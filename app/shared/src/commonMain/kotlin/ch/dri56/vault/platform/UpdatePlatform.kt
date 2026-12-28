package ch.dri56.vault.platform

/** アプリ内の更新（要件 4.59）の端末の側。Android は androidApp/update/、PC は desktopApp の DesktopUpdates */
interface UpdatePlatform {
    /** 今の版（例 0.1.73）。null なら更新を出さない（インストールせずに動かしているとき） */
    val version: String?

    /** この端末で使うファイルの拡張子（.apk・.msi・.deb） */
    val suffix: String

    /** ダウンロードしたものを置くフォルダ。中身はアプリが消す */
    val folder: String

    /** インストールの途中で、アプリからやめられるか */
    val canCancelInstall: Boolean

    /** ダウンロードの前に確かめる。足りない許可などがあれば、その文を返す */
    fun prepare(): String?

    /** インストールする。うまくいくとアプリは終わるので、返るのは失敗したときだけ（その文） */
    suspend fun install(path: String): String

    /** アプリを閉じた後のインストールが失敗していたら、その文を1度だけ返す */
    fun takeFailure(): String? = null
}

/** SHA-256 を少しずつ計算する */
internal expect class Sha256() {
    fun update(bytes: ByteArray, length: Int)
    /** 小文字の16進 */
    fun hex(): String
}
