package ch.dri56.vault.ui.chat

import ch.dri56.vault.data.api.ChatEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** チャットの画面に並べる1つ分 */
sealed interface ChatItem {
    val key: String

    /** 本人の発言 */
    data class Mine(override val key: String, val text: String) : ChatItem

    /** Claude の本文 */
    data class Reply(override val key: String, val text: String) : ChatItem

    /** ツールの呼び出し（1行。畳み・差分は 1c で） */
    data class Tool(override val key: String, val name: String, val summary: String) : ChatItem

    /** 区切りの知らせ（フックに止められた・止めた・失敗した） */
    data class Note(override val key: String, val text: String, val warn: Boolean = false) : ChatItem
}

/** Stop フックに止められたときの本体の user 行の書き出し（routine_bot が 2.1.347 で見たもの。Docs には書かれていない） */
private const val STOP_FEEDBACK = "Stop hook feedback:"
private val STOP_LABEL = Regex("""\[([^\]\s]+チェック)\]""")

/** ツールの呼び出しを1行にするとき、入力のうちどれを出すか（前にあるものを優先） */
private val TOOL_KEYS = listOf("file_path", "path", "command", "pattern", "skill", "url", "query", "description", "prompt")

/**
 * 出力の列（API が保存した順）を、画面に並べるものにする（要件 4.17「1b で気をつけること」）。
 * - 出さないもの: system（init・SessionStart フックの hook_*。本文に Vault の状況の全文が入る）、rate_limit_event、
 *   result、ツールの結果、サブエージェントの行（parent_tool_use_id があるもの）
 * - end は、普通に終わった（done）なら出さない
 */
fun chatItems(events: List<ChatEvent>): List<ChatItem> = buildList {
    for (e in events) {
        when (e.kind) {
            "user" -> add(ChatItem.Mine("${e.seq}", e.data.str("text").orEmpty()))
            "claude" -> claudeLine(e.seq, e.data, this)
            "end" -> endNote(e)?.let(::add)
        }
    }
}

private fun claudeLine(seq: Int, line: JsonObject, out: MutableList<ChatItem>) {
    val parent = line["parent_tool_use_id"]
    if (parent != null && parent !is JsonNull) return
    val content = (line["message"] as? JsonObject)?.get("content")
    when (line.str("type")) {
        "assistant" -> (content as? JsonArray)?.forEachIndexed { i, c ->
            val block = c as? JsonObject ?: return@forEachIndexed
            when (block.str("type")) {
                "text" -> block.str("text")?.trim()?.takeIf { it.isNotEmpty() }?.let { out += ChatItem.Reply("$seq-$i", it) }
                "tool_use" -> out += ChatItem.Tool("$seq-$i", block.str("name") ?: "?", toolSummary(block["input"]))
            }
        }
        "user" -> {
            val texts = when (content) {
                is JsonPrimitive -> listOfNotNull(content.contentOrNull)
                is JsonArray -> content.mapNotNull { (it as? JsonObject)?.takeIf { b -> b.str("type") == "text" }?.str("text") }
                else -> emptyList()
            }
            texts.firstOrNull { it.startsWith(STOP_FEEDBACK) }?.let { fb ->
                val labels = STOP_LABEL.findAll(fb).map { it.groupValues[1] }.distinct().joinToString("・").ifEmpty { "理由不明" }
                out += ChatItem.Note("$seq", "↻ フック（$labels）に止められたので、ここから書き直し")
            }
        }
    }
}

internal fun toolSummary(input: JsonElement?): String {
    val obj = input as? JsonObject ?: return ""
    val v = TOOL_KEYS.firstNotNullOfOrNull { obj.str(it)?.takeIf { s -> s.isNotBlank() } } ?: return ""
    val line = v.lineSequence().first().trim()
    return if (line.length > 80 || v.contains('\n')) line.take(80) + "…" else line
}

private fun endNote(e: ChatEvent): ChatItem.Note? {
    val detail = e.data.str("detail")?.let { "（$it）" }.orEmpty()
    return when (e.data.str("status")) {
        "done" -> null
        "stopped" -> ChatItem.Note("${e.seq}", "■ 止めた")
        "interrupted" -> ChatItem.Note("${e.seq}", "⚠ 返事が途中で終わった$detail", warn = true)
        else -> ChatItem.Note("${e.seq}", "⚠ 返事を作れなかった$detail", warn = true)
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

/** 一覧に出す時刻（"2026-12-20T15:03:16+09:00" → "12-20 15:03"） */
fun shortTime(iso: String): String = if (iso.length >= 16) iso.substring(5, 16).replace('T', ' ') else iso
