package ch.dri56.vault.ui.chat

import ch.dri56.vault.data.api.ChatEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** ツールの種類（行の左のアイコンを決める） */
enum class ToolKind { Read, Edit, Search, Command, Skill, Agent, Web, Todo, Other }

/** 区切りの知らせの種類（左のアイコンを決める） */
enum class NoteKind { Retry, Stopped, Warning, ToClaude, FromClaude }

/** 送った添付。[thumbRef] は、画像なら小さな絵をもらうときの「日付/置き場」 */
data class SentFile(val name: String, val thumbRef: String? = null)

private val UPLOAD_REF = Regex("""[/\\]uploads[/\\](\d{4}-\d{2}-\d{2})[/\\]([0-9a-f]{8})[/\\]""")

/** 常時稼働機のパス（…/uploads/2026-12-22/ab12cd34/写真.png）から、名前と小さな絵の場所を取り出す */
internal fun sentFile(path: String): SentFile {
    val name = fileName(path)
    val ref = if (isImageName(name)) UPLOAD_REF.find(path)?.let { "${it.groupValues[1]}/${it.groupValues[2]}" } else null
    return SentFile(name, ref)
}

/** チャットの画面に並べる1つ分 */
sealed interface ChatItem {
    val key: String

    /** 本人の発言。files は添付（文だけなら空。添付だけなら text が空）。viaClaude は Claude アプリから送ったもの */
    data class Mine(
        override val key: String,
        val text: String,
        val files: List<SentFile> = emptyList(),
        val at: String? = null,
        val viaClaude: Boolean = false,
    ) : ChatItem

    /** 相手（Claude・Gemini）の本文。at は返事の最後の本文にだけ入る（下に時刻とコピーを出す。途中の本文は null） */
    data class Reply(override val key: String, val text: String, val at: String? = null) : ChatItem

    /**
     * ツールの呼び出し。label は畳んだときの1行（例「タスク.md を読んだ」）、detail は開いたときの入力、
     * result はツールの結果（まだ無ければ null）。diff は Edit・Write の差分（あれば最初から開いて見せる。2節）
     */
    data class Tool(
        override val key: String,
        val name: String,
        val kind: ToolKind,
        val label: String,
        val detail: String = "",
        val result: String? = null,
        val failed: Boolean = false,
        val diff: List<DiffLine>? = null,
    ) : ChatItem

    /** 続いたツールの呼び出しを1行にまとめたもの（groupTools が作る。2件以上） */
    data class Tools(override val key: String, val tools: List<Tool>) : ChatItem {
        /** 動いている間は今の作業、終わったら件数（失敗があればその数も） */
        val label: String get() {
            val failed = tools.count { it.failed }
            return "${tools.size}件の作業" + when {
                tools.last().result == null -> "  ${tools.last().label}"
                failed > 0 -> "（${failed}件失敗）"
                else -> ""
            }
        }
    }

