package ch.dri56.vault

import ch.dri56.vault.data.api.DiaryNote
import ch.dri56.vault.data.api.DiaryResponse
import ch.dri56.vault.data.api.Habits
import ch.dri56.vault.data.calendar.CalResult
import ch.dri56.vault.data.calendar.CalendarListResponse
import ch.dri56.vault.data.calendar.EventsResponse
import ch.dri56.vault.data.calendar.defaultIds
import ch.dri56.vault.data.calendar.sortEvents
import ch.dri56.vault.data.calendar.toDayEvents
import ch.dri56.vault.ui.diary.DiaryItem
import ch.dri56.vault.ui.diary.buildTimeline
import ch.dri56.vault.ui.today.calendarText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json

class CalendarTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val day = LocalDate(2026, 12, 21)

    /** events.list の応答の形（公式の Events リソースの項目だけ。値は作ったもの） */
    private val events = json.decodeFromString<EventsResponse>(
        """
        {"items": [
          {"id": "a", "status": "confirmed", "summary": "歯医者", "start": {"dateTime": "2026-12-21T10:00:00+09:00"}, "end": {"dateTime": "2026-12-21T11:00:00+09:00"}},
          {"id": "b", "status": "cancelled", "summary": "取り消し", "start": {"dateTime": "2026-12-21T12:00:00+09:00"}, "end": {"dateTime": "2026-12-21T13:00:00+09:00"}},
          {"id": "c", "summary": "断った会議", "start": {"dateTime": "2026-12-21T14:00:00+09:00"}, "end": {"dateTime": "2026-12-21T15:00:00+09:00"},
           "attendees": [{"email": "x@example.com", "self": true, "responseStatus": "declined"}]},
          {"id": "d", "summary": "自宅", "eventType": "workingLocation", "start": {"date": "2026-12-21"}, "end": {"date": "2026-12-22"}},
          {"id": "e", "summary": "旅行", "start": {"date": "2026-12-20"}, "end": {"date": "2026-12-23"}},
          {"id": "f", "summary": "明日の終日", "start": {"date": "2026-12-22"}, "end": {"date": "2026-12-23"}},
          {"id": "g", "summary": "夜ふかし", "start": {"dateTime": "2026-12-22T01:30:00+09:00"}, "end": {"dateTime": "2026-12-22T02:00:00+09:00"}},
          {"id": "h", "summary": "朝4時より前", "start": {"dateTime": "2026-12-21T02:00:00+09:00"}, "end": {"dateTime": "2026-12-21T03:00:00+09:00"}},
          {"id": "i", "summary": "夜行バス", "start": {"dateTime": "2026-12-20T23:00:00+09:00"}, "end": {"dateTime": "2026-12-21T06:30:00+09:00"}},
          {"id": "j", "start": {"dateTime": "2026-12-21T01:00:00Z"}, "end": {"dateTime": "2026-12-21T01:30:00Z"}}
        ]}
        """,
    ).items

    @Test
    fun keepsOnlyTheActivityDay() {
        val got = sortEvents(toDayEvents(day, "cal", events))
        // 終日（旅行）→ 前から続く（夜行バス）→ 10:00 歯医者・10:00（UTC 01:00）題なし → 次の日の 01:30
        assertEquals(listOf("旅行", "夜行バス", "歯医者", "（題なし）", "夜ふかし"), got.map { it.title })
        assertEquals(true, got[0].allDay)
        assertEquals(true, got[1].fromBefore)
        assertEquals(10, got[3].start?.hour)
    }

    @Test
    fun timelinePlacesEvents() {
        val d = DiaryResponse(
            date = "2026-12-21",
            exists = true,
            habits = Habits(wake = "09:00"),
            notes = listOf(DiaryNote(index = 0, time = "12:00", text = "昼", raw = "12:00 昼")),
        )
        val items = buildTimeline(d, sortEvents(toDayEvents(day, "cal", events)))
        val texts = items.map { if (it is DiaryItem.Auto) "${it.time} ${it.text}" else "note ${(it as DiaryItem.Note).note.text}" }
        assertEquals(
            listOf(
                "null 旅行",
                "null 夜行バス（前から続く〜06:30）",
                "09:00 起床",
                "10:00 歯医者〜11:00",
                "10:00 （題なし）〜10:30",
                "note 昼",
                "01:30 夜ふかし〜02:00",
            ),
            texts,
        )
    }

    @Test
    fun longEventShowsEndDate() {
        val long = json.decodeFromString<EventsResponse>(
            """{"items": [
              {"id": "k", "summary": "申込期間", "start": {"dateTime": "2026-11-27T10:00:00+09:00"}, "end": {"dateTime": "2027-01-07T15:00:00+09:00"}},
              {"id": "l", "summary": "夜勤", "start": {"dateTime": "2026-12-21T22:00:00+09:00"}, "end": {"dateTime": "2026-12-22T09:00:00+09:00"}}
            ]}""",
        ).items
        val d = DiaryResponse(date = "2026-12-21", exists = true)
        val items = buildTimeline(d, sortEvents(toDayEvents(day, "cal", long)))
        val texts = items.map { (it as DiaryItem.Auto).let { a -> "${a.time} ${a.text}" } }
        assertEquals(listOf("null 申込期間（前から続く〜1/7 15:00）", "22:00 夜勤〜12/22 09:00"), texts)
    }

    @Test
    fun defaultChoiceAndSummary() {
        val list = json.decodeFromString<CalendarListResponse>(
            """{"items": [
              {"id": "me@example.com", "summary": "me@example.com", "primary": true, "selected": true, "accessRole": "owner"},
              {"id": "ja.japanese#holiday@group.v.calendar.google.com", "summary": "日本の祝日", "selected": true, "accessRole": "reader"},
              {"id": "other", "summary": "隠している", "summaryOverride": "別名", "accessRole": "reader"}
            ]}""",
        ).items
        assertEquals(setOf("me@example.com", "ja.japanese#holiday@group.v.calendar.google.com"), defaultIds(list))
        assertEquals("別名", list[2].name)
        assertNull(calendarText(CalResult.NotConnected))
        assertEquals("予定 2", calendarText(CalResult.Ok(sortEvents(toDayEvents(day, "c", events)).take(2))))
    }
}
