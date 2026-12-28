package ch.dri56.vault.data.notify

import ch.dri56.vault.data.JST
import ch.dri56.vault.data.calendar.Block
import ch.dri56.vault.data.calendar.CalResult
import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.platform.BlockAlarm
import ch.dri56.vault.platform.BlockAlarms
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
 * 済み = [doneIds]（台帳で済み・取りやめのものと、画面で済みにしたもの）にタスクの 🆔 があるもの
 */
internal fun alarmsFor(blocks: List<Block>, doneIds: Set<String>, now: Instant): List<BlockAlarm> =
    blocks.filter { !it.eventId.startsWith("tmp-") && (it.taskId == null || it.taskId !in doneIds) }
        .mapNotNull { b ->
            val at = b.start.toInstant(JST)
            if (at <= now) null else BlockAlarm(b.eventId, b.title, at.toEpochMilliseconds(), "${hm(b.start)}〜${hm(b.end)} の作業ブロック")
        }

/**
 * 作業ブロックの開始の通知の予約を、今日のブロックに合わせる。
 * アプリが今日のブロックを読んだ・変えたときに呼ぶ。
 * アプリを閉じている間に変わった分は、API からの知らせを受けて [refresh] が読み直す（要件 4.56）
 */
class BlockReminder internal constructor(
    private val settings: SettingsRepository,
    private val alarms: BlockAlarms,
) {
    private val lock = Mutex()   // 画面からと、知らせを受けた裏の作業からが重なっても、予約が食い違わないように

    suspend fun sync(blocks: List<Block>, doneIds: Set<String>) = lock.withLock {
        if (!settings.blockNotify.first()) {
            alarms.replaceAll(emptyList())
        } else {
            alarms.replaceAll(alarmsFor(blocks, doneIds, Clock.System.now()))
        }
    }

    /** 今日のブロックを読み直して予約を合わせる。つながらなければ false（後でやり直す） */
    internal suspend fun refresh(read: suspend () -> CalResult<List<Block>>): Boolean {
        if (!settings.blockNotify.first()) return true
        return when (val r = read()) {
            is CalResult.Ok -> {
                sync(r.value, r.value.filter { it.done }.mapNotNull { it.taskId }.toSet())
                true
            }
            is CalResult.Failed -> false
            CalResult.NotConnected, CalResult.NeedsConsent -> true   // 待っても直らない
        }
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
