package ch.dri56.vault.data.api

import kotlinx.datetime.LocalDate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 予定と作業ブロックの API（要件 4.48）。Google へは API がつなぎ、端末は Google を直接は使わない */
interface CalendarApi {
    suspend fun calendarSettings(): ApiResult<CalendarSettingsResponse>
    suspend fun putCalendarSelection(ids: List<String>, key: String): ApiResult<Unit>
    suspend fun ensureOwnCalendar(key: String): ApiResult<OwnCalendarResponse>
    /** [forAlarms]: 読んだブロックで開始の通知を予約し直す。API はこの端末に伝わったものとして覚える（要件 4.56） */
    suspend fun dayCalendar(date: LocalDate, forAlarms: Boolean = false): ApiResult<DayCalendarResponse>
    suspend fun postBlock(date: LocalDate, body: BlockBody, key: String): ApiResult<BlockResponse>
    suspend fun patchBlock(eventId: String, body: SpanBody, key: String): ApiResult<BlockResponse>
    suspend fun deleteBlock(eventId: String, key: String): ApiResult<Unit>
}

/** state は ok・not_connected・needs_auth・no_calendar・ambiguous・error（routers/calendar.py） */
@Serializable
data class CalendarSettingsResponse(
    val state: String,
    val message: String? = null,
    val calendars: List<CalendarEntry> = emptyList(),
    val own: OwnState? = null,
)

/** 予定を出すカレンダーの候補。selected は出しているか（全部の端末で共通） */
@Serializable
data class CalendarEntry(val id: String, val name: String, val primary: Boolean = false, val selected: Boolean = false)

/** 専用カレンダー */
@Serializable
data class OwnState(val state: String, val message: String? = null, val name: String = "")

/** created が false なら、もうあったものを使う */
@Serializable
data class OwnCalendarResponse(val name: String, val created: Boolean)

@Serializable
data class DayCalendarResponse(val date: String, val events: EventsPart, val blocks: BlocksPart)

@Serializable
data class EventsPart(val state: String, val message: String? = null, val items: List<EventJson> = emptyList())

@Serializable
data class BlocksPart(val state: String, val message: String? = null, val items: List<BlockJson> = emptyList())

/** 時刻は RFC 3339。終日なら null */
@Serializable
data class EventJson(
    @SerialName("calendar_id") val calendarId: String,
    val title: String,
    @SerialName("all_day") val allDay: Boolean,
    val start: String? = null,
    val end: String? = null,
    @SerialName("from_before") val fromBefore: Boolean = false,
    val location: String? = null,
)

@Serializable
data class BlockJson(
    @SerialName("event_id") val eventId: String,
    @SerialName("task_id") val taskId: String? = null,
    val title: String,
    val start: String,
    val end: String,
    /** タスクが済み・取りやめ */
    val done: Boolean = false,
)

@Serializable
data class BlockResponse(val block: BlockJson)

@Serializable
data class BlockBody(@SerialName("task_id") val taskId: String, val start: String, val end: String)

@Serializable
data class SpanBody(val start: String, val end: String)

@Serializable
internal data class SelectionBody(val ids: List<String>)
