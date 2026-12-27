package ch.dri56.vault.ui.diary

import ch.dri56.vault.data.DAY_START_HOUR
import ch.dri56.vault.data.api.DiaryNote
import ch.dri56.vault.data.api.DiaryResponse
import ch.dri56.vault.data.api.StayView
import ch.dri56.vault.data.calendar.CalEvent
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/** 自動の記録の種類（画面でアイコンを選ぶ） */
enum class AutoKind { Wake, Bedtime, Done, Event, Stay }

/** 日記タブの列の1行（要件 2 の日記タブ: 一言と自動の記録を時刻順の1本の列に混ぜる） */
sealed interface DiaryItem {
    /** 並べる時刻（"HH:MM"）。ないものは null */
    val time: String?

    /** 一言（濃く出す） */
    data class Note(val note: DiaryNote) : DiaryItem {
        override val time get() = note.time
    }

    /** 自動の記録（アイコンつきで薄く出す）。taskId があればタップでタスクの詳細、stay があればタップで名前を直す */
    data class Auto(
        override val time: String?,
        val kind: AutoKind,
        val text: String,
        val taskId: String? = null,
        val stay: StayView? = null,
    ) : DiaryItem
}

/** "HH:MM" を0時からの分にする。読めなければ null */
private fun minutesOf(time: String?): Int? {
    val parts = time?.split(":") ?: return null
    if (parts.size != 2) return null
    val h = parts[0].toIntOrNull() ?: return null
    val m = parts[1].toIntOrNull() ?: return null
    return h * 60 + m
}

/**
 * 活動日の中での順番（分）。活動日は起きてから寝るまでなので（diary スキルの2節。2026-12-20 本人）、
 * 活動日の始まり [startMin] より前の時刻は、日付をまたいだものとして後ろに置く。読めなければ null。
 * [startMin] の既定は朝4時（起床も一言の時刻も分からないとき）。
 */
internal fun minutesInDay(time: String?, startMin: Int = DAY_START_HOUR * 60): Int? {
    val base = minutesOf(time) ?: return null
    return if (base < startMin) base + 24 * 60 else base
}

/**
 * 活動日の始まり（分）: 起床と、最初の時刻つきの一言（習慣の値の訂正の行は除く。行頭は直した時刻なので）の早いほう。
 * どちらもなければ朝4時。寝ずに4時を過ぎて書いた一言（例 05:38）が、昼の一言より上に出ないようにする。
 */
internal fun dayStartMinutes(d: DiaryResponse): Int =
    listOfNotNull(minutesOf(d.habits.wake), d.notes.firstNotNullOfOrNull { n -> if (isHabitFix(n)) null else minutesOf(n.time) })
        .minOrNull() ?: (DAY_START_HOUR * 60)

private val HABIT_FIX = Regex("""^訂正:\s*(起床|就寝|気分|運動|勉強)\s+\S+$""")

/**
 * 習慣の値の訂正の行（日記タブで値を直すと API が手動欄に足す「訂正: 気分 4」など。構築方針 決定事項42）。
 * 列には薄く出し、長押しで消せるようにする（2026-12-20 obsidian 側と合意。初めは出さなかった）。
 * 「訂正: 「〜」を消す」は普通の一言として出す。
 */
internal fun isHabitFix(n: DiaryNote): Boolean = HABIT_FIX.matches(n.text)

/**
 * 一言と自動の記録を1本の列にする。
 * - 習慣の値の訂正の行も一言として並べる（画面で薄く出す。isHabitFix）。
 * - 時刻のない一言は、書かれた位置のまま（直前の一言の時刻に続けて）置く。先頭なら一番上。
 * - 自動の記録: 起床・済ませたタスク・就寝。時刻の分からないタスクは最後にまとめる。
 * - 同じ時刻なら一言を先にする。
 * - とどまった場所（要件 4.52）: 着いた時刻に置く。朝4時より前からいた場所は一番上。
 * - 予定（Google カレンダー。要件 2 の日記タブ「自動の記録」）: 時刻つきは始まりの時刻に置く。終日と、朝4時より前から続くものは一番上。
 */
