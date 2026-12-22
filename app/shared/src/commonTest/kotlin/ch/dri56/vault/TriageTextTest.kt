package ch.dri56.vault

import ch.dri56.vault.ui.triage.dueText
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class TriageTextTest {
    @Test
    fun dueIsShownWithDistanceFromToday() {
        val today = LocalDate(2026, 12, 22)
        assertEquals("期限 12/20（2日過ぎ）", dueText("2026-12-20", today))
        assertEquals("期限 12/22（今日）", dueText("2026-12-22", today))
        assertEquals("期限 12/23（明日）", dueText("2026-12-23", today))
        assertEquals("期限 12/29（あと7日）", dueText("2026-12-29", today))
        assertEquals("期限 2027/1/15", dueText("2027-01-15", today))
        assertEquals("期限 未定", dueText("未定", today))
    }
}
