package ch.dri56.vault

import ch.dri56.vault.ui.today.dragged
import ch.dri56.vault.ui.today.blockMinutes
import ch.dri56.vault.data.sync.durationText
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.Estimate
import ch.dri56.vault.ui.today.Slot
import ch.dri56.vault.ui.today.hhmm
import ch.dri56.vault.ui.today.layoutSlots
import ch.dri56.vault.ui.today.minuteOf
import ch.dri56.vault.ui.today.snap
import ch.dri56.vault.ui.today.timeAt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

class TimelineTest {
    private val day = LocalDate(2026, 12, 21)

    @Test
    fun minutesFromFourAm() {
        assertEquals(0, minuteOf(day, LocalDateTime(2026, 12, 21, 4, 0)))
        assertEquals(6 * 60, minuteOf(day, LocalDateTime(2026, 12, 21, 10, 0)))
        assertEquals(21 * 60 + 30, minuteOf(day, LocalDateTime(2026, 12, 22, 1, 30)))
        assertEquals(0, minuteOf(day, LocalDateTime(2026, 12, 21, 2, 0)))   // 朝4時より前は上の端
        assertEquals(LocalDateTime(2026, 12, 22, 1, 30), timeAt(day, 21 * 60 + 30))
        assertEquals("01:30", hhmm(21 * 60 + 30))
        assertEquals(45, snap(52))
        assertEquals(60, snap(53))
    }

    @Test
    fun overlappingSlotsSplitIntoLanes() {
        val a = Slot(60, 180)
        val b = Slot(120, 150)
        val c = Slot(160, 200)   // a とだけ重なる → b の空いた列に入る
        val d = Slot(300, 360)   // 離れている → 1列
        val got = layoutSlots(listOf(d, c, b, a)).associate { it.slot to (it.lane to it.lanes) }
        assertEquals(0 to 2, got[a])
        assertEquals(1 to 2, got[b])
        assertEquals(1 to 2, got[c])
        assertEquals(0 to 1, got[d])
    }

    @Test
    fun dragSnapsOnlyWhenMoved() {
        assertEquals(365, dragged(365, 0))      // 10:05 のブロックは、触れただけでは動かない
        assertEquals(365, dragged(365, 7))
        assertEquals(375, dragged(365, 8))
        assertEquals(330, dragged(365, -30))    // 335 → 15分刻みで 330
    }

    @Test
    fun blockLengthComesFromEstimate() {
        val t = TaskView(id = "a", status = "open", title = "t")
        assertEquals(60, blockMinutes(t))
        assertEquals(45, blockMinutes(t.copy(estimate = Estimate(45))))
        assertEquals(listOf("45分", "2時間", "1時間5分"), listOf(45, 120, 65).map(::durationText))
    }
}
