package ch.dri56.vault.data.location

import ch.dri56.vault.platform.Fix
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlinx.serialization.Serializable

/** 端末に登録してある場所。座標は端末の外に出さない。名前だけを送る */
@Serializable
data class Place(val name: String, val lat: Double, val lon: Double, val home: Boolean = false)

/** とどまった記録。時刻は epoch ミリ秒。end が null ならまだいる */
@Serializable
data class Stay(
    val id: String,
    val start: Long,
    val end: Long? = null,
    val lat: Double,
    val lon: Double,
    val acc: Double,
    /** 登録してある場所の名前。一度入ったら消さない（入っていれば、座標は送らない） */
    val name: String? = null,
    /** 今の形を API に送ったか */
    val sent: Boolean = false,
)

/** 今の場所の外で見た位置。同じところでもう一度見たら、そこにとどまっているとみなす */
@Serializable
data class Seen(val lat: Double, val lon: Double, val acc: Double, val at: Long)

/** 記録の様子の1行（抜けたときに原因を調べるため）。座標は入れない。端末の外に送らない */
@Serializable
data class StayEvent(val at: Long, val text: String)

const val HOME_NAME = "自宅"

/** 自宅とみなす距離（m。これに位置の誤差を足す）。住所を出さないことを優先して、広めに取る */
private const val HOME_RADIUS = 150.0

/** 本人が名前を付けた、ほかの場所。隣の店まで同じ名前にしないよう狭くする */
private const val PLACE_RADIUS = 50.0

/** 前と同じ場所にいるとみなす距離（m。これに誤差を足す） */
private const val SAME_RADIUS = 150.0

private const val KEEP_MS = 30L * 24 * 60 * 60_000

/** 動き始めてからここまで一度も居るのを確かめられず、また同じ場所で止まったら、出かけて戻ったとみなす */
private const val AWAY_MS = 60L * 60_000

/** 止まってから、ここまで動かなければ「とどまった」とする */
const val STAY_MS = 10L * 60_000

/** 定期の確認で、これより粗い位置は使わない（m） */
const val ROUGH = 200.0

/** 動いた知らせがないときは、外にいる位置をこれだけ空けて2回見てから離れたとする（位置の飛び1回で区切らない） */
private const val TWICE_MS = 5L * 60_000

/** 止まった知らせを、定期の確認で見つけた場所の始まりに使ってよい差 */
private const val STILL_NEAR_MS = 20L * 60_000

private const val KEEP_EVENTS = 400

/** API の名前の付け方を変えたら増やす。1: 町名と駅を並べる・候補を残す（2026-12-24） */
internal const val NAMING = 1

internal fun metres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
    hypot((lat2 - lat1) * 111_320.0, (lon2 - lon1) * 111_320.0 * cos(lat1 * PI / 180))

/**
 * 記録の状態と、その進め方（要件 4.52）。端末のことは知らない（試験できるように、時刻と位置は渡してもらう）。
 *
 * 止まった（[still]）→ 10分たっても止まっていれば位置を取る（[arrived]）→ 動いた（[moved]）→ 20分たってまだ離れていれば終わりにする（[checkedAfterMove]）。
 * 手に取っただけ・近くを歩いただけのときは続きとして扱う。離れた時刻は、動き始めた時刻にする。
 *
 * 知らせは来ないことがある（2026-12-26 に4時間半抜けた）ので、15分ごとの確認（[checked]）でも始め・終わりを決める。
 */
