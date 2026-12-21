package ch.dri56.vault.data.calendar

import ch.dri56.vault.data.DAY_START_HOUR
import ch.dri56.vault.data.JST
import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.platform.CALENDAR_OWN_SCOPES
import ch.dri56.vault.platform.CALENDAR_READ_SCOPES
import ch.dri56.vault.platform.CalendarAuth
import ch.dri56.vault.platform.CalendarTokenResult
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Instant

// ---- Calendar API v3 の応答（使う項目だけ。https://developers.google.com/workspace/calendar/api/v3/reference） ----

@Serializable
data class CalendarListResponse(val items: List<CalendarEntry> = emptyList(), val nextPageToken: String? = null)

/** calendarList の1件。selected は「Google カレンダーの画面で表示している」 */
@Serializable
data class CalendarEntry(
    val id: String,
    val summary: String = "",
    val summaryOverride: String? = null,
    val backgroundColor: String? = null,
    val primary: Boolean = false,
    val selected: Boolean = false,
    val accessRole: String = "",
) {
    val name: String get() = summaryOverride?.takeIf { it.isNotBlank() } ?: summary.ifBlank { id }
}

@Serializable
data class EventsResponse(val items: List<GEvent> = emptyList(), val nextPageToken: String? = null)

@Serializable
data class GEvent(
    val id: String = "",
    val status: String? = null,
    val summary: String? = null,
    val start: GTime? = null,
    val end: GTime? = null,
    val eventType: String? = null,
    val attendees: List<GAttendee> = emptyList(),
    val extendedProperties: GExtended? = null,
)

@Serializable
data class GExtended(@SerialName("private") val private_: Map<String, String> = emptyMap())

/** calendars.insert・calendars.get の応答（使うのは id だけ） */
@Serializable
data class GCalendar(val id: String = "", val summary: String = "")

/** 終日なら date（YYYY-MM-DD、end は次の日＝含まない）、時刻つきなら dateTime（RFC 3339） */
@Serializable
data class GTime(val date: String? = null, val dateTime: String? = null, val timeZone: String? = null)

@Serializable
data class GAttendee(val self: Boolean = false, val responseStatus: String? = null)

@Serializable
private data class GErrorBody(val error: GError? = null)

@Serializable
private data class GError(val code: Int = 0, val message: String = "", val status: String? = null)

// ---- アプリで使う形 ----

/** 活動日の予定の1件。時刻は日本時間 */
data class CalEvent(
    val calendarId: String,
    val title: String,
    val allDay: Boolean,
    val start: LocalDateTime? = null,
    val end: LocalDateTime? = null,
    /** 活動日の始まり（朝4時）より前から続いている */
    val fromBefore: Boolean = false,
)

sealed interface CalResult<out T> {
    fun <R> map(f: (T) -> R): CalResult<R> = when (this) {
        is Ok -> Ok(f(value))
        is Failed -> this
        NeedsConsent -> NeedsConsent
        NotConnected -> NotConnected
    }

    data class Ok<T>(val value: T) : CalResult<T>
    /** 設定でつないでいない（予定は出さない） */
    data object NotConnected : CalResult<Nothing>
    /** 同意が取り消された・足りない（設定でつなぎ直す） */
    data object NeedsConsent : CalResult<Nothing>
    data class Failed(val message: String) : CalResult<Nothing>
}

/** タイムラインのブロック（専用カレンダーの予定の1件。要件 4.26）。taskId は extendedProperties.private の vaultTask（🆔） */
data class Block(
    val eventId: String,
    val taskId: String?,
    val title: String,
    val start: LocalDateTime,
    val end: LocalDateTime,
)

/** ブロックの予定に付ける印のキー（extendedProperties.private。値は 🆔） */
internal const val TASK_KEY = "vaultTask"

/** 専用カレンダーの名前（2026-12-21 本人） */
const val OWN_CALENDAR_NAME = "Vault"

