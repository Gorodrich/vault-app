package ch.dri56.vault.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ch.dri56.vault.data.api.AGENT_GEMINI
import ch.dri56.vault.data.api.ChatModel
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.ChatApi
import ch.dri56.vault.data.api.ChatEvent
import ch.dri56.vault.data.api.ChatStreamException
import ch.dri56.vault.data.api.ChatView
import ch.dri56.vault.data.api.UploadResult
import ch.dri56.vault.platform.PickedFile
import ch.dri56.vault.platform.SharedContent
import ch.dri56.vault.platform.decodeImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal fun failureText(r: ApiResult<*>): String? = when (r) {
    is ApiResult.Ok -> null
    is ApiResult.Failure -> r.message
    is ApiResult.Conflict -> r.message
    ApiResult.NotConfigured -> "API に未接続です。設定から接続先を入力してください"
}

@OptIn(ExperimentalUuidApi::class)
private fun newKey() = Uuid.random().toString()

private const val ATTACH_HEAD = "\n\n📎 添付（Read で読める）:\n"
private const val ATTACH_ONLY = "添付を見てほしい。"

/** 送る前の添付（常時稼働機に置いたもの）と、画像のときの小さな絵 */
class Attachment(val file: UploadResult, val thumb: ImageBitmap?)

/** 発言に添付のパスを書き足す（相手はパスのファイルを読む。決定済み）。画面では splitAttachments で分ける */
internal fun withAttachments(text: String, files: List<UploadResult>): String {
    if (files.isEmpty()) return text
    val head = text.ifEmpty { ATTACH_ONLY }
    return head + ATTACH_HEAD + files.joinToString("\n") { "- ${it.path}" }
}

/**
 * withAttachments の逆: 発言を、本人の文と添付のパスに分ける（パスを文字のまま画面に出さないため）。
 * 形が違えば（本人が似た文を書いただけなど）分けない。文なしで送ったときの既定の文は空にする
 */
internal fun splitAttachments(text: String): Pair<String, List<String>> {
    val at = text.lastIndexOf(ATTACH_HEAD)
    if (at < 0) return text to emptyList()
    val lines = text.substring(at + ATTACH_HEAD.length).lines()
    if (!lines.all { it.startsWith("- ") && it.contains("/uploads/") }) return text to emptyList()
    return text.substring(0, at).let { if (it == ATTACH_ONLY) "" else it } to lines.map { it.removePrefix("- ") }
}

/**
 * 1つの会話（チャット）。chatId が null なら、最初の発言で会話を作る（taskId があればタスクから始めた相談）。
 * 出力は SSE で受ける。返事を作っている間は開いたままにし、切れたら受けた最後の seq から開き直す（要件 4.17）。
 * 返事は常時稼働機で最後まで作られるので、画面を閉じても、開き直せば続きから出る。
 */
