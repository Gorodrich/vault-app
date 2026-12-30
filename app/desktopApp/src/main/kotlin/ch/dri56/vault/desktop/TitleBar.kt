package ch.dri56.vault.desktop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.toArgb
import ch.dri56.vault.ui.theme.groundColor
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference

/**
 * Windows のタイトルバーと枠を、画面の地と同じ色にする（要件 4.64）。OS の明るい・暗いの切り替えにも付いていく。
 * 色を選べるのは Windows 11 から。10 では暗いときに黒くなるだけ。Linux のタイトルバーはデスクトップが描くので、ここでは変えない
 */
@Composable
internal fun MatchTitleBar(window: ComposeWindow) {
    if (isLinux) return
    val dark = isSystemInDarkTheme()
    DisposableEffect(window, dark) {
        paintTitleBar(window, dark)
        onDispose { }
    }
}

private const val DARK_MODE = 20
private const val BORDER_COLOR = 34
private const val CAPTION_COLOR = 35

private interface Dwm : Library {
    fun DwmSetWindowAttribute(window: Pointer, attribute: Int, value: IntByReference, size: Int): Int
}

private val dwm: Dwm? by lazy { runCatching { Native.load("dwmapi", Dwm::class.java) }.getOrNull() }

/** 文字とボタンの色は、暗いかどうかから Windows が決める */
internal fun paintTitleBar(window: ComposeWindow, dark: Boolean) {
    val handle = window.windowHandle.takeIf { it != 0L } ?: return
    fun set(attribute: Int, value: Int) = dwm?.DwmSetWindowAttribute(Pointer(handle), attribute, IntByReference(value), Int.SIZE_BYTES)
    val rgb = groundColor(dark).toArgb()
    val bgr = (rgb and 0xFF shl 16) or (rgb and 0xFF00) or (rgb shr 16 and 0xFF)
    set(DARK_MODE, if (dark) 1 else 0)
    set(CAPTION_COLOR, bgr)
    set(BORDER_COLOR, bgr)
}
