package ch.dri56.vault.android.notify

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import ch.dri56.vault.android.MainActivity
import ch.dri56.vault.platform.BlockAlarm
import ch.dri56.vault.platform.BlockAlarms
import org.json.JSONArray
import org.json.JSONObject

/**
 * 作業ブロックの開始の通知（要件 4.28。公式「Schedule alarms」の書き方）。
 * - 時刻どおりに出すため setExactAndAllowWhileIdle（Doze 中でも出る）。許可は USE_EXACT_ALARM（カレンダーの通知に当たる。自動で許可）。
 *   canScheduleExactAlarms() が false の端末では setWindow（最大10分ほど遅れうる）にする。
 * - 予約は端末の再起動で消えるので、入れたものを SharedPreferences に覚えておき、BOOT_COMPLETED で入れ直す（BlockAlarmReceiver）。
 */
class AndroidBlockAlarms(private val context: Context) : BlockAlarms {
    private val am = context.getSystemService(AlarmManager::class.java)
    private val prefs get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun replaceAll(alarms: List<BlockAlarm>) {
        stored().forEach { am.cancel(pending(context, it)) }
        val now = System.currentTimeMillis()
        val future = alarms.filter { it.atMillis > now }
        future.forEach { schedule(it) }
        save(future)
    }

    /** 覚えておいたものを入れ直す（再起動・許可の変化の後） */
    fun restore() {
        val now = System.currentTimeMillis()
        val future = stored().filter { it.atMillis > now }
        future.forEach { schedule(it) }
        save(future)
    }

    private fun schedule(a: BlockAlarm) {
        val pi = pending(context, a)
        if (am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, a.atMillis, pi)
        } else {
            am.setWindow(AlarmManager.RTC_WAKEUP, a.atMillis, 10 * 60_000L, pi)
        }
    }

    override fun canExact(): Boolean = am.canScheduleExactAlarms()

    override fun notificationsAllowed(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    @Composable
    override fun rememberNotificationPermission(onResult: (Boolean) -> Unit): () -> Unit {
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> onResult(ok && notificationsAllowed()) }
        return {
            if (notificationsAllowed()) onResult(true) else launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun openExactAlarmSettings() {
        context.startActivity(
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun stored(): List<BlockAlarm> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                BlockAlarm(o.getString("id"), o.getString("title"), o.getLong("at"), o.getString("text"))
            }
        }.getOrDefault(emptyList())
    }

    private fun save(list: List<BlockAlarm>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("id", it.id).put("title", it.title).put("at", it.atMillis).put("text", it.text)) }
        prefs.edit().putString(KEY, arr.toString()).apply()
    }

    companion object {
        private const val PREFS = "block_alarms"
        private const val KEY = "alarms"
        const val CHANNEL = "block_start"
        const val EXTRA_ID = "id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val ACTION_FIRE = "ch.dri56.vault.BLOCK_START"

        /** 同じ予定には同じ PendingIntent（requestCode は予定の ID から）。取り消しにも使う */
        fun pending(context: Context, a: BlockAlarm): PendingIntent {
            val i = Intent(context, BlockAlarmReceiver::class.java)
                .setAction(ACTION_FIRE)
                .putExtra(EXTRA_ID, a.id)
                .putExtra(EXTRA_TITLE, a.title)
                .putExtra(EXTRA_TEXT, a.text)
            return PendingIntent.getBroadcast(context, a.id.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "作業ブロックの開始", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "今日のタイムラインに置いたブロックの始まり"
                }
            )
        }
    }
}

/** 予約した時刻に通知を出す。再起動・正確なアラームの許可の変化では、覚えておいた予約を入れ直す */
class BlockAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AndroidBlockAlarms.ACTION_FIRE -> show(context, intent)
            Intent.ACTION_BOOT_COMPLETED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> AndroidBlockAlarms(context).restore()
        }
    }

    private fun show(context: Context, intent: Intent) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        AndroidBlockAlarms.ensureChannel(context)
        val id = intent.getStringExtra(AndroidBlockAlarms.EXTRA_ID) ?: return
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, AndroidBlockAlarms.CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("▶ " + (intent.getStringExtra(AndroidBlockAlarms.EXTRA_TITLE) ?: ""))
            .setContentText(intent.getStringExtra(AndroidBlockAlarms.EXTRA_TEXT))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(id.hashCode(), n)
    }
}
