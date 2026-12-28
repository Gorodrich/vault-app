package ch.dri56.vault.desktop

import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import ch.dri56.vault.platform.Fix
import ch.dri56.vault.platform.LocationPlatform
import ch.dri56.vault.platform.OutboxScheduler
import ch.dri56.vault.platform.PushPlatform
import androidx.compose.runtime.Composable
import java.awt.GraphicsEnvironment
import java.io.File
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.StandardOpenOption
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val isWindows = System.getProperty("os.name").startsWith("Windows")
internal val isLinux = System.getProperty("os.name") == "Linux"

/**
 * 設定・送信待ちなどを置くフォルダ。
 * Windows の %LOCALAPPDATA%\Vault はインストール先になるので、別の名前にする（入れ直しで消えないように）。
 * VAULT_APP_DATA で変えられる（試すとき、ふだん使うものと分ける）
 */
internal fun dataDir(): File {
    val home = System.getProperty("user.home")
    val dir = System.getenv("VAULT_APP_DATA")?.let(::File)
        ?: if (isWindows) File(System.getenv("LOCALAPPDATA") ?: "$home\\AppData\\Local", "ch.dri56.vault")
        else File(System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share", "ch.dri56.vault")
    dir.mkdirs()
    return dir
}

/** 同じフォルダを使うアプリを1つだけにする。2つ目は、先に動いているものに「前に出て」と伝える */
internal class SingleInstance(dir: File) {
    private val lockFile = File(dir, "app.lock")
    private val socket = File(dir, "app.sock")

    /** はじめの1つなら true。[onShow] は、2つ目が起動されたときに呼ぶ */
    fun acquire(onShow: () -> Unit): Boolean {
        val lock = FileChannel.open(lockFile.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).tryLock()
        val address = UnixDomainSocketAddress.of(socket.toPath())
        if (lock == null) {
            // つなぐこと自体が合図
            try { SocketChannel.open(address).close() } catch (_: IOException) { }
            return false
        }
        held += lock
        // 合図を受けられなくても、アプリは動かす
        try {
            socket.delete()   // 前回の残り
            val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(address)
            thread(isDaemon = true, name = "single-instance") {
                try {
                    while (true) {
                        server.accept().close()
                        onShow()
                    }
                } catch (_: IOException) { }
            }
        } catch (_: IOException) {
        } catch (_: UnsupportedOperationException) { }
        return true
    }

    private companion object {
        // どこからも参照しないと、GC でチャンネルが閉じてロックが外れ、2つ目が動いてしまう
        val held = mutableListOf<FileLock>()
    }
}

// ---- ウィンドウの大きさと位置 ----

private const val WINDOW_FILE = "window.properties"

internal fun loadWindowState(dir: File): WindowState {
    val p = Properties().apply { File(dir, WINDOW_FILE).takeIf { it.exists() }?.inputStream()?.use(::load) }
    fun num(k: String) = p.getProperty(k)?.toFloatOrNull()
    val size = DpSize((num("w") ?: 1200f).coerceAtLeast(420f).dp, (num("h") ?: 800f).coerceAtLeast(560f).dp)
    val x = num("x")
    val y = num("y")
    // 外した画面の上に出て見えなくならないよう、上の端がどれかの画面に入っているときだけ使う
    val visible = x != null && y != null && GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        .any { it.defaultConfiguration.bounds.contains((x + size.width.value / 2).toInt(), (y + 10).toInt()) }
    return WindowState(
        placement = if (p.getProperty("maximized") == "true") WindowPlacement.Maximized else WindowPlacement.Floating,
        position = if (visible) WindowPosition(x!!.dp, y!!.dp) else WindowPosition(Alignment.Center),
        size = size,
    )
}

internal fun saveWindowState(dir: File, s: WindowState) {
    val file = File(dir, WINDOW_FILE)
    val p = Properties()
    try {
        if (file.exists()) file.inputStream().use(p::load)
        p["maximized"] = (s.placement == WindowPlacement.Maximized).toString()
        // 最大化の間の大きさは覚えない（元に戻したときに、前の大きさになるように）
        if (s.placement == WindowPlacement.Floating && !s.isMinimized) {
            p["w"] = s.size.width.value.toString()
            p["h"] = s.size.height.value.toString()
            if (s.position.isSpecified) {
                p["x"] = s.position.x.value.toString()
                p["y"] = s.position.y.value.toString()
            }
        }
        file.outputStream().use { p.store(it, null) }
    } catch (_: IOException) { }
}

// ---- Android だけのもの ----

/** 送信待ち: アプリが動いている間、間を空けて送り直す（閉じている間の分は、次に開いたときに送る） */
internal class RetryOutboxScheduler : OutboxScheduler {
    var send: (suspend () -> Boolean)? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val waiting = AtomicBoolean()

    override fun scheduleWhenOnline() {
        if (!waiting.compareAndSet(false, true)) return
        scope.launch {
            var wait = 15_000L
            try {
                do {
                    delay(wait)
                    wait = (wait * 2).coerceAtMost(5 * 60_000L)
                } while (send?.invoke() != true)
            } finally {
                waiting.set(false)
            }
        }
    }
}

internal object NoPush : PushPlatform {
    override val used = false
    override val available = false
    override val deviceName: String get() = System.getProperty("os.name")
    override fun newKey(): String = error("PC ではプッシュ通知を使わない")
    override fun clearChat(chatId: String) = Unit
}

internal object NoLocation : LocationPlatform {
    override val supported = false
    override fun allowed() = false

    @Composable
    override fun rememberPermission(background: Boolean, onResult: (Boolean) -> Unit): () -> Unit = { onResult(false) }

    override suspend fun current(precise: Boolean, maxAgeMs: Long): Fix? = null
    override fun trouble(): String? = null
    override fun start() = Unit
    override fun stop() = Unit
}
