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
import ch.dri56.vault.data.calendar.CalEvent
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

    /** 帯に出すもの: plan の順に、未完了（API）と、この画面で済みにしたもの */
    fun band(s: DaySummary): List<TaskView> {
        val open = s.planTasks.associateBy { it.id }
        return s.plan.mapNotNull { open[it] ?: doneTasks[it] }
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
            calendarJob = launch { events = calendar.events(d) }
            summary = when (val r = api.daySummary(d)) {
                is ApiResult.Ok -> SummaryState.Loaded(r.value)
                ApiResult.NotConfigured -> SummaryState.NotConfigured
                is ApiResult.Failure -> SummaryState.Failed(r.message)
                is ApiResult.Conflict -> SummaryState.Failed(r.message)   // GET では起きない
            }
        }
    }

    /** 帯の長押し: 済み（reason は本人の理由。空なら null） */
    fun markDone(task: TaskView, reason: String?) {
        doneTasks[task.id] = task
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
    val vm = viewModel { TodayViewModel(container.api, container.sender, container.days, container.calendar) }
    var doneAsk by remember { mutableStateOf<TaskView?>(null) }
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        container.sender.kick()   // 送信待ちがあれば送ってみる
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(dayTitle(vm.day), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onOpenSettings) { Text("⚙", style = MaterialTheme.typography.titleLarge) }
        }
        OutboxLine(container)
        SummaryLine(vm.summary, calendarText(vm.events), onRetry = vm::refresh, onOpenSettings = onOpenSettings, onOpenTriage = onOpenTriage, onOpenWaiting = onOpenWaiting, onOpenNight = onOpenNight)
        // 「今日やる」の帯（タイムラインを作るまでは、ここが今日タブの主）
        Box(Modifier.weight(1f).fillMaxWidth()) {
            (vm.summary as? SummaryState.Loaded)?.let { PlanBand(it.summary, vm.band(it.summary), vm.doneTasks.keys, onOpenTask) { t -> doneAsk = t } }
        }
        NoteInput(vm)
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
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlanBand(
    s: DaySummary,
    tasks: List<TaskView>,
    doneIds: Set<String>,
    onOpenTask: (String) -> Unit,
    onDone: (TaskView) -> Unit,
) {
    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        Text("今日やる ${tasks.size - tasks.count { it.id in doneIds }}", style = MaterialTheme.typography.titleMedium)
        if (tasks.isEmpty()) {
            Text(
                if (s.morningDone) "今日やるものは決めていない" else "朝の振り分けで、右にスワイプしたものがここに出る",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 8.dp),
            )
            return@Column
        }
        Text("タップで詳細・長押しで済み", style = MaterialTheme.typography.labelSmall)
        LazyColumn(Modifier.fillMaxSize()) {
            items(tasks, key = { it.id }) { t ->
                val done = t.id in doneIds
                Column(
                    Modifier.fillMaxWidth()
                        .alpha(if (done) 0.4f else 1f)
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
