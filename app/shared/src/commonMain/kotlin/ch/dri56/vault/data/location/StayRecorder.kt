package ch.dri56.vault.data.location

import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.StayBody
import ch.dri56.vault.data.api.StayView
import ch.dri56.vault.platform.Fix
import ch.dri56.vault.platform.LocationPlatform
import ch.dri56.vault.platform.OutboxScheduler
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

/** 記録の置き場所（中身は暗号化して置く。SettingsRepository） */
interface StayStore {
    suspend fun loadStays(): String?
    suspend fun saveStays(json: String)
}

/** とどまった場所の API（server の routers/stays.py） */
interface StayApi {
    suspend fun putStay(id: String, body: StayBody, key: String): ApiResult<StayView>
    suspend fun renameStay(id: String, name: String, key: String): ApiResult<StayView>
}

/** とどまった場所を記録して API に送る（要件 4.52）。登録してある場所は、名前だけを送る */
class StayRecorder internal constructor(
    private val store: StayStore,
    private val api: StayApi,
    private val platform: LocationPlatform,
    private val scheduler: OutboxScheduler,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Mutex()
    private val sending = Mutex()
    private val _log = MutableStateFlow<StayLog?>(null)

    /** 今の状態（読むまでは null） */
    val log: StateFlow<StayLog?> = _log

    /** 送れていないわけ（送れたら null） */
    val problem = MutableStateFlow<String?>(null)

    suspend fun load(): StayLog = lock.withLock { read() }

    private suspend fun read(): StayLog = _log.value
        ?: (store.loadStays()?.let { runCatching { json.decodeFromString<StayLog>(it) }.getOrNull() } ?: StayLog()).also { _log.value = it }

    private suspend fun change(f: (StayLog) -> StayLog): StayLog = lock.withLock {
        val old = read()
        val new = f(old)
        if (new != old) {
            store.saveStays(json.encodeToString(new))
            _log.value = new
        }
        new
    }

    /** アプリの起動・端末の再起動・更新の後。記録していれば、知らせの登録をやり直す */
    suspend fun resume() {
        val s = change { it.renaming() }
        if (s.on) platform.start()
        if (s.stays.any { !it.sent }) scheduler.scheduleWhenOnline()
    }

    /** 止まった。true なら、10分後に位置を取って [arrived] を呼ぶ */
    suspend fun still(at: Long): Boolean = change { if (it.on) it.still(at) else it }.needsArrivalCheck

    /** 動いた。true なら、しばらくして位置を取って [checkedAfterMove] を呼ぶ */
    suspend fun moved(at: Long): Boolean = change { if (it.on) it.moved(at) else it }.let { it.on && it.current != null }

    @OptIn(ExperimentalUuidApi::class)
    /** false なら、止まる前の位置だったので決められない（取り直して、また呼ぶ） */
    suspend fun arrived(fix: Fix): Boolean {
        val s = change { it.arrived(fix, now(), Uuid.random().toString()) }
        send()
        return !s.needsArrivalCheck
    }

    /** true なら、まだ離れたと決まっていないので、もう一度しばらくして呼ぶ。[fix] が null なら位置が取れなかった */
    suspend fun checkedAfterMove(fix: Fix?): Boolean {
        val s = change { if (fix == null) it else it.checkedAfterMove(fix) }
        send()
        return s.on && s.movedAt != null
    }

    suspend fun turn(on: Boolean) {
        val s = change { it.turned(on, now()) }
        if (s.on) platform.start() else platform.stop()
        send()
    }

    suspend fun setHome(fix: Fix) {
        change { it.withHome(fix) }
        send()
    }

    suspend fun forget(place: Place) {
        change { it.without(place) }
    }

    /** 名前を直す。この端末の記録なら、その場所の名前として覚える */
    @OptIn(ExperimentalUuidApi::class)
    suspend fun rename(id: String, name: String): ApiResult<StayView> {
        val r = api.renameStay(id, name, Uuid.random().toString())
        if (r is ApiResult.Ok) {
            change { it.learned(id, r.value.name) }
            send()
        }
        return r
    }

    /** ほかの端末で直した名前が届いたら、覚える（日記を読んだとき） */
    suspend fun absorb(stays: List<StayView>) {
        if (learn(stays)) send()
    }

    private suspend fun learn(stays: List<StayView>): Boolean {
        var learned = false
        change { log ->
            stays.fold(log) { l, v ->
                if (v.named && l.stays.any { it.id == v.id && it.name == null }) l.learned(v.id, v.name).also { learned = true } else l
            }
        }
        return learned
    }

    /** まだ送っていない記録を送る。つながらなければ、つながったときに送るよう頼んで false */
    suspend fun send(): Boolean = sending.withLock {
        for (s in load().stays.filterNot { it.sent }) {
            when (val r = api.putStay(s.id, s.body(), key(s))) {
                is ApiResult.Ok -> {
                    change { l ->
                        // API がまだ古ければ、名前の引き直しは済んでいない。次に開いたときにもう一度送る
                        val naming = if (s.name == null && r.value.candidates == null) 0 else l.naming
                        l.copy(stays = l.stays.map { if (it == s) it.copy(sent = true) else it }, naming = naming)
                    }
                    problem.value = null
                    learn(listOf(r.value))   // 送り直しがあれば、次に送るときに任せる
                }
                is ApiResult.Failure -> {
                    problem.value = r.message
                    // 断られたもの1件で、後の記録まで止めない
                    if (r.retryable) {
                        scheduler.scheduleWhenOnline()
                        return@withLock false
                    }
                }
                is ApiResult.Conflict -> problem.value = r.message
                ApiResult.NotConfigured -> { problem.value = "接続が入っていない"; return@withLock true }
            }
        }
        true
    }

    private fun key(s: Stay) = "${s.id}-${s.end ?: 0}"
}

/** 送る形。名前が分かっていれば、座標は入れない */
internal fun Stay.body() = StayBody(
    start = Instant.fromEpochMilliseconds(start).toString(),
    end = end?.let { Instant.fromEpochMilliseconds(it).toString() },
    name = name,
    lat = lat.takeIf { name == null },
    lon = lon.takeIf { name == null },
    acc = acc.takeIf { name == null },
)
