package ch.dri56.vault.data.sync

import ch.dri56.vault.data.JST
import ch.dri56.vault.data.api.ActionBody
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.DraftBody
import ch.dri56.vault.data.api.DueBody
import ch.dri56.vault.data.api.EstimateBody
import ch.dri56.vault.data.api.NoteBody
import ch.dri56.vault.data.api.NoteDeleteBody
import ch.dri56.vault.data.api.NoteEditBody
import ch.dri56.vault.data.api.PlanBody
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.TodayDraftBody
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.api.WaitBody
import ch.dri56.vault.data.db.OutboxDao
import ch.dri56.vault.data.db.OutboxEntry
import ch.dri56.vault.platform.OutboxScheduler
import io.ktor.http.encodeURLQueryComponent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * API への書き込み1つ。key は Idempotency-Key（送り直しでも変えない。要件 3.1）、at は本人が操作した時刻。
 */
sealed class Op(val label: String) {
    @OptIn(ExperimentalUuidApi::class)
    val key: String = Uuid.random().toString()
    val at: Instant = Clock.System.now()

    class Plan(val day: LocalDate, val plan: List<String>, val hold: List<String>) : Op("今日やる・保留の一覧")
    /**
     * action は done・cancel・reopen。reason は本人の理由（空なら null）。台帳の行の注記に残り、Claude が読む
     * （Discord のボタンの入力欄と同じ。要件 1節の課題）。完了候補のあるタスクの done は、API が「承認」として書く
     */
    class Action(val task: TaskView, val action: String, val reason: String? = null) :
        Op("「${task.title}」を${actionLabel(action, task)}")
    class Due(val task: TaskView, val due: LocalDate?, val reason: String? = null) :
        Op(if (due == null) "「${task.title}」の期限を外す" else "「${task.title}」の期限を $due に")
    /** 本人が決めた所要時間（分。5分単位）。null は外す（次の見積もりは Claude に任せる） */
    class SetEstimate(val task: TaskView, val minutes: Int?) :
        Op(if (minutes == null) "所要時間を外す" else "所要時間を${durationText(minutes)}に")
    class Wait(val task: TaskView, val what: String) : Op("「${task.title}」を待ちに設定")
    class Unwait(val task: TaskView) : Op("「${task.title}」の待ちを外す")
    class RejectUnwait(val task: TaskView) : Op("「${task.title}」の待ち解除候補を却下")
    class RejectCandidate(val task: TaskView, val reason: String? = null) : Op("「${task.title}」の完了候補を却下")
    class TriageDone(val day: LocalDate, val kind: String) : Op("振り分け完了の記録")
    /**
     * 夜の締めの日記の下書きを routine_bot に頼む（構築方針 決定事項43）。key がそのまま頼みの req になる
     * （送り直しでも同じ頼み）。頼みはその日の「締め済み」の印にもなる（Bot が振り返りの DM を出さない）
     */
    class DiaryDraft(val day: LocalDate) : Op("$day の日記下書きをリクエスト")
    /** 起床（要件 4.53）。API の活動日を、押した日に切り替える。朝の提案はまだ作らない */
    class Wake : Op("起床") {
        val day: LocalDate = at.toLocalDateTime(JST).date
    }
    /** 就寝の時刻を routine_bot に伝える（仮の睡眠時間に使う）。日記の「就寝」の一言は別に足す */
    class Sleep(val day: LocalDate) : Op("就寝の時刻")
    /** 朝の提案（/today）を頼む。plan と振り分けを終えた印より後に送る（その結果を踏まえて作るため）。key が頼みの req */
    class TodayDraft(val day: LocalDate, val redo: Boolean) : Op("今日の提案をリクエスト")
    /** 一言を日次ノートの「## 手動」欄に足す（day は書いた時点の活動日） */
    class Note(val day: LocalDate, val text: String) : Op("一言「${text.lineSequence().first().take(20)}」")
    /**
     * 一言を直す・消す（日記タブ）。index と raw は GET /diary で読んだときのもの。
     * ほかで書き換えられていたら API が 409 を返す（上書きしない）。text が null なら消す
     */
    class EditNote(val day: LocalDate, val index: Int, val raw: String, val text: String?) :
        Op((if (text == null) "一言を削除「" else "一言を編集「") + raw.lineSequence().first().take(20) + "」")
    /** 習慣の値（frontmatter）。values は送る項目だけ（JsonNull で空にする）。項目名は API のまま（wake・mood など） */
    class Habits(val day: LocalDate, val values: Map<String, JsonElement>) : Op("$day の習慣の値")
}

