package ch.dri56.vault

import ch.dri56.vault.data.api.ChatEvent
import ch.dri56.vault.data.api.ChatsResponse
import ch.dri56.vault.ui.chat.ChatItem
import ch.dri56.vault.ui.chat.NoteKind
import ch.dri56.vault.ui.chat.ToolKind
import ch.dri56.vault.ui.chat.chatItems
import ch.dri56.vault.ui.chat.shortTime
import ch.dri56.vault.ui.chat.DiffKind
import ch.dri56.vault.ui.chat.DiffLine
import ch.dri56.vault.ui.chat.lineDiff
import ch.dri56.vault.ui.chat.SentFile
import ch.dri56.vault.ui.chat.chatTime

import ch.dri56.vault.ui.chat.diffCounts
import ch.dri56.vault.ui.chat.diffHead
import ch.dri56.vault.ui.chat.groupTools
import ch.dri56.vault.ui.chat.splitAttachments
import ch.dri56.vault.ui.chat.withAttachments
import ch.dri56.vault.ui.chat.withoutFileLinks
import ch.dri56.vault.ui.share.needsSizeWarning
import ch.dri56.vault.data.api.UploadResult
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** 相談の出力（server の chat_runner が保存する形。obsidian で本物の claude が出した行の並び）を画面の形にできるか */
class ChatTest {
    private val AT = "2026-12-20T15:04:00+09:00"
    private val json = Json { ignoreUnknownKeys = true }

    private fun ev(seq: Int, kind: String, data: String) = ChatEvent(seq, kind, AT, json.parseToJsonElement(data).jsonObject)

    @Test
    fun hidesSystemLinesAndShowsTextToolsAndNotes() {
        val events = listOf(
            ev(1, "user", """{"text": "相談したい"}"""),
            ev(2, "claude", """{"type": "system", "subtype": "hook_response", "output": "Vault の状況の全文", "session_id": "s"}"""),
            ev(3, "claude", """{"type": "system", "subtype": "init", "session_id": "s"}"""),
            ev(4, "claude", """{"type": "assistant", "parent_tool_use_id": null, "message": {"content": [
                {"type": "text", "text": "読みます"},
                {"type": "tool_use", "id": "t1", "name": "Read", "input": {"file_path": "50_運用/タスク.md"}}]}}"""),
            ev(5, "claude", """{"type": "user", "message": {"content": [{"type": "tool_result", "tool_use_id": "t1", "content": "中身"}]}}"""),
            ev(6, "claude", """{"type": "assistant", "parent_tool_use_id": "t9", "message": {"content": [{"type": "text", "text": "サブエージェント"}]}}"""),
            ev(7, "claude", """{"type": "rate_limit_event", "rate_limit_info": {}}"""),
            ev(8, "claude", """{"type": "user", "message": {"content": [{"type": "text", "text": "Stop hook feedback:\n[本文チェック] …\n[推測チェック] …"}]}}"""),
            ev(9, "claude", """{"type": "assistant", "message": {"content": [{"type": "text", "text": "  書き直した答え  "}]}}"""),
            ev(10, "claude", """{"type": "result", "subtype": "success", "is_error": false, "result": "書き直した答え"}"""),
            ev(11, "end", """{"status": "done", "detail": null}"""),
            ev(12, "user", """{"text": "続き"}"""),
            ev(13, "end", """{"status": "error", "detail": "exit 1"}"""),
        )
        assertEquals(
            listOf(
                ChatItem.Mine("1", "相談したい", at = AT),
                ChatItem.Reply("4-0", "読みます"),
                ChatItem.Tool("4-1", "Read", ToolKind.Read, "タスク.md を読んだ", detail = "50_運用/タスク.md", result = "中身"),
                ChatItem.Note("8", "フック（本文チェック・推測チェック）で中断されたため、ここから書き直します", NoteKind.Retry),
                ChatItem.Reply("9-0", "書き直した答え", at = AT),
                ChatItem.Mine("12", "続き", at = AT),
                ChatItem.Note("13", "回答を生成できませんでした（exit 1）", NoteKind.Warning),
            ),
            chatItems(events),
        )
    }

    @Test
    fun showsWhatWasSaidInTheClaudeApp() {
        val events = listOf(
            ev(1, "remote", """{"state": "start", "url": "https://claude.ai/code/session_x"}"""),
            ev(2, "user", """{"text": "外から", "via": "claude_app", "images": 2}"""),
            ev(3, "claude", """{"type": "assistant", "parent_tool_use_id": null, "message": {"role": "assistant", "content": [{"type": "text", "text": "答え"}]}}"""),
            ev(4, "remote", """{"state": "end", "reason": "アプリに戻した", "synced": true}"""),
            ev(5, "remote", """{"state": "end", "reason": "アプリに戻した"}"""),
        )
        assertEquals(
            listOf(
                ChatItem.Note("1", "ここから Claude アプリで継続しました", NoteKind.ToClaude),
                ChatItem.Mine("2", "外から", listOf(SentFile("画像"), SentFile("画像")), AT, viaClaude = true),
                ChatItem.Reply("3-0", "答え", at = AT),
                ChatItem.Note("4", "アプリに戻りました（アプリに戻した）", NoteKind.FromClaude),
                ChatItem.Note("5", "アプリに戻りました（アプリに戻した）。Claude アプリでのやり取りはここに表示されませんが、Claude は記憶しています", NoteKind.FromClaude),
            ),
            chatItems(events),
        )
    }

