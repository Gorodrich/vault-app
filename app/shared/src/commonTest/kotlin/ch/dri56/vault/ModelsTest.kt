package ch.dri56.vault

import ch.dri56.vault.data.api.CardsResponse
import ch.dri56.vault.data.api.DaySummary
import ch.dri56.vault.data.api.ProjectDetail
import ch.dri56.vault.data.api.ProjectsResponse
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.ui.projects.OTHER_GROUP
import ch.dri56.vault.ui.projects.buildGroups
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json

/** API の応答（server/src/vault_api の routers と triage.task_json の形）を読めるか */
class ModelsTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val task = """
        {"id": "abc123", "status": "open", "title": "見積もりを送る", "body": "- [ ] 見積もりを送る 🆔 abc123 📅 2026-12-20",
         "due": "2026-12-20", "start": null, "done": null, "cancelled": null, "tags": ["#仕事"], "links": ["メモ"],
         "project": "DS鯖の運営", "group": "仕事",
         "wait": {"since": "2026-12-15", "what": "田中さん・返事"},
         "candidate": null, "unwait_candidate": {"date": "2026-12-19", "reason": "返信が来た"}, "archived": false}
    """

    @Test
    fun summary() {
        val s = json.decodeFromString<DaySummary>(
            """{"date": "2026-12-19", "overdue": 1, "due_soon": 2, "waiting": 3, "yesterday_notes": 0,
               "auto": "- 予定", "plan": ["abc123"], "hold": [], "plan_tasks": [$task],
               "morning_done": true, "night_done": false}""",
        )
        assertEquals(2, s.dueSoon)
        assertEquals(true, s.morningDone)
        assertEquals("abc123", s.planTasks.single().id)
    }

    @Test
    fun cardsWithWaiting() {
        val waiting = task.trim().removeSuffix("}") + """, "wait_days": 4}"""
        val c = json.decodeFromString<CardsResponse>(
            """{"date": "2026-12-19", "kind": "morning", "cards": [{"reason": "overdue", "task": $task}], "waiting": [$waiting]}""",
        )
        assertEquals("overdue", c.cards.single().reason)
        assertEquals(4, c.waiting.single().waitDays)
        assertEquals("田中さん・返事", c.waiting.single().wait?.what)
        assertEquals("返信が来た", c.waiting.single().unwaitCandidate?.reason)
    }

    @Test
    fun taskDetailWithEvents() {
        val t = json.decodeFromString<TaskView>(task.trim().removeSuffix("}") + """, "events": [{"kind": "done", "at": "2026-12-19T10:12:00+09:00"}]}""")
        assertEquals("done", t.events.single().kind)
        assertNull(t.start)
    }

    @Test
    fun projects() {
        val p = json.decodeFromString<ProjectsResponse>(
            """{"groups": [{"group": "仕事", "projects": [{"name": "DS鯖の運営", "group": "仕事", "summary": "", "next": "🆔 abc123",
               "deadline": "", "current": "ここまで", "current_updated": "2026-12-18", "last_moved": null, "open_tasks": 2}]},
               {"group": "その他", "projects": []}]}""",
        )
        assertEquals(2, p.groups.first().projects.single().openTasks)
        val d = json.decodeFromString<ProjectDetail>(
            """{"name": "DS鯖の運営", "group": "仕事", "summary": "", "next": "", "deadline": "", "current": "",
               "current_updated": "", "last_moved": "2026-12-18", "open_tasks": 1,
               "milestones": [{"date": "2026-12-31", "content": "移行", "state": "✅ 2026-12-18", "done": true}],
               "tasks": [$task], "research": [{"name": "2026-12-18_調査", "status": "完了", "updated": "2026-12-18", "summary": "s"}]}""",
        )
        assertEquals(true, d.milestones.single().done)
    }

    @Test
    fun looseTasksGoToTheirGroupBeforeOther() {
        val base = json.decodeFromString<TaskView>(task)
        val tasks = listOf(
            base.copy(id = "t1", project = "DS鯖の運営", group = "仕事"),          // 進行中のプロジェクトの中
            base.copy(id = "t2", project = null, group = "仕事"),                  // プロジェクトなし
            base.copy(id = "t3", project = "終わったもの", group = "趣味"),        // 進行中でないプロジェクト・API の一覧にない group
            base.copy(id = "t4", project = null, group = null),
        )
        val projects = json.decodeFromString<ProjectsResponse>(
            """{"groups": [{"group": "仕事", "projects": [{"name": "DS鯖の運営", "group": "仕事"}]}, {"group": "その他", "projects": []}]}""",
        ).groups.map { it.group to it.projects }
        val g = buildGroups(projects, tasks)
        assertEquals(listOf("仕事", "趣味", OTHER_GROUP), g.map { it.group })
        assertEquals(listOf("t2"), g[0].looseTasks.map { it.id })
        assertEquals(listOf("t3"), g[1].looseTasks.map { it.id })
        assertEquals(listOf("t4"), g[2].looseTasks.map { it.id })
    }
}
