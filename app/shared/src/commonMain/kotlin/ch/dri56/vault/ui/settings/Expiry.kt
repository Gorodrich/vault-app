package ch.dri56.vault.ui.settings

import ch.dri56.vault.data.JST
import ch.dri56.vault.data.api.ClaudeSignIn
import ch.dri56.vault.ui.parts.shortDate
import kotlin.time.Instant
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime

// 設定の「期限」（要件 2・4.43）。強調を始める日数は、要件 2 の通知の日数にそろえる

/** Claude のログイン: 10日前から（Claude Code 自身が警告を出し始める時期） */
private const val SIGN_IN_WARN_DAYS = 10

/** サービストークン: 1か月前から */
private const val TOKEN_WARN_DAYS = 30

/** サービストークンの長さ。Cloudflare の既定は 8760 時間 = 365日 */
private const val TOKEN_DAYS = 365

/** 期限のタイル1枚に出すもの。[warn] なら赤で目立たせる */
internal data class Expiry(val text: String, val detail: String, val warn: Boolean = false)

private val DATE = Regex("""\d{4}-\d{2}-\d{2}""")

/**
 * サーバーの Claude のログイン。`between 2026-12-21 and 2026-12-24 (…Z)` のように幅で返るので、
 * 早いほうの日で数える（切れてから気づくより、早めに知るほうがよい）。読めなければ null
 */
internal fun signInExpiry(s: ClaudeSignIn?, today: LocalDate): Expiry? {
    if (s == null) return null
    val until = s.until?.let { runCatching { Instant.parse(it).toLocalDateTime(JST).date }.getOrNull() }
    val written = DATE.findAll(s.text.substringBefore("(")).mapNotNull { runCatching { LocalDate.parse(it.value) }.getOrNull() }.toList()
    val dates = written + listOfNotNull(until)
    val first = dates.minOrNull() ?: return null
    val last = dates.max()
    // 1か月ほどの先までなので、年は付けない
    val range = if (first == last) monthDay(first) else "${monthDay(first)}〜${monthDay(last)}"
    val left = today.daysUntil(first)
    return when {
        today > last -> Expiry("切れている", "$range に終了", warn = true)
        left <= 0 -> Expiry("まもなく", "$range に切れる", warn = true)
        else -> Expiry("あと $left 日", "$range に切れる", warn = left <= SIGN_IN_WARN_DAYS)
    }
}

private fun monthDay(d: LocalDate) = shortDate("$d", d)

/** 接続のトークン。発行日から1年で数える。発行日がない・読めなければ null */
internal fun tokenExpiry(issuedOn: String, today: LocalDate): Expiry? {
    val issued = runCatching { LocalDate.parse(issuedOn.trim()) }.getOrNull() ?: return null
    val end = issued + DatePeriod(days = TOKEN_DAYS)
    val left = today.daysUntil(end)
    val day = shortDate("$end", today)
    return when {
        left < 0 -> Expiry("切れている", "$day に終了", warn = true)
        left == 0 -> Expiry("今日まで", "$day に切れる", warn = true)
        else -> Expiry("あと $left 日", "$day に切れる", warn = left <= TOKEN_WARN_DAYS)
    }
}

/** 画面に出すサーバーの名前（https:// と後ろの / を除く） */
internal fun hostOf(baseUrl: String): String = baseUrl.trim().substringAfter("://").substringBefore("/")
