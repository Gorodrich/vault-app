package ch.dri56.vault.data.calendar

import ch.dri56.vault.data.JST
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.BlockBody
import ch.dri56.vault.data.api.BlockJson
import ch.dri56.vault.data.api.CalendarApi
import ch.dri56.vault.data.api.CalendarSettingsResponse
import ch.dri56.vault.data.api.DayCalendarResponse
import ch.dri56.vault.data.api.EventJson
import ch.dri56.vault.data.api.SpanBody
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/** 活動日の予定の1件。時刻は日本時間 */
data class CalEvent(
    val calendarId: String,
    val title: String,
    val allDay: Boolean,
    val start: LocalDateTime? = null,
    val end: LocalDateTime? = null,
    /** 活動日の始まり（朝4時）より前から続いている */
    val fromBefore: Boolean = false,
    /** 予定の「場所」の欄 */
    val location: String? = null,
)

/** タイムラインのブロック（専用カレンダーの予定の1件。要件 4.26）。taskId は 🆔（手で足した予定なら null） */
data class Block(
    val eventId: String,
    val taskId: String?,
    val title: String,
    val start: LocalDateTime,
    val end: LocalDateTime,
    /** 読んだときに、タスクが済み・取りやめだった */
    val done: Boolean = false,
)

sealed interface CalResult<out T> {
    data class Ok<T>(val value: T) : CalResult<T>
    /** 予定: API が Google につながっていない（出さない）。ブロック: 専用カレンダーがない */
    data object NotConnected : CalResult<Nothing>
    /** Google の許可が取り消された・足りない（常時稼働機でつなぎ直す） */
    data object NeedsConsent : CalResult<Nothing>
    data class Failed(val message: String) : CalResult<Nothing>
}

/** 活動日の予定とブロック。片方だけ読めないこともある */
data class DayCalendar(val events: CalResult<List<CalEvent>>, val blocks: CalResult<List<Block>>)

private fun time(s: String): LocalDateTime = Instant.parse(s).toLocalDateTime(JST)

private fun rfc3339(t: LocalDateTime): String = t.toInstant(JST).toString()

internal fun EventJson.toEvent() = CalEvent(calendarId, title, allDay, start?.let(::time), end?.let(::time), fromBefore, location)

internal fun BlockJson.toBlock() = Block(eventId, taskId, title, time(start), time(end), done)

private fun <T> part(state: String, message: String?, items: () -> List<T>): CalResult<List<T>> = when (state) {
    "ok" -> runCatching { items() }.fold({ CalResult.Ok(it) }, { CalResult.Failed("応答を読み込めませんでした（${it.message}）") })
    "not_connected", "no_calendar" -> CalResult.NotConnected
    "needs_auth" -> CalResult.NeedsConsent
    else -> CalResult.Failed(message ?: state)
}

internal fun DayCalendarResponse.toDay() = DayCalendar(
    events = part(events.state, events.message) { events.items.map { it.toEvent() } },
    blocks = part(blocks.state, blocks.message) { blocks.items.map { it.toBlock() } },
)

private fun ApiResult<*>.toFailure(): CalResult<Nothing> = when (this) {
    is ApiResult.Failure -> CalResult.Failed(message)
    is ApiResult.Conflict -> CalResult.Failed(message)
    ApiResult.NotConfigured -> CalResult.NotConnected
    is ApiResult.Ok -> error("Ok は失敗ではない")
}

/**
 * 予定と作業ブロック（要件 4.48）。読み書きはすべて API を通すので、どの端末でも同じものが見える。
 * [legacyIds] は、前の版がこの端末に覚えていた「予定を出すカレンダー」。1回だけ API に渡し、[clearLegacy] で消す。
 */
class VaultCalendar internal constructor(
    private val api: CalendarApi,
    private val legacyIds: suspend () -> Set<String>?,
    private val clearLegacy: suspend () -> Unit,
) {
    /** 前の版で選んだカレンダーを API に移す。送れなければ、次に読むときにまた試す */
    private suspend fun moveLegacy() {
        val ids = legacyIds() ?: return
        if (api.putCalendarSelection(ids.sorted(), newKey()) is ApiResult.Ok) clearLegacy()
    }

    /** [forAlarms] は、読んだブロックで開始の通知を予約し直すとき（要件 4.56） */
    suspend fun day(day: LocalDate, forAlarms: Boolean = false): DayCalendar {
        moveLegacy()
        return when (val r = api.dayCalendar(day, forAlarms)) {
            is ApiResult.Ok -> r.value.toDay()
            else -> r.toFailure().let { DayCalendar(it, it) }
        }
    }

    suspend fun settings(): ApiResult<CalendarSettingsResponse> {
        moveLegacy()
        return api.calendarSettings()
    }

    suspend fun select(ids: Set<String>): ApiResult<Unit> = send { api.putCalendarSelection(ids.sorted(), it) }

    /** 専用カレンダーを用意する（もうあれば、それを使う） */
    suspend fun ensureOwn() = send { api.ensureOwnCalendar(it) }

    /** タスクを [start]〜[end] のブロックとして [day]（活動日）に置く */
    suspend fun placeBlock(day: LocalDate, taskId: String, start: LocalDateTime, end: LocalDateTime): CalResult<Block> =
        when (val r = send { api.postBlock(day, BlockBody(taskId, rfc3339(start), rfc3339(end)), it) }) {
            is ApiResult.Ok -> CalResult.Ok(r.value.block.toBlock())
            else -> r.toFailure()
        }

    suspend fun moveBlock(eventId: String, start: LocalDateTime, end: LocalDateTime): CalResult<Unit> =
        when (val r = send { api.patchBlock(eventId, SpanBody(rfc3339(start), rfc3339(end)), it) }) {
            is ApiResult.Ok -> CalResult.Ok(Unit)
            else -> r.toFailure()
        }

    suspend fun removeBlock(eventId: String): CalResult<Unit> =
        when (val r = send { api.deleteBlock(eventId, it) }) {
            is ApiResult.Ok -> CalResult.Ok(Unit)
            else -> r.toFailure()
        }

    /** 応答を受け損ねたときのために、同じ操作（同じ Idempotency-Key）を1回だけ送り直す。2つ置かれることはない */
    private suspend fun <T> send(f: suspend (String) -> ApiResult<T>): ApiResult<T> {
        val key = newKey()
        val r = f(key)
        return if (r is ApiResult.Failure && r.retryable) f(key) else r
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun newKey() = Uuid.random().toString()
}
