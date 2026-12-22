package ch.dri56.vault.ui.diary

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.DayClock
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.DiaryNote
import ch.dri56.vault.data.api.DiaryResponse
import ch.dri56.vault.data.calendar.CalEvent
import ch.dri56.vault.data.calendar.CalResult
import ch.dri56.vault.data.calendar.GoogleCalendar
import ch.dri56.vault.data.api.Habits
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.sync.Op
import ch.dri56.vault.data.sync.OpSender
import ch.dri56.vault.ui.today.dayTitle
import kotlinx.coroutines.launch
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant

sealed interface DiaryState {
    data object Loading : DiaryState
    data object NotConfigured : DiaryState
    data class Loaded(val diary: DiaryResponse) : DiaryState
    data class Failed(val message: String) : DiaryState
}

/** さかのぼれる日数（スワイプの範囲。月のカレンダーからもこの範囲で選ぶ） */
private const val DAYS_BACK = 365 * 5

class DiaryViewModel(
    private val api: VaultApi,
    private val sender: OpSender,
    private val days: DayClock,
    private val calendar: GoogleCalendar,
) : ViewModel() {
    var today by mutableStateOf(days.today())
        private set
    /** 日付ごとの中身。スワイプで行き来しても読み直さない（画面に戻ったときと書いた後に読み直す） */
    val states = mutableStateMapOf<LocalDate, DiaryState>()
    /** 日付ごとの予定（Google カレンダー。つないでいない・読めないときは空で、読めないときは calendarNote に理由） */
    val events = mutableStateMapOf<LocalDate, List<CalEvent>>()
    val calendarNote = mutableStateMapOf<LocalDate, String>()
    var message by mutableStateOf<String?>(null)
        private set

    /** 日記タブの一言の入力欄（今日の日付のときだけ出す） */
    val note = TextFieldState()

    fun onResume() {
        states.keys.toList().forEach { load(it) }
        viewModelScope.launch { today = days.refresh() }
    }

    fun ensure(day: LocalDate) {
        if (day !in states) load(day)
    }

    fun load(day: LocalDate) {
        if (states[day] !is DiaryState.Loaded) states[day] = DiaryState.Loading
        viewModelScope.launch {
            when (val r = calendar.events(day)) {
                is CalResult.Ok -> { events[day] = r.value; calendarNote -= day }
                CalResult.NotConnected -> { events -= day; calendarNote -= day }
                CalResult.NeedsConsent -> calendarNote[day] = "予定を読めない（設定で Google カレンダーをつなぎ直す）"
                is CalResult.Failed -> calendarNote[day] = "予定を読めない: ${r.message}"
            }
        }
        viewModelScope.launch {
            states[day] = when (val r = api.diary(day)) {
                is ApiResult.Ok -> DiaryState.Loaded(r.value)
                ApiResult.NotConfigured -> DiaryState.NotConfigured
                is ApiResult.Failure -> DiaryState.Failed(r.message)
                is ApiResult.Conflict -> DiaryState.Failed(r.message)   // GET では起きない
            }
        }
    }

    /** 送って、結果を下に出す。通ったら（409 で今の形が分かったときも）その日を読み直す */
    private fun send(day: LocalDate, op: Op, okText: String) {
        message = "送っています…"
        viewModelScope.launch {
            val r = sender.submit(op).await()
            message = when (r) {
                is ApiResult.Ok -> okText
                is ApiResult.Failure ->
                    if (r.retryable) "つながらないので送信待ちに入れた（つながったら送る）" else "送れなかった: ${r.message}"
                ApiResult.NotConfigured -> "送信待ちに入れた（設定で接続を入れると送る）"
                is ApiResult.Conflict -> "${r.message}。読み直した"
            }
            if (r is ApiResult.Ok || r is ApiResult.Conflict) load(day)
        }
    }

    fun editNote(day: LocalDate, n: DiaryNote, text: String) {
        val t = text.trim()
        if (t.isEmpty() || t == n.text) return
        send(day, Op.EditNote(day, n.index, n.raw, t), if (n.processed) "直した（日記に反映し直される）" else "直した")
    }

    /** 反映前の一言だけ消せる（API も反映済みは 409 にする） */
    fun deleteNote(day: LocalDate, n: DiaryNote) {
        send(day, Op.EditNote(day, n.index, n.raw, null), "消した")
    }

    /** 反映済みの一言は消さずに「訂正: 〜を消す」を足す（要件 2 の日記タブ） */
    fun addRemoval(day: LocalDate, n: DiaryNote) {
        val head = n.text.lineSequence().first().take(40)
        send(day, Op.Note(day, "訂正: 「$head」を消す"), "「訂正: 〜を消す」を足した")
    }

    /** 一言を足す（今日の日付のときだけ。時刻は API が at から HH:MM にする） */
    fun sendNote() {
        val text = note.text.toString().trim()
        if (text.isEmpty()) return
        note.clearText()
        val day = days.today()
        send(day, Op.Note(day, text), "一言を足した")
    }

    /**
     * 習慣の値を1つ書く。画面にはすぐ出し（読み直しで API の値に合わせる）、送信待ちを通して送る。
     * 起床・就寝は API が手動欄に「訂正: 起床 HH:MM」も足す（diary スキルが CSV より優先するため）。
     */
    fun setHabit(day: LocalDate, key: String, value: JsonElement, apply: (Habits) -> Habits) {
        (states[day] as? DiaryState.Loaded)?.let { states[day] = DiaryState.Loaded(it.diary.copy(habits = apply(it.diary.habits))) }
        send(day, Op.Habits(day, mapOf(key to value)), "習慣の値を書いた")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiaryScreen(container: AppContainer, onOpenTask: (String) -> Unit) {
    val vm = viewModel { DiaryViewModel(container.api, container.sender, container.days, container.calendar) }
    LifecycleResumeEffect(Unit) {
        vm.onResume()
        onPauseOrDispose { }
    }
    // 活動日が変わったら（朝4時をまたいで開き直したら）作り直す
    key(vm.today) {
        val today = vm.today
        val pager = rememberPagerState(initialPage = DAYS_BACK) { DAYS_BACK + 1 }
        val scope = rememberCoroutineScope()
        var picking by remember { mutableStateOf(false) }
        fun dayOf(page: Int) = today.minus(DatePeriod(days = DAYS_BACK - page))
        val shown = dayOf(pager.currentPage)

        Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }, enabled = pager.currentPage > 0) { Text("◀") }
                Text(
                    dayTitle(shown) + if (shown == today) " 今日" else "",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).clickable(onClickLabel = "日付を選ぶ") { picking = true },
                )
                TextButton(onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }, enabled = pager.currentPage < DAYS_BACK) { Text("▶") }
            }
            HorizontalPager(pager, modifier = Modifier.weight(1f).fillMaxWidth(), beyondViewportPageCount = 0) { page ->
                val day = dayOf(page)
                LaunchedEffect(day) { vm.ensure(day) }
                DiaryPage(vm, day, vm.states[day] ?: DiaryState.Loading, onOpenTask)
            }
            vm.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (shown == today) NoteInput(vm)
        }

        if (picking) {
            val todayMillis = today.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
            val firstMillis = dayOf(0).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
            val state = rememberDatePickerState(
                initialSelectedDateMillis = shown.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds(),
                selectableDates = object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis in firstMillis..todayMillis
                },
            )
            DatePickerDialog(
                onDismissRequest = { picking = false },
                confirmButton = {
                    TextButton(
                        onClick = {
                            state.selectedDateMillis?.let {
                                val d = Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC).date
                                scope.launch { pager.scrollToPage(DAYS_BACK - d.daysUntil(today)) }
                            }
                            picking = false
                        },
                        enabled = state.selectedDateMillis != null,
                    ) { Text("この日を開く") }
                },
                dismissButton = { TextButton(onClick = { picking = false }) { Text("やめる") } },
            ) { DatePicker(state) }
        }
    }
}