/** 専用カレンダーの予定を、活動日 [day] のブロックにする（時刻つきだけ。始まりの順） */
internal fun toBlocks(day: LocalDate, items: List<GEvent>): List<Block> {
    val (from, to) = dayWindow(day)
    return items.mapNotNull { e ->
        if (e.status == "cancelled") return@mapNotNull null
        val s = e.start?.dateTime?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return@mapNotNull null
        val en = e.end?.dateTime?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return@mapNotNull null
        if (s >= to || en <= from) return@mapNotNull null
        Block(e.id, e.extendedProperties?.private_?.get(TASK_KEY), e.summary ?: "（題なし）", s.toLocalDateTime(JST), en.toLocalDateTime(JST))
    }.sortedBy { it.start }
}

/** 書き込み用の予定の形（events.insert・patch の本文。null の項目は送らない） */
@Serializable
internal data class GEventWrite(
    val summary: String? = null,
    val start: GTime? = null,
    val end: GTime? = null,
    val extendedProperties: GExtended? = null,
    val reminders: GReminders? = null,
)

@Serializable
internal data class GReminders(val useDefault: Boolean = false, val overrides: List<GOverride> = emptyList())

@Serializable
internal data class GOverride(val method: String, val minutes: Int)

@Serializable
internal data class GCalendarWrite(val summary: String, val timeZone: String)

private const val TZ = "Asia/Tokyo"

internal fun gTime(t: LocalDateTime) = GTime(dateTime = t.toInstant(JST).toString(), timeZone = TZ)

/** 活動日 [day] の範囲: その日の朝4時から次の日の朝4時まで（日本時間。DAY_START_HOUR） */
internal fun dayWindow(day: LocalDate): Pair<Instant, Instant> {
    val from = day.atTime(LocalTime(DAY_START_HOUR, 0)).toInstant(JST)
    val to = day.plus(DatePeriod(days = 1)).atTime(LocalTime(DAY_START_HOUR, 0)).toInstant(JST)
    return from to to
}

/**
 * 1つのカレンダーの予定を、活動日 [day] のものにする（時刻順）。
 * - 取り消し（cancelled）・自分が断ったもの・勤務場所（workingLocation）は出さない
 * - 終日: start.date ≦ day ＜ end.date
 * - 時刻つき: 活動日の範囲（朝4時〜次の朝4時）に重なるもの
 */
internal fun toDayEvents(day: LocalDate, calendarId: String, items: List<GEvent>): List<CalEvent> {
    val (from, to) = dayWindow(day)
    return items.mapNotNull { e ->
        if (e.status == "cancelled" || e.eventType == "workingLocation") return@mapNotNull null
        if (e.attendees.any { it.self && it.responseStatus == "declined" }) return@mapNotNull null
        val title = e.summary?.takeIf { it.isNotBlank() } ?: "（題なし）"
        val sd = e.start?.date
        if (sd != null) {
            val s = runCatching { LocalDate.parse(sd) }.getOrNull() ?: return@mapNotNull null
            val en = e.end?.date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: s.plus(DatePeriod(days = 1))
            return@mapNotNull if (s <= day && day < en) CalEvent(calendarId, title, allDay = true) else null
        }
        val s = e.start?.dateTime?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return@mapNotNull null
        val en = e.end?.dateTime?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: s
        if (s >= to || en <= from) return@mapNotNull null
        CalEvent(calendarId, title, allDay = false, start = s.toLocalDateTime(JST), end = en.toLocalDateTime(JST), fromBefore = s < from)
    }
}

/** 終日を先に、あとは始まりの順 */
internal fun sortEvents(events: List<CalEvent>): List<CalEvent> =
    events.sortedWith(compareBy<CalEvent>({ !it.allDay }, { it.start }))

/** カレンダーを選んでいないときに出すもの: メイン（primary）と、Google カレンダーで表示しているもの */
internal fun defaultIds(list: List<CalendarEntry>): Set<String> = list.filter { it.primary || it.selected }.map { it.id }.toSet()

/**
 * Google カレンダーを端末から直接読む（要件 3「Google カレンダーはアプリから直接読み書きする」・4.24）。
 * API（vault-api）は通さない。トークンは [CalendarAuth] から毎回もらう（Play 開発者サービスが控えを持つ）。
 */
