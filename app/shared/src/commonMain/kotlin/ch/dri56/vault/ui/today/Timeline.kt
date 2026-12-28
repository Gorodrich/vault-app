package ch.dri56.vault.ui.today

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ch.dri56.vault.data.DAY_START_HOUR
import ch.dri56.vault.data.JST
import ch.dri56.vault.data.calendar.Block
import ch.dri56.vault.data.calendar.CalEvent
import ch.dri56.vault.platform.ScrollBar
import ch.dri56.vault.ui.parts.secondaryClick
import ch.dri56.vault.ui.theme.AppIcons
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.minutes

/** 予定・ブロックの角 */
private val BLOCK_SHAPE = RoundedCornerShape(8.dp)
/** タイムラインの1時間の高さ */
internal val HOUR_HEIGHT: Dp = 56.dp
/** 活動日の長さ（分）。朝4時から次の朝4時まで */
internal const val DAY_MINUTES = 24 * 60
/** 置く・長さを変えるときの刻み（分） */
internal const val SNAP = 15
/** 帯から置いたブロックの最初の長さ（要件 2: 最初は1時間） */
internal const val DEFAULT_BLOCK_MINUTES = 60

/** 活動日 [day] の朝4時からの分（範囲の外は 0〜DAY_MINUTES に丸める） */
internal fun minuteOf(day: LocalDate, t: LocalDateTime): Int {
    val m = day.daysUntil(t.date) * DAY_MINUTES + t.hour * 60 + t.minute - DAY_START_HOUR * 60
    return m.coerceIn(0, DAY_MINUTES)
}

/** 活動日 [day] の朝4時から [minute] 分の日時（日本時間） */
internal fun timeAt(day: LocalDate, minute: Int): LocalDateTime =
    (day.atTime(LocalTime(DAY_START_HOUR, 0)).toInstant(JST) + minute.minutes).toLocalDateTime(JST)

internal fun snap(minute: Int): Int = ((minute.toFloat() / SNAP).roundToInt() * SNAP).coerceIn(0, DAY_MINUTES)

/**
 * [from]（分）から [delta] 分だけ引っ張った先。刻みにそろえるのは、動かしたときだけ
 * （Google カレンダーで決めた 10:05 のような時刻を、触れただけで変えないため）
 */
internal fun dragged(from: Int, delta: Int): Int = if (abs(delta) <= SNAP / 2) from else snap(from + delta)

/** タイムラインに並べる1件（既存のカレンダーの予定か、専用カレンダーのブロック） */
internal data class Slot(val start: Int, val end: Int, val event: CalEvent? = null, val block: Block? = null)

/** 横に並べる位置: 重なるものどうしを列に分ける（lane 番目 / lanes 列） */
internal data class Placed(val slot: Slot, val lane: Int, val lanes: Int)

/**
 * 重なる予定を左右に分ける。始まりの順に、空いている一番左の列に入れ、
 * 重なりのかたまりごとに列の数をそろえる。
 */
internal fun layoutSlots(slots: List<Slot>): List<Placed> {
    val sorted = slots.sortedWith(compareBy({ it.start }, { -it.end }))
    val out = mutableListOf<Placed>()
    var cluster = mutableListOf<Pair<Slot, Int>>()
    var laneEnds = mutableListOf<Int>()
    var clusterEnd = -1
    fun flush() {
        val n = laneEnds.size.coerceAtLeast(1)
        cluster.forEach { (s, l) -> out += Placed(s, l, n) }
        cluster = mutableListOf()
        laneEnds = mutableListOf()
    }
    for (s in sorted) {
        val end = maxOf(s.end, s.start + SNAP)   // 短すぎるものも見える高さにする
        if (cluster.isNotEmpty() && s.start >= clusterEnd) flush()
        var lane = laneEnds.indexOfFirst { it <= s.start }
        if (lane == -1) {
            laneEnds += end
            lane = laneEnds.size - 1
        } else {
            laneEnds[lane] = end
        }
        cluster += s to lane
        clusterEnd = if (cluster.size == 1) end else maxOf(clusterEnd, end)
    }
    if (cluster.isNotEmpty()) flush()
    return out
}