    @Test
    fun readsChatList() {
        val r = json.decodeFromString<ChatsResponse>(
            """{"chats": [{"id": "3efa3c0a", "title": "近い期限", "task_id": "near01", "project": "テスト計画",
                "session_id": "8c6972b3", "status": "done", "created_at": "2026-12-20T15:04:00+09:00",
                "updated_at": "2026-12-20T15:05:12+09:00", "running": false}]}""",
        )
        assertEquals("near01", r.chats.single().taskId)
        assertEquals("12-20 15:05", shortTime(r.chats.single().updatedAt))
    }

    @Test
    fun editShowsDiffAndRunningToolHasNoResult() {
        val items = chatItems(listOf(
            ev(1, "claude", """{"type": "assistant", "message": {"content": [
                {"type": "tool_use", "id": "e1", "name": "Edit", "input": {"file_path": "/opt/vault/50_運用/タスク.md",
                 "old_string": "a\nb\nc", "new_string": "a\nB\nc"}},
                {"type": "tool_use", "id": "b1", "name": "Bash", "input": {"command": "python x.py\n--y", "description": "台帳を読む"}}]}}"""),
            ev(2, "claude", """{"type": "user", "message": {"content": [{"type": "tool_result", "tool_use_id": "e1", "content": [{"type": "text", "text": "updated"}]}]}}"""),
        ))
        val edit = items[0] as ChatItem.Tool
        assertEquals("タスク.md を書き換えた", edit.label)
        assertEquals("updated", edit.result)
        assertEquals(
            listOf(DiffLine(DiffKind.Same, "a"), DiffLine(DiffKind.Removed, "b"), DiffLine(DiffKind.Added, "B"), DiffLine(DiffKind.Same, "c")),
            edit.diff,
        )
        val bash = items[1] as ChatItem.Tool
        assertEquals("台帳を読む…", bash.label)   // 結果がまだない
        assertNull(bash.result)
        assertNull(bash.diff)
        assertEquals("python x.py\n--y", bash.detail)
    }

    @Test
    fun diffFoldsFarUnchangedLines() {
        val old = (1..10).joinToString("\n") { "l$it" }
        val new = old.replace("l5", "L5")
        val d = lineDiff(old, new)
        assertEquals(DiffKind.Gap, d.first().kind)              // l1〜l2 は畳む
        assertEquals("l3", d[1].text)
        assertTrue(d.count { it.kind == DiffKind.Gap } == 2)    // 後ろの l8〜l10 も畳む
        assertEquals(listOf(DiffKind.Added, DiffKind.Added), lineDiff("", "x\ny").map { it.kind })   // Write は全部足した行
    }

    @Test
    fun attachmentsAreWrittenAsPaths() {
        val a = UploadResult("/home/akihiro/.local/state/vault-api/uploads/2026-12-20/ab12cd34/写真.png", "写真.png", 10)
        assertEquals("これ見て", withAttachments("これ見て", emptyList()))
        assertEquals("これ見て\n\n📎 添付（Read で読める）:\n- ${a.path}", withAttachments("これ見て", listOf(a)))
        assertTrue(withAttachments("", listOf(a)).startsWith("添付を見てほしい。"))
    }

    @Test
    fun sentAttachmentsShowNamesNotPaths() {
        val a = UploadResult("/home/akihiro/.local/state/vault-api/uploads/2026-12-20/ab12cd34/写真.png", "写真.png", 10)
        val b = UploadResult("/home/akihiro/.local/state/vault-api/uploads/2026-12-20/ef56ab78/資料 1.pdf", "資料 1.pdf", 10)
        assertEquals("これ見て" to listOf(a.path, b.path), splitAttachments(withAttachments("これ見て", listOf(a, b))))
        assertEquals("" to listOf(a.path), splitAttachments(withAttachments("", listOf(a))))
        // 本人が似た文を書いただけなら、そのまま出す
        val typed = "手順\n\n📎 添付（Read で読める）:\n- なし"
        assertEquals(typed to emptyList(), splitAttachments(typed))
        val mine = chatItems(listOf(ChatEvent(1, "user", "2026-12-20T15:04:00+09:00", JsonObject(mapOf("text" to JsonPrimitive(withAttachments("これ見て", listOf(a, b)))))))).single()
        assertEquals(ChatItem.Mine("1", "これ見て", listOf(SentFile("写真.png", "2026-12-20/ab12cd34"), SentFile("資料 1.pdf")), AT), mine)
    }