@Serializable
data class StayLog(
    /** 記録するか。自宅を登録するまでオンにできない */
    val on: Boolean = false,
    val places: List<Place> = emptyList(),
    /** 古い順。30日で消す */
    val stays: List<Stay> = emptyList(),
    val still: Boolean = false,
    val stillAt: Long? = null,
    /** 今の場所から動き始めた時刻（まだ離れたとは決まっていない） */
    val movedAt: Long? = null,
    /** 今の場所にいると最後に確かめた時刻 */
    val seenAt: Long? = null,
    /** 名前の付け方の版（[NAMING]）。古ければ [renaming] で前の記録も引き直してもらう */
    val naming: Int = 0,
    /** 今の場所の外で最初に見た位置 */
    val passing: Seen? = null,
    /** 止まった・動いたの知らせを最後に受けた（登録し直した）時刻 */
    val heardAt: Long = 0,
    /** 記録の様子。古い順 */
    val events: List<StayEvent> = emptyList(),
) {
    val home: Place? get() = places.firstOrNull { it.home }
    val current: Stay? get() = stays.lastOrNull()?.takeIf { it.end == null }

    /** 止まった。同じ知らせが重ねて来ても、最初の時刻を残す */
    fun still(at: Long): StayLog = if (still) this else copy(still = true, stillAt = at)

    /** 止まったあと、位置を取って確かめる必要があるか */
    val needsArrivalCheck: Boolean get() = on && still && (current == null || movedAt != null)

    fun moved(at: Long): StayLog = copy(still = false, stillAt = null, movedAt = if (current == null) null else movedAt ?: at)

    /** 止まって10分たった。同じ場所なら続き、違えば前を終わりにして新しく始める */
    fun arrived(fix: Fix, now: Long, id: String): StayLog {
        if (!on || !still || fix.at < (stillAt ?: 0L) - 60_000) return this   // 止まる前の位置では、着いた場所が分からない
        // 動き始めてから長くたっていれば、戻ってきたところ（途中で離れたことを確かめられなかった）
        val away = movedAt != null && (stillAt ?: now) - movedAt > AWAY_MS
        if (current?.isAt(fix) == true && !away) return copy(movedAt = null, seenAt = now, passing = null)
        val since = stillAt ?: (now - STAY_MS)
        // 定期の確認で先に見ていれば、そのときにはもう着いていた（ずっと前に通っただけのものは使わない）
        val seen = passing?.takeIf { it.isNear(fix) && since - it.at <= AWAY_MS }?.at ?: since
        return closed().started(fix, minOf(since, seen), now, id)
    }

    /**
     * 15分ごとの確認。知らせが来なくても、同じ場所を10分以上空けて2回見たら始まり、外にいれば終わりにする。
     * 位置は何分か前のものが返ることがあるので、時刻はいつも [Fix.at] で見る。
     */
    fun checked(fix: Fix, now: Long, id: String): StayLog {
        if (!on || fix.acc > ROUGH) return this
        val c = current ?: return settling(fix, now, id)
        if (fix.at <= maxOf(seenAt ?: c.start, movedAt ?: 0L)) return this   // もう分かっていることより前の位置
        if (c.isAt(fix)) {
            // 長く確かめられなかった後なら、戻ってきたところ（arrived と同じ）
            if (movedAt != null && fix.at - movedAt > AWAY_MS) return closed().copy(passing = null).settling(fix, now, id)
            return copy(movedAt = if (movedAt == null || stoppedBy(fix)) null else fix.at, seenAt = fix.at, passing = null)
        }
        if (movedAt == null) {
            if (passing == null) return copy(passing = fix.seen())
            if (fix.at - passing.at < TWICE_MS) return this
        }
        val left = closed()
        // 動いた知らせが抜けていたら、前の場所で止まった時刻が残っている。次の知らせを受けられるよう消す
        val stale = left.stillAt != null && left.stillAt <= (left.stays.last().end ?: 0L)
        return (if (stale) left.copy(still = false, stillAt = null) else left).settling(fix, now, id)
    }

    /** 今の場所がないとき。前に見た位置と同じところに10分以上いれば、始める */
    private fun settling(fix: Fix, now: Long, id: String): StayLog {
        val p = passing?.takeIf { it.isNear(fix) } ?: return copy(passing = fix.seen())
        if (fix.at - p.at < STAY_MS) return this
        val from = stillAt?.takeIf { still && it < p.at && p.at - it <= STILL_NEAR_MS } ?: p.at
        return started(fix, from, now, id).copy(seenAt = fix.at)
    }

    private fun started(fix: Fix, from: Long, now: Long, id: String): StayLog {
        val stay = Stay(id, maxOf(from, stays.lastOrNull()?.end ?: 0L), null, fix.lat, fix.lon, fix.acc, nameOf(fix.lat, fix.lon, fix.acc))
        return copy(stays = stays.filter { it.start > now - KEEP_MS } + stay, movedAt = null, seenAt = now, passing = null)
    }

    /** その位置を取ったとき、もう止まっていたか。止まる前の位置では、今もそこにいるとは言えない */
    private fun stoppedBy(fix: Fix) = still && fix.at >= (stillAt ?: 0L)

    /** 動き始めてしばらくたった。離れていれば終わりにする。近くにいてまだ動いているなら、位置を取った時刻から数え直す */
    fun checkedAfterMove(fix: Fix): StayLog {
        val c = current ?: return this
        if (movedAt == null || fix.at <= movedAt) return this   // 動き始める前の位置では何も分からない
        if (!c.isAt(fix)) return closed().copy(passing = if (fix.acc <= ROUGH) fix.seen() else null)
        return copy(movedAt = if (stoppedBy(fix)) null else fix.at, seenAt = fix.at, passing = null)
    }

    /** 今の場所を終わりにする */
    private fun closed(): StayLog {
        val c = current ?: return this
        val end = maxOf(movedAt ?: seenAt ?: c.start, c.start)
        return copy(stays = stays.dropLast(1) + c.copy(end = end, sent = false), movedAt = null, seenAt = null)
    }

    /** 記録を始める・やめる。やめたら、今の場所は今で終わりにする */
    fun turned(on: Boolean, now: Long): StayLog = when {
        on -> if (home == null) this else copy(on = true)
        else -> copy(seenAt = now).closed().copy(on = false, still = false, stillAt = null, passing = null)
    }

    /** ここを自宅にする。離れた場所に登録し直したときは、前の自宅の座標も送らないよう、名前を変えて残す */
    fun withHome(fix: Fix): StayLog {
        val old = home?.takeIf { metres(it.lat, it.lon, fix.lat, fix.lon) > HOME_RADIUS }
        val rest = places.filterNot { it.home } + listOfNotNull(old?.copy(name = "前の自宅", home = false))
        return copy(places = listOf(Place(HOME_NAME, fix.lat, fix.lon, home = true)) + rest).renamed()
    }

    /** 本人がその記録の名前を直した。その場所を登録し、次からも、まだ名前のない前の記録にも使う */
    fun learned(id: String, name: String): StayLog {
        val s = stays.firstOrNull { it.id == id } ?: return this
        val named = copy(stays = stays.map { if (it.id == id) it.copy(name = name) else it })
        val known = placeOf(s.lat, s.lon, s.acc)
        return when {
            known == null -> named.copy(places = places + Place(name, s.lat, s.lon)).renamed()
            known.home -> named   // 自宅の登録は変えない（この1件だけ直す）
            else -> named.copy(places = places.map { if (it == known) it.copy(name = name) else it })
        }
    }

    fun without(place: Place): StayLog = if (place.home) this else copy(places = places - place)

    /** 登録した場所に当たる、まだ名前のない記録に名前を入れて、送り直す */
    private fun renamed(): StayLog = copy(
        stays = stays.map { s -> if (s.name != null) s else nameOf(s.lat, s.lon, s.acc)?.let { s.copy(name = it, sent = false) } ?: s },
    )

    /** 名前の付け方が変わっていれば、一覧から引いた名前の記録を送り直す（端末には30日分の座標がある） */
    fun renaming(): StayLog = if (naming == NAMING) this else
        copy(naming = NAMING, stays = stays.map { if (it.name == null) it.copy(sent = false) else it })

    private fun placeOf(lat: Double, lon: Double, acc: Double): Place? {
        home?.let { if (metres(it.lat, it.lon, lat, lon) <= HOME_RADIUS + acc) return it }
        return places.filterNot { it.home }.map { it to metres(it.lat, it.lon, lat, lon) }
            .filter { it.second <= PLACE_RADIUS + minOf(acc, PLACE_RADIUS) }.minByOrNull { it.second }?.first
    }

    private fun nameOf(lat: Double, lon: Double, acc: Double): String? = placeOf(lat, lon, acc)?.name

    fun noted(at: Long, text: String): StayLog = copy(events = (events + StayEvent(at, text)).takeLast(KEEP_EVENTS))

    /** 今の場所からの距離（m）。今の場所がなければ null */
    internal fun distance(fix: Fix): Double? = current?.let { metres(it.lat, it.lon, fix.lat, fix.lon) }

    private fun Fix.seen() = Seen(lat, lon, acc, at)

    private fun Seen.isNear(fix: Fix) = metres(lat, lon, fix.lat, fix.lon) <= SAME_RADIUS + maxOf(acc, fix.acc)

    private fun Stay.isAt(fix: Fix) = metres(lat, lon, fix.lat, fix.lon) <= SAME_RADIUS + maxOf(acc, fix.acc)
}
