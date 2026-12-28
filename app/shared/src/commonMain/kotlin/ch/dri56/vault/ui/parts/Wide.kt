package ch.dri56.vault.ui.parts

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ch.dri56.vault.platform.isDesktop
import androidx.window.core.layout.WindowSizeClass

/**
 * 2列に並べる広さか（要件 4.57）: 幅 840dp 以上、かつ高さ 480dp 以上。
 * 高さも見るのは、横にしたスマホ（幅はあるが高さがない）を今の1列のままにするため
 */
internal fun WindowSizeClass.isWide(): Boolean =
    isAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND, WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)

/** 今のウィンドウが2列に並べる広さか（端末でなくウィンドウの大きさなので、画面分割で狭くすれば1列に戻る） */
@Composable
internal fun isWideWindow(): Boolean = currentWindowAdaptiveInfoV2().windowSizeClass.isWide()

/** タブレットの大きさか（縦向きも入る。横にしたスマホは高さで外れる） */
internal fun WindowSizeClass.isTablet(): Boolean =
    isAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND, WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)

@Composable
internal fun isTabletWindow(): Boolean = currentWindowAdaptiveInfoV2().windowSizeClass.isTablet()

/** 広い列の中でも、文の行が長くなりすぎないようにする（PC の大きなウィンドウだけ。スマホとタブレットは変えない） */
internal fun Modifier.readable(): Modifier = if (!isDesktop) fillMaxWidth() else fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = 840.dp).fillMaxWidth()

/** 1列のままの全画面（タスクの詳細・設定・振り分け）を、広い画面では中央に寄せて、行が長くなりすぎないようにする */
@Composable
internal fun CenteredWhenWide(content: @Composable () -> Unit) {
    val wide = isWideWindow()
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(if (wide) Modifier.widthIn(max = 640.dp) else Modifier) { content() }
    }
}
