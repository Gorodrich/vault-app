package ch.dri56.vault.ui.parts

import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/** 「（🆔 rprt01）」のような、かっこ付きのタスク番号（かっこは全角・半角・なしのどれでも） */
private val TASK_ID = Regex("""\s*[（(]?\s*🆔\s*([A-Za-z0-9_-]+)\s*[）)]?""")
private val LEADING_DATE = Regex("""^\d{4}-\d{2}-\d{2}[_\s]+(?=\S)""")

/** 画面に出す文から、内部のタスク番号を除く */
internal fun withoutTaskId(text: String): String = TASK_ID.replace(text, "").trim()

/** 文の中の最初のタスク番号（次の一手からタスクの詳細へ飛ぶのに使う）。なければ null */
internal fun taskIdIn(text: String): String? = TASK_ID.find(text)?.groupValues?.get(1)

/** 文の中のタスク番号を、出てくる順に全部（同じものは1つに） */
internal fun taskIdsIn(text: String): List<String> = TASK_ID.findAll(text).map { it.groupValues[1] }.distinct().toList()

private val WIKI_LINK = Regex("""\[\[([^\]|#]+)(?:#[^\]|]*)?(?:\|([^\]]+))?]]""")

/** ノートの文を画面に出す形にする: タスク番号を除き、[[ノート|別名]] は名前だけにする */
internal fun plainNote(text: String): String =
    WIKI_LINK.replace(withoutTaskId(text)) { m -> m.groupValues[2].ifEmpty { m.groupValues[1] } }

/** ファイル名の頭の日付を除く（「2026-12-19_過去問の…」→「過去問の…」。日付は別に出すため） */
internal fun withoutLeadingDate(name: String): String = LEADING_DATE.replace(name, "")

/** 「2026-12-23」→「12/23」。[today] と年が違えば「2027/1/24」。日付として読めなければそのまま */
internal fun shortDate(date: String, today: LocalDate): String {
    val d = runCatching { LocalDate.parse(date) }.getOrNull() ?: return date
    val md = "${d.month.ordinal + 1}/${d.day}"
    return if (d.year == today.year) md else "${d.year}/$md"
}

/** 期限を過ぎているか（当日はまだ過ぎていない） */
internal fun isOverdue(due: String?, today: LocalDate): Boolean =
    due != null && runCatching { LocalDate.parse(due) < today }.getOrDefault(false)

/** [today] から見て何日前か（読めない日付・先の日付は null） */
internal fun daysSince(date: String?, today: LocalDate): Int? =
    date?.let { runCatching { LocalDate.parse(it).daysUntil(today) }.getOrNull() }?.takeIf { it >= 0 }

/** 期限が近い（今日から3日以内。台帳のカードの色分け SOON_DAYS と同じ） */
internal fun isDueSoon(due: String?, today: LocalDate): Boolean =
    due != null && runCatching { today.daysUntil(LocalDate.parse(due)) in 0..3 }.getOrDefault(false)
