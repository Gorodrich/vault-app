package ch.dri56.vault.data

import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime

/** 日付と時刻は日本時間（要件 3.1） */
val JST: TimeZone = TimeZoneContext.System.get("Asia/Tokyo")

/** これより前の時刻は前日の活動日とみなす（API の Settings.day_start_hour・routine_bot の DAY_START_HOUR と同じ） */
const val DAY_START_HOUR = 4

/** 時刻だけで決める活動日（朝4時で切り替わる）。API の Settings.activity_day と同じ計算。ふだんは [DayClock] を使う */
fun activityDay(now: Instant = Clock.System.now()): LocalDate =
    (now - DAY_START_HOUR.hours).toLocalDateTime(JST).date

/**
 * 今の活動日。API の `GET /status` の today（routine_bot と同じ決め方: 寝るまでは日付をまたいでも前日で、
 * 起床（アプリ・起床ボタン）か正午の自動実行で切り替わる。2026-12-20）を覚えておき、聞けないときだけ4時で決める。
 * 画面を開いたとき・戻ったときに [refresh] で聞き直し、書くときは [today] を使う。
 */
class DayClock internal constructor(private val fetch: suspend () -> LocalDate?) {
    private var known: LocalDate? = null
    private var knownAt: Instant? = null

    /** 覚えている API の値（聞いてから [KEEP] 以内で、4時の決め方より先でない）か、4時の決め方 */
    fun today(now: Instant = Clock.System.now()): LocalDate {
        val base = activityDay(now)
        val k = known
        val at = knownAt
        return if (k != null && at != null && now - at < KEEP && k <= base) k else base
    }

    /** API に聞き直す（[FRESH] 以内に聞いていれば聞かない）。聞けなければ [today] のまま */
    suspend fun refresh(now: () -> Instant = { Clock.System.now() }): LocalDate {
        val at = knownAt
        if (at == null || now() - at >= FRESH) {
            fetch()?.let { known = it; knownAt = now() }
        }
        return today(now())
    }

    /** 次の [refresh] で必ず聞き直す（起床を送った後） */
    fun invalidate() {
        knownAt = null
    }

    companion object {
        val FRESH = 1.minutes
        /** つながらないときに、前に聞いた値を使い続ける長さ */
        val KEEP = 3.hours
    }
}
