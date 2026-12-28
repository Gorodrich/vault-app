package ch.dri56.vault.ui.today

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.DayClock
import ch.dri56.vault.data.JST
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.DaySummary
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.calendar.Block
import ch.dri56.vault.data.calendar.CalEvent
import ch.dri56.vault.data.calendar.CalResult
import ch.dri56.vault.data.calendar.VaultCalendar
import ch.dri56.vault.data.notify.BlockReminder
import ch.dri56.vault.data.sync.Op
import ch.dri56.vault.data.sync.OpSender
import ch.dri56.vault.platform.isDesktop
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.LocalRefresh
import ch.dri56.vault.ui.parts.NoteInputBar
import ch.dri56.vault.ui.parts.isOverdue
import ch.dri56.vault.ui.parts.isWideWindow
import ch.dri56.vault.ui.parts.secondaryClick
import ch.dri56.vault.ui.parts.shortDate
import ch.dri56.vault.ui.task.ReasonDialog
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.card
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime

sealed interface SummaryState {
    data object Loading : SummaryState
    data object NotConfigured : SummaryState
    data class Loaded(val summary: DaySummary) : SummaryState
    data class Failed(val message: String) : SummaryState
}

/**
 * もう終わったタスク（🆔 → done・cancelled）: 台帳の状態と、この画面で済みにして台帳にまだ出ていないもの。
 * 完了日は見ない（0時を過ぎて別の経路で済ませると、✅ が活動日とずれることがあるため）
 */
internal fun closedTasks(ledger: Map<String, TaskView>, local: Set<String>): Map<String, String> =
    ledger.filterValues { it.status != "open" }.mapValues { it.value.status } + local.associateWith { "done" }

/** 帯に出すもの: plan の順に、タイムラインに置いていないもの。終わったものも残す（薄く出す） */
internal fun bandTasks(s: DaySummary, placed: Set<String>, ledger: Map<String, TaskView>, local: Map<String, TaskView>): List<TaskView> {
    val open = s.planTasks.associateBy { it.id }
    return s.plan.filter { it !in placed }.mapNotNull { open[it] ?: local[it] ?: ledger[it] }
}

/** 帯から置くときの長さ: 所要時間の見積もり、なければ1時間 */
internal fun blockMinutes(t: TaskView): Int = t.estimate?.minutes ?: DEFAULT_BLOCK_MINUTES

