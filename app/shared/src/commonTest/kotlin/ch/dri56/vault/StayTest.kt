package ch.dri56.vault

import androidx.compose.runtime.Composable
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.DiaryResponse
import ch.dri56.vault.data.api.Habits
import ch.dri56.vault.data.api.StayBody
import ch.dri56.vault.data.api.StayView
import ch.dri56.vault.data.calendar.CalEvent
import ch.dri56.vault.data.location.StayApi
import ch.dri56.vault.data.location.StayLog
import ch.dri56.vault.data.location.StayRecorder
import ch.dri56.vault.data.location.StayStore
import ch.dri56.vault.platform.Fix
import ch.dri56.vault.platform.LocationPlatform
import ch.dri56.vault.platform.OutboxScheduler
import ch.dri56.vault.ui.diary.DiaryItem
import ch.dri56.vault.ui.diary.buildTimeline
import ch.dri56.vault.ui.diary.stayNames
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime

private const val MIN = 60_000L

/** 架空の場所。東へ [east]・北へ [north] m */
private fun at(east: Int, north: Int = 0, acc: Double = 15.0, t: Long = Long.MAX_VALUE) = Fix(35.0 + north / 111_320.0, 135.0 + east / 91_187.0, acc, t)

private class FakeStays : StayStore, StayApi, LocationPlatform, OutboxScheduler {
    var saved: String? = null
    var now = 0L
    var offline = false
    /** 候補を返さない古い API */
    var oldApi = false
    var started = false
    var scheduled = 0
    val sent = mutableListOf<Pair<String, StayBody>>()
    val server = mutableMapOf<String, StayView>()

    override suspend fun loadStays() = saved
    override suspend fun saveStays(json: String) { saved = json }

    override suspend fun putStay(id: String, body: StayBody, key: String): ApiResult<StayView> {
        if (offline) return ApiResult.Failure("つながらない", retryable = true)
        sent += id to body
        val old = server[id]
        val (name, named) = when {
            old != null && (old.named || body.name == null) -> old.name to old.named
            body.name != null -> body.name to true
            else -> "試験駅" to false
        }
        return ApiResult.Ok(StayView(id, body.start, body.end, name, named, if (oldApi) null else emptyList()).also { server[id] = it })
    }

    override suspend fun renameStay(id: String, name: String, key: String): ApiResult<StayView> {
        if (offline) return ApiResult.Failure("つながらない", retryable = true)
        return ApiResult.Ok(server.getValue(id).copy(name = name, named = true).also { server[id] = it })
    }

    override fun allowed() = true
    override fun trouble(): String? = null
    @Composable
    override fun rememberPermission(background: Boolean, onResult: (Boolean) -> Unit): () -> Unit = {}
    override suspend fun current(precise: Boolean, maxAgeMs: Long): Fix? = null
    var starts = 0
    override fun start() { started = true; starts++ }
    override fun stop() { started = false }
    override fun scheduleWhenOnline() { scheduled++ }

    /** 時刻を決めていない位置は、今取ったものにする */
    fun Fix.now() = if (at == Long.MAX_VALUE) copy(at = now) else this

    fun recorder() = StayRecorder(this, this, this, this) { now }

    /** [t] 分に止まり、10分後に位置を取る */
    suspend fun stop(r: StayRecorder, t: Int, fix: Fix) {
        now = t * MIN
        if (r.still(now)) { now += 10 * MIN; r.arrived(fix.now()) }
    }

    /** [t] 分の定期の確認 */
    suspend fun check(r: StayRecorder, t: Int, fix: Fix?) {
        now = t * MIN
        r.checked(fix?.now())
    }

    /** [t] 分に動き始め、20分後に位置を取る */
    suspend fun leave(r: StayRecorder, t: Int, fix: Fix): Boolean {
        now = t * MIN
        if (!r.moved(now)) return false
        now += 20 * MIN
        return r.checkedAfterMove(fix.now())
    }

    fun times() = server.values.map { v -> Triple(minute(v.start), v.end?.let(::minute), v.name) }
    private fun minute(iso: String) = (kotlin.time.Instant.parse(iso).toEpochMilliseconds() / MIN).toInt()
}