/** 45分・1時間・1時間30分 */
internal fun durationText(minutes: Int): String = when {
    minutes < 60 -> "${minutes}分"
    minutes % 60 == 0 -> "${minutes / 60}時間"
    else -> "${minutes / 60}時間${minutes % 60}分"
}

private fun actionLabel(action: String, task: TaskView) = when (action) {
    "done" -> if (task.candidate != null) "承認して済みに" else "済みに"
    "cancel" -> "取りやめに"
    "reopen" -> "未完了に戻す"
    else -> action
}

private val json = Json

/** 送信待ちの表に入れる形（HTTP の要求そのもの）。本文の at で、後から送っても操作した時刻が API に伝わる */
private fun Op.toEntry(seq: Long): OutboxEntry {
    val at = at.toString()
    val (method, path, body) = when (this) {
        is Op.Plan -> Triple("PUT", "/v1/days/$day/plan", json.encodeToString(PlanBody(plan, hold)))
        is Op.Action -> Triple("POST", "/v1/tasks/${task.id}/$action", json.encodeToString(ActionBody(at = at, reason = reason)))
        is Op.Due -> Triple("PUT", "/v1/tasks/${task.id}/due", json.encodeToString(DueBody(due?.toString(), at, reason)))
        is Op.SetEstimate -> Triple("PUT", "/v1/tasks/${task.id}/estimate", json.encodeToString(EstimateBody(minutes)))
        is Op.Wait -> Triple("PUT", "/v1/tasks/${task.id}/wait", json.encodeToString(WaitBody(what, at)))
        is Op.Unwait -> Triple("DELETE", "/v1/tasks/${task.id}/wait", null)
        is Op.RejectUnwait -> Triple("DELETE", "/v1/tasks/${task.id}/unwait-candidate", null)
        is Op.RejectCandidate ->
            Triple("DELETE", "/v1/tasks/${task.id}/candidate" + (reason?.let { "?reason=" + it.encodeURLQueryComponent() } ?: ""), null)
        is Op.TriageDone -> Triple("PUT", "/v1/days/$day/triage/$kind", null)
        is Op.DiaryDraft -> Triple("POST", "/v1/days/$day/diary-draft", json.encodeToString(DraftBody(at)))
        is Op.Wake -> Triple("POST", "/v1/days/$day/wake", json.encodeToString(DraftBody(at)))
        is Op.Sleep -> Triple("POST", "/v1/days/$day/sleep", json.encodeToString(DraftBody(at)))
        is Op.TodayDraft -> Triple("POST", "/v1/days/$day/today-draft", json.encodeToString(TodayDraftBody(at, redo)))
        is Op.Note -> Triple("POST", "/v1/days/$day/notes", json.encodeToString(NoteBody(text, at)))
        is Op.EditNote ->
            if (text == null) Triple("DELETE", "/v1/days/$day/notes/$index", json.encodeToString(NoteDeleteBody(raw)))
            else Triple("PATCH", "/v1/days/$day/notes/$index", json.encodeToString(NoteEditBody(raw, text)))
        is Op.Habits -> Triple("PATCH", "/v1/days/$day/habits", JsonObject(values + ("at" to JsonPrimitive(at))).toString())
    }
    return OutboxEntry(opId = key, method = method, path = path, body = body, at = at, label = label, seq = seq)
}

/**
 * 書き込みを、送信待ち（Room の outbox）に入れてから、入れた順に1本ずつ送る（要件 4.1）。
 * - つながらない・5xx・503・未設定: そこで止め、残りは表に残す。OutboxScheduler（WorkManager）がつながったときに drain() を呼ぶ。
 *   順を守るのは、済み → 戻す のような前後のある操作を入れ替えないため。
 * - 409・4xx: 送り直しても通らない。画面が結果を待っていれば画面に出して表から消す。待っていなければ（裏で送った）
 *   rejected として表に残し、今日タブに出す（本人が見て消す）。
 * - 新しい plan が入ったら、同じ日のまだ送っていない plan は消す（plan は一覧全体を置き換えるので要らない）。
 */
