package ch.dri56.vault

import ch.dri56.vault.data.api.Milestone
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.ui.parts.daysSince
import ch.dri56.vault.ui.parts.isDueSoon
import ch.dri56.vault.ui.parts.plainNote
import ch.dri56.vault.ui.parts.taskIdsIn
import ch.dri56.vault.ui.projects.milestoneNote
import ch.dri56.vault.ui.projects.orderedMilestones
import ch.dri56.vault.ui.projects.overdueByProject
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProjectsTest {
    private val today = LocalDate(2026, 12, 22)

    @Test
    fun nextCanPointToSeveralTasks() {
        val next = "点検（🆔 aaa111）を片付け（🆔 bbb222）と一緒に行う（[[2026-12-01_調べ|調べ]]・[[方針#決定]]）"
        assertEquals(listOf("aaa111", "bbb222"), taskIdsIn(next))
        assertEquals("点検を片付けと一緒に行う（調べ・方針）", plainNote(next))
        assertEquals(emptyList(), taskIdsIn("番号のない一手"))
    }

    @Test
    fun milestonesAreInDateOrder() {
        val a = Milestone("2027-01-01", "後")
        val b = Milestone("2026-12-18", "済んだ", "済", done = true)
        val c = Milestone("2026-12-19", "過ぎた")
        assertEquals(listOf(b, c, a) to 1, orderedMilestones(listOf(a, b, c)))
        assertEquals(-1, orderedMilestones(listOf(b)).second)
    }

    @Test
    fun milestoneStateIsShownOnlyWhenItSaysMore() {
        fun note(state: String) = milestoneNote(Milestone("2026-12-22", "x", state))
        listOf("", "済", "未", "済（2026-12-22）", "済 2026-12-22").forEach { assertNull(note(it), it) }
        assertEquals("済（2026-12-20）", note("済（2026-12-20）"))
        assertEquals("延期（返事待ち）", note("延期（返事待ち）"))
    }

    @Test
    fun overdueIsCountedPerProject() {
        fun t(id: String, project: String?, due: String?) = TaskView(id = id, status = "open", title = id, project = project, due = due)
        val tasks = listOf(t("1", "A", "2026-12-21"), t("2", "A", "2026-12-01"), t("3", "A", "2026-12-22"), t("4", null, "2026-12-01"), t("5", "B", null))
        assertEquals(mapOf("A" to 2), overdueByProject(tasks, today))
    }

    @Test
    fun daysAreCountedFromToday() {
        assertEquals(0, daysSince("2026-12-22", today))
        assertEquals(22, daysSince("2026-11-30", today))
        assertNull(daysSince("2026-12-23", today))
        assertNull(daysSince("未定", today))
        assertTrue(isDueSoon("2026-12-22", today))
        assertTrue(isDueSoon("2026-12-25", today))
        assertFalse(isDueSoon("2026-12-26", today))
        assertFalse(isDueSoon("2026-12-21", today))
    }
}