    @Test
    fun groupsConsecutiveToolsButKeepsEdits() {
        fun tool(k: String, result: String? = "ok", failed: Boolean = false, diff: List<DiffLine>? = null) = ChatItem.Tool(k, "Read", ToolKind.Read, "$k を読んだ", result = result, failed = failed, diff = diff)
        val edit = tool("e", diff = listOf(DiffLine(DiffKind.Added, "x")))
        val reply = ChatItem.Reply("r", "答え")
        val items = groupTools(listOf(tool("a"), tool("b", failed = true), edit, tool("c"), reply, tool("d"), tool("f", result = null)))
        assertEquals(listOf("a", "e", "c", "r", "d"), items.map { it.key })
        assertEquals("2件の作業（1件失敗）", (items[0] as ChatItem.Tools).label)
        assertEquals(edit, items[1])
        assertTrue(items[2] is ChatItem.Tool)   // 1件だけならまとめない
        assertEquals("2件の作業  f を読んだ", (items[4] as ChatItem.Tools).label)   // 動いている間は今の作業
    }

    @Test
    fun onlyFinishedRepliesGetTime() {
        fun text(seq: Int, at: String) = ev(seq, "claude", """{"type": "assistant", "message": {"content": [{"type": "text", "text": "t$seq"}]}}""").copy(at = at)
        val running = listOf(ev(1, "user", """{"text": "q"}"""), text(2, "2026-12-20T15:05:00+09:00"), text(3, "2026-12-20T15:06:00+09:00"))
        fun times(events: List<ChatEvent>) = chatItems(events).filterIsInstance<ChatItem.Reply>().map { it.at }
        assertEquals(listOf<String?>(null, null), times(running))   // 作っている途中
        // 終わったら最後の本文だけ。時刻は終わりの印ではなく、その本文のもの
        assertEquals(listOf(null, "2026-12-20T15:06:00+09:00"), times(running + ev(4, "end", """{"status": "done"}""")))
        // 本文のないまま失敗した2つ目の返事が、前の返事を書き換えない
        val more = running + ev(4, "end", """{"status": "done"}""") + ev(5, "user", """{"text": "q2"}""") + ev(6, "end", """{"status": "error"}""")
        assertEquals(listOf(null, "2026-12-20T15:06:00+09:00"), times(more))
        assertEquals("15:06", chatTime("2026-12-20T15:06:00+09:00", "2026-12-20"))
        assertEquals("12-20 15:06", chatTime("2026-12-20T15:06:00+09:00", "2026-12-21"))
    }

    @Test
    fun longDiffShowsHeadOnly() {
        fun lines(n: Int) = List(n) { DiffLine(DiffKind.Added, "l$it") }
        assertEquals(12, diffHead(lines(12)).size)
        assertEquals(10, diffHead(lines(13)).size)
        assertEquals(2 to 1, diffCounts(lineDiff("a\nb", "a\nB\nc")))
    }

    @Test
    fun bigNonPdfNeedsConfirmation() {
        val mb = 1024 * 1024
        assertTrue(needsSizeWarning("写真.jpg", "image/jpeg", 6 * mb))
        assertTrue(!needsSizeWarning("写真.jpg", "image/jpeg", 4 * mb))
        assertTrue(!needsSizeWarning("論文.pdf", "application/octet-stream", 30 * mb))   // PDF は Sync に乗らない
        assertTrue(!needsSizeWarning("論文", "application/pdf", 30 * mb))
    }

    /** Gemini の書き込みには書いた中身がない（要件 4.60）。空の差分を開いて見せない */
    @Test
    fun writeWithoutContentHasNoDiff() {
        fun line(name: String) = """{"type":"assistant","parent_tool_use_id":null,"message":{"role":"assistant","content":[{"type":"tool_use","id":"agy-1-2","name":"$name","input":{"file_path":"/opt/vault/a.md"}}]}}"""
        for ((name, label) in listOf("Write" to "a.md を書いた…", "Edit" to "a.md を書き換えた…")) {
            val tool = chatItems(listOf(ChatEvent(1, "claude", "", Json.parseToJsonElement(line(name)).jsonObject))).single() as ChatItem.Tool
            assertEquals(label, tool.label)
            assertNull(tool.diff)
        }
    }

    @Test
    fun fileLinksBecomePlainText() {
        assertEquals("見本B.md と [公式](https://a.b/c)", withoutFileLinks("[見本B.md](file:///opt/vault/10_メモ/見本B.md#L3) と [公式](https://a.b/c)"))
    }
}
