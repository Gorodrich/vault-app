package ch.dri56.vault.ui.task

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle

/**
 * 台帳の注記。task_cards.py が付ける （本人・済 2026-12-22: 理由）・（本人・候補却下 2026-12-22〈根拠: …〉）と、
 * 印や自動の完了を残した （待ち 2026-12-22: …）・（自動完了 2026-12-22: …）の形。
 * 済・承認・やめる には時刻が付くことがある（（本人・済 2026-12-22 02:52: 理由）。日付は活動日、時刻は時計のまま）
 */
internal data class LedgerNote(val label: String, val date: String, val reason: String, val time: String? = null)

/**
 * 台帳の行の本文を、読む形に分けたもの。題（API の title）にすでに出ている文は繰り返さない。
 * [lead] は手順の前の補足（かっこの補足が並ぶだけなら、1つずつに分ける）、[steps] は ① ② ③ の手順、[notes] は操作の注記
 */
internal data class TaskMemo(val lead: List<String>, val steps: List<String>, val notes: List<LedgerNote>)

private val NOTE = Regex(
    """\s*（(?:本人・([^（）:\s]+)|(待ち|待ち解除候補|完了候補|自動完了)) (\d{4}-\d{2}-\d{2})(?: (\d{2}:\d{2})(?=[:）]))?(?:: )?((?:[^（）]|（[^（）]*）)*)）""",
)
private const val CIRCLED = "①②③④⑤⑥⑦⑧⑨⑩⑪⑫⑬⑭⑮⑯⑰⑱⑲⑳"
/** 丸数字の直後にこれが来たら、手順の頭ではなく「①〜④」「①②が入ったら」のような参照 */
private const val REFERENCE_NEXT = "$CIRCLED〜～~、・と-"

/** [links] は別の欄（関連するノート）に出すノートの名前。補足の終わりに並べただけのものは、補足から省く */
internal fun taskMemo(body: String, title: String, links: List<String> = emptyList()): TaskMemo {
    val notes = NOTE.findAll(body).map { m ->
        val (byUser, mark, date, time, reason) = m.destructured
        LedgerNote(byUser.ifEmpty { mark }, date, reason.trim(), time.ifEmpty { null })
    }.toList()
    val text = NOTE.replace(body, "").trim()

    // ①から順に続く丸数字だけを手順の頭とみなす。1つしかなければ手順にしない
    val heads = mutableListOf<Int>()
    text.forEachIndexed { i, c ->
        if (c == CIRCLED.getOrNull(heads.size) && text.getOrNull(i + 1)?.let { it in REFERENCE_NEXT } != true) heads += i
    }
    if (heads.size < 2) heads.clear()

    val before = if (heads.isEmpty()) text else text.substring(0, heads.first())
    // 題が文の頭と同じなら除く。違う（途中のかっこを除いた題・長くて切った題）なら、抜けないように全文を出す
    val rest = before.removePrefix(title).trim { it in "：:、。 \n" }
    // 手順は行の終わりまで。その下の行は手順ではない補足なので、補足のほうに出す
    val parts = heads.mapIndexed { n, at -> text.substring(at + 1, heads.getOrNull(n + 1) ?: text.length).trim().lines() }
    val steps = parts.map { it.first().trim() }
    // 台帳の字下げの行（構築方針 決定事項46）は改行でつながって来るので、1行ずつに分ける
    val lead = (rest.lines() + parts.flatMap { it.drop(1) }).map { it.trim() }.filter { it.isNotEmpty() }.flatMap(::splitParens)
        .map { dropLinks(it, links) }.filter { it.isNotEmpty() }
    return TaskMemo(lead, steps, notes)
}

/** 「文。ノート名、ノート名」の終わりのノート名を省く。「〜は ノート名」のように文の中で使っているものは残す */
private fun dropLinks(text: String, links: List<String>): String {
    var s = text
    while (true) {
        val link = links.filter { it.isNotEmpty() && s.endsWith(it) }.maxByOrNull { it.length } ?: return text
        s = s.removeSuffix(link).trimEnd(' ', '、', '・')
        if (s.isEmpty() || s.endsWith("。")) return s
    }
}

private val CODE = Regex("`([^`\n]+)`")

/** `コマンド` を、記号を外して等幅の字にする */
internal fun codeText(text: String): AnnotatedString = buildAnnotatedString {
    var at = 0
    for (m in CODE.findAll(text)) {
        append(text.substring(at, m.range.first))
        withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(m.groupValues[1]) }
        at = m.range.last + 1
    }
    append(text.substring(at))
}

/** 「（A）（B）」だけでできた文は、かっこを外して1つずつに。ほかの文が混ざっていればそのまま */
private fun splitParens(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val out = mutableListOf<String>()
    var depth = 0
    var start = 0
    text.forEachIndexed { i, c ->
        when {
            c == '（' -> { if (depth == 0) start = i + 1; depth++ }
            c == '）' -> {
                depth--
                if (depth < 0) return listOf(text)
                if (depth == 0) out += text.substring(start, i).trim()
            }
            depth == 0 && !c.isWhitespace() -> return listOf(text)
        }
    }
    return if (depth == 0) out.filter { it.isNotEmpty() } else listOf(text)
}