class TodayViewModel(
    private val api: VaultApi,
    private val sender: OpSender,
    private val days: DayClock,
    private val calendar: VaultCalendar,
    private val reminder: BlockReminder,
) : ViewModel() {
    var day by mutableStateOf(days.today())
        private set
    var summary by mutableStateOf<SummaryState>(SummaryState.Loading)
        private set
    private var job: Job? = null
    /** 今日の予定（Google カレンダー。API がつながっていなければ NotConnected） */
    var events by mutableStateOf<CalResult<List<CalEvent>>?>(null)
        private set
    private var calendarJob: Job? = null
    /** 今日のブロック（専用カレンダー。要件 4.26）。専用カレンダーがなければ NotConnected */
    var blocks by mutableStateOf<CalResult<List<Block>>?>(null)
        private set
    /** 台帳のタスク（🆔 → 済み・取りやめも含む）。どの経路で済ませても薄くするのに使う。読めなければ前のまま */
    var ledger by mutableStateOf<Map<String, TaskView>>(emptyMap())
        private set

    /** この画面で済みにして、台帳にまだ出ていないもの（押したらすぐ薄くする）。台帳を読み直せたら外す */
    val doneTasks = mutableStateMapOf<String, TaskView>()

    /** 一言の入力欄 */
    val note = TextFieldState()
    /** 直前の一言の結果 */
    var noteMessage by mutableStateOf<String?>(null)
        private set

    init {
        // 送信待ちが空になったら（振り分けの plan などが届いたら）読み直す
        viewModelScope.launch {
            sender.pendingCount.distinctUntilChanged().drop(1).filter { it == 0 }.collect {
                days.invalidate()   // 送信待ちだった起床が届いて、活動日が変わったかもしれない
                refresh()
            }
        }
    }

    /** 起床を送っている間（二度押しさせない） */
    var waking by mutableStateOf(false)
        private set

    /** 起床を送る（要件 4.53）。届いたら活動日を聞き直し、[onDone] で朝の振り分けへ進む */
    fun wake(onDone: () -> Unit) {
        if (waking) return
        waking = true
        viewModelScope.launch {
            val r = sender.submit(Op.Wake()).await()
            waking = false
            when (r) {
                is ApiResult.Ok -> {
                    days.invalidate()
                    onDone()
                }
                is ApiResult.Failure -> noteMessage =
                    if (r.retryable) "起床時刻を送信待ちに入れました。接続後に今日へ切り替わります" else "起床を送信できませんでした: ${r.message}"
                ApiResult.NotConfigured -> noteMessage = "起床を送信待ちに入れました（設定で接続先を入力すると送信されます）"
                is ApiResult.Conflict -> noteMessage = "起床を送信できませんでした: ${r.message}"
            }
        }
    }

    /**
     * 帯に出すもの: plan の順に、未完了と、済み・取りやめになったもの（薄くして残す）。
     * タイムラインに置いたもの（今日のブロックの vaultTask）は除く（要件 4.11・4.26: 帯は「まだ時間に置いていないもの」）
     */
    fun band(s: DaySummary): List<TaskView> {
        val placed = (blocks as? CalResult.Ok)?.value?.mapNotNull { it.taskId }?.toSet().orEmpty()
        return bandTasks(s, placed, ledger, doneTasks)
    }

    /** 薄くするタスク（🆔 → done・cancelled） */
    fun closed(): Map<String, String> = closedTasks(ledger, doneTasks.keys)

    /** ブロックのタスク（plan の未完了、なければ台帳から探す。見つからなければ null） */
    fun taskOf(b: Block): TaskView? {
        val s = (summary as? SummaryState.Loaded)?.summary ?: return null
        return s.planTasks.firstOrNull { it.id == b.taskId } ?: doneTasks[b.taskId] ?: ledger[b.taskId]
    }

    /** カレンダーへの書き込みの途中の数と、始めた回数。途中や、読んでいる間に始めた書き込みを、古い読み取りで戻さないため */
    private var writing = 0
    private var writes = 0

    private suspend fun <T> write(f: suspend () -> T): T {
        writing++
        writes++
        try {
            return f()
        } finally {
            writing--
        }
    }

    /** 今日の予定とブロックを読む。[quiet] なら（1分ごとの取り直し）、読めなかったときは前のまま残す */
    private suspend fun loadCalendar(d: LocalDate, quiet: Boolean) {
        val before = writes
        val r = calendar.day(d, forAlarms = true)
        if (d != day) return
        if (!quiet || r.events is CalResult.Ok) events = r.events
        if (writing == 0 && writes == before && (!quiet || r.blocks is CalResult.Ok)) blocks = r.blocks
    }

    /** 表示している間、Google カレンダーで動かした・消した分と、自動で置いた分を拾う（要件 4.54）。通知の予約も合わせる */
    suspend fun poll() {
        if (writing > 0 || calendarJob?.isActive == true) return
        loadCalendar(day, quiet = true)
        resync()
    }

    private fun setBlocks(f: (List<Block>) -> List<Block>) {
        val cur = (blocks as? CalResult.Ok)?.value ?: return
        blocks = CalResult.Ok(f(cur))
        resync()
    }

    /** 作業ブロックの開始の通知の予約を、今のブロックに合わせる（要件 4.28） */
    private fun resync() {
        val list = (blocks as? CalResult.Ok)?.value ?: return
        val done = closed().keys
        viewModelScope.launch { reminder.sync(list, done) }
    }

    private fun calendarFailed(what: String, r: CalResult<*>) {
        noteMessage = when (r) {
            CalResult.NeedsConsent -> "$what: Google の連携許可が切れています（常時稼働機で再連携してください）"
            CalResult.NotConnected -> "$what: 専用カレンダーがありません（設定から作成してください）"
            is CalResult.Failed -> "$what: ${r.message}"
            is CalResult.Ok -> null
        }
    }

    /** 帯から引っ張ってきたタスクを、[minute]（朝4時からの分）に見積もりの長さ（なければ1時間）のブロックとして置く */
    fun place(task: TaskView, minute: Int) {
        val start = timeAt(day, minute)
        val end = timeAt(day, minOf(minute + blockMinutes(task), DAY_MINUTES))
        val temp = Block("tmp-${task.id}", task.id, task.title, start, end)
        setBlocks { it + temp }
        viewModelScope.launch {
            when (val r = write { calendar.placeBlock(day, task.id, start, end) }) {
                is CalResult.Ok -> setBlocks { l -> l.map { if (it.eventId == temp.eventId) r.value else it } }
                else -> {
                    setBlocks { l -> l.filter { it.eventId != temp.eventId } }
                    calendarFailed("配置できませんでした", r)
                }
            }
        }
    }

    /** ブロックを、長さはそのままで [startMinute] から始まるように動かす（左のつかむ印 を引っ張った） */
    fun move(b: Block, startMinute: Int) {
        if (b.eventId.startsWith("tmp-")) return
        val length = minuteOf(day, b.end) - minuteOf(day, b.start)
        val newStart = timeAt(day, startMinute)
        val newEnd = timeAt(day, minOf(startMinute + length, DAY_MINUTES))
        setBlocks { l -> l.map { if (it.eventId == b.eventId) it.copy(start = newStart, end = newEnd) else it } }
        viewModelScope.launch {
            val r = write { calendar.moveBlock(b.eventId, newStart, newEnd) }
            if (r !is CalResult.Ok) {
                setBlocks { l -> l.map { if (it.eventId == b.eventId) it.copy(start = b.start, end = b.end) else it } }
                calendarFailed("移動できませんでした", r)
            }
        }
    }

    /** ブロックの終わりを [endMinute] にする（下の端を引っ張った） */
    fun resize(b: Block, endMinute: Int) {
        if (b.eventId.startsWith("tmp-")) return
        val newEnd = timeAt(day, endMinute)
        setBlocks { l -> l.map { if (it.eventId == b.eventId) it.copy(end = newEnd) else it } }
        viewModelScope.launch {
            val r = write { calendar.moveBlock(b.eventId, b.start, newEnd) }
            if (r !is CalResult.Ok) {
                setBlocks { l -> l.map { if (it.eventId == b.eventId) it.copy(end = b.end) else it } }
                calendarFailed("時間を変更できませんでした", r)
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
                val b = launch { loadCalendar(d, quiet = false) }
                val lg = launch {
                    // 送り終えたものだけ、台帳の状態に任せる（ほかで戻されたら薄いのも戻る）。送信待ちのものは薄いまま持つ
                    val sent = if (sender.pendingCount.first() == 0) doneTasks.keys.toSet() else emptySet()
                    (api.allTasks() as? ApiResult.Ok)?.let { r ->
                        ledger = r.value.tasks.associateBy { it.id }
                        sent.forEach { doneTasks -= it }
                    }
                }
                b.join()
                lg.join()
                resync()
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
        noteMessage = "送信中…"
        viewModelScope.launch {
            noteMessage = when (val r = sender.submit(op).await()) {
                is ApiResult.Ok -> "一言を追加しました"
                is ApiResult.Failure ->
                    if (r.retryable) "オフラインのため送信待ちに入れました（接続後に送信されます）" else "送信できませんでした: ${r.message}\n「$text」"
                ApiResult.NotConfigured -> "送信待ちに入れました（設定で接続先を入力すると送信されます）"
                is ApiResult.Conflict -> "送信できませんでした: ${r.message}"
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
    var wakeAsk by remember { mutableStateOf(false) }
    // 帯のつかむ印から引っ張っているタスクと、指の位置（画面の左上から）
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
        return snap(((yIn + scroll.value) / pxPerMinute).roundToInt() - (dragTask?.let(::blockMinutes) ?: DEFAULT_BLOCK_MINUTES) / 4).coerceAtMost(DAY_MINUTES - SNAP)
    }
    val now = remember(vm.day, vm.summary) { Clock.System.now().toLocalDateTime(JST) }
    val nowMinute = minuteOf(vm.day, now).takeIf { it in 1 until DAY_MINUTES }
    // 開いたら、今の時刻の少し上まで動かす
    LaunchedEffect(vm.day) {
        val target = ((nowMinute ?: (9 - 4) * 60) - 60).coerceAtLeast(0)
        scroll.scrollTo((target * pxPerMinute).roundToInt())
    }
    LifecycleResumeEffect(LocalRefresh.current) {
        vm.refresh()
        container.sender.kick()   // 送信待ちがあれば送ってみる
        onPauseOrDispose { }
    }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(vm, lifecycle) {
        // PC では、ほかのウィンドウを使っている間も見えていることがある
        lifecycle.repeatOnLifecycle(if (isDesktop) Lifecycle.State.STARTED else Lifecycle.State.RESUMED) {
            while (true) {
                delay(1.minutes)
                vm.poll()
            }
        }
    }
    val canPlace = vm.blocks is CalResult.Ok
    val showTimeline = canPlace || vm.events is CalResult.Ok
    val header: @Composable ColumnScope.() -> Unit = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(dayTitle(vm.day), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onOpenSettings) { Icon(AppIcons.Settings, contentDescription = "設定", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        OutboxLine(container)
        SummaryLine(vm.summary, calendarText(vm.events), onRetry = vm::refresh, onOpenSettings = onOpenSettings, onOpenTriage = onOpenTriage, onOpenWaiting = onOpenWaiting, onOpenNight = onOpenNight,
            waking = vm.waking,
            // 夜の締めがまだなら、押し間違いで日が切り替わらないように確かめる
            onWake = { nightDone -> if (nightDone) vm.wake(onOpenTriage) else wakeAsk = true },
        )
    }
    val band: @Composable ColumnScope.(compact: Boolean) -> Unit = { compact ->
        // 「今日やる」の帯（まだ時間に置いていないもの）。compact なら2件分の高さに抑える
        (vm.summary as? SummaryState.Loaded)?.let {
            Box(if (compact) Modifier.fillMaxWidth() else Modifier.weight(1f).fillMaxWidth()) {
                PlanBand(
                    it.summary, vm.band(it.summary), vm.closed(), vm.day, compact = compact, onOpenTask, { t -> doneAsk = t },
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
    }
    val timeline: @Composable ColumnScope.() -> Unit = {
        if (!canPlace && vm.blocks == CalResult.NotConnected) {
            Text("設定で専用カレンダーを作成すると、「今日やる」のタスクをタイムラインに配置できます", style = MaterialTheme.typography.labelSmall)
        }
        val evs = (vm.events as? CalResult.Ok)?.value.orEmpty()
        val allDay = evs.filter { it.allDay || it.fromBefore }
        if (allDay.isNotEmpty()) {
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.CalendarToday, contentDescription = "終日の予定", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Text(
                    allDay.joinToString("・") { it.title },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        (vm.blocks as? CalResult.Failed)?.let { Text("作業ブロックを取得できませんでした: ${it.message}", style = MaterialTheme.typography.bodySmall) }
        HorizontalDivider(Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Timeline(
            day = vm.day,
            events = evs.filter { !it.allDay && !it.fromBefore },
            blocks = (vm.blocks as? CalResult.Ok)?.value.orEmpty(),
            closed = vm.closed(),
            nowMinute = nowMinute,
            dropMinutes = dragTask?.let(::blockMinutes) ?: DEFAULT_BLOCK_MINUTES,
            dropAt = if (dragTask != null) dropMinute() else null,
            scroll = scroll,
            onTapBlock = { b -> b.taskId?.let(onOpenTask) },
            onLongBlock = { b -> vm.taskOf(b)?.let { doneAsk = it } ?: b.taskId?.let(onOpenTask) },
            onResize = vm::resize,
            onMove = vm::move,
            modifier = Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { timelineCoords = it },
        )
    }
    val noteBar: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().imePadding().padding(top = 8.dp)) {
            vm.noteMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 16.dp, bottom = 4.dp)) }
            NoteInputBar(vm.note, vm::sendNote)
        }
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { rootCoords = it }) {
    // 広い画面（要件 4.57）: 左に状況・「今日やる」・一言、右にタイムラインを高さいっぱい
    if (isWideWindow()) Row(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(2f).fillMaxHeight()) {
            header()
            if (vm.summary is SummaryState.Loaded) band(false) else Spacer(Modifier.weight(1f))
            noteBar()
        }
        Column(Modifier.weight(3f).fillMaxHeight()) {
            if (showTimeline) timeline()
            // 読んでいる途中（null）は何も出さない
            else if (vm.events != null) Text(
                "予定を表示できません。設定で Google カレンダーの接続を確認してください",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    } else Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        header()
        band(showTimeline)
        if (showTimeline) timeline()
        else if (vm.summary !is SummaryState.Loaded) Spacer(Modifier.weight(1f))
        noteBar()
    }
    // 引っ張っている間、指の下にタスク名を出す
    dragTask?.let { t ->
        val origin = rootCoords?.positionInRoot() ?: Offset.Zero
        Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .offset { IntOffset((dragPos.x - origin.x).roundToInt() + 24, (dragPos.y - origin.y).roundToInt() - 60) }
                .alpha(0.9f),
        ) {
            Text(t.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
        }
    }
    }
    if (wakeAsk) AlertDialog(
        onDismissRequest = { wakeAsk = false },
        title = { Text("起床を記録して今日を始める") },
        text = { Text("${dayTitle(vm.day)}の夜の締めが未完了です。起床を記録すると、その日の締めはアプリから行えなくなります（日記は一言をもとに朝の提案時に作成されます）。") },
        confirmButton = { TextButton(onClick = { wakeAsk = false; vm.wake(onOpenTriage) }) { Text("起床する") } },
        dismissButton = { TextButton(onClick = { wakeAsk = false }) { Text("キャンセル") } },
    )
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

/** 帯のつかむ印を引っ張ったときに呼ぶもの（位置は画面の左上から） */
internal class BandDrag(
    val start: (TaskView, Offset) -> Unit,
    val move: (Offset) -> Unit,
    val end: () -> Unit,
    val cancel: () -> Unit,
)

/** 帯を畳まずに見せる件数（タイムラインがあるとき。続きは帯の中を動かす） */
private const val BAND_ROWS = 2

/**
 * 「今日やる」の帯（要件 2 の今日タブ）: plan のうち、まだ時間に置いていないもの。見出しを押すと畳める。
 * タップでタスクの詳細、長押しで済み（タイムラインのブロックと同じ操作）。済み・取りやめは（どこで決めても）薄くして残す。
 * [compact] なら、行の高さをそろえてちょうど [BAND_ROWS] 件で切る（途中で切れた行を見せない）
 */
@Composable
private fun PlanBand(
    s: DaySummary,
    tasks: List<TaskView>,
    closed: Map<String, String>,
    day: LocalDate,
    compact: Boolean,
    onOpenTask: (String) -> Unit,
    onDone: (TaskView) -> Unit,
    drag: BandDrag? = null,
) {
    var open by rememberSaveable { mutableStateOf(true) }
    val listState = rememberLazyListState()
    // 題1行（bodyLarge）＋補足1行（bodySmall）。端末の字の大きさに合わせて伸びる
    val type = MaterialTheme.typography
    val rowHeight = with(LocalDensity.current) { type.bodyLarge.lineHeight.toDp() + type.bodySmall.lineHeight.toDp() } + 16.dp
    GroupCard(Modifier.padding(top = 8.dp)) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(enabled = tasks.isNotEmpty(), onClickLabel = if (open) "折りたたむ" else "開く") { open = !open }
                .heightIn(min = 44.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("今日やる ${tasks.count { it.id !in closed }}", style = type.titleSmall, fontWeight = FontWeight.Bold)
            val note = when {
                tasks.isEmpty() -> if (s.morningDone) "今日やるタスクは未選択です" else "朝の振り分けで選んだタスクが並びます"
                open && compact && listState.canScrollForward -> "下に続きあり"
                else -> ""
            }
            Text(
                note,
                style = type.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            if (tasks.isNotEmpty()) {
                Icon(if (open) AppIcons.ExpandLess else AppIcons.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (open && tasks.isNotEmpty()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            LazyColumn(if (compact) Modifier.heightIn(max = rowHeight * BAND_ROWS) else Modifier, state = listState) {
                itemsIndexed(tasks, key = { _, t -> t.id }) { i, t ->
                    Box {
                        PlanRow(t, closed[t.id], day, if (compact) Modifier.height(rowHeight) else Modifier.heightIn(min = rowHeight), compact, onOpenTask, onDone, drag)
                        if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlanRow(
    t: TaskView,
    closed: String?,
    day: LocalDate,
    modifier: Modifier,
    oneLine: Boolean,
    onOpenTask: (String) -> Unit,
    onDone: (TaskView) -> Unit,
    drag: BandDrag?,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val done = closed != null
    Row(modifier.fillMaxWidth().alpha(if (done) 0.4f else 1f), verticalAlignment = Alignment.CenterVertically) {
        if (drag != null && !done) {
            var handle by remember { mutableStateOf<LayoutCoordinates?>(null) }
            Box(
                Modifier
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
                    .width(44.dp).fillMaxHeight().heightIn(min = 44.dp),
                contentAlignment = Alignment.Center,
            ) { Icon(AppIcons.DragIndicator, contentDescription = "ドラッグしてタイムラインに配置", tint = muted) }
        } else if (done) {
            Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
                // 取りやめはチェックを付けず、題に線を引く
                if (closed == "done") Icon(AppIcons.Check, contentDescription = "済み", tint = muted, modifier = Modifier.size(20.dp))
            }
        } else {
            Spacer(Modifier.width(16.dp))
        }
        Column(
            Modifier.weight(1f)
                .then(if (oneLine) Modifier.fillMaxHeight() else Modifier)
                .secondaryClick(enabled = !done) { onDone(t) }
                .combinedClickable(
                    onClick = { onOpenTask(t.id) },
                    onLongClick = { if (!done) onDone(t) },
                    onLongClickLabel = "済みにする",
                )
                .padding(top = 6.dp, bottom = 6.dp, end = 16.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                t.title,
                style = MaterialTheme.typography.bodyLarge,
                textDecoration = if (closed == "cancelled") TextDecoration.LineThrough else null,
                maxLines = if (oneLine) 1 else Int.MAX_VALUE,
                overflow = TextOverflow.Ellipsis,
            )
            if (t.due != null || t.project != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    t.due?.let {
                        val late = !done && isOverdue(it, day)
                        Text(
                            "期限 ${shortDate(it, day)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (late) MaterialTheme.colorScheme.error else muted,
                            modifier = Modifier.padding(end = 12.dp),
                        )
                    }
                    t.project?.let {
                        Icon(AppIcons.Folder, contentDescription = "プロジェクト", tint = muted, modifier = Modifier.padding(end = 4.dp).size(14.dp))
                        Text(it, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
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
                "送信待ち $pending 件（接続後に自動送信）",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = container.sender::kick) { Text("今すぐ送る") }
        }
    }
    if (rejected.isNotEmpty()) {
        Column {
            rejected.takeLast(3).forEach {
                Row {
                    Icon(AppIcons.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.padding(end = 4.dp).size(16.dp))
                    Text("${it.label}: ${it.message ?: ""}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton(onClick = { scope.launch { container.sender.clearRejected() } }) {
                Text(if (rejected.size > 3) "失敗した ${rejected.size} 件を消去" else "確認して消去")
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
    waking: Boolean,
    onWake: (nightDone: Boolean) -> Unit,
) {
    when (state) {
        SummaryState.Loading -> Text("読み込み中…", style = MaterialTheme.typography.bodyMedium)
        SummaryState.NotConfigured -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("API に未接続です。", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onOpenSettings) { Text("設定で接続する") }
        }
        is SummaryState.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(state.message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onRetry) { Text("再読み込み") }
        }
        // 押せる範囲を少し詰めて（48dp → 40dp）、タイムラインに高さを譲る
        is SummaryState.Loaded -> CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 40.dp) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val s = state.summary
                    Text(
                        buildAnnotatedString {
                            calendar?.let { append("$it ・ ") }
                            if (s.overdue > 0) {
                                withStyle(SpanStyle(color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)) { append("期限切れ ${s.overdue}") }
                            } else {
                                append("期限切れ 0")
                            }
                            append(" ・ 7日以内 ${s.dueSoon}")
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    // 押すと待ちの一覧（要件 2「待ちの一覧」）
                    Surface(onClick = onOpenWaiting, shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer) {
                        Row(Modifier.padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("待ち ${s.waiting}", style = MaterialTheme.typography.labelLarge)
                            Icon(AppIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                    }
                }
                // 朝の振り分けの入口。しなかった日は、済むまで色つきの帯で出し続ける。済んだ後も、残りのカードを見に入れる。
                // 夜の締めの入口は、朝が済んでいなくても・昼でも開ける
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (state.summary.canWake) {
                        // 前の日のまま朝になった: 起床を送ると今日に切り替わり、そのまま振り分けに入る（要件 4.53）
                        MorningBanner(
                            if (waking) "今日に切り替え中…" else "起きて振り分けへ", "起床",
                            { onWake(state.summary.nightDone) }, Modifier.weight(1f),
                        )
                    } else if (state.summary.morningDone) {
                        EntryChip("朝 済・提案", AppIcons.Check, onOpenTriage)
                        Spacer(Modifier.weight(1f))
                    } else {
                        MorningBanner("朝の振り分けが未完了です", "始める", onOpenTriage, Modifier.weight(1f))
                    }
                    if (state.summary.nightDone) EntryChip("夜 済", AppIcons.Check, onOpenNight) else EntryChip("夜の締め", AppIcons.DarkMode, onOpenNight)
                }
                if (state.summary.wakeUnread) Text(
                    "起床が routine_bot に届いていません。朝の提案が作成されない可能性があります（obsidian の Bot を確認してください）",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** 朝・夜の入口の小さなボタン */
@Composable
private fun EntryChip(text: String, icon: ImageVector, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.card,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 6.dp).size(18.dp))
            Text(text, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** 朝の入口の帯（起床・振り分けがまだ）。どこを押しても始まる */
@Composable
private fun MorningBanner(text: String, button: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = modifier) {
        Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Sunny, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(20.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f).padding(end = 8.dp))
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary) {
                Text(button, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
            }
        }
    }
}

/** 要約の「予定 N」。つないでいない・まだ読んでいないときは null（出さない） */
internal fun calendarText(r: CalResult<List<CalEvent>>?): String? = when (r) {
    null, CalResult.NotConnected -> null
    is CalResult.Ok -> "予定 ${r.value.size}"
    CalResult.NeedsConsent -> "予定 ?（Google 連携が切れています）"
    is CalResult.Failed -> "予定 ?"
}

private val weekdays = mapOf(
    DayOfWeek.MONDAY to "月", DayOfWeek.TUESDAY to "火", DayOfWeek.WEDNESDAY to "水", DayOfWeek.THURSDAY to "木",
    DayOfWeek.FRIDAY to "金", DayOfWeek.SATURDAY to "土", DayOfWeek.SUNDAY to "日",
)

internal fun dayTitle(d: LocalDate): String = "${d.month.ordinal + 1}月${d.day}日（${weekdays[d.dayOfWeek]}）"
