package ch.dri56.vault.desktop

import androidx.compose.runtime.Composable
import ch.dri56.vault.platform.BlockAlarm
import ch.dri56.vault.platform.BlockAlarms
import ch.dri56.vault.platform.ExpiryAlarm
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Properties
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** 通知を押したときに開くもの */
internal enum class Open { Window, Night, Settings, Chat }

internal data class Notice(val title: String, val text: String, val open: Open, val chatId: String? = null)

private val TOKYO = ZoneId.of("Asia/Tokyo")
private const val TICK_MS = 5_000L

/** これより遅れたら出さない（PC がスリープしていた間に始まったブロックなど） */
private const val BLOCK_LATE_MS = 10 * 60_000L
private const val NIGHT_LATE_MS = 60 * 60_000L

/**
 * ローカル通知（要件 4.28・4.29・4.50）の PC の側。アプリが動いている間だけ出す。
 * 数秒ごとに時計を見る（スリープの間は待ち時間が進まないので、予約した長さだけ待つ作りにはしない）。
 * ブロックと夜の締めの予約は、起動のたびに App が入れ直すので覚えない
 */
internal class DesktopAlarms(dir: File, private val clock: () -> Long = System::currentTimeMillis, private val notify: (Notice) -> Unit) : BlockAlarms {
    private val file = File(dir, "notify.properties")
    private val state = Properties().apply { if (file.exists()) file.inputStream().use(::load) }
    private var blocks = emptyList<BlockAlarm>()
    private var expiry = emptyList<ExpiryAlarm>()
    private var night: LocalTime? = null
    private var nextNight: ZonedDateTime? = null

    suspend fun run() {
        while (true) {
            tick()
            delay(TICK_MS)
        }
    }

    /** 時刻の来たものを出す */
    @Synchronized
    fun tick() {
        val now = clock()
        val (due, later) = blocks.partition { it.atMillis <= now }
        blocks = later
        due.filter { now - it.atMillis <= BLOCK_LATE_MS }.forEach { notify(Notice("▶ ${it.title}", it.text, Open.Window)) }

        val (ending, rest) = expiry.partition { it.atMillis <= now }
        expiry = rest
        ending.forEach {
            notify(Notice(it.title, it.text, Open.Settings))
            put("expiry.${it.id}", it.end)
        }

        nextNight?.let { at ->
            val late = now - at.toInstant().toEpochMilli()
            if (late < 0) return@let
            if (late <= NIGHT_LATE_MS && state.getProperty("nightDone") != activityDay(at).toString()) {
                notify(Notice("夜の締め", "やり残しと日記を確認して、今日を締めくくりましょう", Open.Night))
            }
            scheduleNight()
        }
    }

    @Synchronized
    override fun replaceAll(alarms: List<BlockAlarm>) {
        val now = clock()
        blocks = alarms.filter { it.atMillis > now }
    }

    @Synchronized
    override fun replaceExpiry(alarms: List<ExpiryAlarm>) {
        val now = clock()
        expiry = alarms.filter { it.atMillis > now }
    }

    @Synchronized
    override fun expiryFired(): Map<String, String> =
        state.stringPropertyNames().filter { it.startsWith("expiry.") }.associate { it.removePrefix("expiry.") to state.getProperty(it) }

    @Synchronized
    override fun setNightReminder(hour: Int?, minute: Int) {
        night = hour?.let { LocalTime.of(it, minute) }
        scheduleNight()
    }

    private fun scheduleNight() {
        val time = night
        val now = Instant.ofEpochMilli(clock()).atZone(TOKYO)
        nextNight = time?.let { t -> now.with(t).let { if (it.isAfter(now)) it else it.plusDays(1) } }
    }

    @Synchronized
    override fun markNightDone(day: String) = put("nightDone", day)

    private fun put(key: String, value: String) {
        if (state.getProperty(key) == value) return
        state[key] = value
        try { file.outputStream().use { state.store(it, null) } } catch (_: IOException) { }
    }

    // 許可を頼む仕組みは PC にはない（出さない設定は OS の側にある）
    override fun canExact() = true
    override fun notificationsAllowed() = true

    @Composable
    override fun rememberNotificationPermission(onResult: (Boolean) -> Unit): () -> Unit = { onResult(true) }

    override fun openExactAlarmSettings() = Unit
}

/** その時刻の活動日（朝4時より前は前の日） */
private fun activityDay(t: ZonedDateTime): LocalDate = (if (t.hour < 4) t.minusDays(1) else t).toLocalDate()

/** Linux の通知（libnotify の notify-send）。押されたら [onClick]。押せない古い版では、出すだけ */
internal suspend fun notifyLinux(n: Notice, onClick: () -> Unit) {
    withContext(Dispatchers.IO) {
        fun start(vararg extra: String) = ProcessBuilder(listOf("notify-send", "-a", "Vault", *extra, "--", n.title, n.text)).redirectErrorStream(true).start()
        try {
            val p = start("-A", "default=開く")
            // 古い版は -A を知らず、すぐ失敗で終わる
            if (p.waitFor(300, TimeUnit.MILLISECONDS) && p.exitValue() != 0) start()
            // 押されるまで終わらないので、別のスレッドで待つ（次の通知を止めない）
            else Thread {
                if (p.inputStream.bufferedReader().readText().trim() == "default") onClick()
            }.apply { isDaemon = true }.start()
        } catch (_: IOException) { }   // notify-send が入っていない
    }
}
