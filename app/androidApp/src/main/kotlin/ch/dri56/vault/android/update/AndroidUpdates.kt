package ch.dri56.vault.android.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import ch.dri56.vault.android.MainActivity
import ch.dri56.vault.platform.UpdatePlatform
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * アプリ内の更新（要件 4.59）。PackageInstaller で自分自身を入れ替える。
 * 自分の更新なので確認なしを頼むが、OS が確認を求めたらその画面を出す（InstallReceiver）
 */
class AndroidUpdates(private val context: Context) : UpdatePlatform {
    override val version: String? = context.packageManager.getPackageInfo(context.packageName, 0).versionName
    override val suffix = ".apk"
    override val folder: String = File(context.cacheDir, "updates").path
    override val canCancelInstall = true

    override fun prepare(): String? {
        if (context.packageManager.canRequestPackageInstalls()) return null
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return "開いた画面で「この提供元のアプリを許可」をオンにしてから、もう一度「更新」を押してください"
    }

    override suspend fun install(path: String): String {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        val done = CompletableDeferred<String>()
        waiting = id to done
        try {
            withContext(Dispatchers.IO) {
                installer.openSession(id).use { session ->
                    val file = File(path)
                    session.openWrite("base.apk", 0, file.length()).use { out ->
                        file.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                    prefs(context).edit().putBoolean(KEY_UPDATING, true).commit()
                    // 結果を書き込んでもらうので MUTABLE（宛先は自分の受け口に決めてある）
                    val result = PendingIntent.getBroadcast(
                        context, id, Intent(context, InstallReceiver::class.java),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                    )
                    session.commit(result.intentSender)
                }
            }
            // 成功すると、ここでプロセスごと終わる
            return done.await()
        } catch (e: CancellationException) {
            abandon(installer, id)
            throw e
        } catch (e: Exception) {
            abandon(installer, id)
            throw e
        } finally {
            waiting = null
            prefs(context).edit().remove(KEY_UPDATING).apply()
        }
    }

    private fun abandon(installer: PackageInstaller, id: Int) {
        try { installer.abandonSession(id) } catch (_: SecurityException) { }   // もう終わっている
    }

    internal companion object {
        const val KEY_UPDATING = "updating"
        /** 待っているセッションの番号と、失敗の文の届け先 */
        @Volatile var waiting: Pair<Int, CompletableDeferred<String>>? = null
        fun prefs(context: Context) = context.getSharedPreferences("app_update", Context.MODE_PRIVATE)
    }
}

/** インストールの結果と、入れ替わった後の合図を受ける */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) return replaced(context)
        val (id, done) = AndroidUpdates.waiting ?: return
        if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != id) return
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm == null) done.complete("インストールの確認画面を開けませんでした")
                else context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> done.complete("インストールをキャンセルしました")
            PackageInstaller.STATUS_FAILURE_STORAGE -> done.complete("端末の空き容量が足りません")
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                done.complete("署名が異なるなどの理由で、この端末のアプリを更新できません（${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}）")
            else -> done.complete("インストールできませんでした（$status: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}）")
        }
    }

    /** アプリ内から更新すると画面が閉じたままになるので、開き直せるよう知らせる（ほかの方法で更新したときは出さない） */
    private fun replaced(context: Context) {
        val prefs = AndroidUpdates.prefs(context)
        if (!prefs.getBoolean(AndroidUpdates.KEY_UPDATING, false)) return
        prefs.edit().remove(AndroidUpdates.KEY_UPDATING).apply()
        val nm = NotificationManagerCompat.from(context)
        if (!nm.areNotificationsEnabled()) return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "アプリの更新", NotificationManager.IMPORTANCE_DEFAULT))
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        nm.notify(
            "update", 1,
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("$version に更新しました")
                .setContentText("タップすると開きます")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    private companion object {
        const val CHANNEL = "app_update"
    }
}
