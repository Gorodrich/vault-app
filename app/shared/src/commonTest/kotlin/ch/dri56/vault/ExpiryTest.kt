package ch.dri56.vault

import ch.dri56.vault.data.api.ApiStatus
import ch.dri56.vault.data.api.ClaudeSignIn
import ch.dri56.vault.ui.settings.Expiry
import ch.dri56.vault.ui.settings.hostOf
import ch.dri56.vault.ui.settings.notConnected
import ch.dri56.vault.ui.settings.signInExpiry
import ch.dri56.vault.ui.settings.tokenExpiry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json

/** 設定の「期限」: Claude のログインと接続のトークンの残り日数 */
class ExpiryTest {
    private val signIn = ClaudeSignIn("between 2026-12-21 and 2026-12-24 (2026-12-24T05:03:17.632Z)", "2026-12-24T05:03:17.632Z")

    @Test
    fun statusCarriesSignIn() {
        val json = Json { ignoreUnknownKeys = true }
        val base = """"ok": true, "version": "0.4", "read_only": false, "today": "2026-12-22", "vault_reachable": true, "chats_running": 0"""
        val s = json.decodeFromString<ApiStatus>(
            """{$base, "claude_sign_in": {"text": "between 2026-12-21 and 2026-12-24 (2026-12-24T05:03:17.632Z)", "until": "2026-12-24T05:03:17.632Z"}}""",
        )
        assertEquals(signIn, s.claudeSignIn)
        assertNull(json.decodeFromString<ApiStatus>("""{$base, "claude_sign_in": null}""").claudeSignIn)
        assertNull(json.decodeFromString<ApiStatus>("""{$base}""").claudeSignIn)
    }

    @Test
    fun signInCountsToTheEarlierDay() {
        assertEquals(Expiry("あと 11 日", "12/21〜12/24 に期限切れ"), signInExpiry(signIn, LocalDate(2026, 12, 10)))
        assertEquals(Expiry("あと 10 日", "12/21〜12/24 に期限切れ", warn = true), signInExpiry(signIn, LocalDate(2026, 12, 11)))
        assertEquals(Expiry("まもなく", "12/21〜12/24 に期限切れ", warn = true), signInExpiry(signIn, LocalDate(2026, 12, 21)))
        assertEquals("まもなく", signInExpiry(signIn, LocalDate(2026, 12, 24))?.text)
        assertEquals(Expiry("期限切れ", "12/21〜12/24 に終了", warn = true), signInExpiry(signIn, LocalDate(2026, 12, 25)))
    }

    @Test
    fun signInInOtherShapes() {
        val today = LocalDate(2026, 12, 1)
        assertEquals("12/24 に期限切れ", signInExpiry(ClaudeSignIn("soon", "2026-12-24T05:03:17Z"), today)?.detail)
        assertEquals("あと 23 日", signInExpiry(ClaudeSignIn("2026-12-24"), today)?.text)
        // UTC の夜は、日本では次の日
        assertEquals("12/25 に期限切れ", signInExpiry(ClaudeSignIn("", "2026-12-24T20:00:00Z"), today)?.detail)
        assertEquals("1/14〜1/17 に期限切れ", signInExpiry(ClaudeSignIn("between 2027-01-14 and 2027-01-17"), today)?.detail)
        assertNull(signInExpiry(ClaudeSignIn("unknown"), today))
        assertNull(signInExpiry(null, today))
    }

    @Test
    fun tokenLastsOneYear() {
        assertEquals(Expiry("あと 344 日", "2027/12/1 に期限切れ"), tokenExpiry("2026-12-01", LocalDate(2026, 12, 22)))
        assertEquals(false, tokenExpiry("2026-12-01", LocalDate(2027, 10, 31))?.warn)
        assertEquals(true, tokenExpiry("2026-12-01", LocalDate(2027, 11, 1))?.warn)
        assertEquals("今日まで", tokenExpiry(" 2026-12-01 ", LocalDate(2027, 12, 1))?.text)
        assertEquals("期限切れ", tokenExpiry("2026-12-01", LocalDate(2027, 12, 2))?.text)
        assertNull(tokenExpiry("", LocalDate(2026, 12, 22)))
        assertNull(tokenExpiry("去年", LocalDate(2026, 12, 22)))
    }

    @Test
    fun hostOnly() {
        assertEquals("vault.example.com", hostOf("https://vault.example.com/v1/"))
        assertEquals("vault.example.com", hostOf("vault.example.com"))
        assertEquals("", hostOf(""))
    }

    @Test
    fun notConnectedIsSaidOnce() {
        assertEquals("接続できません（timeout）", notConnected("接続できません（timeout）"))
        assertEquals("接続できません: 403", notConnected("403"))
    }
}
