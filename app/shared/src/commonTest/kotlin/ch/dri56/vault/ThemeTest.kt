package ch.dri56.vault

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import ch.dri56.vault.ui.theme.DarkColors
import ch.dri56.vault.ui.theme.LightColors
import ch.dri56.vault.ui.theme.added
import ch.dri56.vault.ui.theme.card
import kotlin.test.Test
import kotlin.test.assertTrue

/** 配色の文字の読みやすさ（WCAG 2 の AA: 普通の文字は 4.5 以上） */
class ThemeTest {
    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    private fun check(name: String, c: ColorScheme) {
        val pairs = mapOf(
            "onSurface/surface" to (c.onSurface to c.surface),
            "onSurface/containerHighest" to (c.onSurface to c.surfaceContainerHighest),
            "onSurfaceVariant/surface" to (c.onSurfaceVariant to c.surface),
            "onSurfaceVariant/surfaceVariant" to (c.onSurfaceVariant to c.surfaceVariant),
            "onSurfaceVariant/containerHighest" to (c.onSurfaceVariant to c.surfaceContainerHighest),
            "primary/surface" to (c.primary to c.surface),
            "primary/surfaceVariant" to (c.primary to c.surfaceVariant),
            "error/surface" to (c.error to c.surface),
            "added/containerLow" to (c.added to c.surfaceContainerLow),
            "error/containerLow" to (c.error to c.surfaceContainerLow),
            "onSurfaceVariant/containerLow" to (c.onSurfaceVariant to c.surfaceContainerLow),
            "onPrimary/primary" to (c.onPrimary to c.primary),
            "onPrimaryContainer" to (c.onPrimaryContainer to c.primaryContainer),
            "onSecondaryContainer" to (c.onSecondaryContainer to c.secondaryContainer),
            "onTertiaryContainer" to (c.onTertiaryContainer to c.tertiaryContainer),
            "primary/primaryContainer" to (c.primary to c.primaryContainer),
            "onSurfaceVariant/card" to (c.onSurfaceVariant to c.card),
            "error/card" to (c.error to c.card),
            "primary/tertiaryContainer" to (c.primary to c.tertiaryContainer),
        )
        pairs.forEach { (k, p) -> contrast(p.first, p.second).let { assertTrue(it >= 4.5f, "$name $k: $it") } }
    }

    @Test
    fun textIsReadableInBothSchemes() {
        check("light", LightColors)
        check("dark", DarkColors)
    }
}
