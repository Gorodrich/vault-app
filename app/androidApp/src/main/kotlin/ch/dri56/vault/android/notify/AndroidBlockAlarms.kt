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
import ch.dri56.vault.platform.ExpiryAlarm
import java.time.ZoneId
import java.time.ZonedDateTime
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
        scheduleNextNight()
        replaceExpiry(storedExpiry())
    }

    private fun schedule(a: BlockAlarm) = setAt(a.atMillis, pending(context, a))

    private fun setAt(atMillis: Long, pi: PendingIntent) {
        if (am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
        } else {
            am.setWindow(AlarmManager.RTC_WAKEUP, atMillis, 10 * 60_000L, pi)
        }
    }

    // ---- 夜の締めの声かけ（要件 4.29）: 毎日1回。出したら（受け口で）次の日を予約する ----

    override fun setNightReminder(hour: Int?, minute: Int) {
        val e = prefs.edit()
        if (hour == null) e.remove(KEY_NIGHT) else e.putString(KEY_NIGHT, "%02d:%02d".format(hour, minute))
        e.apply()
        am.cancel(nightPending(context))
        if (hour != null) scheduleNextNight(hour, minute)
    }

    override fun markNightDone(day: String) {
        prefs.edit().putString(KEY_NIGHT_DONE, day).apply()
    }

    /** 覚えた時刻の、次に来る分を予約する（なければ何もしない） */
    fun scheduleNextNight() {
        val t = prefs.getString(KEY_NIGHT, null) ?: return
        val (h, m) = t.split(":").map { it.toInt() }
        scheduleNextNight(h, m)
    }

    private fun scheduleNextNight(hour: Int, minute: Int) {
        val now = ZonedDateTime.now(TOKYO)
        var at = now.withHour(hour).withMinute(minute).withSecond(0).withNano(0)
        if (!at.isAfter(now)) at = at.plusDays(1)
        setAt(at.toInstant().toEpochMilli(), nightPending(context))
    }

    /** 今出すか: 今の活動日（朝4時より前は前の日）の夜の締めが済んでいなければ出す */
    fun nightPending(): Boolean {
        val now = ZonedDateTime.now(TOKYO)
        val day = (if (now.hour < 4) now.minusDays(1) else now).toLocalDate().toString()
        return prefs.getString(KEY_NIGHT_DONE, null) != day
    }

    // ---- 期限が近いことの通知（要件 4.50） ----

    override fun replaceExpiry(alarms: List<ExpiryAlarm>) {
        storedExpiry().forEach { am.cancel(expiryPending(context, it)) }
        val now = System.currentTimeMillis()
        val future = alarms.filter { it.atMillis > now }
        future.forEach { setAt(it.atMillis, expiryPending(context, it)) }
        val arr = JSONArray()
        future.forEach {
            arr.put(JSONObject().put("id", it.id).put("title", it.title).put("text", it.text).put("at", it.atMillis).put("end", it.end))
        }
        prefs.edit().putString(KEY_EXPIRY, arr.toString()).apply()
    }

    private fun storedExpiry(): List<ExpiryAlarm> {
        val raw = prefs.getString(KEY_EXPIRY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                ExpiryAlarm(o.getString("id"), o.getString("title"), o.getString("text"), o.getLong("at"), o.getString("end"))
            }
        }.getOrDefault(emptyList())
    }

    override fun expiryFired(): Map<String, String> {
        val o = runCatching { JSONObject(prefs.getString(KEY_EXPIRY_FIRED, null) ?: "{}") }.getOrDefault(JSONObject())
        return o.keys().asSequence().associateWith { o.getString(it) }
    }

    /** 出したことを覚える（同じ期限では二度出さない） */
    fun markExpiryFired(id: String, end: String) {
        prefs.edit().putString(KEY_EXPIRY_FIRED, JSONObject(expiryFired() + (id to end)).toString()).apply()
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
        private const val KEY_NIGHT = "night_time"
        private const val KEY_NIGHT_DONE = "night_done_day"
        private const val KEY_EXPIRY = "expiry_alarms"
        private const val KEY_EXPIRY_FIRED = "expiry_fired"
        const val CHANNEL_EXPIRY = "expiry"
        const val ACTION_EXPIRY = "ch.dri56.vault.EXPIRY"
        const val EXTRA_END = "end"
        private val TOKYO = ZoneId.of("Asia/Tokyo")
        const val CHANNEL_NIGHT = "night_closing"
        const val ACTION_NIGHT = "ch.dri56.vault.NIGHT_CLOSING"
        /** MainActivity に「夜の締めを開く」を伝える */
        const val EXTRA_OPEN = "open"

        fun nightPending(context: Context): PendingIntent =
            PendingIntent.getBroadcast(
                context, NIGHT_REQUEST,
                Intent(context, BlockAlarmReceiver::class.java).setAction(ACTION_NIGHT),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        private const val NIGHT_REQUEST = 2230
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

        fun expiryPending(context: Context, a: ExpiryAlarm): PendingIntent {
            val i = Intent(context, BlockAlarmReceiver::class.java)
                .setAction(ACTION_EXPIRY)
                .putExtra(EXTRA_ID, a.id)
                .putExtra(EXTRA_TITLE, a.title)
                .putExtra(EXTRA_TEXT, a.text)
                .putExtra(EXTRA_END, a.end)
            return PendingIntent.getBroadcast(context, a.id.hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "作業ブロックの開始", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "タイムラインに配置した作業ブロックの開始時刻"
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_NIGHT, "夜の締めの通知", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "設定した時刻に夜の締めをお知らせします"
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_EXPIRY, "期限が近いとき", NotificationManager.IMPORTANCE_DEFAULT).apply {
                    description = "Claude ログインや接続トークンの有効期限"
                }
            )
        }
    }
}

