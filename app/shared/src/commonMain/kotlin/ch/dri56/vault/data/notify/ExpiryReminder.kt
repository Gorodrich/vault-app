package ch.dri56.vault.data.notify

import ch.dri56.vault.data.JST
import ch.dri56.vault.data.api.ClaudeSignIn
import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.platform.BlockAlarms
import ch.dri56.vault.platform.ExpiryAlarm
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

// 期限が近いことの通知（要件 2「設定」の期限・4.50）。日数は設定の「期限」の赤い表示と同じ

/** Claude のログイン: 10日前（Claude Code 自身が警告を出し始める時期）と3日前 */
internal val SIGN_IN_NOTICE_DAYS = listOf(10, 3)

/** 接続のトークン: 1か月前 */
internal val TOKEN_NOTICE_DAYS = listOf(30)

/** サービストークンの長さ。Cloudflare の既定は 8760 時間 = 365日 */
private const val TOKEN_DAYS = 365

/** 出す時刻（日本時間） */
private val NOTICE_TIME = LocalTime(9, 0)

/** 期限の日がこれより大きく動いたら、更新されたとみなす（ログインの期限は幅で返り、読むたびに少し動きうるため） */
private const val SAME_EXPIRY_DAYS = 7

private val DATE = Regex("""\d{4}-\d{2}-\d{2}""")

/**
 * ログインの終わりの幅（早い日 to 遅い日）。`between 2026-12-21 and 2026-12-24 (…Z)` のように幅で返る。
 * 読めなければ null
 */
internal fun signInDates(s: ClaudeSignIn?): Pair<LocalDate, LocalDate>? {
    if (s == null) return null
    val until = s.until?.let { runCatching { Instant.parse(it).toLocalDateTime(JST).date }.getOrNull() }
    val written = DATE.findAll(s.text.substringBefore("(")).mapNotNull { runCatching { LocalDate.parse(it.value) }.getOrNull() }.toList()
    val dates = written + listOfNotNull(until)
    return if (dates.isEmpty()) null else dates.min() to dates.max()
}

/** 接続のトークンの終わり。発行日から1年で数える。発行日がない・読めなければ null */
internal fun tokenEnd(issuedOn: String): LocalDate? =
    runCatching { LocalDate.parse(issuedOn.trim()) }.getOrNull()?.plus(DatePeriod(days = TOKEN_DAYS))

/**
 * 1つの期限の予約を選ぶ。[days] 日前の朝9時に出す。
 * もう過ぎた分は、いちばん期限に近い1つだけを次の朝9時に出す（後から期限が分かった・電源が切れていた、のとき）。
 * [fired] は出した通知の id → そのときの期限。同じ期限の同じ通知は二度出さない
 */
internal fun expiryAlarms(
    kind: String,
    title: String,
    end: LocalDate,
    days: List<Int>,
    fired: Map<String, LocalDate>,
    now: Instant,
    text: (left: Int) -> String,
): List<ExpiryAlarm> {
    fun id(d: Int) = "$kind-$d"
    fun at(day: LocalDate) = LocalDateTime(day, NOTICE_TIME).toInstant(JST)
    fun done(d: Int) = fired[id(d)]?.let { abs(it.daysUntil(end)) <= SAME_EXPIRY_DAYS } == true

    val today = now.toLocalDateTime(JST).date
    val nextMorning = if (now < at(today)) today else today + DatePeriod(days = 1)
    val (late, coming) = days.sorted().partition { at(end - DatePeriod(days = it)) <= now }
    val planned = coming.map { it to end - DatePeriod(days = it) }
    // 次の段が同じ朝に出るなら、それに任せる
    val catchUp = late.firstOrNull()?.takeIf { planned.none { (_, day) -> day == nextMorning } }?.let { it to nextMorning }
    return (listOfNotNull(catchUp) + planned)
        .filter { (d, day) -> !done(d) && day <= end }
        .map { (d, day) -> ExpiryAlarm(id(d), title, text(day.daysUntil(end)), at(day).toEpochMilliseconds(), end.toString()) }
}

private fun left(n: Int) = if (n <= 0) "今日" else "あと $n 日"
private fun md(d: LocalDate) = "${d.month.ordinal + 1}/${d.day}"

/** 期限が近いことの通知の予約を、いま分かっている期限に合わせる */
class ExpiryReminder internal constructor(
    private val settings: SettingsRepository,
    private val alarms: BlockAlarms,
) {
    private val lock = Mutex()

    /**
     * アプリを開いた・設定を変えた・API の状態を読んだときに呼ぶ。
     * [signIn] は今読めたログインの期限（読んでいない・読めなければ null。前に読めた値を使う）
     */
    suspend fun sync(signIn: ClaudeSignIn? = null) = lock.withLock {
        if (signInDates(signIn) != null) settings.saveSignIn(signIn!!)
        if (!settings.expiryNotify.first()) {
            alarms.replaceExpiry(emptyList())
            return@withLock
        }
        val now = Clock.System.now()
        val fired = alarms.expiryFired().mapNotNull { (id, end) -> runCatching { id to LocalDate.parse(end) }.getOrNull() }.toMap()
        val claude = signInDates(settings.lastSignIn())?.let { (first, last) ->
            val range = if (first == last) md(first) else "${md(first)}〜${md(last)}"
            expiryAlarms("sign-in", "Claude ログインの期限が近づいています", first, SIGN_IN_NOTICE_DAYS, fired, now) {
                "${left(it)}（$range）。常時稼働機で /login してください"
            }
        }
        val token = tokenEnd(settings.loadForm().tokenIssuedOn)?.let { end ->
            expiryAlarms("token", "接続トークンの期限が近づいています", end, TOKEN_NOTICE_DAYS, fired, now) {
                "${left(it)}（${md(end)}）。Cloudflare で更新し、設定の値と発行日を変更してください"
            }
        }
        alarms.replaceExpiry(claude.orEmpty() + token.orEmpty())
    }
}
