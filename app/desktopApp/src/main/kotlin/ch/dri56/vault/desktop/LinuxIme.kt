package ch.dri56.vault.desktop

import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.Point
import java.awt.Window
import java.lang.reflect.Field
import java.lang.reflect.Method
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Linux の日本語入力で、変換の候補をカーソルのそばに出す（要件 4.61）。
 *
 * .deb に入れる JetBrains Runtime は、カーソルの位置を入力メソッドに伝えられる。ただし、そのままでは2つ足りない。
 * - 伝えるのは、変換中の文字を別枠に出す方式のときだけ。入力欄の中に出す方式（fcitx5 の UseOnTheSpot）では候補がウィンドウの左下に出る。
 * - 位置を枠（タイトルバー）を含めた左上から測るのに、受け取る側は枠を除いた左上から測るので、枠の分だけ右下にずれる。
 *
 * 公開されていない所を呼ぶので、ほかの Java や将来の版で合わなければ何もしない（候補の場所がずれるだけ）。
 */
internal fun followCaretWithCandidates() = SwingUtilities.invokeLater {
    val follower = CandidateFollower()
    // カーソルは、文字が変わって画面が組み直された後に動く。イベントでは早すぎるので、短い間隔で見る（動いたときだけ伝わる）
    Timer(100) { e ->
        try {
            follower.tick()
        } catch (_: ReflectiveOperationException) {
            (e.source as Timer).stop()
        } catch (_: RuntimeException) {   // --add-opens がない（InaccessibleObjectException）など
            (e.source as Timer).stop()
        }
    }.start()
}

private class CandidateFollower {
    private var lastMethod: Any? = null
    private var lastPoint: Any? = null

    fun tick() {
        val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: return
        val context = owner.inputContext ?: return
        val im = context.javaClass.field("inputMethod").get(context) ?: return
        letRuntimeSend(im, force = im !== lastMethod)
        lastMethod = im
        // JetBrains Runtime は、伝えるたびに新しい Point を入れる。その直後に、枠の分を引いた位置で伝え直す
        val point = im.javaClass.field("lastKnownCandidatesNativeWindowAbsolutePosition").get(im) as Point?
        if (point == null || point === lastPoint) return
        val window = owner as? Window ?: SwingUtilities.getWindowAncestor(owner) ?: return
        if (!window.isShowing) return
        val origin = contentOrigin(window)
        send(im, point.x - origin.x, point.y - origin.y)
        lastPoint = point
    }

    /** 入力欄の中に出す方式でも、JetBrains Runtime に位置を計算させて伝えさせる */
    private fun letRuntimeSend(im: Any, force: Boolean) {
        val supported = im.javaClass.field("doesSupportMovingCandidatesNativeWindow")
        if (supported.getBoolean(im)) return   // 別枠の方式: 自分で伝えている
        val update = im.javaClass.method("updateCandidatesNativeWindowPosition", Boolean::class.javaPrimitiveType!!)
        // この印は、クリックや確定の扱いも変えてしまうので、位置を伝える間だけ立てる
        supported.setBoolean(im, true)
        try {
            update.invoke(im, force)
        } finally {
            supported.setBoolean(im, false)
        }
    }

    /** 枠を除いた左上の、画面の画素での位置。倍率の計算は、JetBrains Runtime が [Point] を作るときと同じものを使う */
    private fun contentOrigin(window: Window): Point {
        val at = window.locationOnScreen.apply { translate(window.insets.left, window.insets.top) }
        val device = window.graphicsConfiguration.device
        val screens = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val int = Int::class.javaPrimitiveType!!
        return screens.javaClass.method("scaleUp", device.javaClass, int, int).invoke(screens, device, at.x, at.y) as Point? ?: at
    }

    private fun send(im: Any, x: Int, y: Int) {
        val int = Int::class.javaPrimitiveType!!
        val adjust = im.javaClass.method("adjustCandidatesNativeWindowPosition", int, int)
        val toolkit = Class.forName("sun.awt.SunToolkit")
        toolkit.method("awtLock").invoke(null)
        try {
            adjust.invoke(im, x, y)
        } finally {
            toolkit.method("awtUnlock").invoke(null)
        }
    }
}

private fun Class<*>.method(name: String, vararg types: Class<*>): Method =
    getDeclaredMethod(name, *types).apply { isAccessible = true }

private fun Class<*>.field(name: String): Field =
    generateSequence(this) { it.superclass }
        .firstNotNullOfOrNull { c -> c.declaredFields.firstOrNull { it.name == name } }
        ?.apply { isAccessible = true }
        ?: throw NoSuchFieldException(name)
