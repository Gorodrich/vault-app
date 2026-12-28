package ch.dri56.vault.desktop

import java.awt.KeyboardFocusManager
import java.lang.reflect.Field
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Linux の日本語入力で、変換の候補をカーソルのそばに出す（要件 4.61）。
 *
 * .deb に入れる JetBrains Runtime は、カーソルの位置を入力メソッドに伝えられる。ただし伝えるのは、変換中の文字を別枠に出す
 * 方式のときだけで、入力欄の中に出す方式（fcitx5 の UseOnTheSpot）では候補がウィンドウの左下に出る。その方式でも伝えさせる。
 * 公開されていない所を呼ぶので、ほかの Java や将来の版で合わなければ何もしない（候補の場所が左下に戻るだけ）。
 */
internal fun followCaretWithCandidates() = SwingUtilities.invokeLater {
    var last: Any? = null
    // カーソルは、文字が変わって画面が組み直された後に動く。イベントでは早すぎるので、短い間隔で見る（動いたときだけ伝わる）
    Timer(100) { e ->
        try {
            val im = focusedInputMethod()
            if (im != null) moveCandidates(im, force = im !== last)
            last = im
        } catch (_: ReflectiveOperationException) {
            (e.source as Timer).stop()
        } catch (_: RuntimeException) {   // --add-opens がない（InaccessibleObjectException）など
            (e.source as Timer).stop()
        }
    }.start()
}

private fun focusedInputMethod(): Any? {
    val context = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner?.inputContext ?: return null
    return context.javaClass.field("inputMethod").get(context)
}

private fun moveCandidates(im: Any, force: Boolean) {
    val supported = im.javaClass.field("doesSupportMovingCandidatesNativeWindow")
    if (supported.getBoolean(im)) return   // 別枠の方式: JetBrains Runtime が自分で伝えている
    val update = im.javaClass.getDeclaredMethod("updateCandidatesNativeWindowPosition", Boolean::class.javaPrimitiveType)
    update.isAccessible = true
    // この印は、クリックや確定の扱いも変えてしまうので、位置を伝える間だけ立てる
    supported.setBoolean(im, true)
    try {
        update.invoke(im, force)
    } finally {
        supported.setBoolean(im, false)
    }
}

private fun Class<*>.field(name: String): Field =
    generateSequence(this) { it.superclass }
        .firstNotNullOfOrNull { c -> c.declaredFields.firstOrNull { it.name == name } }
        ?.apply { isAccessible = true }
        ?: throw NoSuchFieldException(name)
