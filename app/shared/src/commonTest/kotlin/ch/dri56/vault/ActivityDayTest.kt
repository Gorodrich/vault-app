package ch.dri56.vault

import ch.dri56.vault.data.DayClock
import ch.dri56.vault.data.activityDay
import ch.dri56.vault.ui.triage.canPropose
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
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

    /** 中で止まらない suspend を、その場で動かす（kotlinx-coroutines-test を足さないため） */
    private fun <T> now(block: suspend () -> T): T {
        var out: Result<T>? = null
        block.startCoroutine(Continuation(EmptyCoroutineContext) { out = it })
        return out!!.getOrThrow()
    }

    @Test
    fun dayClockUsesApiDayUntilMorning() {
        // 2026-12-20 05:40 JST。寝ずに4時を過ぎた。API（routine_bot の朝の処理の前）は 12-19 と言う
        val t0 = Instant.parse("2026-12-19T20:40:00Z")
        var answer: LocalDate? = LocalDate(2026, 12, 19)
        var calls = 0
        val clock = DayClock { calls++; answer }
        assertEquals(LocalDate(2026, 12, 20), clock.today(t0))                 // 聞く前は4時の決め方
        assertEquals(LocalDate(2026, 12, 19), now { clock.refresh { t0 } })
        assertEquals(LocalDate(2026, 12, 19), clock.today(t0 + 2.hours))       // 聞いた値を使う
        now { clock.refresh { t0 + 30.minutes / 60 } }
        assertEquals(1, calls)                                                 // 1分以内は聞き直さない
        answer = null                                                          // つながらない
        assertEquals(LocalDate(2026, 12, 19), now { clock.refresh { t0 + 1.hours } })
        assertEquals(LocalDate(2026, 12, 20), clock.today(t0 + 3.hours))       // 3時間たったら4時の決め方に戻る
        answer = LocalDate(2026, 12, 20)                                       // 朝の処理が済んだ
        assertEquals(LocalDate(2026, 12, 20), now { clock.refresh { t0 + 4.hours } })
    }

    @Test
    fun invalidateAsksAgainAfterWake() {
        val t0 = Instant.parse("2026-12-19T22:00:00Z")   // 12-20 07:00 JST
        var answer = LocalDate(2026, 12, 19)
        val clock = DayClock { answer }
        assertEquals(LocalDate(2026, 12, 19), now { clock.refresh { t0 } })
        answer = LocalDate(2026, 12, 20)                  // 起床を送った
        assertEquals(LocalDate(2026, 12, 19), now { clock.refresh { t0 } })
        clock.invalidate()
        assertEquals(LocalDate(2026, 12, 20), now { clock.refresh { t0 } })
    }

    @Test
    fun proposalOnlyOnTheSameCalendarDay() {
        val day = LocalDate(2026, 12, 20)
        assertEquals(true, canPropose(day, Instant.parse("2026-12-19T19:00:00Z")))    // 04:00
        assertEquals(false, canPropose(day, Instant.parse("2026-12-19T18:59:00Z")))   // 03:59
        assertEquals(true, canPropose(day, Instant.parse("2026-12-20T14:59:00Z")))    // 23:59
        assertEquals(false, canPropose(day, Instant.parse("2026-12-20T15:00:00Z")))   // 翌日 0:00（活動日はまだ同じ）
    }
}
