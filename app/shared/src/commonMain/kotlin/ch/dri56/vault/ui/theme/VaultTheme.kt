package ch.dri56.vault.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp

// 見た目の決まり（要件 4.64）: 無彩の地に面を置くだけで、枠線と影は使わない。
// 黒（暗い配色では白）は1画面の主な操作だけ、藍は自分の作業の時間・選んだ値・オンの印だけ、赤は期限切れと失敗だけ。

private class Tones(
    val ground: Color, val plane: Color, val well: Color, val line: Color,
    val ink: Color, val sub: Color, val onAct: Color, val accentText: Color, val bad: Color, val badWell: Color,
)

private val light = Tones(
    ground = Color(0xFFF3F4F6), plane = Color(0xFFFFFFFF), well = Color(0xFFE8EAED), line = Color(0xFFE6E8EB),
    ink = Color(0xFF111318), sub = Color(0xFF5F646E), onAct = Color(0xFFFFFFFF), accentText = Color(0xFF4540DC),
    bad = Color(0xFFC2222B), badWell = Color(0xFFFBE7E7),
)
private val dark = Tones(
    ground = Color(0xFF0C0D0F), plane = Color(0xFF191B1F), well = Color(0xFF272A30), line = Color(0xFF2A2D33),
    ink = Color(0xFFF3F4F6), sub = Color(0xFFA0A5AF), onAct = Color(0xFF111318), accentText = Color(0xFFAEB2FF),
    bad = Color(0xFFFF8E88), badWell = Color(0xFF3A1B1C),
)

/**
 * Material の色の名前への写し方。Material の部品（ダイアログ・メニュー・日付選び・シート）もこの配色で出る:
 * 浮いて出るものの地（surfaceContainer〜High）は面の白、入力欄や札の地（surfaceVariant・Highest）は一段沈んだ灰色
 */
private fun ColorScheme.with(t: Tones) = copy(
    primary = t.ink, onPrimary = t.onAct, primaryContainer = t.well, onPrimaryContainer = t.ink, inversePrimary = t.accentText,
    secondary = t.sub, onSecondary = t.ground, secondaryContainer = t.well, onSecondaryContainer = t.ink,
    tertiary = t.sub, onTertiary = t.ground, tertiaryContainer = t.well, onTertiaryContainer = t.ink,
    background = t.ground, onBackground = t.ink, surface = t.ground, onSurface = t.ink,
    surfaceVariant = t.well, onSurfaceVariant = t.sub, surfaceTint = t.plane, inverseSurface = t.ink, inverseOnSurface = t.ground,
    error = t.bad, onError = t.onAct, errorContainer = t.badWell, onErrorContainer = t.bad,
    outline = t.sub, outlineVariant = t.line,
    surfaceBright = t.plane, surfaceDim = t.ground, surfaceContainerLowest = t.plane, surfaceContainerLow = t.plane,
    surfaceContainer = t.plane, surfaceContainerHigh = t.plane, surfaceContainerHighest = t.well,
)

internal val LightColors = lightColorScheme().with(light)
internal val DarkColors = darkColorScheme().with(dark)

private val ColorScheme.isDark: Boolean get() = surface.luminance() < 0.5f
private fun ColorScheme.pick(light: Long, dark: Long) = Color(if (isDark) dark else light)

/** カードの地 */
internal val ColorScheme.card: Color get() = surfaceContainerLow

/** 札・入力欄・押せる丸の地（カードの上でも画面の地の上でも見える、一段沈んだ灰色） */
internal val ColorScheme.well: Color get() = surfaceContainerHighest

/** 藍: 自分の作業の時間・次の一手・選んだ値・オンの印。上の文字は [onAccent] */
internal val ColorScheme.accent: Color get() = pick(0xFF4B47E6, 0xFF5551EA)
internal val ColorScheme.onAccent: Color get() = Color.White

/** 地やカードの上に、文字として出す藍（押せる文など） */
internal val ColorScheme.accentText: Color get() = pick(0xFF4540DC, 0xFFAEB2FF)

/** 選択中の札・切り替えの面 */
internal val ColorScheme.picked: Color get() = pick(0xFFFFFFFF, 0xFF444952)

/** スイッチのオフの地 */
internal val ColorScheme.switchOff: Color get() = pick(0xFFC3C7CE, 0xFF4A4F58)

/** 差分で足した行の数・接続中などの緑（消したほうは error を使う） */
internal val ColorScheme.added: Color get() = pick(0xFF14713F, 0xFF74D69C)
internal val ColorScheme.addedLine: Color get() = pick(0xFFE5F4EA, 0xFF14301F)
internal val ColorScheme.removedLine: Color get() = errorContainer

/** 角の丸み。extraSmall はメニュー、extraLarge はダイアログと下のシート */
private val shapes = Shapes(
    extraSmall = RoundedCornerShape(16.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

/** 画面の地の色。PC のタイトルバーも同じ色にする */
fun groundColor(dark: Boolean): Color = (if (dark) DarkColors else LightColors).background

/** アプリ全体の見た目。明るい・暗いは端末の設定に合わせる。起動の瞬間の地の色は androidApp の res/values(-night)/colors.xml（そろえて変える） */
@Composable
fun VaultTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, typography = appTypography(), shapes = shapes, content = content)
}
