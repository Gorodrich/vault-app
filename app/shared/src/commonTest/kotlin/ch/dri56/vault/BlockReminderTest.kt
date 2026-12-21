package ch.dri56.vault

import ch.dri56.vault.data.JST
import ch.dri56.vault.data.calendar.Block
import ch.dri56.vault.data.notify.alarmsFor
import ch.dri56.vault.data.notify.parseHm
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant

class BlockReminderTest {
    private fun b(id: String, task: String?, h: Int) =
        Block(id, task, "題$id", LocalDateTime(2026, 12, 21, h, 0), LocalDateTime(2026, 12, 21, h + 1, 0))

    @Test
    fun onlyFutureUndoneSavedBlocks() {
        val now = LocalDateTime(2026, 12, 21, 12, 0).toInstant(JST)
        val got = alarmsFor(
            listOf(b("past", "t1", 10), b("now", "t2", 12), b("done", "t3", 14), b("tmp-t4", "t4", 15), b("ok", "t5", 16), b("free", null, 17)),
            doneIds = setOf("t3"),
            now = now,
        )
        assertEquals(listOf("ok", "free"), got.map { it.id })
        assertEquals("16:00〜17:00 の作業ブロック", got[0].text)
        assertEquals(LocalDateTime(2026, 12, 21, 16, 0).toInstant(JST).toEpochMilliseconds(), got[0].atMillis)
    }

    @Test
    fun parsesNightTime() {
        assertEquals(22 to 30, parseHm("22:30"))
        assertEquals(1 to 5, parseHm(" 1:05 "))
        assertEquals(null, parseHm("24:00"))
        assertEquals(null, parseHm("22時"))
    }
}
