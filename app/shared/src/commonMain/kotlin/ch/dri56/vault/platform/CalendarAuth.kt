package ch.dri56.vault.platform

import androidx.compose.runtime.Composable

/**
 * Google カレンダーを読むスコープ（要件 4.24。3a は読むだけ）。
 * - calendarlist.readonly: 既存のカレンダーの一覧（タイムラインに出すものを選ぶ）。2026-12-21 本人の了承で足した
 * - events.readonly: 予定を読む
 * calendar.app.created（専用カレンダー）は 3b で、作る操作のときに頼む（公式の勧め: 使う操作のときに頼む）
 */
val CALENDAR_READ_SCOPES = listOf(
    "https://www.googleapis.com/auth/calendar.calendarlist.readonly",
    "https://www.googleapis.com/auth/calendar.events.readonly",
)

/**
 * 専用カレンダー（3b。要件 4.26）を作って、その予定（タイムラインのブロック）を書くときのスコープ。
 * calendar.app.created は「アプリが作ったカレンダーだけ」を作る・読む・書く。既存のカレンダーには書けない（決定済み）。
 * 設定の「専用カレンダーを作る」を押したときに、読む2つに足して頼む
 */
val CALENDAR_OWN_SCOPES = CALENDAR_READ_SCOPES + "https://www.googleapis.com/auth/calendar.app.created"

/** アクセストークンを取った結果 */
sealed interface CalendarTokenResult {
    data class Ok(val token: String) : CalendarTokenResult
    /** 本人の同意が要る（設定の「つなぐ」から同意の画面を出す） */
    data object NeedsConsent : CalendarTokenResult
    data class Failed(val message: String) : CalendarTokenResult
}

/**
 * Google のアクセストークン（1時間）を取る（Android の実装は androidApp/calendar/ の AuthorizationClient）。
 * トークンは Google Play 開発者サービスが端末に持ち、取り直しもする。アプリは保存しない。
 */
interface CalendarAuth {
    /** 本人の操作なしに取る。まだ同意していなければ NeedsConsent */
    suspend fun token(scopes: List<String> = CALENDAR_READ_SCOPES): CalendarTokenResult

    /** 使えなかった（401 の）トークンを、端末の控えから捨てる。次の token() は取り直す */
    suspend fun clearToken(token: String)

    /** 押したら（要れば同意の画面を出して）トークンを取る関数を返す。設定の「つなぐ」で使う */
    @Composable
    fun rememberConsent(scopes: List<String> = CALENDAR_READ_SCOPES, onResult: (CalendarTokenResult) -> Unit): () -> Unit
}
