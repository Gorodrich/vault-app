package ch.dri56.vault.ui.today

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ch.dri56.vault.data.DAY_START_HOUR
import ch.dri56.vault.data.JST
import ch.dri56.vault.data.calendar.Block
import ch.dri56.vault.data.calendar.CalEvent
import ch.dri56.vault.platform.ScrollBar
import ch.dri56.vault.ui.parts.ICON
import ch.dri56.vault.ui.parts.secondaryClick
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.accent
import ch.dri56.vault.ui.theme.accentText
import ch.dri56.vault.ui.theme.card
import ch.dri56.vault.ui.theme.onAccent
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.minutes
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.atTime
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/** 予定・ブロックの角 */
private val BLOCK_SHAPE = RoundedCornerShape(12.dp)
/** 目盛りの字が線の上下にまたがる分、いちばん上に空ける高さ */
internal val TIMELINE_TOP: Dp = 10.dp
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
 * - 既存のカレンダーの予定: 白い面。触れない
 * - ブロック（専用カレンダー）: 藍。タップで詳細、長押しで済み、下の端を引っ張って長さを変える。済み・取りやめは薄く残す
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
            Box(Modifier.fillMaxWidth().height(HOUR_HEIGHT * 24 + TIMELINE_TOP).padding(top = TIMELINE_TOP)) {
                val colors = MaterialTheme.colorScheme
                // 時刻の目盛り。字の中央を線にそろえる
                for (h in 0 until 24) {
                    if (nowMinute != null && abs(nowMinute - h * 60) < 18) continue   // 今の時刻の札と重なる
                    val hour = (DAY_START_HOUR + h) % 24
                    Row(Modifier.offset(y = HOUR_HEIGHT * h - 8.dp).fillMaxWidth().height(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${hour.toString().padStart(2, '0')}:00", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, modifier = Modifier.width(labelWidth))
                        HorizontalDivider(color = colors.outlineVariant)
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
                            val height = y(maxOf(s.end - s.start, SNAP)) - 2.dp
                            Box(
                                Modifier.offset(x = x, y = y(s.start) + 1.dp).width(w - 2.dp).height(height)
                                    .clip(BLOCK_SHAPE)
                                    .background(colors.card)
                                    .padding(horizontal = 12.dp, vertical = blockPadding(height)),
                            ) {
                                Text(e.title, style = blockStyle(height), color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        } else if (b != null) {
                            BlockView(b, b.taskId?.let { closed[it] }, s.start, s.end, x, w, pxPerMinute, onTapBlock, onLongBlock, onResize, onMove)
                        }
                    }
                    dropAt?.let { m ->
                        Box(
                            Modifier.offset(y = y(m)).fillMaxWidth().height(y(maxOf(dropMinutes, SNAP)))
                                .clip(BLOCK_SHAPE)
                                .background(colors.accent.copy(alpha = 0.25f)),
                            contentAlignment = Alignment.TopStart,
                        ) {
                            Text("${hhmm(m)} に配置", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
                        }
                    }
                }
                // 今の時刻
                nowMinute?.let { m ->
                    Row(Modifier.offset(y = y(m) - 8.dp).fillMaxWidth().height(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            hhmm(m), style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp, fontWeight = FontWeight.SemiBold), color = colors.surface, textAlign = TextAlign.Center,
                            modifier = Modifier.width(40.dp).background(colors.onSurface, RoundedCornerShape(4.dp)),
                        )
                        Box(Modifier.weight(1f).height(2.dp).background(colors.onSurface))
                    }
                }
            }
        }
        ScrollBar(scroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

/** 短いブロックでも題が読めるように、高さに合わせて上下の余白と字を詰める */
private fun blockPadding(height: Dp): Dp = if (height < 24.dp) 0.dp else if (height < 48.dp) 3.dp else 8.dp

@Composable
private fun blockStyle(height: Dp): TextStyle =
    if (height < 24.dp) MaterialTheme.typography.labelMedium.copy(lineHeight = 12.sp) else MaterialTheme.typography.labelLarge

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
    // 右のつかむ印を引っ張っている間のずれ（px）。長さはそのままで、始まりごと動かす
    var moveDrag by remember(b.eventId, start) { mutableFloatStateOf(0f) }
    val length = end - start
    fun moved() = dragged(start, (moveDrag / pxPerMinute).roundToInt()).coerceIn(0, maxOf(DAY_MINUTES - length, 0))
    fun resized() = dragged(end, (drag / pxPerMinute).roundToInt()).let { if (it == end) end else it.coerceAtLeast(start + SNAP) }
    // 時刻は実際のまま出す。引っ張っている間だけ刻みにそろえる
    val shownStart = moved()
    val shownEnd = if (moveDrag != 0f) shownStart + length else resized()
    val height = HOUR_HEIGHT * (maxOf(shownEnd - shownStart, SNAP) / 60f)   // 短すぎるものも見える高さにする
    // 済んだものは面を薄くして、文字は読める濃さのまま残す
    val colors = MaterialTheme.colorScheme
    val onAccent = if (done) colors.accentText else colors.onAccent
    Box(
        Modifier.offset(x = x, y = HOUR_HEIGHT * (shownStart / 60f) + 1.dp).width(w - 2.dp).height(height - 2.dp)
            .clip(BLOCK_SHAPE)
            .background(if (done) colors.accent.copy(alpha = 0.16f).compositeOver(colors.background) else colors.accent),
    ) {
        Row(Modifier.fillMaxSize()) {
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .secondaryClick(enabled = !done) { onLong(b) }
                    .combinedClickable(
                        onClick = { onTap(b) },
                        onLongClick = { if (!done) onLong(b) },
                        onLongClickLabel = "済みにする",
                    )
                    .padding(start = 12.dp, end = 4.dp, top = blockPadding(height), bottom = blockPadding(height)),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (closed == "done") Icon(AppIcons.Check, contentDescription = "済み", tint = onAccent, modifier = Modifier.padding(end = 4.dp).size(16.dp))
                    val exact = shownEnd - shownStart < 45 && moveDrag == 0f && shownStart % SNAP != 0
                    Text(
                        if (exact) "${hhmm(shownStart)} ${b.title}" else b.title,   // 短くて時刻の行がないとき、目盛りから読めない時刻だけ添える
                        style = blockStyle(height),
                        color = onAccent,
                        textDecoration = if (closed == "cancelled") TextDecoration.LineThrough else null,
                        maxLines = if (height < 72.dp) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (shownEnd - shownStart >= 45 || moveDrag != 0f) {
                    Text("${hhmm(shownStart)}〜${hhmm(shownEnd)}", style = MaterialTheme.typography.labelMedium, color = onAccent.copy(alpha = 0.85f), maxLines = 1)
                }
            }
            // 右のつかむ印: 上下に引っ張って始まりを動かす（帯と同じ印。長押しの「済み」と重ならないよう、つかむところを分ける）
            if (!done) {
                Box(
                    Modifier.width(36.dp).fillMaxHeight()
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
                    Icon(
                        AppIcons.DragIndicator, contentDescription = "開始時刻を移動", tint = onAccent.copy(alpha = 0.75f),
                        modifier = Modifier.padding(top = blockPadding(height)).size(minOf(ICON, height - 2.dp)),
                    )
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
                contentAlignment = Alignment.BottomCenter,
            ) {
                Box(Modifier.padding(bottom = 4.dp).width(24.dp).height(3.dp).background(onAccent.copy(alpha = 0.55f), CircleShape))
            }
        }
    }
}