/**
 * 今日タブの日表示のタイムライン（要件 2・4.26）。朝4時から次の朝4時まで。
 * - 既存のカレンダーの予定: 薄い灰色。触れない
 * - ブロック（専用カレンダー）: 色つき。タップで詳細、長押しで済み、下の端を引っ張って長さを変える。済み・取りやめは薄く残す
 * - [dropAt]: 帯から引っ張っている間の置き場所（分）。線で出す
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Timeline(
    day: LocalDate,
    events: List<CalEvent>,
    blocks: List<Block>,
    closed: Map<String, String>,
    nowMinute: Int?,
    dropAt: Int?,
    dropMinutes: Int,
    scroll: ScrollState,
    onTapBlock: (Block) -> Unit,
    onLongBlock: (Block) -> Unit,
    onResize: (Block, Int) -> Unit,
    onMove: (Block, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val pxPerMinute = with(density) { HOUR_HEIGHT.toPx() } / 60f
    fun y(m: Int): Dp = HOUR_HEIGHT * (m / 60f)
    val slots = events.filter { !it.allDay && it.start != null }.map { e ->
        Slot(minuteOf(day, e.start!!), minuteOf(day, e.end ?: e.start), event = e)
    } + blocks.map { b -> Slot(minuteOf(day, b.start), minuteOf(day, b.end), block = b) }
    val placed = layoutSlots(slots)
    val labelWidth = 44.dp

    Box(modifier) {
        Box(Modifier.verticalScroll(scroll)) {
            Box(Modifier.fillMaxWidth().height(HOUR_HEIGHT * 24)) {
                // 時刻の目盛り
                for (h in 0 until 24) {
                    val hour = (DAY_START_HOUR + h) % 24
                    Box(Modifier.offset(y = HOUR_HEIGHT * h).fillMaxWidth()) {
                        HorizontalDivider(Modifier.padding(start = labelWidth), color = MaterialTheme.colorScheme.outlineVariant)
                        Text(
                            "${hour.toString().padStart(2, '0')}:00",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                BoxWithConstraints(Modifier.padding(start = labelWidth + 4.dp).fillMaxSize()) {
                    val full = maxWidth
                    for (p in placed) {
                        val w = full / p.lanes
                        val x = w * p.lane
                        val s = p.slot
                        val e = s.event
                        val b = s.block
                        if (e != null) {
                            Box(
                                Modifier.offset(x = x, y = y(s.start)).width(w - 2.dp).height(y(maxOf(s.end - s.start, SNAP)) - 1.dp)
                                    .clip(BLOCK_SHAPE)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(horizontal = 8.dp),
                            ) {
                                Text(e.title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        } else if (b != null) {
                            BlockView(b, b.taskId?.let { closed[it] }, s.start, s.end, x, w, pxPerMinute, onTapBlock, onLongBlock, onResize, onMove)
                        }
                    }
                    nowMinute?.let { m ->
                        val red = MaterialTheme.colorScheme.error
                        Box(Modifier.offset(y = y(m)).fillMaxWidth().height(2.dp).background(red))
                        Box(Modifier.offset(x = (-4).dp, y = y(m) - 3.dp).size(8.dp).background(red, CircleShape))
                    }
                    dropAt?.let { m ->
                        Box(
                            Modifier.offset(y = y(m)).fillMaxWidth().height(y(maxOf(dropMinutes, SNAP)))
                                .clip(BLOCK_SHAPE)
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                            contentAlignment = Alignment.TopStart,
                        ) {
                            Text(" ${hhmm(m)} に配置", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
        ScrollBar(scroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

internal fun hhmm(minute: Int): String {
    val total = (DAY_START_HOUR * 60 + minute) % DAY_MINUTES
    return "${(total / 60).toString().padStart(2, '0')}:${(total % 60).toString().padStart(2, '0')}"
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BlockView(
    b: Block,
    closed: String?,
    start: Int,
    end: Int,
    x: Dp,
    w: Dp,
    pxPerMinute: Float,
    onTap: (Block) -> Unit,
    onLong: (Block) -> Unit,
    onResize: (Block, Int) -> Unit,
    onMove: (Block, Int) -> Unit,
) {
    val done = closed != null
    // 下の端を引っ張っている間のずれ（px）。離したら刻みにそろえて送る
    var drag by remember(b.eventId, end) { mutableFloatStateOf(0f) }
    // 左のつかむ印を引っ張っている間のずれ（px）。長さはそのままで、始まりごと動かす
    var moveDrag by remember(b.eventId, start) { mutableFloatStateOf(0f) }
    val length = end - start
    fun moved() = dragged(start, (moveDrag / pxPerMinute).roundToInt()).coerceIn(0, maxOf(DAY_MINUTES - length, 0))
    fun resized() = dragged(end, (drag / pxPerMinute).roundToInt()).let { if (it == end) end else it.coerceAtLeast(start + SNAP) }
    // 時刻は実際のまま出す。引っ張っている間だけ刻みにそろえる
    val shownStart = moved()
    val shownEnd = if (moveDrag != 0f) shownStart + length else resized()
    val height = HOUR_HEIGHT * (maxOf(shownEnd - shownStart, SNAP) / 60f)   // 短すぎるものも見える高さにする
    Box(
        Modifier.offset(x = x, y = HOUR_HEIGHT * (shownStart / 60f)).width(w - 2.dp).height(height - 1.dp)
            .alpha(if (done) 0.4f else 1f)
            .clip(BLOCK_SHAPE)
            .background(MaterialTheme.colorScheme.primaryContainer),
    ) {
        Row(Modifier.fillMaxSize()) {
        // 左のつかむ印: 上下に引っ張って始まりを動かす（帯と同じ印。長押しの「済み」と重ならないよう、つかむところを分ける）
        if (!done) {
            Box(
                Modifier.width(22.dp).fillMaxHeight()
                    .pointerInput(b.eventId, start) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                val newStart = moved()
                                if (newStart != start) onMove(b, newStart) else moveDrag = 0f
                            },
                            onDragCancel = { moveDrag = 0f },
                        ) { change, amount ->
                            change.consume()
                            moveDrag += amount
                        }
                    },
                contentAlignment = Alignment.TopCenter,
            ) {
                Icon(AppIcons.DragIndicator, contentDescription = "開始時刻を移動", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 1.dp).size(18.dp))
            }
        }
        Column(
            Modifier.weight(1f).fillMaxHeight()
                .secondaryClick(enabled = !done) { onLong(b) }
                .combinedClickable(
                    onClick = { onTap(b) },
                    onLongClick = { if (!done) onLong(b) },
                    onLongClickLabel = "済みにする",
                )
                .padding(horizontal = 4.dp),
        ) {
            Row {
                if (closed == "done") Icon(AppIcons.Check, contentDescription = "済み", tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.padding(end = 4.dp).size(16.dp))
                val exact = shownEnd - shownStart < 45 && moveDrag == 0f && shownStart % SNAP != 0
                Text(
                    if (exact) "${hhmm(shownStart)} ${b.title}" else b.title,   // 短くて時刻の行がないとき、目盛りから読めない時刻だけ添える
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    textDecoration = if (closed == "cancelled") TextDecoration.LineThrough else null,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (shownEnd - shownStart >= 45 || moveDrag != 0f) {
                Text("${hhmm(shownStart)}〜${hhmm(shownEnd)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
        }
        // 下の端: 上下に引っ張って長さを変える
        if (!done) {
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(minOf(14.dp, height / 3))   // 短いブロックでも、押して詳細を開けるように
                    .pointerInput(b.eventId, end) {
                        detectVerticalDragGestures(
                            onDragEnd = {
                                val newEnd = resized()
                                if (newEnd != end) onResize(b, newEnd) else drag = 0f
                            },
                            onDragCancel = { drag = 0f },
                        ) { change, amount ->
                            change.consume()
                            drag += amount
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.width(28.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.5f)))
            }
        }
    }
}