fun buildTimeline(d: DiaryResponse, events: List<CalEvent> = emptyList()): List<DiaryItem> {
    data class Keyed(val key: Int, val order: Int, val item: DiaryItem)

    val start = dayStartMinutes(d)
    fun key(t: String?) = minutesInDay(t, start)
    val out = mutableListOf<Keyed>()
    var order = 0
    var lastKey = -1
    for (n in d.notes) {
        val k = key(n.time) ?: lastKey
        lastKey = k
        out += Keyed(k, order++, DiaryItem.Note(n))
    }
    val untimed = mutableListOf<DiaryItem>()
    d.habits.wake?.let { t ->
        key(t)?.let { out += Keyed(it, 10_000 + order++, DiaryItem.Auto(t, AutoKind.Wake, "起床")) }
    }
    for (task in d.doneTasks) {
        val item = DiaryItem.Auto(task.time, AutoKind.Done, task.title, task.id)
        val k = key(task.time)
        if (k == null) untimed += item else out += Keyed(k, 10_000 + order++, item)
    }
    d.habits.bedtime?.let { t ->
        key(t)?.let { out += Keyed(it, 10_000 + order++, DiaryItem.Auto(t, AutoKind.Bedtime, "就寝")) }
    }
    val head = mutableListOf<DiaryItem>()
    val day = runCatching { LocalDate.parse(d.date) }.getOrNull()
    for (e in events) {
        val start = e.start
        if (e.allDay || e.fromBefore || start == null || day == null) {
            head += DiaryItem.Auto(null, AutoKind.Event, e.title + if (e.fromBefore) "（以前から継続${endText(e.start, e.end, day)}）" else "")
            continue
        }
        // 予定は日付が分かるので、活動日の0時からの分で置く（次の日の0〜4時は後ろ）
        val k = start.hour * 60 + start.minute + if (start.date > day) 24 * 60 else 0
        out += Keyed(k, 10_000 + order++, DiaryItem.Auto(hhmm(start), AutoKind.Event, e.title + endText(e.start, e.end, day)))
    }
    for (s in d.stays) {
        val from = localTime(s.start) ?: continue
        val to = s.end?.let(::localTime)
        if (day == null || from < LocalDateTime(day, LocalTime(DAY_START_HOUR, 0))) {
            head += DiaryItem.Auto(null, AutoKind.Stay, "${s.name}（以前から継続${endText(from, to, day)}）", stay = s)
            continue
        }
        val k = from.hour * 60 + from.minute + if (from.date > day) 24 * 60 else 0
        out += Keyed(k, 10_000 + order++, DiaryItem.Auto(hhmm(from), AutoKind.Stay, s.name + endText(from, to, day), stay = s))
    }
    return head + out.sortedWith(compareBy({ it.key }, { it.order })).map { it.item } + untimed
}

/** 予定と記録がこれより短くしか重ならなければ、前後の予定とみなす */
private const val OVERLAP_MIN = 10

/**
 * 直すときに選べる名前。時刻の重なる予定の場所（なければ題）を先に、地図の一覧の候補（近い順）を後に。
 * 予定どおりに行かない日もあるので、自動では置き換えず、本人が選ぶ。[now] はまだいる場所の終わりの代わり。
 */
internal fun stayNames(stay: StayView, events: List<CalEvent>, now: LocalDateTime): List<String> {
    val from = localTime(stay.start) ?: return stay.candidates.orEmpty()
    val to = stay.end?.let(::localTime) ?: now
    val planned = events.mapNotNull { e ->
        val s = e.start
        val t = e.end
        if (e.allDay || s == null || t == null) return@mapNotNull null
        val overlap = minutesBetween(maxOf(from, s), minOf(to, t))
        placeOf(e)?.takeIf { overlap >= OVERLAP_MIN }?.let { overlap to it }
    }.sortedByDescending { it.first }.map { it.second }
    return (planned + stay.candidates.orEmpty()).distinct() - stay.name
}

/** 予定の場所の名前。「店名, 日本、〒…」は店名だけにする。オンラインの予定（URL）は場所にしない */
private fun placeOf(e: CalEvent): String? {
    val where = e.location?.trim().orEmpty()
    if ("://" in where) return null
    return where.lineSequence().first().substringBefore(",").trim().ifEmpty { e.title.trim() }.take(100).ifEmpty { null }
}

private fun minutesBetween(a: LocalDateTime, b: LocalDateTime): Long =
    TimeZone.of("Asia/Tokyo").let { (b.toInstant(it) - a.toInstant(it)).inWholeMinutes }

/** API の時刻（時差つき）を日本時間にする */
internal fun localTime(iso: String): LocalDateTime? =
    runCatching { Instant.parse(iso).toLocalDateTime(TimeZone.of("Asia/Tokyo")) }.getOrNull()

private fun hhmm(t: LocalDateTime) = "${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}"

/**
 * 「〜11:00」（終わりがないか、始まりと同じなら空）。
 * 活動日（朝4時〜次の朝4時）のうちに終わらないものは「〜1/7 15:00」と日付をつける。
 */
private fun endText(start: LocalDateTime?, end: LocalDateTime?, day: LocalDate?): String {
    if (end == null || end == start) return ""
    if (day != null) {
        val next = day.plus(1, DateTimeUnit.DAY)
        val within = end.date == day || (end.date == next && end.hour * 60 + end.minute <= 4 * 60)
        if (!within) return "〜${end.date.month.number}/${end.date.day} " + hhmm(end)
    }
    return "〜" + hhmm(end)
}