    /** 区切りの知らせ（フックに止められた・止めた・失敗した） */
    data class Note(override val key: String, val text: String, val kind: NoteKind) : ChatItem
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
fun chatItems(events: List<ChatEvent>): List<ChatItem> {
    val results = toolResults(events)
    return buildList {
        var replyAt = ""   // 最後に本文が増えた時刻
        for (e in events) {
            // 返事の区切り: 最後の本文に時刻を付ける
            if (e.kind != "claude") closeReply(replyAt)
            val before = size
            when (e.kind) {
                "user" -> add(if (e.data.str("via") == "claude_app") claudeAppItem(e) else mineItem("${e.seq}", e.data.str("text").orEmpty(), e.at))
                "claude" -> claudeLine(e.seq, e.data, results, this)
                "end" -> endNote(e)?.let(::add)
                "remote" -> add(remoteNote(e))
            }
            if (subList(before, size).any { it is ChatItem.Reply }) replyAt = e.at
        }
    }
}

/** 終わった返事の最後の本文に時刻を付ける（本人の発言まで戻って本文がなければ、何もしない） */
private fun MutableList<ChatItem>.closeReply(at: String) {
    val i = indexOfLast { it is ChatItem.Reply || it is ChatItem.Mine }
    val reply = getOrNull(i) as? ChatItem.Reply ?: return
    if (reply.at == null) this[i] = reply.copy(at = at)
}

/** 本人の発言（送ったままの文。添付のパスは名前にする） */
internal fun mineItem(key: String, sent: String, at: String? = null): ChatItem.Mine {
    val (text, paths) = splitAttachments(sent)
    return ChatItem.Mine(key, text, paths.map(::sentFile), at)
}

/** Claude アプリから送った画像の札（名前は分からない） */
internal const val IMAGE_LABEL = "画像"

/** Claude アプリから送った発言。画像は、あったことだけを出す（API は数だけを持つ） */
private fun claudeAppItem(e: ChatEvent): ChatItem.Mine {
    val images = (e.data["images"] as? JsonPrimitive)?.intOrNull ?: 0
    return ChatItem.Mine("${e.seq}", e.data.str("text").orEmpty(), List(images) { SentFile(IMAGE_LABEL) }, e.at, viaClaude = true)
}

/**
 * 続いたツールの呼び出しを1つにまとめる（本文が作業の行に埋もれないように）。
 * 書き換え（差分のあるもの）は何を変えたかを見せたいので、まとめずに残す。1件だけのものもそのまま。
 * まとめの key は最初の1件のものにして、作業が増えても同じ行として扱う
 */
fun groupTools(items: List<ChatItem>): List<ChatItem> = buildList {
    val run = mutableListOf<ChatItem.Tool>()
    fun flush() {
        if (run.size == 1) add(run.single()) else if (run.size > 1) add(ChatItem.Tools(run.first().key, run.toList()))
        run.clear()
    }
    for (item in items) {
        if (item is ChatItem.Tool && item.diff == null) run += item else { flush(); add(item) }
    }
    flush()
}

/** Claude アプリで続けた印。向こうで話した分は、この2つの印の間に並ぶ。synced がないもの（2026-12-28 より前）は、話した分を持っていない */
private fun remoteNote(e: ChatEvent): ChatItem.Note =
    if (e.data.str("state") == "start") ChatItem.Note("${e.seq}", "ここから Claude アプリで継続しました", NoteKind.ToClaude)
    else {
        val synced = (e.data["synced"] as? JsonPrimitive)?.booleanOrNull == true
        val missing = if (synced) "" else "。Claude アプリでのやり取りはここに表示されませんが、Claude は記憶しています"
        ChatItem.Note("${e.seq}", "アプリに戻りました（${e.data.str("reason") ?: "終えた"}）$missing", NoteKind.FromClaude)
    }

private fun isMain(line: JsonObject): Boolean = line["parent_tool_use_id"].let { it == null || it is JsonNull }

/** tool_use_id → (結果の文, 失敗したか)。本体の user 行の tool_result から */
private fun toolResults(events: List<ChatEvent>): Map<String, Pair<String, Boolean>> = buildMap {
    for (e in events) {
        if (e.kind != "claude" || e.data.str("type") != "user" || !isMain(e.data)) continue
        val content = (e.data["message"] as? JsonObject)?.get("content") as? JsonArray ?: continue
        for (c in content) {
            val b = c as? JsonObject ?: continue
            if (b.str("type") != "tool_result") continue
            val id = b.str("tool_use_id") ?: continue
            val text = when (val body = b["content"]) {
                is JsonPrimitive -> body.contentOrNull.orEmpty()
                is JsonArray -> body.mapNotNull { (it as? JsonObject)?.str("text") }.joinToString("\n")
                else -> ""
            }
            put(id, text to ((b["is_error"] as? JsonPrimitive)?.contentOrNull == "true"))
        }
    }
}

private fun claudeLine(seq: Int, line: JsonObject, results: Map<String, Pair<String, Boolean>>, out: MutableList<ChatItem>) {
    if (!isMain(line)) return
    val content = (line["message"] as? JsonObject)?.get("content")
    when (line.str("type")) {
        "assistant" -> (content as? JsonArray)?.forEachIndexed { i, c ->
            val block = c as? JsonObject ?: return@forEachIndexed
            when (block.str("type")) {
                "text" -> block.str("text")?.trim()?.takeIf { it.isNotEmpty() }?.let { out += ChatItem.Reply("$seq-$i", withoutFileLinks(it)) }
                "tool_use" -> {
                    val r = block.str("id")?.let { results[it] }
                    out += toolItem("$seq-$i", block.str("name") ?: "?", block["input"] as? JsonObject ?: JsonObject(emptyMap()), r)
                }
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
                out += ChatItem.Note("$seq", "フック（$labels）で中断されたため、ここから書き直します", NoteKind.Retry)
            }
        }
    }
}

private val FILE_LINK = Regex("""\[([^\]\n]+)\]\(<?file://[^)\n]*\)""")

/** 常時稼働機のファイルへのリンク（Gemini がよく書く）は端末では開けないので、文字だけにする */
internal fun withoutFileLinks(text: String): String = FILE_LINK.replace(text) { it.groupValues[1] }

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
        "stopped" -> ChatItem.Note("${e.seq}", "停止しました", NoteKind.Stopped)
        "interrupted" -> ChatItem.Note("${e.seq}", "回答が途中で終了しました$detail", NoteKind.Warning)
        else -> ChatItem.Note("${e.seq}", "回答を生成できませんでした$detail", NoteKind.Warning)
    }
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

