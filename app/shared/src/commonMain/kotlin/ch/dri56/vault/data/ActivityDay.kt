package ch.dri56.vault.data

import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime

/** 日付と時刻は日本時間（要件 3.1） */
val JST: TimeZone = TimeZoneContext.System.get("Asia/Tokyo")

/** これより前の時刻は前日の活動日とみなす（API の Settings.day_start_hour・routine_bot の DAY_START_HOUR と同じ） */
const val DAY_START_HOUR = 4

/** 活動日（朝4時で切り替わる）。API の Settings.activity_day と同じ計算 */
fun activityDay(now: Instant = Clock.System.now()): LocalDate =
    (now - DAY_START_HOUR.hours).toLocalDateTime(JST).date
