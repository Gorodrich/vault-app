package ch.dri56.vault

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import ch.dri56.vault.platform.BlockAlarm
import ch.dri56.vault.platform.BlockAlarms
import ch.dri56.vault.platform.ExpiryAlarm
import ch.dri56.vault.platform.FilePicker
import ch.dri56.vault.platform.Fix
import ch.dri56.vault.platform.LocationPlatform
import ch.dri56.vault.platform.OutboxScheduler
import ch.dri56.vault.platform.PickedFile
import ch.dri56.vault.platform.PushPlatform
import ch.dri56.vault.platform.SecretStore
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * PC の画面を、ウィンドウを出さずに描いて画像にする（見た目を確かめる道具。ふだんの試験では何もしない）。
 * VAULT_SHOTS に出力先を入れると動く。API は 127.0.0.1:8765（架空の Vault）だけにつなぐ
 */
class Shots {
    @Test
    fun shoot() {
        val out = File(System.getenv("VAULT_SHOTS") ?: return).apply { mkdirs() }
        val dark = System.getenv("VAULT_SHOTS_NAME").orEmpty()
        val container = createAppContainer(
            Files.createTempDirectory("vault-shots").toFile(), Plain, object : OutboxScheduler { override fun scheduleWhenOnline() = Unit },
            NoFiles, NoAlarms, NoPush, NoLocation, FakeUpdates(),
        )
        runBlocking(Dispatchers.Main) {
            container.settings.saveConnection("http://127.0.0.1:8765", "demo", "demo", "2026-12-01")
            val commands = MutableSharedFlow<AppCommand>(extraBufferCapacity = 8)
            val s = Stage(1200, 800, out, dark) { App(container, commands = commands) }
            s.settle(3500); s.png("today")
            s.click(800f, 230f, PointerButton.Secondary); s.settle(700); s.png("today_right")
            s.click(320f, 760f); s.settle(500)
            // 帯からタイムラインへ引っ張る
            s.drag(126f, 217f, 800f, 700f); s.settle(1500); s.png("today_dropped")
            for ((c, n) in listOf(AppCommand.Projects to "projects", AppCommand.Diary to "diary", AppCommand.Chat to "chat")) {
                commands.emit(c); s.settle(1000)
                if (n == "projects") { s.click(300f, 337f); s.settle(1200) }
                if (n == "chat") { s.click(300f, 280f); s.settle(1500) }
                s.png(n)
            }
            commands.emit(AppCommand.Settings); s.settle(1200); s.png("settings")
            s.close()
            val big = Stage(1920, 1040, out, dark) { App(container, commands = commands) }
            big.settle(2000); big.png("big_today")
            commands.emit(AppCommand.Projects); big.settle(1000); big.click(300f, 337f); big.settle(1000); big.png("big_projects")
            commands.emit(AppCommand.Chat); big.settle(1000); big.click(300f, 280f); big.settle(1500); big.png("big_chat")
            big.close()
            val small = Stage(480, 760, out, dark) { App(container, commands = commands) }
            small.settle(2000); small.png("small")
            small.close()
            val tall = Stage(900, 2600, out, dark) { App(container, commands = commands) }
            tall.settle(500); commands.emit(AppCommand.Settings); tall.settle(1500); tall.png("settings_all")
            tall.close()
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
internal class Stage(w: Int, h: Int, private val out: File, private val prefix: String, content: @Composable () -> Unit) {
    private val owner = object : LifecycleOwner, ViewModelStoreOwner {
        override val lifecycle = LifecycleRegistry(this)
        override val viewModelStore = ViewModelStore()
    }.apply { lifecycle.currentState = Lifecycle.State.RESUMED }
    private val scene = ImageComposeScene(w, h, Density(1f), Dispatchers.Main) {
        CompositionLocalProvider(LocalLifecycleOwner provides owner, LocalViewModelStoreOwner provides owner, content = content)
    }
    private val began = System.nanoTime()

    fun frame() = scene.render(System.nanoTime() - began)

    suspend fun settle(ms: Long) {
        val end = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < end) {
            frame().close()
            delay(16)
        }
    }

    suspend fun png(name: String) {
        val bytes = frame().encodeToData()!!.bytes
        withContext(Dispatchers.IO) { File(out, "$prefix$name.png").writeBytes(bytes) }
    }

    fun click(x: Float, y: Float, button: PointerButton = PointerButton.Primary) {
        val at = Offset(x, y)
        val right = button == PointerButton.Secondary
        scene.sendPointerEvent(PointerEventType.Move, at)
        scene.sendPointerEvent(PointerEventType.Press, at, buttons = PointerButtons(isPrimaryPressed = !right, isSecondaryPressed = right), button = button)
        scene.sendPointerEvent(PointerEventType.Release, at, buttons = PointerButtons(), button = button)
    }

    suspend fun drag(x0: Float, y0: Float, x1: Float, y1: Float) {
        val held = PointerButtons(isPrimaryPressed = true)
        scene.sendPointerEvent(PointerEventType.Move, Offset(x0, y0))
        scene.sendPointerEvent(PointerEventType.Press, Offset(x0, y0), buttons = held, button = PointerButton.Primary)
        for (i in 1..20) {
            scene.sendPointerEvent(PointerEventType.Move, Offset(x0 + (x1 - x0) * i / 20, y0 + (y1 - y0) * i / 20), buttons = held)
            settle(20)
        }
        scene.sendPointerEvent(PointerEventType.Release, Offset(x1, y1), buttons = PointerButtons(), button = PointerButton.Primary)
    }

    fun close() {
        owner.lifecycle.currentState = Lifecycle.State.DESTROYED
        owner.viewModelStore.clear()
        scene.close()
    }
}

private object Plain : SecretStore {
    override fun encrypt(plain: String) = plain
    override fun decrypt(sealed: String) = sealed
}

private object NoFiles : FilePicker {
    @Composable
    override fun rememberLauncher(onPicked: (PickedFile?, String?) -> Unit): () -> Unit = {}
}

private object NoAlarms : BlockAlarms {
    override fun replaceAll(alarms: List<BlockAlarm>) = Unit
    override fun canExact() = true
    override fun notificationsAllowed() = true

    @Composable
    override fun rememberNotificationPermission(onResult: (Boolean) -> Unit): () -> Unit = { onResult(true) }
    override fun openExactAlarmSettings() = Unit
    override fun setNightReminder(hour: Int?, minute: Int) = Unit
    override fun markNightDone(day: String) = Unit
    override fun replaceExpiry(alarms: List<ExpiryAlarm>) = Unit
    override fun expiryFired() = emptyMap<String, String>()
}

private object NoPush : PushPlatform {
    override val used = false
    override val available = false
    override val deviceName = "test"
    override fun newKey() = ""
    override fun clearChat(chatId: String) = Unit
}

private object NoLocation : LocationPlatform {
    override val supported = false
    override fun allowed() = false

    @Composable
    override fun rememberPermission(background: Boolean, onResult: (Boolean) -> Unit): () -> Unit = {}
    override suspend fun current(precise: Boolean, maxAgeMs: Long): Fix? = null
    override fun trouble(): String? = null
    override fun start() = Unit
    override fun stop() = Unit
}
