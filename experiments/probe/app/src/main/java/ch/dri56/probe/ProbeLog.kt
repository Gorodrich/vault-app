package ch.dri56.probe

import android.app.usage.UsageStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 試験の記録。端末内の filesDir/probe.csv に1行ずつ足す。
 * 列: 端末の時刻, 種類, 連番, 送った時刻, 遅れ(ms), 画面がついているか, Doze 中か, 電池(%), 充電中か, 通信, 段, 詳細
 * 種類: fcm（受信）・token・activity（行動の変化）・stay（とどまった場所）・heartbeat（生きているか）・boot・start ほか
 */
object ProbeLog {
    const val FILE_NAME = "probe.csv"
    private const val HEADER =
        "device_time,kind,seq,sent_at,delay_ms,interactive,idle,battery,charging,network,bucket,detail"
    private val formatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    fun file(context: Context) = File(context.filesDir, FILE_NAME)

    @Synchronized
    fun write(
        context: Context,
        kind: String,
        seq: String = "",
        sentAtMillis: Long? = null,
        detail: String = "",
    ) {
        val now = System.currentTimeMillis()
        val s = DeviceState.read(context)
        val f = file(context)
        if (!f.exists()) f.writeText(HEADER + "\n")
        val cells = listOf(
            iso(now),
            kind,
            seq,
            sentAtMillis?.let { iso(it) } ?: "",
            sentAtMillis?.let { (now - it).toString() } ?: "",
            s.interactive.toString(),
            s.idle.toString(),
            s.battery.toString(),
            s.charging.toString(),
            s.network,
            bucketName(s.bucket),
            detail.replace(",", ";").replace("\n", " "),
        )
        f.appendText(cells.joinToString(",") + "\n")
    }

    /** 新しい順に n 行（見出しを除く）。 */
    fun tail(context: Context, n: Int): List<String> {
        val f = file(context)
        if (!f.exists()) return emptyList()
        return f.readLines().drop(1).takeLast(n).reversed()
    }

    fun iso(millis: Long): String =
        OffsetDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault()).format(formatter)

    fun bucketName(bucket: Int): String = when (bucket) {
        UsageStatsManager.STANDBY_BUCKET_ACTIVE -> "active"
        UsageStatsManager.STANDBY_BUCKET_WORKING_SET -> "working_set"
        UsageStatsManager.STANDBY_BUCKET_FREQUENT -> "frequent"
        UsageStatsManager.STANDBY_BUCKET_RARE -> "rare"
        UsageStatsManager.STANDBY_BUCKET_RESTRICTED -> "restricted"
        else -> bucket.toString()
    }
}

/** 記録の各行に添える端末の状態。 */
data class DeviceState(
    val interactive: Boolean,
    val idle: Boolean,
    val battery: Int,
    val charging: Boolean,
    val network: String,
    val bucket: Int,
) {
    companion object {
        fun read(context: Context): DeviceState {
            val pm = context.getSystemService(PowerManager::class.java)
            val bm = context.getSystemService(BatteryManager::class.java)
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val usm = context.getSystemService(UsageStatsManager::class.java)
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            val network = when {
                caps == null -> "none"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
                else -> "other"
            }
            return DeviceState(
                interactive = pm.isInteractive,
                idle = pm.isDeviceIdleMode,
                battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
                charging = bm.isCharging,
                network = network,
                bucket = usm.appStandbyBucket,
            )
        }
    }
}
