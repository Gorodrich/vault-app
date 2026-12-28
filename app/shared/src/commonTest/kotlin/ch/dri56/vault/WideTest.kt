package ch.dri56.vault

import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import ch.dri56.vault.ui.parts.isTablet
import ch.dri56.vault.ui.parts.isWide
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WideTest {
    private fun size(width: Int, height: Int) = WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(width, height)
    private fun wide(width: Int, height: Int) = size(width, height).isWide()

    @Test
    fun padIsTabletInBothDirectionsButPhoneIsNot() {
        assertTrue(size(1138, 711).isTablet())
        assertTrue(size(711, 1138).isTablet())
        assertFalse(size(411, 914).isTablet())
        assertFalse(size(914, 411).isTablet())
    }

    @Test
    fun padInLandscapeIsWide() {
        assertTrue(wide(1138, 711))
        assertTrue(wide(840, 480))
    }

    @Test
    fun padInPortraitOrSplitStaysOneColumn() {
        assertFalse(wide(711, 1138))
        assertFalse(wide(560, 711))
    }

    @Test
    fun phoneStaysOneColumnEvenInLandscape() {
        assertFalse(wide(411, 914))
        assertFalse(wide(914, 411))
    }
}
