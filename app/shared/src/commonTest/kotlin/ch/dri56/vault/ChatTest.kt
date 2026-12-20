package ch.dri56.vault

import ch.dri56.vault.data.api.ChatEvent
import ch.dri56.vault.data.api.ChatsResponse
import ch.dri56.vault.ui.chat.ChatItem
import ch.dri56.vault.ui.chat.chatItems
import ch.dri56.vault.ui.chat.shortTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** 相談の出力（server の chat_runner が保存する形。obsidian で本物の claude が出した行の並び）を画面の形にできるか */
class ChatTest {
    private val json = Json { ignoreUnknownKeys = true }

    private fun ev(seq: Int, kind: String, data: String) = ChatEvent(seq, kind, "2026-12-20T15:04:00+09:00", json.parseToJsonElement(data).jsonObject)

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
                ChatItem.Mine("1", "相談したい"),
                ChatItem.Reply("4-0", "読みます"),
                ChatItem.Tool("4-1", "Read", "50_運用/タスク.md"),
                ChatItem.Note("8", "↻ フック（本文チェック・推測チェック）に止められたので、ここから書き直し"),
                ChatItem.Reply("9-0", "書き直した答え"),
                ChatItem.Mine("12", "続き"),
                ChatItem.Note("13", "⚠ 返事を作れなかった（exit 1）", warn = true),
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
}
