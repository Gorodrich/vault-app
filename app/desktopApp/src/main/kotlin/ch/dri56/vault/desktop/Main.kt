package ch.dri56.vault.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.configureSwingGlobalsForCompose
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberTrayState
import ch.dri56.vault.App
import ch.dri56.vault.AppCommand
import ch.dri56.vault.AppContainer
import ch.dri56.vault.createAppContainer
import ch.dri56.vault.platform.SharedContent
import ch.dri56.vault.ui.share.ShareSheet
import java.awt.Dimension
import java.awt.Toolkit
import java.io.File
import kotlin.system.exitProcess
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import org.jetbrains.skia.Image

/** Windows・Linux の入口（要件 4.58） */
fun main() {
    if (isLinux) {
        nameWindowsAfterMain()
        followCaretWithCandidates()
    }
    if (isWindows) keepCandidatesOffText()
    start(dataDir())
}

/**
 * Linux のデスクトップは、ウィンドウの名前（WM_CLASS）と .desktop の StartupWMClass を照らしてアイコンを選ぶ。
 * AWT は最初に使われたスレッドの一番下のクラスを名前にするので、ここで使い始めて ch-dri56-vault-desktop-MainKt にする
 * （別のスレッドからだと java-lang-Thread になる）。このファイルかパッケージの名前を変えたら scripts/build-deb.sh も直す。
 */
@OptIn(ExperimentalComposeUiApi::class)
private fun nameWindowsAfterMain() {
    configureSwingGlobalsForCompose()   // 画面の倍率は、AWT を使い始める前に決めておく必要がある
    Toolkit.getDefaultToolkit()
}

/** [ready] は、ウィンドウを出す前に呼ぶ（試験で接続先を入れるため） */
internal fun start(dir: File, ready: (AppContainer) -> Unit = {}) {
    val show = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    // もう動いていれば、そちらのウィンドウを前に出して終わる（同じ設定のファイルを2つで開くと壊れる）
    if (!SingleInstance(dir).acquire { show.tryEmit(Unit) }) exitProcess(0)

    val notices = MutableSharedFlow<Notice>(extraBufferCapacity = 16)
    val alarms = DesktopAlarms(dir) { notices.tryEmit(it) }
    val files = DesktopFilePicker()
    val outbox = RetryOutboxScheduler()
    val restart = MutableSharedFlow<Unit>(replay = 1)
    val updates = DesktopUpdates(dir) { restart.tryEmit(Unit) }
    val container = createAppContainer(dir, KeyFileSecretStore(dir), outbox, files, alarms, NoPush, NoLocation, updates)
    outbox.send = container::sendOutbox
    ready(container)
    val commands = MutableSharedFlow<AppCommand>(extraBufferCapacity = 8)
    val icon = BitmapPainter(Image.makeFromEncoded(resource("vault.png")).toComposeImageBitmap())

    application(exitProcessOnExit = true) {
        val windowState = remember { loadWindowState(dir) }
        val tray = rememberTrayState()
        // 最後に出した通知。Windows では、通知を押したことがトレイのアイコンの操作として届く
        var last by remember { mutableStateOf<Notice?>(null) }
        fun quit() {
            saveWindowState(dir, windowState)
            exitApplication()
        }

        fun openNotice(n: Notice?) {
            show.tryEmit(Unit)
            when (n?.open) {
                Open.Night -> container.pendingOpenNight.value = true
                Open.Settings -> container.pendingOpenSettings.value = true
                Open.Chat -> container.pendingOpenChat.value = n.chatId
                Open.Window, null -> Unit
            }
        }

        LaunchedEffect(Unit) { alarms.run() }
        LaunchedEffect(Unit) { restart.collect { quit() } }   // 更新で開き直す
        LaunchedEffect(Unit) {
            container.pollInsteadOfPush { id, title, text -> notices.tryEmit(Notice(title, text, Open.Chat, id)) }
        }
        LaunchedEffect(Unit) {
            notices.collect { n ->
                if (isLinux) notifyLinux(n) { openNotice(n) }
                else {
                    last = n
                    tray.sendNotification(Notification(n.title, n.text, Notification.Type.None))
                }
            }
        }
        // トレイのない環境（GNOME など）では出さない。Linux の通知は notify-send なので、なくても届く
        if (isTraySupported) Tray(
            icon = icon,
            state = tray,
            tooltip = "Vault",
            onAction = {
                openNotice(last)
                last = null
            },
            menu = {
                Item("開く", onClick = { openNotice(null) })
                Item("終了", onClick = ::quit)
            },
        )

        Window(
            onCloseRequest = ::quit,
            state = windowState,
            title = "Vault",
            icon = icon,
            onPreviewKeyEvent = { e -> shortcut(e)?.let { commands.tryEmit(it) } ?: false },
        ) {
            MatchTitleBar(window)
            LaunchedEffect(Unit) {
                window.minimumSize = Dimension(420, 560)
                show.collect {
                    windowState.isMinimized = false
                    // 前に出すのを OS に止められることがあるので、一瞬だけいちばん上にする
                    window.isAlwaysOnTop = true
                    window.toFront()
                    window.requestFocus()
                    delay(100)
                    window.isAlwaysOnTop = false
                }
            }
            // 相談の画面の外に落とされたファイル: Android の「共有」と同じ送り先のシートを出す
            var shared by remember { mutableStateOf<SharedContent?>(null) }
            val drop = files.dropTarget(onHover = {}, onPicked = { file, error -> shared = SharedContent(null, file, error) })
            Box(Modifier.fillMaxSize().then(drop)) {
                App(container, commands = commands)
                shared?.let { content ->
                    ShareSheet(
                        container,
                        content,
                        onConsult = {
                            container.pendingShare.value = content
                            commands.tryEmit(AppCommand.ConsultShared)
                            shared = null
                        },
                        onFinished = { shared = null },
                    )
                }
            }
        }
    }
}

/** ショートカットキー。ほかのキーは null（画面に渡す） */
internal fun shortcut(e: KeyEvent): AppCommand? {
    if (e.type != KeyEventType.KeyDown || e.isAltPressed || e.isShiftPressed) return null
    if (e.key == Key.F5) return AppCommand.Refresh
    if (!e.isCtrlPressed) return null
    return when (e.key) {
        Key.One -> AppCommand.Today
        Key.Two -> AppCommand.Projects
        Key.Three -> AppCommand.Diary
        Key.Four -> AppCommand.Chat
        Key.Comma -> AppCommand.Settings
        Key.R -> AppCommand.Refresh
        else -> null
    }
}

private fun resource(name: String): ByteArray =
    checkNotNull(Thread.currentThread().contextClassLoader.getResourceAsStream(name)) { "$name がない" }.use { it.readBytes() }
