package ch.dri56.vault.data.update

import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.platform.Sha256
import ch.dri56.vault.platform.UpdatePlatform
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val LATEST_RELEASE_URL = "https://api.github.com/repos/gorodrich/vault-app/releases/latest"
private const val DAY_MS = 24 * 60 * 60_000L

/** GitHub の応答のうち使うところ */
@Serializable
private data class ReleaseJson(@SerialName("tag_name") val tag: String, val body: String? = null, val assets: List<AssetJson> = emptyList())

@Serializable
private data class AssetJson(
    val name: String,
    val size: Long,
    val digest: String? = null,
    @SerialName("browser_download_url") val url: String,
)

/** この端末に入れられる版 */
data class AppRelease(val version: String, val notes: String, val fileName: String, val size: Long, val sha256: String?, val url: String)

private val json = Json { ignoreUnknownKeys = true }

/** 応答を読む。この端末用のファイルがなければ null */
internal fun parseRelease(text: String, suffix: String): AppRelease? {
    val r = json.decodeFromString<ReleaseJson>(text)
    val a = r.assets.firstOrNull { it.name.endsWith(suffix) } ?: return null
    return AppRelease(r.tag.removePrefix("v"), r.body.orEmpty().trim(), a.name, a.size, a.digest?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"), a.url)
}

/** [a] が [b] より新しいか。0.1.100 と 0.1.99 を数として比べる */
internal fun isNewer(a: String, b: String): Boolean {
    fun parts(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }
    val x = parts(a)
    val y = parts(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return false
}

enum class UpdateStep { Idle, Checking, Downloading, Installing }

data class UpdateState(
    /** 今より新しい版。なければ null */
    val release: AppRelease? = null,
    val step: UpdateStep = UpdateStep.Idle,
    /** ダウンロードの進み（0〜1） */
    val progress: Float = 0f,
    val message: String? = null,
    /** この版の知らせを「×」で消した */
    val hidden: Boolean = false,
) {
    val busy: Boolean get() = step == UpdateStep.Downloading || step == UpdateStep.Installing
}

/**
 * アプリ内の更新（要件 4.59）。GitHub の最新リリースを1日1回まで見て、「更新」を押したときだけダウンロードして入れる。
 * 相手は GitHub なので、Cloudflare Access のヘッダを付ける VaultApi とは別のクライアントを使う
 */
class AppUpdater internal constructor(
    private val settings: SettingsRepository,
    private val platform: UpdatePlatform,
    private val scope: CoroutineScope,
    private val url: String = LATEST_RELEASE_URL,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    val version: String? get() = platform.version
    val canCancelInstall: Boolean get() = platform.canCancelInstall

    private val _state = MutableStateFlow(UpdateState())
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val client by lazy {
        HttpClient {
            expectSuccess = false
            install(HttpTimeout) {
                requestTimeoutMillis = 20_000
                connectTimeoutMillis = 10_000
                socketTimeoutMillis = 30_000
            }
        }
    }
    private val checking = Mutex()
    private var started = false
    private var job: Job? = null

    /** 画面が出ている間ずっと動く。開いたままでも、1日たてば見直す */
    suspend fun run() {
        if (version == null) return
        while (true) {
            autoCheck()
            delay(60 * 60_000L)
        }
    }

    internal suspend fun autoCheck() {
        checking.withLock {
            if (_state.value.busy) return
            if (!started) {
                started = true
                val failure = platform.takeFailure()
                clean()
                // 前に見つけた分は、読みに行かずに出す
                settings.updateFound()?.let { show(it) }
                if (failure != null) _state.update { it.copy(message = failure, hidden = false) }
            }
            val last = settings.updateCheckedAt()
            // 端末の時計が戻ったときに、ずっと見なくなるのを防ぐ
            if (last != null && now() - last in 0 until DAY_MS) return
            // 自動の確認の失敗は知らせない（1時間後にまた見る）
            fetch()
        }
    }

    /** 設定の「更新を確認」 */
    fun check() {
        if (_state.value.step != UpdateStep.Idle) return
        _state.update { it.copy(step = UpdateStep.Checking, message = null) }
        scope.launch {
            val problem = checking.withLock { fetch() }
            _state.update { it.copy(step = UpdateStep.Idle, message = problem ?: if (it.release == null) "最新版です" else null) }
        }
    }

    /** 見に行く。失敗したらその文を返す */
    private suspend fun fetch(): String? = try {
        val r = client.get(url) { header(HttpHeaders.Accept, "application/vnd.github+json") }
        when {
            r.status.isSuccess() -> {
                val text = r.bodyAsText()
                show(text)
                settings.saveUpdate(text, now())
                null
            }
            r.status.value == 403 || r.status.value == 429 -> "GitHub の確認回数の上限に達しました。1時間ほど後に再度お試しください"
            else -> "更新を確認できませんでした（GitHub の応答 ${r.status.value}）"
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        "更新を確認できませんでした。ネットワークを確認してください"
    }

    private suspend fun show(text: String) {
        val current = version ?: return
        val r = parseRelease(text, platform.suffix)?.takeIf { isNewer(it.version, current) }
        val hidden = r != null && settings.updateHidden() == r.version
        _state.update { it.copy(release = r, hidden = hidden) }
    }

    /** この版の知らせを消す（設定からは更新できる） */
    fun hide() {
        val r = _state.value.release ?: return
        _state.update { it.copy(hidden = true) }
        scope.launch { settings.hideUpdate(r.version) }
    }

    /** 「更新」: ダウンロードし、GitHub の SHA-256 と照らしてから入れる */
    fun install() {
        val r = _state.value.release ?: return
        if (_state.value.step != UpdateStep.Idle) return
        platform.prepare()?.let { problem ->
            _state.update { it.copy(message = problem) }
            return
        }
        _state.update { it.copy(step = UpdateStep.Downloading, progress = 0f, message = null) }
        job = scope.launch {
            var problem: String? = null
            try {
                val path = download(r)
                _state.update { it.copy(step = UpdateStep.Installing) }
                problem = platform.install(path)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BadFile) {
                problem = e.message
            } catch (e: Exception) {
                problem = if (_state.value.step == UpdateStep.Installing) "インストールできませんでした（${e.message}）"
                else "ダウンロードできませんでした。ネットワークと端末の空き容量を確認してください"
            } finally {
                clean()
                _state.update { it.copy(step = UpdateStep.Idle, message = problem) }
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    private class BadFile(message: String) : Exception(message)

    private suspend fun download(r: AppRelease): String {
        val expected = r.sha256 ?: throw BadFile("ファイルを検証する情報がないため、更新を中止しました")
        clean()
        SystemFileSystem.createDirectories(Path(platform.folder))
        // 名前は GitHub から来るので、フォルダの外を指せないようにする
        val path = Path(platform.folder, r.fileName.substringAfterLast('/').substringAfterLast('\\'))
        val sha = Sha256()
        client.prepareGet(r.url) {
            timeout { requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS }
        }.execute { res ->
            if (!res.status.isSuccess()) throw BadFile("ダウンロードできませんでした（GitHub の応答 ${res.status.value}）")
            val body = res.bodyAsChannel()
            val buf = ByteArray(64 * 1024)
            var done = 0L
            SystemFileSystem.sink(path).buffered().use { out ->
                while (true) {
                    val n = body.readAvailable(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    sha.update(buf, n)
                    done += n
                    val p = (done.toFloat() / r.size.coerceAtLeast(1)).coerceAtMost(1f)
                    // 1%ごとに画面を変える
                    if (p - _state.value.progress >= 0.01f || p == 1f) _state.update { it.copy(progress = p) }
                }
            }
        }
        if (!sha.hex().equals(expected, ignoreCase = true)) throw BadFile("ダウンロードしたファイルが壊れているため、更新を中止しました。もう一度お試しください")
        return path.toString()
    }

    private fun clean() {
        val dir = Path(platform.folder)
        runCatching { if (SystemFileSystem.exists(dir)) SystemFileSystem.list(dir).forEach { SystemFileSystem.delete(it, mustExist = false) } }
    }
}
