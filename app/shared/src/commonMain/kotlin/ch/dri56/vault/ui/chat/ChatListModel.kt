package ch.dri56.vault.ui.chat

import ch.dri56.vault.data.JST
import ch.dri56.vault.data.activityDay
import ch.dri56.vault.data.api.ChatView
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.ui.parts.shortDate
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toLocalDateTime

// 相談の一覧の並べ方と絞り込み（要件 4.44）

/** 一覧の絞り込み */
internal sealed interface ChatFilter {
    data object All : ChatFilter
    /** タスクから始めた相談 */
    data object Tasks : ChatFilter
    data class Project(val name: String) : ChatFilter
}

/** 一覧の1行。[time] は今日・昨日なら時刻、それより前は日付 */
internal data class ChatLine(val chat: ChatView, val time: String)

internal data class ChatSection(val title: String, val lines: List<ChatLine>)

/** 最後の発言の抜粋。始めたばかりの会話は、題（最初の発言の1行目）と同じ文になるので出さない */
internal fun previewLine(c: ChatView): String? {
    val text = c.lastPreview ?: return null
    if (c.lastRole != "user") return text
    return if (text.startsWith(c.title.removeSuffix("…"))) null else "自分: $text"
}

/** 会話のあるプロジェクトの名前（新しく話した順） */
internal fun chatProjects(chats: List<ChatView>): List<String> = chats.mapNotNull { it.project }.distinct()

/** 絞り込みと検索（題とプロジェクトの名前。空白で区切った語をすべて含むもの） */
internal fun filterChats(chats: List<ChatView>, filter: ChatFilter, query: String): List<ChatView> {
    val words = query.split(' ', '　').filter { it.isNotBlank() }
    return chats.filter { c ->
        when (filter) {
            ChatFilter.All -> true
            ChatFilter.Tasks -> c.taskId != null
            is ChatFilter.Project -> c.project == filter.name
        } && words.all { w -> c.title.contains(w, ignoreCase = true) || c.project?.contains(w, ignoreCase = true) == true }
    }
}

/**
 * 今日・昨日・7日以内・月ごとに分ける。順は [chats] のまま（新しく話した順）。
 * 日の境は活動日（[today]）なので、寝る前に日付をまたいで話した分も「今日」に入る
 */
internal fun chatSections(chats: List<ChatView>, today: LocalDate): List<ChatSection> {
    val groups = linkedMapOf<String, MutableList<ChatLine>>()
    for (c in chats) {
        val at = runCatching { Instant.parse(c.updatedAt) }.getOrNull()
        val day = at?.let(::activityDay)
        val ago = day?.daysUntil(today)
        val title = when {
            day == null || ago == null -> "日付なし"
            ago <= 0 -> "今日"
            ago == 1 -> "昨日"
            ago <= 7 -> "7日以内"
            day.year == today.year -> "${day.month.ordinal + 1}月"
            else -> "${day.year}年${day.month.ordinal + 1}月"
        }
        val time = when {
            at == null || day == null || ago == null -> ""
            ago <= 1 -> at.toLocalDateTime(JST).time.let { "${it.hour.toString().padStart(2, '0')}:${it.minute.toString().padStart(2, '0')}" }
            else -> shortDate("$day", today)
        }
        groups.getOrPut(title) { mutableListOf() } += ChatLine(c, time)
    }
    return groups.map { (title, lines) -> ChatSection(title, lines) }
}

/** 一覧の上に出す「今日やる」のタスク。もう相談のあるものは、下の一覧にあるので出さない */
internal fun tasksWithoutChat(plan: List<TaskView>, chats: List<ChatView>): List<TaskView> {
    val talked = chats.mapNotNull { it.taskId }.toSet()
    return plan.filter { it.id !in talked }
}

/** 頼むことの例: 札の字と、入力欄に入れる文。[needsCalendar] は、カレンダーを読めない Gemini には出さない */
internal data class Prompt(val label: String, val text: String, val needsCalendar: Boolean = false)

internal val PROMPTS = listOf(
    Prompt("今日の予定を整理する", "今日の予定とタスクを見て、進める順番を一緒に整理してほしい", needsCalendar = true),
    Prompt("期限切れのタスクを片付ける", "期限切れのタスクを見て、それぞれどう片付けるか一緒に考えてほしい"),
    Prompt("ノートの要点をまとめる", "次のことについて、ノートから要点をまとめてほしい: "),
)

/** 例を入力欄に入れる。例を選び直しただけなら入れ替え、本人が書いた文があれば消さずに後ろに足す */
internal fun withPrompt(input: String, prompt: Prompt): String =
    if (input.isBlank() || PROMPTS.any { it.text == input }) prompt.text else input.trimEnd() + "\n" + prompt.text

private const val VAULT_ROOT = "/opt/vault/"
private val FOLDER_NUMBER = Regex("""^\d{2}_""")

/** Vault の中のファイルの場所を短く出す（/opt/vault/50_運用/プロジェクト/a.md → 運用 / プロジェクト / a.md）。ほかの場所はそのまま */
internal fun displayPath(path: String): String =
    if (!path.startsWith(VAULT_ROOT)) path
    else path.removePrefix(VAULT_ROOT).replace(FOLDER_NUMBER, "").split('/').joinToString(" / ")