/** 予約した時刻に通知を出す。再起動・正確なアラームの許可の変化では、覚えておいた予約を入れ直す */
class BlockAlarmReceiver : BroadcastReceiver() {
    private companion object {
        const val NIGHT_NOTIFICATION = 2230
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            AndroidBlockAlarms.ACTION_FIRE -> show(context, intent)
            AndroidBlockAlarms.ACTION_NIGHT -> {
                val alarms = AndroidBlockAlarms(context)
                if (alarms.nightPending()) night(context)
                alarms.scheduleNextNight()   // 次の日の分
            }
            AndroidBlockAlarms.ACTION_EXPIRY -> expiry(context, intent)
            Intent.ACTION_BOOT_COMPLETED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> AndroidBlockAlarms(context).restore()
        }
    }

    private fun night(context: Context) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        AndroidBlockAlarms.ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, 1,
            Intent(context, MainActivity::class.java)
                .putExtra(AndroidBlockAlarms.EXTRA_OPEN, "night")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, AndroidBlockAlarms.CHANNEL_NIGHT)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle("夜の締め")
            .setContentText("やり残しと日記を確認して、今日を締めくくりましょう")
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(NIGHT_NOTIFICATION, n)
    }

    private fun expiry(context: Context, intent: Intent) {
        val alarms = AndroidBlockAlarms(context)
        // 出せないときは「出した」と覚えない（許可すれば、次の朝に出る）
        if (!alarms.notificationsAllowed()) return
        val id = intent.getStringExtra(AndroidBlockAlarms.EXTRA_ID) ?: return
        val text = intent.getStringExtra(AndroidBlockAlarms.EXTRA_TEXT)
        AndroidBlockAlarms.ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, 2,
            Intent(context, MainActivity::class.java)
                .putExtra(AndroidBlockAlarms.EXTRA_OPEN, "settings")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(context, AndroidBlockAlarms.CHANNEL_EXPIRY)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(intent.getStringExtra(AndroidBlockAlarms.EXTRA_TITLE))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(id.hashCode(), n)
        alarms.markExpiryFired(id, intent.getStringExtra(AndroidBlockAlarms.EXTRA_END).orEmpty())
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
