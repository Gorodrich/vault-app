package ch.dri56.vault

import ch.dri56.vault.data.api.DaySummary
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.ui.today.bandTasks
import ch.dri56.vault.ui.today.closedTasks
import kotlin.test.Test
import kotlin.test.assertEquals

class TodayClosedTest {
    private fun t(id: String, status: String = "open", done: String? = null) = TaskView(id, status, "題$id", done = done)

    private val ledger = listOf(t("a"), t("b", "done", "2026-12-23"), t("c", "cancelled"), t("d")).associateBy { it.id }

    /** 0時を過ぎてほかで済ませ、✅ が活動日（12-22）の翌日になったものも終わったものとして扱う */
    @Test
    fun closedIgnoresDoneDate() {
        assertEquals(mapOf("b" to "done", "c" to "cancelled"), closedTasks(ledger, emptySet()))
        assertEquals("done", closedTasks(ledger, setOf("a"))["a"])   // 押した直後（台帳はまだ未完了）
    }

    @Test
    fun bandKeepsClosedInPlanOrder() {
        val s = DaySummary(date = "2026-12-22", overdue = 0, dueSoon = 0, waiting = 0, plan = listOf("b", "a", "d", "c", "gone"), planTasks = listOf(t("a"), t("d")))
        assertEquals(listOf("b", "a", "c"), bandTasks(s, placed = setOf("d"), ledger, emptyMap()).map { it.id })
        // 台帳を読めていないときも、この画面で済みにしたものは残る
        assertEquals(listOf("b", "a", "d"), bandTasks(s, emptySet(), emptyMap(), mapOf("b" to t("b"))).map { it.id })
    }
}
