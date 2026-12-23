package ch.dri56.vault

import ch.dri56.vault.data.JST
import ch.dri56.vault.data.notify.expiryAlarms
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/** 期限が近いことの通知（要件 4.50）: いつ・どれを予約するか */
class ExpiryReminderTest {
    private val end = LocalDate(2027, 1, 20)

    private fun plan(day: LocalDate, hour: Int, fired: Map<String, LocalDate> = emptyMap(), end: LocalDate = this.end) =
        expiryAlarms("s", "題", end, listOf(10, 3), fired, LocalDateTime(day.year, day.month, day.day, hour, 0).toInstant(JST)) { "$it" }
            .map { Triple(it.id, Instant.fromEpochMilliseconds(it.atMillis).toLocalDateTime(JST).toString(), it.text) }

    private val ten = Triple("s-10", "2027-01-10T09:00", "10")
    private val three = Triple("s-3", "2027-01-17T09:00", "3")

    @Test
    fun bothAreBookedAhead() {
        assertEquals(setOf(ten, three), plan(LocalDate(2027, 1, 1), 12).toSet())
        assertEquals(setOf(ten, three), plan(LocalDate(2027, 1, 10), 8).toSet())
    }

    @Test
    fun lateOneComesNextMorning() {
        assertEquals(listOf(Triple("s-10", "2027-01-11T09:00", "9"), three), plan(LocalDate(2027, 1, 10), 9))
        assertEquals(listOf(Triple("s-10", "2027-01-12T09:00", "8"), three), plan(LocalDate(2027, 1, 12), 7))
        // 翌朝が3日前なら、そちらだけ
        assertEquals(listOf(three), plan(LocalDate(2027, 1, 16), 12))
        // どちらも過ぎていたら、近いほうだけ
        assertEquals(listOf(Triple("s-3", "2027-01-19T09:00", "1")), plan(LocalDate(2027, 1, 18), 12))
        assertEquals(emptyList(), plan(LocalDate(2027, 1, 20), 12))
    }

    @Test
    fun firedOnceUntilRenewed() {
        val fired = mapOf("s-10" to end)
        assertEquals(listOf(three), plan(LocalDate(2027, 1, 11), 12, fired))
        // 3日前を出した後に、10日前へ戻らない
        assertEquals(emptyList(), plan(LocalDate(2027, 1, 18), 12, mapOf("s-3" to end)))
        // 読むたびに少し動いても、同じ期限とみなす
        assertEquals(listOf("s-3"), plan(LocalDate(2027, 1, 11), 12, fired, LocalDate(2027, 1, 21)).map { it.first })
        // 更新したら、また両方
        assertEquals(setOf("s-10", "s-3"), plan(LocalDate(2027, 1, 12), 12, fired + ("s-3" to end), LocalDate(2027, 2, 12)).map { it.first }.toSet())
    }
}
