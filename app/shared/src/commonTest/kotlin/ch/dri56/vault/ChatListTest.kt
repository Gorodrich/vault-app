package ch.dri56.vault

import ch.dri56.vault.data.api.ChatView
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.ui.chat.ChatFilter
import ch.dri56.vault.ui.chat.PROMPTS
import ch.dri56.vault.ui.chat.chatProjects
import ch.dri56.vault.ui.chat.chatSections
import ch.dri56.vault.ui.chat.displayPath
import ch.dri56.vault.ui.chat.filterChats
import ch.dri56.vault.ui.chat.previewLine
import ch.dri56.vault.ui.chat.tasksWithoutChat
import ch.dri56.vault.ui.chat.withPrompt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.LocalDate

/** 相談の一覧の分け方・絞り込みと、新しい相談の例 */
class ChatListTest {
    private val today = LocalDate(2026, 12, 22)

    private fun chat(id: String, at: String, title: String = id, task: String? = null, project: String? = null) =
        ChatView(id, title, taskId = task, project = project, status = "done", createdAt = at, updatedAt = at)

    @Test
    fun sectionsFollowTheActivityDay() {
        val s = chatSections(
            listOf(
                chat("a", "2026-12-23T00:30:00+09:00"),   // 寝る前なら、まだ22日
                chat("b", "2026-12-22T09:21:00+09:00"),
                chat("c", "2026-12-22T03:59:00+09:00"),
                chat("d", "2026-12-20T22:03:00+09:00"),
                chat("e", "2026-12-15T12:00:00+09:00"),
                chat("f", "2026-12-14T12:00:00+09:00"),
                chat("g", "2026-11-30T12:00:00+09:00"),
                chat("h", "2025-12-30T12:00:00+09:00"),
                chat("i", "?"),
            ),
            today,
        )
        assertEquals(listOf("今日", "昨日", "7日以内", "12月", "11月", "2025年12月", "日付なし"), s.map { it.title })
        assertEquals(listOf("00:30", "09:21"), s[0].lines.map { it.time })
        assertEquals("03:59", s[1].lines.single().time)
        assertEquals(listOf("12/20", "12/15"), s[2].lines.map { it.time })
        assertEquals("2025/12/30", s[5].lines.single().time)
        // 4時を過ぎても、まだ今日が切り替わっていなければ「今日」に入れる
        assertEquals("今日", chatSections(listOf(chat("a", "2026-12-23T05:00:00+09:00")), today).single().title)
    }

    @Test
    fun filterAndSearch() {
        val chats = listOf(
            chat("a", "", "過去問を解く", task = "quiz03", project = "データベース試験"),
            chat("b", "", "手みやげ SQL"),
            chat("c", "", "ノートの形", project = "データベース試験"),
        )
        fun ids(f: ChatFilter, q: String = "") = filterChats(chats, f, q).map { it.id }
        assertEquals(listOf("a", "b", "c"), ids(ChatFilter.All))
        assertEquals(listOf("a"), ids(ChatFilter.Tasks))
        assertEquals(listOf("a", "c"), ids(ChatFilter.Project("データベース試験")))
        assertEquals(listOf("b"), ids(ChatFilter.All, "sql"))
        assertEquals(listOf("c"), ids(ChatFilter.All, "試験　ノート"))
        assertEquals(emptyList(), ids(ChatFilter.Tasks, "手みやげ"))
        assertEquals(listOf("データベース試験"), chatProjects(chats))
    }

    @Test
    fun planWithoutTalkedTasks() {
        val plan = listOf(TaskView("quiz03", "open", "過去問"), TaskView("trin01", "open", "指定席"))
        assertEquals(listOf("trin01"), tasksWithoutChat(plan, listOf(chat("a", "", task = "quiz03"))).map { it.id })
    }

    @Test
    fun promptKeepsWhatTheUserWrote() {
        assertEquals(PROMPTS[0].text, withPrompt(" ", PROMPTS[0]))
        assertEquals(PROMPTS[1].text, withPrompt(PROMPTS[0].text, PROMPTS[1]))
        assertEquals("書きかけ\n" + PROMPTS[0].text, withPrompt("書きかけ\n", PROMPTS[0]))
    }

    @Test
    fun vaultPathIsShort() {
        assertEquals("運用 / プロジェクト / 試験.md", displayPath("/opt/vault/50_運用/プロジェクト/試験.md"))
        assertEquals("調査 / 2026 / 2026-12-19_弱点.md", displayPath("/opt/vault/30_調査/2026/2026-12-19_弱点.md"))
        assertEquals("/home/a/uploads/b.png", displayPath("/home/a/uploads/b.png"))
    }

    @Test
    fun previewIsHiddenWhenItRepeatsTheTitle() {
        fun line(title: String, role: String?, preview: String?) =
            previewLine(ChatView(id = "x", title = title, status = "done", createdAt = "2026-12-23T09:00:00+09:00", updatedAt = "2026-12-23T09:00:00+09:00", lastRole = role, lastPreview = preview))
        assertEquals(null, line("レシートをメモにして", "user", "レシートをメモにして"))
        assertEquals(null, line("長い題の…", "user", "長い題の続きの文"))   // 題は途中で切れている
        assertEquals("自分: 金額も足して", line("レシートをメモにして", "user", "金額も足して"))
        assertEquals("レシートをメモにしてと言われました", line("レシートをメモにして", "assistant", "レシートをメモにしてと言われました"))
        assertEquals(null, line("古いサーバー", null, null))
    }
}
