package ch.dri56.vault.desktop

import androidx.compose.ui.awt.ComposeWindow
import ch.dri56.vault.AppContainer
import java.awt.Component
import java.awt.Container
import java.awt.EventQueue
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.io.File
import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skiko.SkiaLayer

/**
 * 本物のウィンドウを出して、キーとマウスの操作を確かめる道具（ふだんの試験では何もしない）。
 * VAULT_WINDOW に出力先を入れると動く。API は 127.0.0.1:8765（架空の Vault）だけにつなぐ。
 * 操作はウィンドウに直接送るので、使っている人のマウスとキーボードは動かさない
 */
class WindowCheck {
    @Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")   // shared の internal（接続先の保存）を試験からだけ使う
    @Test
    fun drive() {
        val out = File(System.getenv("VAULT_WINDOW") ?: return).apply { mkdirs() }
        val dir = Files.createTempDirectory("vault-window").toFile()
        lateinit var container: AppContainer
        thread(isDaemon = true) {
            start(dir) { c -> container = c; runBlocking { c.settings.saveConnection("http://127.0.0.1:8765", "demo", "demo", "2026-12-01") } }
        }
        while (Window.getWindows().none { it.isShowing }) Thread.sleep(100)
        val w = Window.getWindows().first { it.isShowing }
        val layer = find(w)!!
        Thread.sleep(3500)

        fun png(name: String) {
            var bytes: ByteArray? = null
            EventQueue.invokeAndWait { bytes = layer.screenshot()?.let { Image.makeFromBitmap(it).encodeToData(EncodedImageFormat.PNG)?.bytes } }
            File(out, "win_$name.png").writeBytes(checkNotNull(bytes))
        }
        fun click(x: Int, y: Int) {
            val target = layer.components.firstOrNull() ?: layer
            for ((id, mask) in listOf(
                MouseEvent.MOUSE_MOVED to 0, MouseEvent.MOUSE_PRESSED to InputEvent.BUTTON1_DOWN_MASK, MouseEvent.MOUSE_RELEASED to 0,
            )) {
                EventQueue.invokeAndWait {
                    target.dispatchEvent(MouseEvent(target, id, System.currentTimeMillis(), mask, x, y, 1, false, if (id == MouseEvent.MOUSE_MOVED) 0 else MouseEvent.BUTTON1))
                }
                Thread.sleep(40)
            }
            Thread.sleep(1200)
        }
        fun send(id: Int, code: Int, ch: Char, mask: Int) = EventQueue.invokeAndWait {
            val target = w.mostRecentFocusOwner ?: layer
            KeyboardFocusManager.getCurrentKeyboardFocusManager()
                .redispatchEvent(target, KeyEvent(target, id, System.currentTimeMillis(), mask, code, ch))
        }
        fun key(code: Int, mask: Int = 0) {
            send(KeyEvent.KEY_PRESSED, code, KeyEvent.CHAR_UNDEFINED, mask)
            send(KeyEvent.KEY_RELEASED, code, KeyEvent.CHAR_UNDEFINED, mask)
            Thread.sleep(1000)
        }
        fun type(text: String) {
            text.forEach { send(KeyEvent.KEY_TYPED, KeyEvent.VK_UNDEFINED, it, 0) }
            Thread.sleep(400)
        }
        // VAULT_WINDOW_BAR を入れると、タイトルバーの明るい色と暗い色を4秒ずつ出して終わる（外から撮って色を確かめる）
        if (System.getenv("VAULT_WINDOW_BAR") != null) {
            for (dark in listOf(false, true)) {
                EventQueue.invokeAndWait { paintTitleBar(w as ComposeWindow, dark) }
                Thread.sleep(4000)
            }
            return
        }
        val ctrl = InputEvent.CTRL_DOWN_MASK
        key(KeyEvent.VK_COMMA, ctrl); png("1_settings")
        key(KeyEvent.VK_ESCAPE); png("2_settings_esc")
        key(KeyEvent.VK_4, ctrl); click(300, 310); png("3_chat")
        click(800, 720); type("draft text"); png("4_typed")
        key(KeyEvent.VK_ESCAPE); png("5_esc1")
        key(KeyEvent.VK_ESCAPE); png("6_esc2")
        key(KeyEvent.VK_2, ctrl); click(300, 337); png("7_project")
        key(KeyEvent.VK_ESCAPE); png("8_project_esc")
        // Enter だけで送る設定（要件 4.63）
        runBlocking { container.settings.setEnterSends(true) }
        fun enter(mask: Int = 0) {
            send(KeyEvent.KEY_PRESSED, KeyEvent.VK_ENTER, '\n', mask)
            send(KeyEvent.KEY_TYPED, KeyEvent.VK_UNDEFINED, '\n', mask)
            send(KeyEvent.KEY_RELEASED, KeyEvent.VK_ENTER, '\n', mask)
            Thread.sleep(400)
        }
        fun threeLines() {
            type("one"); enter(InputEvent.SHIFT_DOWN_MASK); type("two"); enter(ctrl); type("three")
        }
        key(KeyEvent.VK_1, ctrl); click(320, 720); threeLines(); png("9_note_lines")
        enter(); Thread.sleep(800); png("10_note_sent")
        key(KeyEvent.VK_4, ctrl); click(300, 310); click(800, 720); threeLines(); png("11_chat_lines")
        enter(); Thread.sleep(1500); png("12_chat_sent")
    }

    private fun find(c: Component): SkiaLayer? =
        c as? SkiaLayer ?: (c as? Container)?.components?.firstNotNullOfOrNull(::find)
}
