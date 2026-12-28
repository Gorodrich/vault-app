package ch.dri56.vault

import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.BlockBody
import ch.dri56.vault.data.api.BlockJson
import ch.dri56.vault.data.api.BlockResponse
import ch.dri56.vault.data.api.BlocksPart
import ch.dri56.vault.data.api.CalendarApi
import ch.dri56.vault.data.api.CalendarSettingsResponse
import ch.dri56.vault.data.api.DayCalendarResponse
import ch.dri56.vault.data.api.DiaryNote
import ch.dri56.vault.data.api.DiaryResponse
import ch.dri56.vault.data.api.EventsPart
import ch.dri56.vault.data.api.Habits
import ch.dri56.vault.data.api.OwnCalendarResponse
import ch.dri56.vault.data.api.SpanBody
import ch.dri56.vault.data.calendar.CalResult
import ch.dri56.vault.data.calendar.VaultCalendar
import ch.dri56.vault.data.calendar.toDay
import ch.dri56.vault.ui.diary.DiaryItem
import ch.dri56.vault.ui.diary.buildTimeline
import ch.dri56.vault.ui.today.calendarText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.serialization.json.Json

class CalendarTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val day = LocalDate(2026, 12, 21)

    /** GET /v1/days/{date}/calendar の応答の形（server の routers/calendar.py。値は作ったもの） */
    private val response = json.decodeFromString<DayCalendarResponse>(
        """
        {"date": "2026-12-21",
         "events": {"state": "ok", "message": null, "items": [
          {"calendar_id": "c", "title": "旅行", "all_day": true, "start": null, "end": null, "from_before": false},
          {"calendar_id": "c", "title": "申込期間", "all_day": false, "start": "2026-11-27T10:00:00+09:00", "end": "2027-01-07T15:00:00+09:00", "from_before": true},
          {"calendar_id": "c", "title": "夜行バス", "all_day": false, "start": "2026-12-20T23:00:00+09:00", "end": "2026-12-21T06:30:00+09:00", "from_before": true},
          {"calendar_id": "c", "title": "歯医者", "all_day": false, "start": "2026-12-21T10:00:00+09:00", "end": "2026-12-21T11:00:00+09:00", "from_before": false},
          {"calendar_id": "c", "title": "夜ふかし", "all_day": false, "start": "2026-12-22T01:30:00+09:00", "end": "2026-12-22T02:00:00+09:00", "from_before": false}
         ]},
         "blocks": {"state": "ok", "message": null, "items": [
          {"event_id": "e1", "task_id": null, "title": "手で足した", "start": "2026-12-21T09:00:00+09:00", "end": "2026-12-21T09:30:00+09:00"},
          {"event_id": "e2", "task_id": "abc123", "title": "書く", "start": "2026-12-21T04:00:00Z", "end": "2026-12-21T05:00:00Z"}
         ]}}
        """,
    )

    @Test
    fun readsEventsAndBlocks() {
        val d = response.toDay()
        val blocks = assertIs<CalResult.Ok<List<ch.dri56.vault.data.calendar.Block>>>(d.blocks).value
        assertEquals(listOf(null, "abc123"), blocks.map { it.taskId })
        assertEquals(LocalDateTime(2026, 12, 21, 13, 0), blocks[1].start)   // UTC で来ても日本時間にする
        assertEquals("予定 5", calendarText(d.events))
    }

    @Test
    fun timelinePlacesEvents() {
        val events = assertIs<CalResult.Ok<List<ch.dri56.vault.data.calendar.CalEvent>>>(response.toDay().events).value
        val d = DiaryResponse(
            date = "2026-12-21",
            exists = true,
            habits = Habits(wake = "09:00"),
            notes = listOf(DiaryNote(index = 0, time = "12:00", text = "昼", raw = "12:00 昼")),
        )
        val texts = buildTimeline(d, events).map { if (it is DiaryItem.Auto) "${it.time} ${it.text}" else "note ${(it as DiaryItem.Note).note.text}" }
        assertEquals(
            listOf(
                "null 旅行",
                "null 申込期間（以前から継続〜1/7 15:00）",
                "null 夜行バス（以前から継続〜06:30）",
                "09:00 起床",
                "10:00 歯医者〜11:00",
                "note 昼",
                "01:30 夜ふかし〜02:00",
            ),
            texts,
        )
    }

    @Test
    fun statesBecomeWhatTheScreenShows() {
        fun day(state: String) = DayCalendarResponse("2026-12-21", EventsPart(state, "わけ"), BlocksPart(state, "わけ")).toDay()
        assertNull(calendarText(day("not_connected").events))
        assertEquals(CalResult.NotConnected, day("no_calendar").blocks)
        assertEquals(CalResult.NeedsConsent, day("needs_auth").events)
        assertEquals(CalResult.Failed("わけ"), day("ambiguous").blocks)
        assertEquals("予定 ?", calendarText(day("error").events))
    }

    private class FakeApi : CalendarApi {
        val calls = mutableListOf<Pair<String, String>>()
        var failures = 0
        var body: BlockBody? = null
        private fun <T> reply(what: String, key: String, value: T): ApiResult<T> {
            calls += what to key
            return if (failures-- > 0) ApiResult.Failure("つながらない", retryable = true) else ApiResult.Ok(value)
        }
        override suspend fun calendarSettings() = ApiResult.Ok(CalendarSettingsResponse("ok"))
        override suspend fun putCalendarSelection(ids: List<String>, key: String) = reply("select $ids", key, Unit)
        override suspend fun ensureOwnCalendar(key: String) = reply("own", key, OwnCalendarResponse("Vault", false))
        override suspend fun dayCalendar(date: LocalDate, forAlarms: Boolean) =
            ApiResult.Ok(DayCalendarResponse(date.toString(), EventsPart("ok"), BlocksPart("ok")))
        override suspend fun postBlock(date: LocalDate, body: BlockBody, key: String): ApiResult<BlockResponse> {
            this.body = body
            return reply("post $date", key, BlockResponse(BlockJson("e", body.taskId, "題", body.start, body.end)))
        }
        override suspend fun patchBlock(eventId: String, body: SpanBody, key: String) =
            reply("patch $eventId", key, BlockResponse(BlockJson(eventId, null, "題", body.start, body.end)))
        override suspend fun deleteBlock(eventId: String, key: String) = reply("delete $eventId", key, Unit)
    }

    /** 送り直すのは同じ Idempotency-Key で1回だけ。日付は暦の日でなく活動日 */
    @Test
    fun placingRetriesOnceWithTheSameKey() = runBlocking {
        val api = FakeApi().apply { failures = 1 }
        val cal = VaultCalendar(api, { null }, {})
        val start = LocalDateTime(2026, 12, 22, 1, 0)
        val end = LocalDateTime(2026, 12, 22, 2, 0)
        val r = assertIs<CalResult.Ok<ch.dri56.vault.data.calendar.Block>>(cal.placeBlock(day, "abc123", start, end))
        assertEquals(start to end, r.value.start to r.value.end)
        assertEquals("2026-12-21T16:00:00Z", api.body?.start)
        assertEquals(listOf("post 2026-12-21", "post 2026-12-21"), api.calls.map { it.first })
        assertEquals(1, api.calls.map { it.second }.toSet().size)

        api.calls.clear()
        api.failures = 5
        assertIs<CalResult.Failed>(cal.removeBlock("e"))
        assertEquals(2, api.calls.size)
    }

    /** 前の版で選んだカレンダーは、送れたときに1回だけ API へ移す */
    @Test
    fun oldSelectionMovesOnce() = runBlocking {
        val api = FakeApi().apply { failures = 1 }
        var old: Set<String>? = setOf("b", "a")
        val cal = VaultCalendar(api, { old }, { old = null })
        cal.day(day)
        assertEquals(setOf("b", "a"), old)   // 送れなかったので、まだ消さない
        cal.day(day)
        assertNull(old)
        cal.day(day)
        assertEquals(listOf("select [a, b]", "select [a, b]"), api.calls.map { it.first })
    }
}