class ChatViewModel(
    private val api: ChatApi,
    private var chatId: String?,
    taskId: String?,
    /** 共有の受け口の「相談する」から来たとき: 文字は入力欄に入れ、ファイルは添付にする */
    share: SharedContent? = null,
    /** 新しい相談のモデル: 前に選んだものを読む・選んだものを覚える（要件 4.62） */
    private val loadModel: suspend () -> String? = { null },
    private val saveModel: suspend (String) -> Unit = {},
) : ViewModel() {
    var chat by mutableStateOf<ChatView?>(null)
        private set

    /** 新しい相談を、どのタスクの相談として始めるか */
    var taskId by mutableStateOf(taskId)
        private set

    /** 新しい相談をどのモデルと始めるか。null なら、まだ選んでいない（前の選択もない） */
    private var chosenModel by mutableStateOf<ChatModel?>(null)
    val model: ChatModel get() = chosenModel ?: ChatModel.entries.first()
    val gemini: Boolean get() = (chat?.agent ?: model.agent) == AGENT_GEMINI

    fun chooseModel(model: ChatModel) {
        if (!fresh) return
        chosenModel = model
        viewModelScope.launch { saveModel(model.id) }
    }
    val events = mutableStateListOf<ChatEvent>()
    var error by mutableStateOf<String?>(null)
        private set
    var sending by mutableStateOf(false)
        private set
    var input by mutableStateOf("")

    /** 送る前の添付（常時稼働機に置いたもの。送ったら発言に path を書く） */
    val attachments = mutableStateListOf<Attachment>()

    /** 送った画像の小さな絵。null は出せない（消えた・開けない）。まだ頼んでいないものは入っていない */
    val thumbs = mutableStateMapOf<String, ImageBitmap?>()
    private val askedThumbs = mutableSetOf<String>()

    /** 小さな絵を読む（画面に出たときに呼ぶ。1つにつき1回） */
    fun loadThumb(ref: String) {
        if (ref in thumbs || !askedThumbs.add(ref)) return
        viewModelScope.launch { thumbs[ref] = api.uploadThumb(ref)?.let(::decodeImage) }
    }

    /** いま常時稼働機に置いている途中のファイル */
    var uploadingFile by mutableStateOf<PickedFile?>(null)
        private set
    /** まだ置き終えていない数（PC では、いくつもまとめてドロップできる） */
    private var uploadsLeft by mutableStateOf(0)
    private val uploadLock = Mutex()
    val uploading: Boolean get() = uploadsLeft > 0

    /** 送り直すときに同じ Idempotency-Key を使う（応答だけが届かなかったとき、同じ発言が2回入らないように） */
    private var pending: Pair<Triple<String, String?, ChatModel>, String>? = null
    private var stream: Job? = null

    /** 送った発言（添付のパスつき）。API の出力の列に載って届くまで、先に画面に出しておく */
    var outgoing by mutableStateOf<String?>(null)
        private set
    private var outgoingAfter = 0

    /** 「止める」を押してから、返事が終わるまで */
    var stopping by mutableStateOf(false)
        private set

    val running: Boolean get() = chat?.running == true
    val taskMode: Boolean get() = taskId != null

    /** まだ何も送っていない新しい相談 */
    val fresh: Boolean get() = chatId == null && outgoing == null

    fun chooseTask(id: String?) {
        if (fresh) taskId = id
    }

    init {
        share?.let { sh ->
            sh.text?.let { input = it }
            sh.file?.let(::attach)
            sh.error?.let { error = it }
        }
        if (chatId == null) viewModelScope.launch {
            val last = ChatModel.saved(loadModel())
            if (chosenModel == null && fresh) chosenModel = last
        }
        chatId?.let { id ->
            viewModelScope.launch {
                when (val r = api.chat(id)) {
                    is ApiResult.Ok -> chat = r.value
                    else -> error = failureText(r)
                }
            }
            openStream()
        }
    }

    /** 画面に戻ったとき: 閉じている流れを開き直す（たまっていた分と、返事の続きを受ける） */
    fun resume() {
        if (chatId != null) openStream()
    }

    private fun openStream() {
        val id = chatId ?: return
        if (stream?.isActive == true) return
        stream = viewModelScope.launch {
            var wait = 1_000L
            while (true) {
                try {
                    api.chatEvents(id, events.lastOrNull()?.seq ?: 0).collect { e ->
                        if (e.seq > (events.lastOrNull()?.seq ?: 0)) events.add(e)
                        if (e.kind == "user" && e.seq > outgoingAfter) outgoing = null   // 本物が届いた
                        if (e.kind == "remote") {
                            val url = (e.data["url"] as? JsonPrimitive)?.contentOrNull
                            chat = chat?.copy(remoteUrl = url)
                        }
                        if (e.kind == "end") {
                            val status = (e.data["status"] as? JsonPrimitive)?.contentOrNull ?: "done"
                            chat = chat?.copy(running = false, status = status)
                            stopping = false
                        }
                        error = null
                        wait = 1_000L
                    }
                    break   // API が閉じた = 返事が終わって送り切った
                } catch (e: ChatStreamException) {
                    if (!e.retryable) {
                        error = e.message
                        break
                    }
                    error = "${e.message}。${wait / 1000}秒後に再接続します"
                    delay(wait)
                    wait = (wait * 2).coerceAtMost(30_000L)
                }
            }
            (api.chat(id) as? ApiResult.Ok)?.let { chat = it.value }
            if (!running) stopping = false
        }
    }

    /** 添付を常時稼働機に置く（📎・共有から）。置けたら送る前の添付に並べる */
    fun attach(file: PickedFile) {
        uploadsLeft++
        if (uploadingFile == null) uploadingFile = file
        viewModelScope.launch {
            uploadLock.withLock {
                uploadingFile = file
                when (val r = api.upload(file)) {
                    is ApiResult.Ok -> { attachments.add(Attachment(r.value, file.thumb)); error = null }
                    else -> error = "添付ファイルをアップロードできませんでした: ${failureText(r)}"
                }
                uploadingFile = null
                uploadsLeft--
            }
        }
    }

    fun reportError(message: String) {
        error = message
    }

    fun removeAttachment(a: Attachment) {
        attachments.remove(a)
    }

    /** Claude アプリで続けている間の URL（その間はここから送れない） */
    val remoteUrl: String? get() = chat?.remoteUrl
    var remoteBusy by mutableStateOf(false)
        private set

    /** 「Claude で続ける」を出せるか: 一度返事が来ていて（会話がある）、返事を作っていない */
    val canContinueInClaude: Boolean get() = chat?.sessionId != null && !gemini && !running && remoteUrl == null && !remoteBusy

    val canSend: Boolean get() = !sending && !running && !uploading && remoteUrl == null && !remoteBusy &&
        (input.isNotBlank() || attachments.isNotEmpty())

    /** Claude アプリで続ける: 常時稼働機で対話の claude を起動し、出た URL を open で開く */
    fun continueInClaude(open: (String) -> Unit) {
        val id = chatId ?: return
        remoteBusy = true
        viewModelScope.launch {
            when (val r = api.startRemote(id)) {
                is ApiResult.Ok -> { chat = r.value.chat; error = null; open(r.value.url) }
                else -> error = failureText(r)
            }
            remoteBusy = false
            stream?.cancel()   // 「ここから Claude アプリで続けた」の印を受ける
            stream = null
            openStream()
        }
    }

    /** アプリに戻す: 常時稼働機の対話の claude を終える。次の送信からはここで続く */
    fun backToApp() {
        val id = chatId ?: return
        remoteBusy = true
        viewModelScope.launch {
            when (val r = api.endRemote(id, newKey())) {
                is ApiResult.Ok -> { chat = r.value.chat; error = null }
                else -> error = failureText(r)
            }
            remoteBusy = false
            stream?.cancel()
            stream = null
            openStream()
        }
    }

    fun send() {
        if (!canSend) return
        val draft = input
        val files = attachments.toList()
        val text = withAttachments(draft.trim(), files.map { it.file })
        val model = model
        val body = Triple(text, taskId, model)
        val key = pending?.takeIf { it.first == body }?.second ?: newKey()
        pending = body to key
        // 届くのを待たずに画面に出し、入力欄を空ける。送れなかったら restoreDraft で戻す
        outgoingAfter = events.lastOrNull()?.seq ?: 0
        outgoing = text
        input = ""
        attachments.clear()
        // 送ったばかりの画像は、手元の小さな絵をそのまま出す
        files.forEach { a -> a.thumb?.let { t -> sentFile(a.file.path).thumbRef?.let { ref -> thumbs[ref] = t } } }
        sending = true
        viewModelScope.launch {
            val id = chatId
            val r = if (id == null) api.newChat(text, taskId, model, key) else api.sendChatMessage(id, text, key)
            sending = false
            when (r) {
                is ApiResult.Ok -> {
                    chat = r.value
                    chatId = r.value.id
                    pending = null
                    // 古い API は指定を読まずに既定のモデルで答えるので、黙って違うモデルにしない
                    error = if (id == null && r.value.model != model.id) "常時稼働機の API が古いため、${model.label} ではなく既定のモデルで回答します" else null
                    stream?.cancel()   // 前の返事の流れが残っていれば閉じて、新しい返事を受け直す
                    stream = null
                    openStream()
                }
                is ApiResult.Conflict -> {
                    restoreDraft(draft, files)
                    error = r.message
                    (api.chat(chatId ?: return@launch) as? ApiResult.Ok)?.let { chat = it.value }
                }
                else -> {
                    restoreDraft(draft, files)
                    error = "送信できませんでした: ${failureText(r)}"
                }
            }
        }
    }

    /** 送れなかった発言を入力欄に戻す（送っている間に書いた文があれば、その前に付ける） */
    private fun restoreDraft(draft: String, files: List<Attachment>) {
        outgoing = null
        input = listOf(draft, input).filter { it.isNotBlank() }.joinToString("\n")
        attachments.addAll(0, files)
    }

    fun stop() {
        val id = chatId ?: return
        if (stopping) return
        stopping = true
        viewModelScope.launch {
            when (val r = api.stopChat(id, newKey())) {
                // 止めたら end が届いて stopping が下りる。もう終わっていたら、ここで下ろす
                is ApiResult.Ok -> if (!r.value.stopped) { chat = r.value.chat; stopping = false }
                else -> { error = failureText(r); stopping = false }
            }
        }
    }
}
