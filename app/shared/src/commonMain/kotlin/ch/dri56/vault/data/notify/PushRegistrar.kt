package ch.dri56.vault.data.notify

import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.platform.BlockAlarms
import ch.dri56.vault.platform.PushPlatform
import kotlin.concurrent.Volatile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 相談の返事のプッシュ通知（要件 4.51）の宛先を、API に登録・解除する。
 * 登録するのは、設定がオンで、端末の通知が許可されているときだけ（出せない端末に送ると、FCM に優先度を下げられる）。
 */
class PushRegistrar internal constructor(
    private val settings: SettingsRepository,
    private val api: VaultApi,
    private val alarms: BlockAlarms,
    private val platform: PushPlatform,
) {
    private val lock = Mutex()

    /** いちばん上に開いている会話（アプリが裏にあっても残る）。通知を押したとき、同じ画面を重ねないため */
    @Volatile
    var openChat: String? = null
        private set

    /** いま画面に見えている会話。この会話の通知は、音を出さずにすぐ消す */
    @Volatile
    var visibleChat: String? = null
        private set

    internal fun setOpen(id: String?, open: Boolean) {
        if (open) openChat = id else if (openChat == id) openChat = null
    }

    internal fun setVisible(id: String?, visible: Boolean) {
        if (visible) {
            visibleChat = id
            id?.let(platform::clearChat)
        } else if (visibleChat == id) visibleChat = null
    }

    /** FCM からインストール ID が届いた（初めて・変わった・起動時の同期） */
    suspend fun registered(fid: String) {
        settings.savePushFid(fid)
        sync()
    }

    /** 通知の中身を開ける鍵 */
    suspend fun key(): String? = settings.pushKey()

    /** 設定・許可に合わせて登録か解除をする。うまくいかなければ、設定の画面に出す文を返す */
    internal suspend fun sync(): String? = lock.withLock {
        val wanted = settings.chatNotify.first() && alarms.notificationsAllowed()
        val fid = settings.pushFid()
        if (!wanted) {
            if (fid != null && settings.pushRegistered() && api.deleteDevice(fid) is ApiResult.Ok) settings.setPushRegistered(false)
            return@withLock null
        }
        if (!platform.available) return@withLock "この版にはプッシュ通知の設定が入っていない"
        if (fid == null) return@withLock "Google への登録を待っている。少したってから開き直すと届くようになる"
        val key = settings.pushKey() ?: platform.newKey().also { settings.savePushKey(it) }
        when (val r = api.putDevice(fid, platform.deviceName, key)) {
            is ApiResult.Ok -> {
                settings.setPushRegistered(true)
                if (r.value.push) null else "登録した。ただし常時稼働機に通知の鍵がないので、まだ届かない（手順は server/README.md）"
            }
            is ApiResult.Failure -> "通知の宛先を登録できない: ${r.message}"
            is ApiResult.Conflict -> "通知の宛先を登録できない: ${r.message}"
            ApiResult.NotConfigured -> "上の「接続」を入れて保存すると使える"
        }
    }
}
