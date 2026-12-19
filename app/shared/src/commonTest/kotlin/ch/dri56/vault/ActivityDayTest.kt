package ch.dri56.vault

import ch.dri56.vault.data.activityDay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.datetime.LocalDate

class ActivityDayTest {
    @Test
    fun beforeFourAmIsPreviousDay() {
        // 2026-12-20 03:59 JST = 2026-12-19 18:59 UTC
        assertEquals(LocalDate(2026, 12, 19), activityDay(Instant.parse("2026-12-19T18:59:00Z")))
    }

    @Test
    fun fromFourAmIsSameDay() {
        // 2026-12-20 04:00 JST
        assertEquals(LocalDate(2026, 12, 20), activityDay(Instant.parse("2026-12-19T19:00:00Z")))
    }

    @Test
    fun lateEveningIsSameDay() {
        // 2026-12-19 23:30 JST
        assertEquals(LocalDate(2026, 12, 19), activityDay(Instant.parse("2026-12-19T14:30:00Z")))
    }
}
