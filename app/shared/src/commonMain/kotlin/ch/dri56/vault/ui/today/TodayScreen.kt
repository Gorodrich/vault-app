package ch.dri56.vault.ui.today

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.draw.alpha
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.sync.Op
import ch.dri56.vault.data.sync.OpSender
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import ch.dri56.vault.ui.task.ReasonDialog
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.DayClock
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.DaySummary
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.calendar.Block
import ch.dri56.vault.data.notify.BlockReminder
import ch.dri56.vault.data.calendar.CalEvent
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import ch.dri56.vault.data.JST
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlinx.datetime.toLocalDateTime
import ch.dri56.vault.data.calendar.CalResult
import ch.dri56.vault.data.calendar.GoogleCalendar
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate

sealed interface SummaryState {
    data object Loading : SummaryState
    data object NotConfigured : SummaryState
    data class Loaded(val summary: DaySummary) : SummaryState
    data class Failed(val message: String) : SummaryState
}

class TodayViewModel(
    private val api: VaultApi,
    private val sender: OpSender,
    private val days: DayClock,
    private val calendar: GoogleCalendar,
    private val reminder: BlockReminder,
) : ViewModel() {
    var day by mutableStateOf(days.today())
        private set
    var summary by mutableStateOf<SummaryState>(SummaryState.Loading)
        private set
    private var job: Job? = null
    /** 今日の予定（Google カレンダー。つないでいなければ NotConnected） */
    var events by mutableStateOf<CalResult<List<CalEvent>>?>(null)
        private set
    private var calendarJob: Job? = null
    /** 今日のブロック（専用カレンダー。要件 4.26）。専用カレンダーがなければ NotConnected */
    var blocks by mutableStateOf<CalResult<List<Block>>?>(null)
        private set
    /** その日に済ませたタスク（日記の done_tasks。Discord などで済ませたものも含む）。ブロックを薄くするのに使う */
    var doneToday by mutableStateOf<Set<String>>(emptySet())
        private set

    /** 帯で済みにしたタスク（その日の間は薄くして残す。タイムラインのブロックと同じ決まり）。API の plan_tasks は未完了だけなので、ここで持つ */
    val doneTasks = mutableStateMapOf<String, TaskView>()

    /** 一言の入力欄 */
    val note = TextFieldState()
    /** 直前の一言の結果 */
    var noteMessage by mutableStateOf<String?>(null)
        private set

    init {
        // 送信待ちが空になったら（振り分けの plan などが届いたら）読み直す
        viewModelScope.launch {
            sender.pendingCount.distinctUntilChanged().drop(1).filter { it == 0 }.collect { refresh() }
        }
    }

    /**
     * 帯に出すもの: plan の順に、未完了（API）と、この画面で済みにしたもの。
     * タイムラインに置いたもの（今日のブロックの vaultTask）は除く（要件 4.11・4.26: 帯は「まだ時間に置いていないもの」）
     */
    fun band(s: DaySummary): List<TaskView> {
        val open = s.planTasks.associateBy { it.id }
        val placed = (blocks as? CalResult.Ok)?.value?.mapNotNull { it.taskId }?.toSet().orEmpty()
        return s.plan.filter { it !in placed }.mapNotNull { open[it] ?: doneTasks[it] }
    }

    /** ブロックを薄くするタスク: 日記の done_tasks と、この画面で済みにしたもの */
    fun doneIds(): Set<String> = doneToday + doneTasks.keys

    /** ブロックのタスク（plan の未完了から探す。見つからなければ null） */
    fun taskOf(b: Block): TaskView? {
        val s = (summary as? SummaryState.Loaded)?.summary ?: return null
        return s.planTasks.firstOrNull { it.id == b.taskId } ?: doneTasks[b.taskId]
    }

    private fun setBlocks(f: (List<Block>) -> List<Block>) {
        val cur = (blocks as? CalResult.Ok)?.value ?: return
        blocks = CalResult.Ok(f(cur))
        resync()
    }

    /** 作業ブロックの開始の通知の予約を、今のブロックに合わせる（要件 4.28） */
    private fun resync() {
        val list = (blocks as? CalResult.Ok)?.value ?: return
        val done = doneIds()
        viewModelScope.launch { reminder.sync(list, done) }
    }

    private fun calendarFailed(what: String, r: CalResult<*>) {
        noteMessage = when (r) {
            CalResult.NeedsConsent -> "$what: Google の許可が足りない（設定でつなぎ直す）"
            CalResult.NotConnected -> "$what: 専用カレンダーがない（設定で作る）"
            is CalResult.Failed -> "$what: ${r.message}"
            is CalResult.Ok -> null
        }
    }

    /** 帯から引っ張ってきたタスクを、[minute]（朝4時からの分）に1時間のブロックとして置く */
    fun place(task: TaskView, minute: Int) {
        val start = timeAt(day, minute)
        val end = timeAt(day, minOf(minute + DEFAULT_BLOCK_MINUTES, DAY_MINUTES))
        val temp = Block("tmp-${task.id}", task.id, task.title, start, end)
        setBlocks { it + temp }
        viewModelScope.launch {
            when (val r = calendar.placeBlock(task.id, task.title, start, end)) {
                is CalResult.Ok -> setBlocks { l -> l.map { if (it.eventId == temp.eventId) r.value else it } }
                else -> {
                    setBlocks { l -> l.filter { it.eventId != temp.eventId } }
                    calendarFailed("置けなかった", r)
                }
            }
        }
    }

    /** ブロックを、長さはそのままで [startMinute] から始まるように動かす（左の ⠿ を引っ張った） */
    fun move(b: Block, startMinute: Int) {
        if (b.eventId.startsWith("tmp-")) return
        val length = minuteOf(day, b.end) - minuteOf(day, b.start)
        val newStart = timeAt(day, startMinute)
        val newEnd = timeAt(day, minOf(startMinute + length, DAY_MINUTES))
        setBlocks { l -> l.map { if (it.eventId == b.eventId) it.copy(start = newStart, end = newEnd) else it } }
        viewModelScope.launch {
            val r = calendar.moveBlock(b.eventId, newStart, newEnd)
            if (r !is CalResult.Ok) {
                setBlocks { l -> l.map { if (it.eventId == b.eventId) it.copy(start = b.start, end = b.end) else it } }
                calendarFailed("動かせなかった", r)
            }
        }
    }

    /** ブロックの終わりを [endMinute] にする（下の端を引っ張った） */
    fun resize(b: Block, endMinute: Int) {
        if (b.eventId.startsWith("tmp-")) return
        val newEnd = timeAt(day, endMinute)
        setBlocks { l -> l.map { if (it.eventId == b.eventId) it.copy(end = newEnd) else it } }
        viewModelScope.launch {
            val r = calendar.moveBlock(b.eventId, b.start, newEnd)
            if (r !is CalResult.Ok) {
                setBlocks { l -> l.map { if (it.eventId == b.eventId) it.copy(end = b.end) else it } }
                calendarFailed("長さを変えられなかった", r)
            }
        }
    }

    /** 画面に戻るたびに呼ぶ。活動日が変わったら（朝の処理が済んだら）日付も進む */
    fun refresh() {
        job?.cancel()
        job = viewModelScope.launch {
            val d = days.refresh()
            if (d != day) {
                summary = SummaryState.Loading
                doneTasks.clear()
            }
            day = d
            calendarJob?.cancel()
            calendarJob = launch {
                val b = launch { blocks = calendar.blocks(d) }
                val dn = launch { (api.diary(d) as? ApiResult.Ok)?.let { r -> doneToday = r.value.doneTasks.mapNotNull { it.id }.toSet() } }
                launch { b.join(); dn.join(); resync() }
                events = calendar.events(d)
            }
            summary = when (val r = api.daySummary(d)) {
                is ApiResult.Ok -> {
                    // 夜の締めが済んだ日は、声かけを出さない（要件 4.29）
                    if (r.value.nightDone) reminder.nightDone(d)
                    SummaryState.Loaded(r.value)
                }
                ApiResult.NotConfigured -> SummaryState.NotConfigured
                is ApiResult.Failure -> SummaryState.Failed(r.message)
                is ApiResult.Conflict -> SummaryState.Failed(r.message)   // GET では起きない
            }
        }
    }

    /** 帯の長押し: 済み（reason は本人の理由。空なら null） */
    fun markDone(task: TaskView, reason: String?) {
        doneTasks[task.id] = task
        resync()
        viewModelScope.launch {
            when (val r = sender.submit(Op.Action(task, "done", reason)).await()) {
                is ApiResult.Conflict -> noteMessage = "「${task.title}」: ${r.message}"
                is ApiResult.Failure -> if (!r.retryable) {
                    doneTasks -= task.id
                    noteMessage = "「${task.title}」: ${r.message}"
                }
                else -> Unit
            }
        }
    }

    /** 一言を送る。日付は書いた時点の活動日、時刻は API が at から HH:MM にする */
    fun sendNote() {
        val text = note.text.toString().trim()
        if (text.isEmpty()) return
        note.clearText()
        val op = Op.Note(days.today(), text)
        noteMessage = "送っています…"
        viewModelScope.launch {
            noteMessage = when (val r = sender.submit(op).await()) {
                is ApiResult.Ok -> "一言を足した"
                is ApiResult.Failure ->
                    if (r.retryable) "つながらないので送信待ちに入れた（つながったら送る）" else "送れなかった: ${r.message}\n「$text」"
                ApiResult.NotConfigured -> "送信待ちに入れた（設定で接続を入れると送る）"
                is ApiResult.Conflict -> "送れなかった: ${r.message}"
            }
        }
    }
}

