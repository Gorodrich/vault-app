package ch.dri56.vault.ui.settings

import ch.dri56.vault.data.api.ClaudeSignIn
import ch.dri56.vault.data.notify.SIGN_IN_NOTICE_DAYS
import ch.dri56.vault.data.notify.TOKEN_NOTICE_DAYS
import ch.dri56.vault.data.notify.signInDates
import ch.dri56.vault.data.notify.tokenEnd
import ch.dri56.vault.ui.parts.shortDate
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

// 設定の「期限」（要件 2・4.43）。強調を始める日数は、要件 2 の通知の日数にそろえる

/** 期限のタイル1枚に出すもの。[warn] なら赤で目立たせる */
internal data class Expiry(val text: String, val detail: String, val warn: Boolean = false)

/**
 * サーバーの Claude のログイン。`between 2026-12-21 and 2026-12-24 (…Z)` のように幅で返るので、
 * 早いほうの日で数える（切れてから気づくより、早めに知るほうがよい）。読めなければ null
 */
internal fun signInExpiry(s: ClaudeSignIn?, today: LocalDate): Expiry? {
    val (first, last) = signInDates(s) ?: return null
    // 1か月ほどの先までなので、年は付けない
    val range = if (first == last) monthDay(first) else "${monthDay(first)}〜${monthDay(last)}"
    val left = today.daysUntil(first)
    return when {
        today > last -> Expiry("期限切れ", "$range に終了", warn = true)
        left <= 0 -> Expiry("まもなく", "$range に期限切れ", warn = true)
        else -> Expiry("あと $left 日", "$range に期限切れ", warn = left <= SIGN_IN_NOTICE_DAYS.max())
    }
}

private fun monthDay(d: LocalDate) = shortDate("$d", d)

/** 接続のトークン。発行日から1年で数える。発行日がない・読めなければ null */
internal fun tokenExpiry(issuedOn: String, today: LocalDate): Expiry? {
    val end = tokenEnd(issuedOn) ?: return null
    val left = today.daysUntil(end)
    val day = shortDate("$end", today)
    return when {
        left < 0 -> Expiry("期限切れ", "$day に終了", warn = true)
        left == 0 -> Expiry("今日まで", "$day に期限切れ", warn = true)
        else -> Expiry("あと $left 日", "$day に期限切れ", warn = left <= TOKEN_NOTICE_DAYS.max())
    }
}

/** 画面に出すサーバーの名前（https:// と後ろの / を除く） */
internal fun hostOf(baseUrl: String): String = baseUrl.trim().substringAfter("://").substringBefore("/")
