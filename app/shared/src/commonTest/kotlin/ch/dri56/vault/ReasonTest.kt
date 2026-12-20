package ch.dri56.vault

import ch.dri56.vault.ui.task.REASON_MAX
import ch.dri56.vault.ui.task.reasonOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** タスクの操作の理由（要件 1節の課題）: 空なら送らない、長すぎれば API の上限で切る */
class ReasonTest {
    @Test
    fun blankIsNull() {
        assertNull(reasonOrNull(""))
        assertNull(reasonOrNull("  \n "))
    }

    @Test
    fun trimmedAndCapped() {
        assertEquals("先方から返事が来た", reasonOrNull("  先方から返事が来た \n"))
        assertEquals(REASON_MAX, reasonOrNull("あ".repeat(REASON_MAX + 10))!!.length)
    }
}