@Composable
private fun DiaryPage(vm: DiaryViewModel, day: LocalDate, state: DiaryState, onOpenTask: (String) -> Unit) {
    when (state) {
        DiaryState.Loading -> Text("読み込み中…", modifier = Modifier.padding(top = 8.dp))
        DiaryState.NotConfigured -> Text("API につながっていない。今日タブの右上の設定で接続を入れる", modifier = Modifier.padding(top = 8.dp))
        is DiaryState.Failed -> Column(Modifier.padding(top = 8.dp)) {
            Text(state.message)
            TextButton(onClick = { vm.load(day) }) { Text("再読み込み") }
        }
        is DiaryState.Loaded -> DiaryContent(vm, day, state.diary, onOpenTask)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DiaryContent(vm: DiaryViewModel, day: LocalDate, d: DiaryResponse, onOpenTask: (String) -> Unit) {
    var editing by remember(day) { mutableStateOf<DiaryNote?>(null) }
    var aiOpen by remember(day) { mutableStateOf(false) }
    val dayEvents = vm.events[day].orEmpty()
    val items = remember(d, dayEvents) { buildTimeline(d, dayEvents) }
    LazyColumn(Modifier.fillMaxSize()) {
        item { HabitsBlock(vm, day, d.habits) }
        // AI の日記（diary スキルが書いた「## 日記」欄）。できていれば一番上に畳んで置く
        if (d.diary.isNotBlank()) item {
            Column(Modifier.fillMaxWidth().clickable { aiOpen = !aiOpen }.padding(vertical = 8.dp)) {
                Text((if (aiOpen) "▾ " else "▸ ") + "日記" + if (d.summary.isNotBlank()) "　${d.summary}" else "",
                    style = MaterialTheme.typography.titleSmall, maxLines = if (aiOpen) 3 else 1)
                if (aiOpen) Text(d.diary, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            }
            HorizontalDivider()
        }
        vm.calendarNote[day]?.let { note -> item { Text(note, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp)) } }
        if (items.isEmpty()) item {
            Text(if (d.exists) "まだ何もない" else "この日の日次ノートはない", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        }
        items(items) { item ->
            when (item) {
                is DiaryItem.Note -> NoteRow(item.note, onLongClick = { editing = item.note })
                is DiaryItem.Auto -> Row(
                    Modifier.fillMaxWidth().alpha(0.6f)
                        .then(if (item.taskId != null) Modifier.clickable { onOpenTask(item.taskId) } else Modifier)
                        .padding(vertical = 6.dp),
                ) {
                    Text(item.time ?: "--:--", style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(48.dp))
                    Text("${item.mark} ${item.text}", style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (d.notes.isNotEmpty()) item {
            Text("一言は長押しで直す・消す", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(vertical = 8.dp))
        }
    }
    editing?.let { n -> NoteEditDialog(vm, day, n, onDismiss = { editing = null }) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteRow(n: DiaryNote, onLongClick: () -> Unit) {
    // 習慣の値の訂正の行（API が足した「訂正: 気分 4」など）は薄く小さく出す。長押しで消せる（試験の片付けもここで）
    val fix = isHabitFix(n)
    Row(
        Modifier.fillMaxWidth()
            .alpha(if (fix) 0.5f else 1f)
            .combinedClickable(onClick = {}, onLongClick = onLongClick, onLongClickLabel = "直す・消す")
            .padding(vertical = if (fix) 4.dp else 8.dp),
    ) {
        Text(n.time ?: "", style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(48.dp))
        Column(Modifier.weight(1f)) {
            if (fix) Text(n.text, style = MaterialTheme.typography.bodySmall)
            else Text(n.text, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (n.processed) Text("日記に反映済み", style = MaterialTheme.typography.labelSmall, modifier = Modifier.alpha(0.6f))
        }
    }
}

/**
 * 一言を直す・消す（要件 2 の日記タブ）。
 * 直すのはいつでも（反映済みなら API が #処理済み を外し、diary が反映し直す）。
 * 消せるのは反映前だけ。反映済みは「訂正: 〜を消す」を足す。
 */
@Composable
private fun NoteEditDialog(vm: DiaryViewModel, day: LocalDate, n: DiaryNote, onDismiss: () -> Unit) {
    val field = remember(n) { TextFieldState().apply { setTextAndPlaceCursorAtEnd(n.text) } }
    var confirmDelete by remember(n) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (n.time != null) "${n.time} の一言" else "一言") },
        text = {
            Column {
                OutlinedTextField(state = field, lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 8), modifier = Modifier.fillMaxWidth())
                if (n.processed) Text("日記に反映済み。直すと反映し直される", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                Row(Modifier.padding(top = 8.dp)) {
                    if (!n.processed) {
                        TextButton(onClick = {
                            if (confirmDelete) { vm.deleteNote(day, n); onDismiss() } else confirmDelete = true
                        }) { Text(if (confirmDelete) "本当に消す" else "消す", color = MaterialTheme.colorScheme.error) }
                    } else {
                        TextButton(onClick = { vm.addRemoval(day, n); onDismiss() }) { Text("「訂正: 〜を消す」を足す") }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { vm.editNote(day, n, field.text.toString()); onDismiss() }, enabled = field.text.isNotBlank()) { Text("直す") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("やめる") } },
    )
}

/**
 * 習慣の値（要件 2 の日記タブ）: 気分 1〜5・運動 ○×・勉強時間（0.5 時間刻み）。起床・就寝はタップで直す。
 * どれも直す・消すと、API が手動欄に「訂正: 〜」を足す（diary スキルが計算した値より優先する。構築方針 決定事項42）。
 * 睡眠時間は表示だけ（diary スキルが就寝と起床から計算し直すので、直すときは起床・就寝を直す）。
 */
@Composable
private fun HabitsBlock(vm: DiaryViewModel, day: LocalDate, h: Habits) {
    var editingTime by remember(day) { mutableStateOf<String?>(null) }   // "wake" か "bedtime"
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("気分", modifier = Modifier.width(48.dp))
            (1..5).forEach { v ->
                FilterChip(
                    selected = h.mood == v,
                    onClick = {
                        val nv = if (h.mood == v) null else v   // 同じ値をもう一度押したら空に戻す
                        vm.setHabit(day, "mood", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(mood = nv) }
                    },
                    label = { Text("$v") },
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("運動", modifier = Modifier.width(48.dp))
            listOf(true to "○", false to "×").forEach { (v, label) ->
                FilterChip(
                    selected = h.exercise == v,
                    onClick = {
                        val nv = if (h.exercise == v) null else v
                        vm.setHabit(day, "exercise", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(exercise = nv) }
                    },
                    label = { Text(label) },
                    modifier = Modifier.padding(end = 4.dp),
                )
            }
            Spacer(Modifier.width(16.dp))
            Text("勉強")
            val study = h.studyH
            TextButton(onClick = {
                // 0 からさらに押すと空に戻す（消せる訂正の行がなければ「訂正: 勉強 空」）
                val nv = study?.let { if (it <= 0.0) null else (it - 0.5).coerceAtLeast(0.0) }
                vm.setHabit(day, "study_h", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(studyH = nv) }
            }, enabled = study != null) { Text("−") }
            Text(study?.let { hours(it) } ?: "--")
            TextButton(onClick = {
                val nv = (study ?: 0.0) + 0.5
                vm.setHabit(day, "study_h", JsonPrimitive(nv)) { it.copy(studyH = nv) }
            }) { Text("＋") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { editingTime = "wake" }) { Text("起床 ${h.wake ?: "--:--"}") }
            TextButton(onClick = { editingTime = "bedtime" }) { Text("就寝 ${h.bedtime ?: "--:--"}") }
            Text("睡眠 ${h.sleep?.let { hours(it) } ?: "--"}", style = MaterialTheme.typography.bodyMedium)
        }
        HorizontalDivider()
    }
    editingTime?.let { key ->
        TimeEditDialog(
            title = if (key == "wake") "起床の時刻を直す" else "就寝の時刻を直す",
            initial = if (key == "wake") h.wake else h.bedtime,
            onSave = { t ->
                vm.setHabit(day, key, t?.let { JsonPrimitive(it) } ?: JsonNull) { if (key == "wake") it.copy(wake = t) else it.copy(bedtime = t) }
                editingTime = null
            },
            onDismiss = { editingTime = null },
        )
    }
}

private fun hours(v: Double): String = if (v == v.toLong().toDouble()) "${v.toLong()}h" else "${v}h"

/** "7:30"・"0730" などを "07:30" にする。読めなければ null */
internal fun normalizeTime(s: String): String? {
    val t = s.trim().replace("：", ":")
    val (h, m) = when {
        ":" in t -> t.split(":").let { if (it.size == 2) it[0] to it[1] else return null }
        t.length in 3..4 -> t.dropLast(2) to t.takeLast(2)
        else -> return null
    }
    val hh = h.toIntOrNull() ?: return null
    val mm = m.toIntOrNull() ?: return null
    if (hh !in 0..23 || mm !in 0..59 || m.length != 2) return null
    return "${hh.toString().padStart(2, '0')}:${m}"
}

/** 起床・就寝の時刻を直す・消す（onSave(null)）。手動欄に「訂正: 起床 HH:MM」「訂正: 起床 空」も残る（API が足す） */
@Composable
private fun TimeEditDialog(title: String, initial: String?, onSave: (String?) -> Unit, onDismiss: () -> Unit) {
    val field = remember { TextFieldState(initial ?: "") }
    val parsed = normalizeTime(field.text.toString())
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(state = field, placeholder = { Text("例 7:30") }, lineLimits = TextFieldLineLimits.SingleLine)
                Text("日記の手動欄にも「訂正」の行が残り、時計の記録より優先される", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                if (initial != null) {
                    TextButton(onClick = { onSave(null) }) { Text("消す", color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { parsed?.let(onSave) }, enabled = parsed != null) { Text("直す") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("やめる") } },
    )
}

/** 一言の入力欄（今日の日付のときだけ）。今日タブのものと同じく「## 手動」欄に HH:MM 本文 で足す */
@Composable
private fun NoteInput(vm: DiaryViewModel) {
    Row(Modifier.fillMaxWidth().imePadding().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            state = vm.note,
            placeholder = { Text("一言") },
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = vm::sendNote, enabled = vm.note.text.isNotBlank()) { Text("送る") }
    }
}
