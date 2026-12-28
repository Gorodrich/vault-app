package ch.dri56.vault.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** 明るい配色: 少し温かいオフホワイトの地に紺の文字、押すところは藍色。error は Material 3 の既定のまま */
internal val LightColors = lightColorScheme(
    primary = Color(0xFF4F46E5),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDFE3FC),
    onPrimaryContainer = Color(0xFF1E1B5E),
    inversePrimary = Color(0xFFAEB4FF),
    secondary = Color(0xFF4B5872),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDFE4ED),
    onSecondaryContainer = Color(0xFF172033),
    tertiary = Color(0xFF1F6B5C),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD5EDE6),
    onTertiaryContainer = Color(0xFF0B3B31),
    background = Color(0xFFFAF9F6),
    onBackground = Color(0xFF172033),
    surface = Color(0xFFFAF9F6),
    onSurface = Color(0xFF172033),
    surfaceVariant = Color(0xFFE9EDF3),
    onSurfaceVariant = Color(0xFF56607A),
    surfaceTint = Color(0xFF4F46E5),
    inverseSurface = Color(0xFF2B3342),
    inverseOnSurface = Color(0xFFF1F3F7),
    outline = Color(0xFF7A8499),
    outlineVariant = Color(0xFFD5DAE4),
    surfaceBright = Color(0xFFFAF9F6),
    surfaceDim = Color(0xFFDCDEE1),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF5F5F3),
    surfaceContainer = Color(0xFFF1F2F3),
    surfaceContainerHigh = Color(0xFFEBEDF0),
    surfaceContainerHighest = Color(0xFFE5E8EC),
)

/** 暗い配色: 純黒ではなく濃いスレートの地 */
internal val DarkColors = darkColorScheme(
    primary = Color(0xFFAEB4FF),
    onPrimary = Color(0xFF1D1A6B),
    primaryContainer = Color(0xFF3A3B8C),
    onPrimaryContainer = Color(0xFFE1E3FF),
    inversePrimary = Color(0xFF4F46E5),
    secondary = Color(0xFFB9C4D8),
    onSecondary = Color(0xFF232D3E),
    secondaryContainer = Color(0xFF2F3847),
    onSecondaryContainer = Color(0xFFDCE3EF),
    tertiary = Color(0xFF8FD3C1),
    onTertiary = Color(0xFF07372D),
    tertiaryContainer = Color(0xFF1E4A40),
    onTertiaryContainer = Color(0xFFC6EBDF),
    background = Color(0xFF14181F),
    onBackground = Color(0xFFE4E8EF),
    surface = Color(0xFF14181F),
    onSurface = Color(0xFFE4E8EF),
    surfaceVariant = Color(0xFF252C37),
    onSurfaceVariant = Color(0xFFA9B2C3),
    surfaceTint = Color(0xFFAEB4FF),
    inverseSurface = Color(0xFFE4E8EF),
    inverseOnSurface = Color(0xFF252C37),
    outline = Color(0xFF7F8A9E),
    outlineVariant = Color(0xFF3A4352),
    surfaceBright = Color(0xFF363E4B),
    surfaceDim = Color(0xFF14181F),
    surfaceContainerLowest = Color(0xFF0F1318),
    surfaceContainerLow = Color(0xFF191E26),
    surfaceContainer = Color(0xFF1D232C),
    surfaceContainerHigh = Color(0xFF252C37),
    surfaceContainerHighest = Color(0xFF2E3642),
)

/** 差分で足した行の数の色（Material の配色に「足した」がないので足す。消したほうは error を使う） */
internal val ColorScheme.added: Color get() = if (surface.luminance() < 0.5f) Color(0xFF7FD69A) else Color(0xFF1B6E3C)

/** カードの地。明るいほうは白、暗いほうは地より少し明るい色（surfaceContainerLowest は、暗い配色では地より暗い） */
internal val ColorScheme.card: Color get() = if (surface.luminance() < 0.5f) surfaceContainerLow else surfaceContainerLowest

/** アプリ全体の見た目。明るい・暗いは端末の設定に合わせる。起動の瞬間の地の色は androidApp の res/values(-night)/colors.xml（そろえて変える） */
@Composable
fun VaultTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors, typography = appTypography(), content = content)
}

/** 字の書体。Android は既定のまま、PC では日本語の書体を選ぶ */
@Composable
internal expect fun appTypography(): Typography