class StayTest {
    @Test
    fun nothingIsRecordedUntilHomeIsKnown() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        r.turn(true)
        assertFalse(r.load().on)
        assertFalse(f.started)
        f.stop(r, 0, at(5000))
        assertTrue(f.sent.isEmpty() && r.load().stays.isEmpty())
    }

    @Test
    fun homeIsSentByNameOnly() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        r.setHome(at(0))
        r.turn(true)
        assertTrue(f.started)
        f.stop(r, 0, at(120))   // 自宅の近く
        assertFalse(f.leave(r, 60, at(3000)))
        f.stop(r, 90, at(5000))
        assertEquals(listOf(Triple(0, 60, "自宅"), Triple(90, null, "試験駅")), f.times())
        val home = f.sent.filter { it.second.name == "自宅" }
        assertEquals(2, home.size)   // 着いたときと離れたとき
        assertTrue(home.all { it.second.lat == null && it.second.lon == null && it.second.acc == null })
        assertEquals(5000 / 91_187.0 + 135.0, f.sent.last().second.lon)
        // 位置が粗くて自宅かどうか分からないときも、座標を送らない
        val g = FakeStays()
        g.recorder().also { it.setHome(at(0)); it.turn(true); g.stop(it, 0, at(900, acc = 1000.0)) }
        assertEquals("自宅", g.sent.single().second.name)
    }

    @Test
    fun movingNearbyContinuesTheStay() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        r.setHome(at(0))
        r.turn(true)
        f.stop(r, 0, at(5000))
        // 手に取っただけ: 20分後もそこで止まっている
        r.moved(30 * MIN)
        r.still(31 * MIN)
        f.now = 50 * MIN
        assertFalse(r.checkedAfterMove(at(5010, t = f.now)))
        assertNull(r.load().movedAt)
        // 近くで動き続けている間は、離れた時刻を後ろへ送る
        assertTrue(f.leave(r, 60, at(5030)))
        f.now = 100 * MIN
        assertFalse(r.checkedAfterMove(at(9000, t = f.now)))
        assertEquals(listOf(Triple(0, 80, "試験駅")), f.times())
        // 止まっているという知らせが重なっても、確かめ直さない・時刻を変えない
        f.stop(r, 200, at(5000))
        assertFalse(r.still(230 * MIN))
        assertEquals(200 * MIN, r.load().current?.start)
    }

    @Test
    fun arrivingElsewhereClosesTheStayBefore() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        r.setHome(at(0))
        r.turn(true)
        f.stop(r, 0, at(5000))
        r.moved(30 * MIN)
        f.stop(r, 38, at(7000))   // 20分たつ前に、次の場所で止まった
        assertEquals(listOf(Triple(0, 30, "試験駅"), Triple(38, null, "試験駅")), f.times())
        f.now = 60 * MIN
        r.turn(false)
        assertEquals(60, f.times().last().second)
        assertFalse(f.started)
        assertFalse(r.still(70 * MIN))
    }

    @Test
    fun comingBackAfterALongTimeIsANewStay() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        r.setHome(at(0))
        r.turn(true)
        f.stop(r, 0, at(0))
        // 出ている間、位置が一度も取れなかった
        r.moved(30 * MIN)
        f.stop(r, 200, at(5))
        assertEquals(listOf(Triple(0, 30, "自宅"), Triple(200, null, "自宅")), f.times())
        // 短い外出は続き
        r.moved(300 * MIN)
        f.stop(r, 315, at(5))
        assertEquals(2, f.times().size)
    }

    @Test
    fun oldPositionsAreNotTakenAsNow() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        r.setHome(at(0))
        r.turn(true)
        f.stop(r, 100, at(5000, t = 90 * MIN))   // 着く前の位置
        assertTrue(r.load().stays.isEmpty())
        f.stop(r, 101, at(5000, t = 102 * MIN))   // 着いてすぐの位置（もう止まっているので、時刻は最初のまま）
        assertEquals(100 * MIN, r.load().current?.start)
        // 動く前の位置・取れなかったときは、離れたかどうかを決めない
        assertTrue(f.leave(r, 130, at(5000, t = 125 * MIN)))
        assertTrue(r.checkedAfterMove(null))
        assertEquals(130 * MIN, r.load().movedAt)
        // 動き始めた後の位置なら、そのときまでは居たと分かる
        assertTrue(r.checkedAfterMove(at(5000, t = 140 * MIN)))
        assertEquals(140 * MIN, r.load().movedAt)
    }

    /** 知らせが一度も来なくても、15分ごとの確認で始まりと終わりが決まる */
    @Test
    fun checksFindStaysWithoutNotices() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        r.setHome(at(0))
        r.turn(true)
        f.check(r, 0, at(5000))
        f.check(r, 5, at(5000))
        assertTrue(f.sent.isEmpty())
        f.check(r, 15, at(5020))
        assertEquals(listOf(Triple(0, null, "試験駅")), f.times())
        f.check(r, 30, at(5000))
        // 位置が1回飛んだだけでは区切らない
        f.check(r, 45, at(9000))
        f.check(r, 60, at(5000))
        assertEquals(1, f.times().size)
        // 粗い位置・取れなかったとき・古い位置では決めない
        f.check(r, 75, at(9000, acc = 900.0))
        f.check(r, 80, null)
        f.check(r, 85, at(9000, t = 50 * MIN))
        assertNull(r.load().passing)
        // 移動中は始めない。離れた時刻は、最後に居るのを確かめた時刻
        f.check(r, 90, at(7000))
        f.check(r, 105, at(12000))
        f.check(r, 120, at(20000))
        assertEquals(listOf(Triple(0, 60, "試験駅")), f.times())
        f.check(r, 135, at(20000))
        assertEquals(Triple(120, null, "試験駅"), f.times().last())
    }

    /** 動いた知らせだけ抜けても、次の場所の止まった知らせを受けられる */
    @Test
    fun lostMoveNoticeDoesNotBlockTheNextStop() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        r.setHome(at(0))
        r.turn(true)
        f.stop(r, 0, at(5000))
        f.check(r, 30, at(5000))
        f.check(r, 45, at(8000))
        f.check(r, 60, at(12000))
        f.stop(r, 65, at(15000))
        assertEquals(listOf(Triple(0, 30, "試験駅"), Triple(65, null, "試験駅")), f.times())
        // 知らせと確認の両方で見ても、二重にならない
        f.check(r, 90, at(15010))
        assertEquals(2, f.times().size)
        // 動いた知らせがあれば、確認1回で終わり、その時刻になる
        r.moved(100 * MIN)
        f.check(r, 106, at(19000))
        assertEquals(100, f.times().last().second)
    }

    /** 確認で先に見ていれば、始まりはそのとき。ずっと前に通っただけなら、止まったとき */
    @Test
    fun arrivalUsesAnEarlierCheckOnlyIfRecent() = runTest {
        for ((seen, start) in listOf(85 to 85, 10 to 90)) {
            val f = FakeStays()
            val r = f.recorder()
            r.setHome(at(0))
            r.turn(true)
            f.check(r, seen, at(5000))
            f.stop(r, 90, at(5000))
            assertEquals(listOf(Triple(start, null, "試験駅")), f.times())
        }
    }

    /** 次の店で止まる前に取った位置では、まだ前の場所にいるとしない */
    @Test
    fun positionBeforeStoppingDoesNotContinueTheStay() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        r.setHome(at(0))
        r.turn(true)
        f.stop(r, 0, at(5000))
        r.moved(100 * MIN)
        r.still(110 * MIN)
        f.now = 120 * MIN
        assertTrue(r.checkedAfterMove(at(5000, t = 103 * MIN)))
        assertEquals(103 * MIN, r.load().movedAt)
        f.now = 121 * MIN
        r.arrived(at(5600, t = 120 * MIN))
        assertEquals(listOf(Triple(0, 103, "試験駅"), Triple(110, null, "試験駅")), f.times())
    }

    @Test
    fun quietNoticesAreRegisteredAgainAndLogged() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        f.check(r, 0, at(5000))
        assertTrue(r.load().events.isEmpty())   // 記録していなければ何も残さない
        r.setHome(at(0))
        r.turn(true)
        f.check(r, 60, at(5000))
        assertEquals(1, f.starts)
        f.check(r, 130, null)
        assertEquals(2, f.starts)
        f.check(r, 145, at(5000))
        assertEquals(2, f.starts)
        val lines = r.load().events.map { it.text }
        assertTrue("確認: 位置が取れなかった" in lines)
        assertEquals("確認: 誤差15m・0分前の位置 → とどまっている", lines.last())
        repeat(500) { r.note("$it") }
        assertEquals(400, r.load().events.size)
    }

    @Test
    fun correctedNamesAreUsedNextTime() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        r.setHome(at(0))
        r.turn(true)
        f.stop(r, 0, at(5000))
        f.leave(r, 30, at(7000))
        f.stop(r, 60, at(5010))
        f.leave(r, 90, at(7000))
        assertTrue(r.rename(r.load().stays[0].id, "いつもの店") is ApiResult.Ok)
        // まだ名前のない前の記録も、次に行ったときも同じ名前になる。少し離れた店には付かない
        f.stop(r, 120, at(4990))
        f.leave(r, 150, at(7000))
        f.stop(r, 180, at(5200))
        assertEquals(listOf("いつもの店", "いつもの店", "いつもの店", "試験駅"), f.times().map { it.third })
        // ほかの端末で直した名前も、日記を読んだときに覚える
        val id = r.load().stays.last().id
        f.renameStay(id, "本屋", "k")
        r.absorb(f.server.values.toList())
        assertEquals(listOf("自宅", "いつもの店", "本屋"), r.load().places.map { it.name })
        // 自宅の記録を直しても、自宅の登録は変わらない
        f.leave(r, 210, at(7000))
        f.stop(r, 240, at(0))
        r.rename(r.load().stays.last().id, "隣の家")
        assertEquals("自宅", r.load().home?.name)
        assertEquals("隣の家", f.times().last().third)
    }

    @Test
    fun oldHomeStaysHidden() {
        val log = StayLog().withHome(at(0)).withHome(at(20))
        assertEquals(1, log.places.size)   // 同じ場所での登録し直し
        val moved = log.withHome(at(9000)).turned(true, 0).still(0).arrived(at(10, t = 10 * MIN), 10 * MIN, "a")
        assertEquals("前の自宅", moved.current?.name)
    }

    @Test
    fun unsentStaysAreSentLater() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        r.setHome(at(0))
        r.turn(true)
        f.offline = true
        f.stop(r, 0, at(5000))
        assertEquals(1, f.scheduled)
        assertFalse(r.send())
        assertNotNull(r.problem.value)
        // アプリが止められても、置いてあるものから続ける
        f.offline = false
        val again = f.recorder()
        assertTrue(again.send())
        assertEquals(listOf(Triple(0, null, "試験駅")), f.times())
        val n = f.sent.size
        again.send()
        assertEquals(n, f.sent.size)   // 送ったものは送り直さない
    }

    @Test
    fun oldStaysAreNamedAgainOnce() = runTest {
        val f = FakeStays()
        val r = f.recorder()
        r.setHome(at(0))
        r.turn(true)
        f.stop(r, 0, at(0))
        f.leave(r, 30, at(5000))
        f.stop(r, 60, at(5000))
        // 前の版の記録には naming がない
        f.saved = assertNotNull(f.saved).replace(Regex(",?\"naming\":\\d+"), "")
        f.sent.clear()
        // API がまだ古い間に更新しても、API が新しくなってからもう一度送る
        f.oldApi = true
        f.recorder().also { it.resume(); it.send() }
        assertEquals(1, f.sent.size)
        f.oldApi = false
        f.scheduled = 0
        f.sent.clear()
        val again = f.recorder()
        again.resume()
        assertEquals(1, f.scheduled)
        again.send()
        assertEquals(listOf(null), f.sent.map { it.second.name })   // 自宅は送り直さない
        f.recorder().resume()
        assertEquals(1, f.scheduled)   // 1回だけ
    }

    @Test
    fun namesToChooseFrom() {
        fun t(h: Int, m: Int = 0) = LocalDateTime(2026, 12, 21, h, m)
        fun event(title: String, from: LocalDateTime, to: LocalDateTime, where: String? = null) =
            CalEvent("c", title, false, from, to, location = where)
        val stay = StayView("a", "2026-12-21T13:54:00+09:00", "2026-12-21T15:30:00+09:00", "北町（北駅 付近）", candidates = listOf("喫茶いち", "食堂"))
        val events = listOf(
            CalEvent("c", "終日の予定", true),
            event("映画", t(11), t(14), "試験シネマ"),                       // 重なりが短い
            event("打ち合わせ", t(14), t(15), "https://example.com/x"),       // オンライン
            event("予約", t(14), t(15), "食堂, 日本、〒000-0000 試験市"),
            event("買い物", t(15), t(16)),
        )
        assertEquals(listOf("食堂", "買い物", "喫茶いち"), stayNames(stay, events, t(20)))
        // まだいる場所は、今までの重なりで見る（この後の予定は出さない）
        assertEquals(listOf("喫茶いち", "食堂"), stayNames(stay.copy(end = null), events, t(13, 58)))
        assertEquals(listOf("喫茶いち"), stayNames(stay.copy(name = "食堂"), emptyList(), t(20)))
    }

    @Test
    fun staysAreInTheDiary() {
        val d = DiaryResponse(
            date = "2026-12-21",
            habits = Habits(wake = "08:00"),
            stays = listOf(
                StayView("a", "2026-12-20T22:00:00+09:00", "2026-12-21T09:00:00+09:00", "自宅", true),
                StayView("b", "2026-12-21T17:07:00+09:00", "2026-12-21T22:00:00+09:00", "試験駅"),
                StayView("c", "2026-12-22T00:30:00+09:00", null, "自宅", true),
            ),
        )
        val rows = buildTimeline(d).map { it as DiaryItem.Auto }
        assertEquals(
            listOf("null 自宅（以前から継続〜09:00）", "08:00 起床", "17:07 試験駅〜22:00", "00:30 自宅"),
            rows.map { "${it.time} ${it.text}" },
        )
        assertEquals("b", rows[2].stay?.id)
        // ずっと同じ場所にいる日
        val all = buildTimeline(d.copy(date = "2026-12-23", habits = Habits(), stays = d.stays.takeLast(1)))
        assertEquals("自宅（以前から継続）", (all.single() as DiaryItem.Auto).text)
    }
}
