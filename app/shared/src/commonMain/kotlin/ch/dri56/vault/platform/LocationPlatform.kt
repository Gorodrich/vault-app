package ch.dri56.vault.platform

import androidx.compose.runtime.Composable

/** 位置。acc は誤差（m）、at は取った時刻（epoch ミリ秒。裏では、何分か前のものが返ることがある） */
data class Fix(val lat: Double, val lon: Double, val acc: Double, val at: Long)

/** とどまった場所の記録（要件 4.52）の端末の側。Android の実装は androidApp/location/（Play 開発者サービス） */
interface LocationPlatform {
    /** 記録に使える端末か。PC は false（設定に出さない） */
    val supported: Boolean get() = true

    /** 裏で記録するのに要る許可（位置「常に許可」・身体活動）がそろっているか */
    fun allowed(): Boolean

    /**
     * 許可を頼む。[background] が false なら、画面を開いている間に現在地を取る許可だけ。
     * true なら裏で記録する許可まで（位置の「常に許可」は、Android の決まりで端末の設定の画面が開く）
     */
    @Composable
    fun rememberPermission(background: Boolean, onResult: (Boolean) -> Unit): () -> Unit

    /** 現在地を1回取る。取れなければ null。[precise] は電池を使ってもよく取る。[maxAgeMs] より前に取った位置は使わない */
    suspend fun current(precise: Boolean, maxAgeMs: Long): Fix?

    /** 記録が抜けるおそれのある端末の状態（位置情報がオフ・バッテリーセーバーがオン）。なければ null */
    fun trouble(): String?

    /** 止まった・動いたの知らせと、15分ごとの確認を始める（何度呼んでもよい） */
    fun start()

    fun stop()
}
