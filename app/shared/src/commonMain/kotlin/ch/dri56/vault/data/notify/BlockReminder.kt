package ch.dri56.vault.data.notify

import ch.dri56.vault.data.JST
import ch.dri56.vault.data.calendar.Block
import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.platform.BlockAlarm
import ch.dri56.vault.platform.BlockAlarms
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import kotlin.time.Clock
import kotlin.time.Instant

/** "22:30" → (22, 30)。形が違えば null */
internal fun parseHm(s: String): Pair<Int, Int>? {
    val m = Regex("""^(\d{1,2}):(\d{2})$""").matchEntire(s.trim()) ?: return null
    val h = m.groupValues[1].toInt()
    val mi = m.groupValues[2].toInt()
    return if (h in 0..23 && mi in 0..59) h to mi else null
}

private fun hm(t: LocalDateTime) = "${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}"

/**
 * 予約するものを選ぶ（要件 4.28）: まだ始まっていない・済みでないブロック。
 * 済み = [doneIds]（日記の done_tasks と、画面で済みにしたもの）にタスクの 🆔 があるもの
 */
internal fun alarmsFor(blocks: List<Block>, doneIds: Set<String>, now: Instant): List<BlockAlarm> =
    blocks.filter { !it.eventId.startsWith("tmp-") && (it.taskId == null || it.taskId !in doneIds) }
        .mapNotNull { b ->
            val at = b.start.toInstant(JST)
            if (at <= now) null else BlockAlarm(b.eventId, b.title, at.toEpochMilliseconds(), "${hm(b.start)}〜${hm(b.end)} の作業ブロック")
        }

/**
 * 作業ブロックの開始の通知の予約を、今日のブロックに合わせる。
 * アプリが今日のブロックを読んだ・変えたときに呼ぶ（Google カレンダーを直接いじった分は、次にアプリを開いたときに入る）
 */
class BlockReminder internal constructor(
    private val settings: SettingsRepository,
    private val alarms: BlockAlarms,
) {
    suspend fun sync(blocks: List<Block>, doneIds: Set<String>) {
        if (!settings.blockNotify.first()) {
            alarms.replaceAll(emptyList())
            return
        }
        alarms.replaceAll(alarmsFor(blocks, doneIds, Clock.System.now()))
    }

    /** 通知をオフにしたとき */
    fun clear() = alarms.replaceAll(emptyList())

    /** 夜の締めの声かけを設定に合わせる（設定を変えたとき・アプリを開いたとき） */
    suspend fun syncNight() {
        val (on, time) = settings.night.first()
        val hm = parseHm(time)
        if (on && hm != null) alarms.setNightReminder(hm.first, hm.second) else alarms.setNightReminder(null)
    }

    fun nightDone(day: LocalDate) = alarms.markNightDone(day.toString())
}