class GoogleCalendar internal constructor(
    private val auth: CalendarAuth,
    private val settings: SettingsRepository,
) {
    // 書くとき: null の項目は送らない（patch で消さないため）。既定値（useDefault=false など）は送る
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    private val client = HttpClient {
        expectSuccess = false
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 10_000
        }
        install(ContentNegotiation) { json(json) }
    }

    /** 一覧はめったに変わらないので、アプリが生きている間は覚えておく（設定の画面では読み直す） */
    private var cachedList: List<CalendarEntry>? = null

    /** 予定を読めるカレンダーの一覧（reader 以上。メインを先に） */
    suspend fun calendars(refresh: Boolean = false): CalResult<List<CalendarEntry>> {
        if (!refresh) cachedList?.let { return CalResult.Ok(it) }
        val all = mutableListOf<CalendarEntry>()
        var page: String? = null
        do {
            val url = URLBuilder(BASE).apply {
                appendPathSegments("users", "me", "calendarList")
                parameters.append("minAccessRole", "reader")
                page?.let { parameters.append("pageToken", it) }
            }.buildString()
            when (val r = call<CalendarListResponse>(url)) {
                is CalResult.Ok -> { all += r.value.items; page = r.value.nextPageToken }
                is CalResult.Failed -> return CalResult.Failed(r.message)
                CalResult.NeedsConsent -> return CalResult.NeedsConsent
                CalResult.NotConnected -> return CalResult.NotConnected
            }
        } while (page != null)
        val own = settings.calendar.first().ownId
        val sorted = all.filter { it.id != own }.sortedWith(compareBy({ !it.primary }, { it.name }))
        cachedList = sorted
        return CalResult.Ok(sorted)
    }

    /** 活動日 [day] の予定（選んだカレンダー全部。つないでいなければ NotConnected） */
    suspend fun events(day: LocalDate): CalResult<List<CalEvent>> {
        val choice = settings.calendar.first()
        if (!choice.on) return CalResult.NotConnected
        val ids = choice.ids ?: when (val l = calendars()) {
            is CalResult.Ok -> defaultIds(l.value)
            is CalResult.Failed -> return CalResult.Failed(l.message)
            CalResult.NeedsConsent -> return CalResult.NeedsConsent
            CalResult.NotConnected -> return CalResult.NotConnected
        }
        val readIds = ids - setOfNotNull(choice.ownId)   // 専用カレンダーはタイムラインのブロックとして別に読む
        if (readIds.isEmpty()) return CalResult.Ok(emptyList())
        val (from, to) = dayWindow(day)
        val results = coroutineScope {
            readIds.map { id -> async { id to eventsOf(id, from, to) } }.awaitAll()
        }
        val out = mutableListOf<CalEvent>()
        for ((id, r) in results) when (r) {
            is CalResult.Ok -> out += toDayEvents(day, id, r.value)
            CalResult.NeedsConsent -> return CalResult.NeedsConsent
            is CalResult.Failed -> if (!r.message.startsWith("404")) return CalResult.Failed(r.message)   // 外したカレンダー（404）は飛ばす
            CalResult.NotConnected -> return CalResult.NotConnected
        }
        return CalResult.Ok(sortEvents(out))
    }

    private suspend fun eventsOf(id: String, from: Instant, to: Instant, scopes: List<String> = CALENDAR_READ_SCOPES): CalResult<List<GEvent>> {
        val all = mutableListOf<GEvent>()
        var page: String? = null
        do {
            val url = URLBuilder(BASE).apply {
                appendPathSegments("calendars", id, "events")
                parameters.append("timeMin", from.toString())
                parameters.append("timeMax", to.toString())
                parameters.append("singleEvents", "true")
                parameters.append("orderBy", "startTime")
                parameters.append("maxResults", "250")
                page?.let { parameters.append("pageToken", it) }
            }.buildString()
            when (val r = call<EventsResponse>(url, scopes = scopes)) {
                is CalResult.Ok -> { all += r.value.items; page = r.value.nextPageToken }
                is CalResult.Failed -> return CalResult.Failed(r.message)
                CalResult.NeedsConsent -> return CalResult.NeedsConsent
                CalResult.NotConnected -> return CalResult.NotConnected
            }
        } while (page != null)
        return CalResult.Ok(all)
    }

    // ---- 専用カレンダー（3b。要件 4.26）。書くのはここだけで、既存のカレンダーには書かない ----

    /** 専用カレンダー「Vault」を作って ID を覚える（calendars.insert。calendar.app.created が要る） */
    suspend fun createOwnCalendar(): CalResult<String> {
        val url = URLBuilder(BASE).apply { appendPathSegments("calendars") }.buildString()
        return when (val r = call<GCalendar>(url, HttpMethod.Post, GCalendarWrite(OWN_CALENDAR_NAME, TZ), CALENDAR_OWN_SCOPES)) {
            is CalResult.Ok -> {
                settings.setCalendarOwnId(r.value.id)
                cachedList = null
                CalResult.Ok(r.value.id)
            }
            is CalResult.Failed -> r
            CalResult.NeedsConsent -> CalResult.NeedsConsent
            CalResult.NotConnected -> CalResult.NotConnected
        }
    }

    /**
     * 覚えている専用カレンダーがまだあるか（calendars.get）。404 なら（本人が Google 側で消した）覚えを消して NotConnected。
     * まだ作っていなければ NotConnected
     */
    suspend fun checkOwnCalendar(): CalResult<String> {
        val id = settings.calendar.first().ownId ?: return CalResult.NotConnected
        val url = URLBuilder(BASE).apply { appendPathSegments("calendars", id) }.buildString()
        return when (val r = call<GCalendar>(url, scopes = CALENDAR_OWN_SCOPES)) {
            is CalResult.Ok -> CalResult.Ok(id)
            is CalResult.Failed -> if (r.message.startsWith("404")) {
                settings.setCalendarOwnId(null)
                CalResult.NotConnected
            } else r
            CalResult.NeedsConsent -> CalResult.NeedsConsent
            CalResult.NotConnected -> CalResult.NotConnected
        }
    }

    /** 活動日 [day] のブロック（専用カレンダーの予定）。専用カレンダーがなければ NotConnected */
    suspend fun blocks(day: LocalDate): CalResult<List<Block>> {
        val choice = settings.calendar.first()
        val id = choice.ownId
        if (!choice.on || id == null) return CalResult.NotConnected
        val (from, to) = dayWindow(day)
        return when (val r = eventsOf(id, from, to, CALENDAR_OWN_SCOPES)) {
            is CalResult.Ok -> CalResult.Ok(toBlocks(day, r.value))
            is CalResult.Failed -> if (r.message.startsWith("404")) {
                settings.setCalendarOwnId(null)
                CalResult.NotConnected
            } else r
            CalResult.NeedsConsent -> CalResult.NeedsConsent
            CalResult.NotConnected -> CalResult.NotConnected
        }
    }

    /** タスクを [start]〜[end] のブロックとして置く（events.insert。通知なし。印は vaultTask=🆔） */
    suspend fun placeBlock(taskId: String, title: String, start: LocalDateTime, end: LocalDateTime): CalResult<Block> {
        val id = settings.calendar.first().ownId ?: return CalResult.NotConnected
        val url = URLBuilder(BASE).apply { appendPathSegments("calendars", id, "events") }.buildString()
        val body = GEventWrite(
            summary = title,
            start = gTime(start),
            end = gTime(end),
            extendedProperties = GExtended(mapOf(TASK_KEY to taskId)),
            reminders = GReminders(useDefault = false),
        )
        return when (val r = call<GEvent>(url, HttpMethod.Post, body, CALENDAR_OWN_SCOPES)) {
            is CalResult.Ok -> CalResult.Ok(Block(r.value.id, taskId, title, start, end))
            is CalResult.Failed -> r
            CalResult.NeedsConsent -> CalResult.NeedsConsent
            CalResult.NotConnected -> CalResult.NotConnected
        }
    }

    /** ブロックの時刻を変える（events.patch。start・end だけ送る） */
    suspend fun moveBlock(eventId: String, start: LocalDateTime, end: LocalDateTime): CalResult<Unit> {
        val id = settings.calendar.first().ownId ?: return CalResult.NotConnected
        val url = URLBuilder(BASE).apply { appendPathSegments("calendars", id, "events", eventId) }.buildString()
        return call<GEvent>(url, HttpMethod.Patch, GEventWrite(start = gTime(start), end = gTime(end)), CALENDAR_OWN_SCOPES).map { }
    }

    /** ブロックを外す（events.delete） */
    suspend fun removeBlock(eventId: String): CalResult<Unit> {
        val id = settings.calendar.first().ownId ?: return CalResult.NotConnected
        val url = URLBuilder(BASE).apply { appendPathSegments("calendars", id, "events", eventId) }.buildString()
        return when (val r = callRaw(url, HttpMethod.Delete, null, CALENDAR_OWN_SCOPES)) {
            is CalResult.Ok -> CalResult.Ok(Unit)
            is CalResult.Failed -> if (r.message.startsWith("410") || r.message.startsWith("404")) CalResult.Ok(Unit) else r   // もう消えている
            CalResult.NeedsConsent -> CalResult.NeedsConsent
            CalResult.NotConnected -> CalResult.NotConnected
        }
    }

    private suspend inline fun <reified T> call(
        url: String,
        method: HttpMethod = HttpMethod.Get,
        body: Any? = null,
        scopes: List<String> = CALENDAR_READ_SCOPES,
    ): CalResult<T> = when (val r = callRaw(url, method, body, scopes)) {
        is CalResult.Ok -> try {
            CalResult.Ok(json.decodeFromString<T>(r.value))
        } catch (e: Exception) {
            CalResult.Failed("応答を読めない（${e.message}）")
        }
        is CalResult.Failed -> r
        CalResult.NeedsConsent -> CalResult.NeedsConsent
        CalResult.NotConnected -> CalResult.NotConnected
    }

    /** トークンを付けて呼ぶ（本文は文字のまま返す）。401 なら控えのトークンを捨てて1回だけ取り直す（公式の clearToken の使い方） */
    private suspend fun callRaw(url: String, method: HttpMethod, body: Any?, scopes: List<String>): CalResult<String> {
        repeat(2) { attempt ->
            val token = when (val t = auth.token(scopes)) {
                is CalendarTokenResult.Ok -> t.token
                CalendarTokenResult.NeedsConsent -> return CalResult.NeedsConsent
                is CalendarTokenResult.Failed -> return CalResult.Failed(t.message)
            }
            val res: HttpResponse = try {
                client.request(url) {
                    this.method = method
                    bearerAuth(token)
                    when (body) {
                        null -> Unit
                        is GEventWrite -> setBody(TextContent(json.encodeToString(GEventWrite.serializer(), body), ContentType.Application.Json))
                        is GCalendarWrite -> setBody(TextContent(json.encodeToString(GCalendarWrite.serializer(), body), ContentType.Application.Json))
                        else -> error("送れない本文: ${body::class.simpleName}")
                    }
                }
            } catch (e: Exception) {
                return CalResult.Failed("つながらない（${e.message ?: e::class.simpleName}）")
            }
            if (res.status.isSuccess()) return CalResult.Ok(res.bodyAsText())
            if (res.status == HttpStatusCode.Unauthorized && attempt == 0) {
                auth.clearToken(token)
                return@repeat
            }
            val detail = runCatching { json.decodeFromString<GErrorBody>(res.bodyAsText()).error?.message }.getOrNull()
            // 403 のスコープ不足は、同意をし直せば直る
            if (res.status == HttpStatusCode.Forbidden && detail?.contains("insufficient", ignoreCase = true) == true) return CalResult.NeedsConsent
            return CalResult.Failed("${res.status.value} ${detail ?: res.status.description}")
        }
        return CalResult.NeedsConsent
    }

    private companion object {
        const val BASE = "https://www.googleapis.com/calendar/v3"
    }
}
