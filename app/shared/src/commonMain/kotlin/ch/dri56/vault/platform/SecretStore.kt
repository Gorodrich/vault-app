package ch.dri56.vault.platform

/**
 * 秘密の値（Cloudflare Access のサービストークン）の暗号化（要件 2「設定」・4.2）。
 * Android では androidApp/secure/ の実装（Android Keystore の AES/GCM）を createAppContainer に渡す。
 * 暗号化した文字列は data/settings/ が DataStore に置く。平文はどこにも保存しない。
 */
interface SecretStore {
    /** 平文を暗号化し、保存できる文字列にする */
    fun encrypt(plain: String): String

    /** encrypt の結果を元に戻す。鍵がなくなった・中身が壊れたときは null（設定し直してもらう） */
    fun decrypt(sealed: String): String?
}