@Composable
fun TodayScreen(
    container: AppContainer,
    onOpenSettings: () -> Unit,
    onOpenTask: (String) -> Unit,
    onOpenTriage: () -> Unit,
    onOpenWaiting: () -> Unit,
    onOpenNight: () -> Unit,
) {
    val vm = viewModel { TodayViewModel(container.api, container.sender, container.days, container.calendar, container.reminder) }
    var doneAsk by remember { mutableStateOf<TaskView?>(null) }
    // 帯の ⠿ から引っ張っているタスクと、指の位置（画面の左上から）
    var dragTask by remember { mutableStateOf<TaskView?>(null) }
    var dragPos by remember { mutableStateOf(Offset.Zero) }
    var timelineCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var rootCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val pxPerMinute = with(density) { HOUR_HEIGHT.toPx() } / 60f
    /** 指の位置から、タイムラインの置き場所（分）。タイムラインの外なら null */
    fun dropMinute(): Int? {
        val tc = timelineCoords ?: return null
        val top = tc.positionInRoot()
        val yIn = dragPos.y - top.y
        if (yIn < 0 || yIn > tc.size.height || dragPos.x < top.x) return null
        return snap(((yIn + scroll.value) / pxPerMinute).roundToInt() - DEFAULT_BLOCK_MINUTES / 4).coerceAtMost(DAY_MINUTES - SNAP)
    }
    val now = remember(vm.day, vm.summary) { Clock.System.now().toLocalDateTime(JST) }
    val nowMinute = minuteOf(vm.day, now).takeIf { it in 1 until DAY_MINUTES }
    // 開いたら、今の時刻の少し上まで動かす
    LaunchedEffect(vm.day) {
        val target = ((nowMinute ?: (9 - 4) * 60) - 60).coerceAtLeast(0)
        scroll.scrollTo((target * pxPerMinute).roundToInt())
    }
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        container.sender.kick()   // 送信待ちがあれば送ってみる
        onPauseOrDispose { }
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { rootCoords = it }) {
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(dayTitle(vm.day), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onOpenSettings) { Text("⚙", style = MaterialTheme.typography.titleLarge) }
        }
        OutboxLine(container)
        SummaryLine(vm.summary, calendarText(vm.events), onRetry = vm::refresh, onOpenSettings = onOpenSettings, onOpenTriage = onOpenTriage, onOpenWaiting = onOpenWaiting, onOpenNight = onOpenNight)
        val canPlace = vm.blocks is CalResult.Ok
        val showTimeline = canPlace || vm.events is CalResult.Ok
        // 「今日やる」の帯（まだ時間に置いていないもの）。タイムラインがあれば高さを抑える
        (vm.summary as? SummaryState.Loaded)?.let {
            Box(if (showTimeline) Modifier.fillMaxWidth().heightIn(max = 200.dp) else Modifier.weight(1f).fillMaxWidth()) {
                PlanBand(
                    it.summary, vm.band(it.summary), vm.doneTasks.keys, onOpenTask, { t -> doneAsk = t },
                    drag = if (!canPlace) null else BandDrag(
                        start = { t, pos -> dragTask = t; dragPos = pos },
                        move = { d -> dragPos += d },
                        end = {
                            val t = dragTask
                            val m = dropMinute()
                            dragTask = null
                            if (t != null && m != null) vm.place(t, m)
                        },
                        cancel = { dragTask = null },
                    ),
                )
            }
        }
        if (showTimeline) {
            if (!canPlace && vm.blocks == CalResult.NotConnected) {
                Text("設定で専用カレンダーを作ると、帯のタスクを時間に置ける", style = MaterialTheme.typography.labelSmall)
            }
            val evs = (vm.events as? CalResult.Ok)?.value.orEmpty()
            val allDay = evs.filter { it.allDay || it.fromBefore }
            if (allDay.isNotEmpty()) {
                Text(
                    allDay.joinToString("・") { "📅 " + it.title },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            (vm.blocks as? CalResult.Failed)?.let { Text("ブロックを読めない: ${it.message}", style = MaterialTheme.typography.bodySmall) }
            Timeline(
                day = vm.day,
                events = evs.filter { !it.allDay && !it.fromBefore },
                blocks = (vm.blocks as? CalResult.Ok)?.value.orEmpty(),
                doneIds = vm.doneIds(),
                nowMinute = nowMinute,
                dropAt = if (dragTask != null) dropMinute() else null,
                scroll = scroll,
                onTapBlock = { b -> b.taskId?.let(onOpenTask) },
                onLongBlock = { b -> vm.taskOf(b)?.let { doneAsk = it } ?: b.taskId?.let(onOpenTask) },
                onResize = vm::resize,
                onMove = vm::move,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp).onGloballyPositioned { timelineCoords = it },
            )
        } else if (vm.summary !is SummaryState.Loaded) {
            Spacer(Modifier.weight(1f))
        }
        NoteInput(vm)
    }
    // 引っ張っている間、指の下にタスク名を出す
    dragTask?.let { t ->
        val origin = rootCoords?.positionInRoot() ?: Offset.Zero
        Text(
            "⠿ " + t.title,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .offset { IntOffset((dragPos.x - origin.x).roundToInt() + 24, (dragPos.y - origin.y).roundToInt() - 60) }
                .alpha(0.85f),
        )
    }
    }
    // 長押しの済みも、理由を聞いてから送る（Discord のボタンと同じ。要件 1節の課題）
    doneAsk?.let { t ->
        val approve = t.candidate != null
        ReasonDialog(
            title = if (approve) "「${t.title}」の完了候補を承認して済みにする" else "「${t.title}」を済みにする",
            ok = if (approve) "承認する" else "済みにする",
            initial = if (approve) "候補の根拠どおり" else "",
            onOk = { reason -> doneAsk = null; vm.markDone(t, reason) },
            onDismiss = { doneAsk = null },
        )
    }
}

