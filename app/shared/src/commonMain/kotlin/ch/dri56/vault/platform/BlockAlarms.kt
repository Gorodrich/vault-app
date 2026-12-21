package ch.dri56.vault.platform

import androidx.compose.runtime.Composable

/** 作業ブロックの開始の通知の予約1件（要件 4.28）。id は専用カレンダーの予定の ID */
data class BlockAlarm(
    val id: String,
    val title: String,
    /** 始まり（1970年からのミリ秒） */
    val atMillis: Long,
    /** 通知の本文（例「22:00〜23:00 の作業ブロック」） */
    val text: String,
)

/**
 * 作業ブロックの開始のローカル通知（Android の実装は androidApp/notify/ の AlarmManager）。
 * 予約は replaceAll で丸ごと入れ替える。端末を再起動したら、Android 側が覚えておいた予約から入れ直す。
 */
interface BlockAlarms {
    /** 今の予約を全部消して、[alarms] を予約し直す（過ぎたものは入れない） */
    fun replaceAll(alarms: List<BlockAlarm>)

    /** 時刻どおりに出せるか（正確なアラームの許可）。false なら最大10分ほど遅れうる */
    fun canExact(): Boolean

    /** 通知を出してよいか（通知の許可） */
    fun notificationsAllowed(): Boolean

    /** 通知の許可を頼む関数を返す（設定でオンにしたとき）。結果は許可されたか */
    @Composable
    fun rememberNotificationPermission(onResult: (Boolean) -> Unit): () -> Unit

    /** 正確なアラームの許可の画面（「アラームとリマインダー」）を開く */
    fun openExactAlarmSettings()
}
