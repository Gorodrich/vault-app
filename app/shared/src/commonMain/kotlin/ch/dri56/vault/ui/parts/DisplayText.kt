package ch.dri56.vault.ui.parts

import kotlinx.datetime.LocalDate

/** 「（🆔 rprt01）」のような、かっこ付きのタスク番号（かっこは全角・半角・なしのどれでも） */
private val TASK_ID = Regex("""\s*[（(]?\s*🆔\s*([A-Za-z0-9_-]+)\s*[）)]?""")
private val LEADING_DATE = Regex("""^\d{4}-\d{2}-\d{2}[_\s]+(?=\S)""")

/** 画面に出す文から、内部のタスク番号を除く */
internal fun withoutTaskId(text: String): String = TASK_ID.replace(text, "").trim()

/** 文の中の最初のタスク番号（次の一手からタスクの詳細へ飛ぶのに使う）。なければ null */
internal fun taskIdIn(text: String): String? = TASK_ID.find(text)?.groupValues?.get(1)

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