/**
 * 「今日やる」の帯（要件 2 の今日タブ）。plan のうち未完了のもの。
 * タップでタスクの詳細、長押しで済み（タイムラインのブロックと同じ操作）。済みにしたものは薄くして残す。
 * タイムラインを作ったら、ここは「まだ時間に置いていないもの」だけになる。
 */
/** 帯の ⠿ を引っ張ったときに呼ぶもの（位置は画面の左上から） */
internal class BandDrag(
    val start: (TaskView, Offset) -> Unit,
    val move: (Offset) -> Unit,
    val end: () -> Unit,
    val cancel: () -> Unit,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlanBand(
    s: DaySummary,
    tasks: List<TaskView>,
    doneIds: Set<String>,
    onOpenTask: (String) -> Unit,
    onDone: (TaskView) -> Unit,
    drag: BandDrag? = null,
) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text("今日やる ${tasks.size - tasks.count { it.id in doneIds }}", style = MaterialTheme.typography.titleMedium)
        if (tasks.isEmpty()) {
            Text(
                if (s.morningDone) "今日やるものは決めていない" else "朝の振り分けで、右にスワイプしたものがここに出る",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp),
            )
            return@Column
        }
        Text(if (drag != null) "タップで詳細・長押しで済み・⠿ を下の時間へ引っ張って置く" else "タップで詳細・長押しで済み", style = MaterialTheme.typography.labelSmall)
        LazyColumn(Modifier.fillMaxWidth()) {
            items(tasks, key = { it.id }) { t ->
                val done = t.id in doneIds
                Row(Modifier.fillMaxWidth().alpha(if (done) 0.4f else 1f), verticalAlignment = Alignment.CenterVertically) {
                if (drag != null && !done) {
                    var handle by remember { mutableStateOf<LayoutCoordinates?>(null) }
                    Text(
                        "⠿",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier
                            .onGloballyPositioned { handle = it }
                            .pointerInput(t.id) {
                                detectDragGestures(
                                    onDragStart = { o -> drag.start(t, (handle?.positionInRoot() ?: Offset.Zero) + o) },
                                    onDragEnd = { drag.end() },
                                    onDragCancel = { drag.cancel() },
                                ) { change, amount ->
                                    change.consume()
                                    drag.move(amount)
                                }
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                }
                Column(
                    Modifier.weight(1f)
                        .combinedClickable(
                            onClick = { onOpenTask(t.id) },
                            onLongClick = { if (!done) onDone(t) },
                            onLongClickLabel = "済みにする",
                        )
                        .padding(vertical = 10.dp),
                ) {
                    Text((if (done) "✓ " else "") + t.title, style = MaterialTheme.typography.bodyLarge)
                    val sub = listOfNotNull(t.due?.let { "期限 $it" }, t.project?.let { "📁 $it" })
                    if (sub.isNotEmpty()) Text(sub.joinToString("・"), style = MaterialTheme.typography.bodySmall)
                }
                }
                HorizontalDivider()
            }
        }
    }
}

