package ch.dri56.vault

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import ch.dri56.vault.ui.theme.DarkColors
import ch.dri56.vault.ui.theme.LightColors
import ch.dri56.vault.ui.theme.accent
import ch.dri56.vault.ui.theme.accentText
import ch.dri56.vault.ui.theme.added
import ch.dri56.vault.ui.theme.addedLine
import ch.dri56.vault.ui.theme.card
import ch.dri56.vault.ui.theme.onAccent
import ch.dri56.vault.ui.theme.picked
import ch.dri56.vault.ui.theme.removedLine
import ch.dri56.vault.ui.theme.well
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
            "ink/ground" to (c.onSurface to c.background),
            "ink/card" to (c.onSurface to c.card),
            "ink/well" to (c.onSurface to c.well),
            "ink/picked" to (c.onSurface to c.picked),
            "sub/ground" to (c.onSurfaceVariant to c.background),
            "sub/card" to (c.onSurfaceVariant to c.card),
            "sub/well" to (c.onSurfaceVariant to c.well),
            "onPrimary/primary" to (c.onPrimary to c.primary),
            "onAccent/accent" to (c.onAccent to c.accent),
            "accentText/ground" to (c.accentText to c.background),
            "accentText/card" to (c.accentText to c.card),
            "accentText/well" to (c.accentText to c.well),
            "error/ground" to (c.error to c.background),
            "error/card" to (c.error to c.card),
            "error/well" to (c.error to c.well),
            "error/errorContainer" to (c.error to c.errorContainer),
            "added/card" to (c.added to c.card),
            "added/well" to (c.added to c.well),
            "added/addedLine" to (c.added to c.addedLine),
            "ink/addedLine" to (c.onSurface to c.addedLine),
            "ink/removedLine" to (c.onSurface to c.removedLine),
        )
        pairs.forEach { (k, p) -> contrast(p.first, p.second).let { assertTrue(it >= 4.5f, "$name $k: $it") } }
    }

    @Test
    fun textIsReadableInBothSchemes() {
        check("light", LightColors)
        check("dark", DarkColors)
    }
}
