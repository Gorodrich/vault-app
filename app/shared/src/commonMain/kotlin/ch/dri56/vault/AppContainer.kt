package ch.dri56.vault

import ch.dri56.vault.data.DayClock
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.calendar.VaultCalendar
import ch.dri56.vault.data.db.VaultDatabase
import ch.dri56.vault.data.location.StayRecorder
import ch.dri56.vault.data.notify.Poller
import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.data.sync.OpSender
import ch.dri56.vault.platform.BlockAlarms
import ch.dri56.vault.data.notify.BlockReminder
import ch.dri56.vault.data.notify.ExpiryReminder
import ch.dri56.vault.data.notify.PushRegistrar
import ch.dri56.vault.platform.FilePicker
import ch.dri56.vault.platform.LocationPlatform
import ch.dri56.vault.platform.OutboxScheduler
import ch.dri56.vault.platform.PushPlatform
import ch.dri56.vault.data.update.AppUpdater
import ch.dri56.vault.platform.SharedContent
import ch.dri56.vault.platform.UpdatePlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

/**
 * 部品を組み立てる場所（要件 4.1。DI のライブラリは使わない）。
 * Android では shared の androidMain にある createAppContainer() が作る。
 * Android 専用の部品（platform/ の SecretStore など）は、androidApp が createAppContainer へ引数で渡す。
 * Room などライブラリの型は shared の外に見せない（internal）。
 */
class AppContainer internal constructor(
    internal val database: VaultDatabase,
    internal val settings: SettingsRepository,
    outboxScheduler: OutboxScheduler,
    /** ファイルを選ぶ画面（添付の 📎）。androidApp が渡す */
    val filePicker: FilePicker,
    /** 作業ブロックの開始の通知（AlarmManager）。androidApp が渡す */
    val blockAlarms: BlockAlarms,
    /** プッシュ通知（FCM）。androidApp が渡す */
    pushPlatform: PushPlatform,
    /** 位置（とどまった場所の記録）。androidApp が渡す */
    val location: LocationPlatform,
    /** アプリ内の更新（インストール）。androidApp・desktopApp が渡す */
    updates: UpdatePlatform,
) {
    /** 夜の締めの声かけの通知から開いた。MainActivity が true にし、App が夜の締めを開いて false に戻す */
    val pendingOpenNight = MutableStateFlow(false)

    /** 期限が近いことの通知から開いた。App が設定を開いて false に戻す */
    val pendingOpenSettings = MutableStateFlow(false)

    /** 相談の返事の通知から開いた会話。App がその会話を開いて null に戻す */
    val pendingOpenChat = MutableStateFlow<String?>(null)

    /** ほかのアプリの「共有」から受け取ったもの。共有の受け口の「相談する」で入れ、新しい相談の画面が取り出す */
    val pendingShare = MutableStateFlow<SharedContent?>(null)

    internal val api = VaultApi(settings)

    /** 予定と作業ブロック（API を通す。要件 4.48） */
    internal val calendar = VaultCalendar(api, settings::legacyCalendarIds, settings::clearLegacyCalendar)

    /** 作業ブロックの開始の通知の予約（要件 4.28） */
    internal val reminder = BlockReminder(settings, blockAlarms)

    /** 期限が近いことの通知の予約（要件 4.50） */
    internal val expiry = ExpiryReminder(settings, blockAlarms)

    /** 相談の返事のプッシュ通知の宛先の登録（要件 4.51） */
    val push = PushRegistrar(settings, api, blockAlarms, pushPlatform)

    /** とどまった場所の記録（要件 4.52） */
    val stays = StayRecorder(settings, api, location, outboxScheduler)

    /** 今の活動日（API の /status の today。寝るまでは前日） */
    internal val days = DayClock {
        (api.status() as? ApiResult.Ok)?.value?.let { s ->
            // ログインの期限も同じ応答で分かるので、ついでに通知の予約を合わせる
            expiry.sync(s.claudeSignIn)
            runCatching { LocalDate.parse(s.today) }.getOrNull()
        }
    }

    /** アプリが生きている間ずっと動く（書き込みを送る） */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val sender = OpSender(api, database.outboxDao(), outboxScheduler, scope)

    /** アプリ内の更新（要件 4.59） */
    val updater = AppUpdater(settings, updates, scope)

    /** FCM からインストール ID が届いた。androidApp の受け口から呼ぶ（待たせない） */
    fun pushRegistered(fid: String) {
        scope.launch { push.registered(fid) }
    }

    /** ブロックが変わった知らせを受けて、開始の通知の予約を合わせる。WorkManager の作業から呼ぶ。つながらなければ false */
    suspend fun refreshBlockAlarms(): Boolean = reminder.refresh { calendar.day(days.refresh(), forAlarms = true).blocks }

    /** プッシュ通知の代わりに見に行く（PC。要件 4.58）。[onReply] は返事が終わった相談を知らせる。呼んでいる間ずっと動く */
    suspend fun pollInsteadOfPush(onReply: (id: String, title: String, text: String) -> Unit) =
        Poller(settings, api, push, ::refreshBlockAlarms).run(onReply)

    /** 送信待ちを送る。WorkManager の作業（androidApp/work/）から呼ぶ。全部送れたら true、つながらなければ false */
    suspend fun sendOutbox(): Boolean {
        val sent = sender.drain()
        return stays.send() && sent
    }
}