class OpSender internal constructor(
    private val api: VaultApi,
    private val dao: OutboxDao,
    private val scheduler: OutboxScheduler,
    private val scope: CoroutineScope,
) {
    /** submit の順を保つため、表へ入れるのは1本のコルーチンだけ */
    private val inbox = Channel<Pair<Op, CompletableDeferred<ApiResult<TaskView?>>>>(Channel.UNLIMITED)
    private val drainLock = Mutex()
    /** 結果を待っている画面（opId → 結果）。プロセスが終われば消える（表の中身は残る） */
    private val waiters = mutableMapOf<String, CompletableDeferred<ApiResult<TaskView?>>>()
    private val waitersLock = Mutex()
    /** いま送っている途中の opId（discard で消させない） */
    private var inFlight: String? = null

    /** まだ送れていない数 */
    val pendingCount: Flow<Int> = dao.pendingCountFlow()
    /** 断られたもの（裏で送ったもの） */
    val rejected: Flow<List<OutboxEntry>> = dao.rejectedFlow()

    init {
        scope.launch {
            for ((op, done) in inbox) {
                // 待つ側を先に登録する（入れた直後に、動いている drain が送り終えることがあるため）
                waitersLock.withLock { waiters[op.key] = done }
                if (op is Op.Plan) dao.deletePendingPut("/v1/days/${op.day}/plan")
                dao.insert(op.toEntry(dao.maxSeq() + 1))
                kick()
            }
        }
        kick()   // 前回の起動で送れなかったもの
    }

    /**
     * 送る。結果は待っても待たなくてもよい。つながらなかったときの結果は Failure(retryable = true)
     * （表には残り、つながったら送る）
     */
    fun submit(op: Op): Deferred<ApiResult<TaskView?>> {
        val done = CompletableDeferred<ApiResult<TaskView?>>()
        inbox.trySend(op to done)
        return done
    }

    /** 裏で drain() する（画面を開いたとき・「今すぐ送る」） */
    fun kick() {
        scope.launch { drain() }
    }

    /**
     * 送信待ちを順に送る。全部送れた（残りが rejected だけ）なら true、つながらず止めたら false。
     * WorkManager の作業からも呼ぶ（false なら作業を retry にする）。
     */
    suspend fun drain(): Boolean = drainLock.withLock {
        var allSent = true
        while (true) {
            val e = dao.firstPending() ?: break
            inFlight = e.opId
            val r = api.sendRaw(e.method, e.path, e.body, e.opId)
            inFlight = null
            val waiter = waitersLock.withLock { waiters.remove(e.opId) }
            when {
                r is ApiResult.Ok -> dao.delete(e.opId)
                r is ApiResult.Conflict || (r is ApiResult.Failure && !r.retryable) -> {
                    if (waiter != null) dao.delete(e.opId)
                    else dao.markRejected(e.opId, (r as? ApiResult.Conflict)?.message ?: (r as ApiResult.Failure).message)
                }
                else -> {
                    // つながらない・5xx・未設定: ここで止める（後のものも送らない）
                    waiter?.complete(r)
                    scheduler.scheduleWhenOnline()
                    allSent = false
                    break
                }
            }
            waiter?.complete(r)
        }
        allSent
    }

    /**
     * まだ送っていない書き込みを取り消す（「戻す」で、送る前に取り消すとき）。取り消せたら true。
     * 送っている途中・送った後なら false（呼んだ側が逆の操作を送る）。
     */
    suspend fun discard(op: Op): Boolean {
        if (inFlight == op.key) return false
        val removed = dao.deletePending(op.key) > 0
        // 待っている画面には「何もしなかった」として返す
        if (removed) waitersLock.withLock { waiters.remove(op.key) }?.complete(ApiResult.Ok(null))
        return removed
    }

    suspend fun clearRejected() = dao.clearRejected()
}