/** 一言の入力欄（画面の下に固定）。日次ノートの「## 手動」欄に HH:MM 本文 で足す（要件 2 の日記タブ） */
@Composable
private fun NoteInput(vm: TodayViewModel) {
    Column(Modifier.fillMaxWidth().imePadding().padding(top = 4.dp)) {
        vm.noteMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                state = vm.note,
                placeholder = { Text("一言") },
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = vm::sendNote, enabled = vm.note.text.isNotBlank()) { Text("送る") }
        }
    }
}

/**
 * 送信待ち（要件 4.1）: まだ送れていない数と、断られたもの（裏で送って 409・4xx になったもの）。
 * 送れていないものは、ネットにつながったら WorkManager が送る。
 */
@Composable
private fun OutboxLine(container: AppContainer) {
    val pending by container.sender.pendingCount.collectAsState(initial = 0)
    val rejected by container.sender.rejected.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    if (pending > 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "送信待ち $pending 件（つながったら送る）",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = container.sender::kick) { Text("今すぐ送る") }
        }
    }
    if (rejected.isNotEmpty()) {
        Column {
            rejected.takeLast(3).forEach {
                Text("⚠ ${it.label}: ${it.message ?: ""}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { scope.launch { container.sender.clearRejected() } }) {
                Text(if (rejected.size > 3) "断られた ${rejected.size} 件を見たので消す" else "見たので消す")
            }
        }
    }
}

