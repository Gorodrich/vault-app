package ch.dri56.vault

import ch.dri56.vault.data.calendar.EventsResponse
import ch.dri56.vault.data.calendar.GEventWrite
import ch.dri56.vault.data.calendar.GExtended
import ch.dri56.vault.data.calendar.GReminders
import ch.dri56.vault.data.calendar.TASK_KEY
import ch.dri56.vault.data.calendar.gTime
import ch.dri56.vault.data.calendar.toBlocks
import ch.dri56.vault.ui.today.Slot
import ch.dri56.vault.ui.today.hhmm
import ch.dri56.vault.ui.today.layoutSlots
import ch.dri56.vault.ui.today.minuteOf
import ch.dri56.vault.ui.today.snap
import ch.dri56.vault.ui.today.timeAt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.Json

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
    fun blocksFromOwnCalendar() {
        val json = Json { ignoreUnknownKeys = true }
        val items = json.decodeFromString<EventsResponse>(
            """{"items": [
              {"id": "e2", "summary": "書く", "start": {"dateTime": "2026-12-21T13:00:00+09:00"}, "end": {"dateTime": "2026-12-21T14:00:00+09:00"},
               "extendedProperties": {"private": {"vaultTask": "abc123"}}},
              {"id": "e1", "summary": "手で足した", "start": {"dateTime": "2026-12-21T09:00:00+09:00"}, "end": {"dateTime": "2026-12-21T09:30:00+09:00"}},
              {"id": "e3", "summary": "消した", "status": "cancelled", "start": {"dateTime": "2026-12-21T15:00:00+09:00"}, "end": {"dateTime": "2026-12-21T16:00:00+09:00"}},
              {"id": "e4", "summary": "終日", "start": {"date": "2026-12-21"}, "end": {"date": "2026-12-22"}}
            ]}""",
        ).items
        val got = toBlocks(day, items)
        assertEquals(listOf("e1", "e2"), got.map { it.eventId })
        assertEquals(null, got[0].taskId)
        assertEquals("abc123", got[1].taskId)
        assertEquals(13, got[1].start.hour)
    }

    @Test
    fun patchBodySendsOnlyTimes() {
        // GoogleCalendar と同じ設定: null は送らない（patch で題や印を消さない）、既定値は送る
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        val t = LocalDateTime(2026, 12, 21, 13, 0)
        val patch = json.encodeToString(GEventWrite.serializer(), GEventWrite(start = gTime(t), end = gTime(t)))
        assertFalse("summary" in patch)
        assertFalse("extendedProperties" in patch)
        assertTrue("\"dateTime\":\"2026-12-21T04:00:00Z\"" in patch)
        assertTrue("\"timeZone\":\"Asia/Tokyo\"" in patch)
        val insert = json.encodeToString(
            GEventWrite.serializer(),
            GEventWrite(summary = "書く", extendedProperties = GExtended(mapOf(TASK_KEY to "abc123")), reminders = GReminders()),
        )
        assertTrue("\"private\":{\"vaultTask\":\"abc123\"}" in insert)
        assertTrue("\"reminders\":{\"useDefault\":false,\"overrides\":[]}" in insert)
    }
}