/** 日付つきの時刻（"2026-12-20T15:03:16+09:00" → "12/20 15:03"） */
fun shortTime(iso: String): String = if (iso.length >= 16) iso.substring(5, 16).replace('-', '/').replace('T', ' ') else iso

/** 会話の中の時刻: 今日なら「15:03」、ほかの日は「12/20 15:03」。today は日本時間の今日（YYYY-MM-DD） */
fun chatTime(iso: String, today: String): String = if (iso.length >= 16 && iso.startsWith(today)) iso.substring(11, 16) else shortTime(iso)

// ---------- ツールの呼び出し（要件 2節の相談タブ「ツールの呼び出し」） ----------

private fun JsonObject.text(key: String): String = str(key).orEmpty()

private fun fileName(path: String): String = path.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifEmpty { path }

private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp", "gif", "heic", "bmp")

/** 名前から画像か（添付の札のアイコンを決める） */
internal fun isImageName(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in IMAGE_EXT

private fun oneLine(s: String, max: Int = 60): String {
    val line = s.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    return if (line.length > max || s.trim().contains('\n')) line.take(max) + "…" else line
}

internal fun toolItem(key: String, name: String, input: JsonObject, result: Pair<String, Boolean>?): ChatItem.Tool {
    val file = input.str("file_path") ?: input.str("notebook_path") ?: input.str("path")
    val kind = when (name) {
        "Read" -> ToolKind.Read
        "Write", "Edit", "MultiEdit", "NotebookEdit" -> ToolKind.Edit
        "Grep", "Glob" -> ToolKind.Search
        "Bash" -> ToolKind.Command
        "Skill" -> ToolKind.Skill
        "Task", "Agent" -> ToolKind.Agent
        "WebFetch", "WebSearch" -> ToolKind.Web
        "TodoWrite" -> ToolKind.Todo
        else -> ToolKind.Other
    }
    val label = when (name) {
        "Read" -> "${fileName(file.orEmpty())} を読んだ"
        "Write" -> "${fileName(file.orEmpty())} を書いた"
        "Edit", "MultiEdit", "NotebookEdit" -> "${fileName(file.orEmpty())} を書き換えた"
        "Grep" -> "「${oneLine(input.text("pattern"), 40)}」を探した"
        "Glob" -> "${oneLine(input.text("pattern"), 40)} のファイルを探した"
        "Bash" -> "${oneLine(input.str("description") ?: input.text("command"))}"
        "Skill" -> "スキル ${input.text("skill")} を使った"
        "Task", "Agent" -> "サブエージェント: ${oneLine(input.str("description") ?: input.text("prompt"))}"
        "WebFetch" -> "${oneLine(input.text("url"))} を読んだ"
        "WebSearch" -> "「${oneLine(input.text("query"), 40)}」を調べた"
        "TodoWrite" -> "やることの一覧を書き直した"
        else -> name + toolSummary(input).let { if (it.isEmpty()) "" else "  $it" }
    }.let { if (result == null) "$it…" else if (result.second) "$it（失敗）" else it }
    val detail = when (name) {
        "Bash" -> input.text("command")
        "Read", "Write", "Edit", "MultiEdit", "NotebookEdit" -> displayPath(file.orEmpty())
        else -> input.entries.joinToString("\n") { (k, v) -> "$k: ${(v as? JsonPrimitive)?.contentOrNull ?: v.toString()}" }
    }
    val diff = when (name) {
        "Edit" -> if ("old_string" in input || "new_string" in input) lineDiff(input.text("old_string"), input.text("new_string")) else null
        "MultiEdit" -> (input["edits"] as? JsonArray).orEmpty().flatMapIndexed { i, e ->
            val o = e as? JsonObject ?: return@flatMapIndexed emptyList()
            (if (i > 0) listOf(DiffLine(DiffKind.Gap, "⋯")) else emptyList()) + lineDiff(o.text("old_string"), o.text("new_string"))
        }
        // Gemini の書き込みには、書いた中身も置き換えた文も入っていない
        "Write" -> input.str("content")?.let { lineDiff("", it) }
        else -> null
    }
    return ChatItem.Tool(key, name, kind, label, detail, result?.first, result?.second == true, diff)
}

// ---------- 差分（行ごと） ----------

enum class DiffKind { Same, Removed, Added, Gap }

data class DiffLine(val kind: DiffKind, val text: String)

/** 変わらない行をこれだけ前後に残し、それより離れた変わらない行は「⋯」にまとめる */
private const val DIFF_CONTEXT = 2
/** これより行の多い差分は、最長共通部分列を取らずに「消した行 → 足した行」で出す（計算が重くならないように） */
private const val DIFF_MAX_LINES = 600

/** 足した行と消した行の数（「+12 -4」） */
fun diffCounts(diff: List<DiffLine>): Pair<Int, Int> = diff.count { it.kind == DiffKind.Added } to diff.count { it.kind == DiffKind.Removed }

/** 差分を最初に見せる行数。残りは「残り N 行を開く」で開く */
const val DIFF_SHOWN = 10

/** 最初に見せる差分。残りが少し（2行まで）なら、開く行を出すより全部見せる */
fun diffHead(diff: List<DiffLine>): List<DiffLine> = if (diff.size <= DIFF_SHOWN + 2) diff else diff.take(DIFF_SHOWN)

/** 行ごとの差分（最長共通部分列）。Edit の old_string → new_string、Write は "" → 内容 */
fun lineDiff(old: String, new: String): List<DiffLine> {
    val a = if (old.isEmpty()) emptyList() else old.split('\n')
    val b = if (new.isEmpty()) emptyList() else new.split('\n')
    val raw = if (a.size > DIFF_MAX_LINES || b.size > DIFF_MAX_LINES) {
        a.map { DiffLine(DiffKind.Removed, it) } + b.map { DiffLine(DiffKind.Added, it) }
    } else {
        // lcs[i][j] = a[i..] と b[j..] の最長共通部分列の長さ
        val lcs = Array(a.size + 1) { IntArray(b.size + 1) }
        for (i in a.indices.reversed()) for (j in b.indices.reversed()) {
            lcs[i][j] = if (a[i] == b[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        }
        buildList {
            var i = 0
            var j = 0
            while (i < a.size || j < b.size) {
                when {
                    i < a.size && j < b.size && a[i] == b[j] -> { add(DiffLine(DiffKind.Same, a[i])); i++; j++ }
                    // 消した行を足した行より先に出す
                    i < a.size && (j == b.size || lcs[i + 1][j] >= lcs[i][j + 1]) -> { add(DiffLine(DiffKind.Removed, a[i])); i++ }
                    else -> { add(DiffLine(DiffKind.Added, b[j])); j++ }
                }
            }
        }
    }
    // 変わった行から離れた変わらない行を畳む
    val near = BooleanArray(raw.size)
    raw.forEachIndexed { k, l ->
        if (l.kind != DiffKind.Same) for (d in -DIFF_CONTEXT..DIFF_CONTEXT) (k + d).takeIf { it in raw.indices }?.let { near[it] = true }
    }
    return buildList {
        var gap = false
        raw.forEachIndexed { k, l ->
            if (l.kind != DiffKind.Same || near[k]) { add(l); gap = false } else if (!gap) { add(DiffLine(DiffKind.Gap, "⋯")); gap = true }
        }
    }
}
