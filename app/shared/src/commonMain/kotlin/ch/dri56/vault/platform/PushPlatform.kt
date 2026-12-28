package ch.dri56.vault.platform

/** プッシュ通知（要件 4.51）の端末の側。Android の実装は androidApp/push/（FCM） */
interface PushPlatform {
    /** プッシュ通知を使う端末か。PC は false で、代わりに見に行く（data/notify/Poller） */
    val used: Boolean get() = true

    /** この版に FCM の設定（google-services.json）が入っているか */
    val available: Boolean

    /** API のログで端末を見分けるための機種の名前 */
    val deviceName: String

    /** 通知の中身を包む新しい鍵（AES 256 ビット。Base64） */
    fun newKey(): String

    /** その会話の通知が出ていれば消す（会話を開いたとき） */
    fun clearChat(chatId: String)
}
