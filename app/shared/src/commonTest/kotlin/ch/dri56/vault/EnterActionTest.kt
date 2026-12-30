package ch.dri56.vault

import ch.dri56.vault.ui.parts.EnterAction
import ch.dri56.vault.ui.parts.enterAction
import kotlin.test.Test
import kotlin.test.assertEquals

class EnterActionTest {
    private fun act(enterSends: Boolean, ctrl: Boolean = false, shift: Boolean = false, composing: Boolean = false) =
        enterAction(enterSends, ctrl, shift, composing)

    @Test
    fun ctrlEnterSendsByDefault() {
        assertEquals(EnterAction.Send, act(false, ctrl = true))
        assertEquals(EnterAction.Pass, act(false))
        assertEquals(EnterAction.Pass, act(false, shift = true))
    }

    @Test
    fun enterSendsWhenChosen() {
        assertEquals(EnterAction.Send, act(true))
        assertEquals(EnterAction.NewLine, act(true, ctrl = true))
        assertEquals(EnterAction.NewLine, act(true, shift = true))
    }

    @Test
    fun enterDuringConversionDoesNotSend() {
        assertEquals(EnterAction.Pass, act(true, composing = true))
    }
}