/** 要約1行（要件 2 の今日タブ）。予定の数は Google カレンダー（つないでいるときだけ） */
@Composable
private fun SummaryLine(
    state: SummaryState,
    calendar: String?,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTriage: () -> Unit,
    onOpenWaiting: () -> Unit,
    onOpenNight: () -> Unit,
) {
    when (state) {
        SummaryState.Loading -> Text("読み込み中…", style = MaterialTheme.typography.bodyMedium)
        SummaryState.NotConfigured -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("API につながっていない。", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onOpenSettings) { Text("設定で接続を入れる") }
        }
        is SummaryState.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(state.message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onRetry) { Text("再読み込み") }
        }
        is SummaryState.Loaded -> Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    (calendar?.let { "$it ・ " } ?: "") + "期限切れ ${state.summary.overdue} ・ 7日以内 ${state.summary.dueSoon} ・ ",
                    style = MaterialTheme.typography.bodyLarge,
                )
                // 「待ち N」をタップすると待ちの一覧（要件 2「待ちの一覧」）
                TextButton(onClick = onOpenWaiting) { Text("待ち ${state.summary.waiting}", style = MaterialTheme.typography.bodyLarge) }
            }
            // 朝の振り分けの入口。しなかった日は「（未）」を出し続ける。済んだ後も、残りのカードを見に入れる。
            // 夜の締めの入口（要件 2: 今日タブのボタン。夜の声かけの通知は後の版）。昼でも開ける
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (state.summary.morningDone) {
                    TextButton(onClick = onOpenTriage) { Text("朝の振り分け（済）") }
                } else {
                    Button(onClick = onOpenTriage) { Text("朝の振り分け（未）") }
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onOpenNight) { Text(if (state.summary.nightDone) "夜の締め（済）" else "夜の締め") }
            }
        }
    }
}

/** 要約の「予定 N」。つないでいない・まだ読んでいないときは null（出さない） */
internal fun calendarText(r: CalResult<List<CalEvent>>?): String? = when (r) {
    null, CalResult.NotConnected -> null
    is CalResult.Ok -> "予定 ${r.value.size}"
    CalResult.NeedsConsent -> "予定 ?（設定でつなぎ直す）"
    is CalResult.Failed -> "予定 ?"
}

internal fun summaryText(s: DaySummary): String =
    "期限切れ ${s.overdue} ・ 7日以内 ${s.dueSoon} ・ 待ち ${s.waiting}"

private val weekdays = mapOf(
    DayOfWeek.MONDAY to "月", DayOfWeek.TUESDAY to "火", DayOfWeek.WEDNESDAY to "水", DayOfWeek.THURSDAY to "木",
    DayOfWeek.FRIDAY to "金", DayOfWeek.SATURDAY to "土", DayOfWeek.SUNDAY to "日",
)

internal fun dayTitle(d: LocalDate): String = "${d.month.ordinal + 1}月${d.day}日（${weekdays[d.dayOfWeek]}）"
