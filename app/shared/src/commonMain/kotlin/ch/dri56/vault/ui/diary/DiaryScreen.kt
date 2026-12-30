package ch.dri56.vault.ui.diary

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.DayClock
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.DiaryNote
import ch.dri56.vault.data.api.DiaryResponse
import ch.dri56.vault.data.api.Habits
import ch.dri56.vault.data.api.StayView
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.calendar.CalEvent
import ch.dri56.vault.data.calendar.CalResult
import ch.dri56.vault.data.calendar.VaultCalendar
import ch.dri56.vault.data.location.HOME_NAME
import ch.dri56.vault.data.location.StayRecorder
import ch.dri56.vault.data.sync.Op
import ch.dri56.vault.data.sync.OpSender
import ch.dri56.vault.platform.ScrollBar
import ch.dri56.vault.ui.MarkdownText
import ch.dri56.vault.ui.noteBody
import ch.dri56.vault.ui.parts.AppButton
import ch.dri56.vault.ui.parts.AppDatePicker
import ch.dri56.vault.ui.parts.AppDialog
import ch.dri56.vault.ui.parts.ButtonSize
import ch.dri56.vault.ui.parts.Choice
import ch.dri56.vault.ui.parts.DialogField
import ch.dri56.vault.ui.parts.Field
import ch.dri56.vault.ui.parts.FoldRow
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.ICON
import ch.dri56.vault.ui.parts.Kind
import ch.dri56.vault.ui.parts.LinkButton
import ch.dri56.vault.ui.parts.LocalRefresh
import ch.dri56.vault.ui.parts.NoteInputBar
import ch.dri56.vault.ui.parts.PlainIconButton
import ch.dri56.vault.ui.parts.RowDivider
import ch.dri56.vault.ui.parts.Segments
import ch.dri56.vault.ui.parts.Stat
import ch.dri56.vault.ui.parts.StatColumns
import ch.dri56.vault.ui.parts.StatusText
import ch.dri56.vault.ui.parts.Stepper
import ch.dri56.vault.ui.parts.isWideWindow
import ch.dri56.vault.ui.parts.secondaryClick
import ch.dri56.vault.ui.settings.Notice
import ch.dri56.vault.ui.settings.NoticeBand
import ch.dri56.vault.ui.settings.stayTrouble
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.accentText
import ch.dri56.vault.ui.today.dayHeading
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.flow.drop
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

sealed interface DiaryState {
    data object Loading : DiaryState
    data object NotConfigured : DiaryState
    data class Loaded(val diary: DiaryResponse) : DiaryState
    data class Failed(val message: String) : DiaryState
}

/** 最後の行が画面より高くても下の端まで動かすための、行の中のずらし（px。行き過ぎた分は下の端で止まる） */
private const val END_OFFSET = 100_000

/** さかのぼれる日数（スワイプの範囲。月のカレンダーからもこの範囲で選ぶ） */
private const val DAYS_BACK = 365 * 5

class DiaryViewModel(
    private val api: VaultApi,
    private val sender: OpSender,
    private val days: DayClock,
    private val calendar: VaultCalendar,
    private val recorder: StayRecorder,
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
            when (val r = calendar.day(day).events) {
                is CalResult.Ok -> { events[day] = r.value; calendarNote -= day }
                CalResult.NotConnected -> { events -= day; calendarNote -= day }
                CalResult.NeedsConsent -> calendarNote[day] = "予定を取得できませんでした（Google 連携が切れています。常時稼働機で再連携してください）"
                is CalResult.Failed -> calendarNote[day] = "予定を取得できませんでした: ${r.message}"
            }
        }
        viewModelScope.launch {
            states[day] = when (val r = api.diary(day)) {
                is ApiResult.Ok -> {
                    // ほかの端末で場所の名前を直していたら、この端末でも覚える
                    launch { recorder.absorb(r.value.stays) }
                    DiaryState.Loaded(r.value)
                }
                ApiResult.NotConfigured -> DiaryState.NotConfigured
                is ApiResult.Failure -> DiaryState.Failed(r.message)
                is ApiResult.Conflict -> DiaryState.Failed(r.message)   // GET では起きない
            }
        }
    }

    /** 送って、結果を下に出す。通ったら（409 で今の形が分かったときも）その日を読み直す */
    private fun send(day: LocalDate, op: Op, okText: String) {
        message = "送信中…"
        viewModelScope.launch {
            val r = sender.submit(op).await()
            message = when (r) {
                is ApiResult.Ok -> okText
                is ApiResult.Failure ->
                    if (r.retryable) "オフラインのため送信待ちに入れました（接続後に送信されます）" else "送信できませんでした: ${r.message}"
                ApiResult.NotConfigured -> "送信待ちに入れました（設定で接続先を入力すると送信されます）"
                is ApiResult.Conflict -> "${r.message}。再読み込みしました"
            }
            if (r is ApiResult.Ok || r is ApiResult.Conflict) load(day)
        }
    }

    fun editNote(day: LocalDate, n: DiaryNote, text: String) {
        val t = text.trim()
        if (t.isEmpty() || t == n.text) return
        send(day, Op.EditNote(day, n.index, n.raw, t), if (n.processed) "編集しました（日記に再反映されます）" else "編集しました")
    }

    /** 反映前の一言だけ消せる（API も反映済みは 409 にする） */
    fun deleteNote(day: LocalDate, n: DiaryNote) {
        send(day, Op.EditNote(day, n.index, n.raw, null), "削除しました")
    }

    /** 反映済みの一言は消さずに「訂正: 〜を消す」を足す（要件 2 の日記タブ） */
    fun addRemoval(day: LocalDate, n: DiaryNote) {
        val head = n.text.lineSequence().first().take(40)
        send(day, Op.Note(day, "訂正: 「$head」を消す"), "削除の訂正行を追加しました")
    }

    /** とどまった場所の名前を直す（つながっているときだけ） */
    fun renameStay(day: LocalDate, stay: StayView, name: String) {
        val t = name.trim()
        if (t.isEmpty() || (t == stay.name && stay.named)) return
        message = "送信中…"
        viewModelScope.launch {
            val known = stay.name != HOME_NAME && recorder.load().stays.any { it.id == stay.id }
            message = when (val r = recorder.rename(stay.id, t)) {
                is ApiResult.Ok -> if (known) "変更しました。次回からこの場所は「$t」になります" else "変更しました"
                is ApiResult.Failure -> "変更できませんでした: ${r.message}"
                is ApiResult.Conflict -> "変更できませんでした: ${r.message}"
                ApiResult.NotConfigured -> "変更できませんでした: 接続が未設定です"
            }
            load(day)
        }
    }

    /** 一言を足す（今日の日付のときだけ。時刻は API が at から HH:MM にする） */
    fun sendNote() {
        val text = note.text.toString().trim()
        if (text.isEmpty()) return
        note.clearText()
        val day = days.today()
        send(day, Op.Note(day, text), "一言を追加しました")
    }

    /**
     * 習慣の値を1つ書く。画面にはすぐ出し（読み直しで API の値に合わせる）、送信待ちを通して送る。
     * 起床・就寝は API が手動欄に「訂正: 起床 HH:MM」も足す（diary スキルが CSV より優先するため）。
     */
    fun setHabit(day: LocalDate, key: String, value: JsonElement, apply: (Habits) -> Habits) {
        (states[day] as? DiaryState.Loaded)?.let { states[day] = DiaryState.Loaded(it.diary.copy(habits = apply(it.diary.habits))) }
        send(day, Op.Habits(day, mapOf(key to value)), "習慣の記録を保存しました")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiaryScreen(container: AppContainer, onOpenTask: (String) -> Unit) {
    val vm = viewModel { DiaryViewModel(container.api, container.sender, container.days, container.calendar, container.stays) }
    val stays by container.stays.log.collectAsState()
    var trouble by remember { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(LocalRefresh.current) {
        vm.onResume()
        trouble = container.location.trouble()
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
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        dayHeading(shown), style = MaterialTheme.typography.headlineSmall, maxLines = 1,
                        autoSize = TextAutoSize.StepBased(minFontSize = 16.sp, maxFontSize = MaterialTheme.typography.headlineSmall.fontSize),
                        modifier = Modifier.weight(1f, fill = false).alignByBaseline(),
                    )
                    if (shown == today) StatusText("今日", Modifier.alignByBaseline())
                }
                PlainIconButton(AppIcons.CalendarToday, "日付を選ぶ", { picking = true })
                PlainIconButton(AppIcons.ChevronLeft, "前の日", { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } }, enabled = pager.currentPage > 0)
                PlainIconButton(AppIcons.ChevronRight, "次の日", { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } }, enabled = pager.currentPage < DAYS_BACK)
            }
            trouble?.takeIf { stays?.on == true && shown == today }?.let {
                NoticeBand(Notice(stayTrouble(it), ok = false), Modifier.padding(top = 8.dp))
            }
            HorizontalPager(pager, pageSpacing = 16.dp, modifier = Modifier.weight(1f).fillMaxWidth(), beyondViewportPageCount = 0) { page ->
                val day = dayOf(page)
                LaunchedEffect(day) { vm.ensure(day) }
                DiaryPage(vm, day, day == today, vm.states[day] ?: DiaryState.Loading, onOpenTask)
            }
            // 広い画面では、一言は足した先が見える右の列の下に置く
            Row(Modifier.fillMaxWidth().imePadding(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                if (isWideWindow()) Spacer(Modifier.weight(2f))
                Column(Modifier.weight(3f)) {
                    vm.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 16.dp, top = 8.dp)) }
                    // 一言は今日の日付のときだけ。今日タブのものと同じく「## 手動」欄に HH:MM 本文 で足す
                    if (shown == today) NoteInputBar(vm.note, vm::sendNote, Modifier.padding(top = 8.dp))
                }
            }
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
            AppDatePicker(
                state, "開く",
                onOk = {
                    state.selectedDateMillis?.let {
                        val d = Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC).date
                        scope.launch { pager.scrollToPage(DAYS_BACK - d.daysUntil(today)) }
                    }
                    picking = false
                },
                onDismiss = { picking = false },
            )
        }
    }
}

@Composable
private fun DiaryPage(vm: DiaryViewModel, day: LocalDate, isToday: Boolean, state: DiaryState, onOpenTask: (String) -> Unit) {
    when (state) {
        DiaryState.Loading -> Text("読み込み中…", modifier = Modifier.padding(top = 8.dp))
        DiaryState.NotConfigured -> Text("API に未接続です。今日タブ右上の設定から接続先を入力してください", modifier = Modifier.padding(top = 8.dp))
        is DiaryState.Failed -> Column(Modifier.padding(top = 8.dp)) {
            Text(state.message)
            LinkButton("再読み込み", { vm.load(day) })
        }
        is DiaryState.Loaded -> DiaryContent(vm, day, isToday, state.diary, onOpenTask)
    }
}

@Composable
private fun DiaryContent(vm: DiaryViewModel, day: LocalDate, isToday: Boolean, d: DiaryResponse, onOpenTask: (String) -> Unit) {
    var editing by remember(day) { mutableStateOf<DiaryNote?>(null) }
    var naming by remember(day) { mutableStateOf<StayView?>(null) }
    // 今日のまだ入れていない値があるときだけ開いて出す。入れている途中で勝手に畳まないよう、決めるのは開いたときの1回
    // 広い画面では場所があるので、いつも開いて出す
    val wide = isWideWindow()
    var habitsOpen by remember(day, wide) { mutableStateOf(wide || isToday && !habitsEntered(d.habits)) }
    val dayEvents = vm.events[day].orEmpty()
    val items = remember(d, dayEvents) { buildTimeline(d, dayEvents) }
    // 新しいものから見るので、一番下から開く（大きすぎる番号は最後の行に収まる）
    val list = rememberLazyListState(initialFirstVisibleItemIndex = Int.MAX_VALUE)
    // 一番下を見ている間は、予定が後から届く・一言を足す・キーボードが出る、のあとも一番下のままにする。上へ動かしたら止める
    var atEnd by rememberSaveable(day.toString()) { mutableStateOf(true) }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress }.drop(1).collect { moving -> if (!moving) atEnd = !list.canScrollForward }
    }
    LaunchedEffect(list) {
        snapshotFlow { list.layoutInfo.totalItemsCount to list.layoutInfo.viewportSize }.collect { (count, _) ->
            if (atEnd && count > 0) list.scrollToItem(count - 1, END_OFFSET)
        }
    }
    // テンプレートの説明のコメントだけの欄は、まだ書かれていないのと同じ
    val diary = noteBody(d.diary)
    // 時刻順の列。1列のときは、上に AI の日記も一緒に流す
    val records: @Composable (Modifier) -> Unit = { modifier ->
        LazyColumn(modifier, state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
            if (!wide && diary.isNotEmpty()) item { AiDiaryCard(d.summary, diary) }
            vm.calendarNote[day]?.let { note -> item { Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp)) } }
            item { Spacer(Modifier.height(12.dp)) }
            if (items.isEmpty()) item {
                Text(if (d.exists) "まだ記録がありません" else "この日の日次ノートはありません", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            items(items) { item ->
                when (item) {
                    is DiaryItem.Note -> NoteRow(item.note, onLongClick = { editing = item.note })
                    is DiaryItem.Auto -> AutoRow(item, onOpenTask, onNameStay = { naming = it })
                }
            }
        }
    }
    // 広い画面（要件 4.57）: 左に習慣の値と AI の日記、右に時刻順の記録
    if (wide) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(2f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 16.dp)) {
            HabitsCard(vm, day, d.habits, isToday, habitsOpen, onToggle = { habitsOpen = !habitsOpen })
            if (diary.isNotEmpty()) AiDiaryCard(d.summary, diary, whole = true)
        }
        Box(Modifier.weight(3f).fillMaxHeight()) {
            records(Modifier.fillMaxSize())
            ScrollBar(list, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    } else BoxWithConstraints(Modifier.fillMaxSize()) {
        // 習慣の値は上に固定する。開いたまま画面が狭くなっても（キーボード・大きな字）、下の列が隠れきらないようにする
        val habitsMax = maxHeight * 0.7f
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.padding(vertical = 8.dp).heightIn(max = habitsMax).verticalScroll(rememberScrollState())) {
                HabitsCard(vm, day, d.habits, isToday, habitsOpen, onToggle = { habitsOpen = !habitsOpen })
            }
            records(Modifier.weight(1f).fillMaxWidth())
        }
    }
    editing?.let { n -> NoteEditDialog(vm, day, n, onDismiss = { editing = null }) }
    naming?.let { s -> StayNameDialog(s, stayNames(s, dayEvents, Clock.System.now().toLocalDateTime(TimeZone.of("Asia/Tokyo"))), onOk = { vm.renameStay(day, s, it); naming = null }, onDismiss = { naming = null }) }
}

/** AI の日記（diary スキルが書いた「## 日記」欄）。読むだけ。長ければ途中まで見せて、押すと全部開く。[whole] なら初めから全部 */
@Composable
private fun AiDiaryCard(summary: String, diary: String, whole: Boolean = false) {
    var open by remember { mutableStateOf(whole) }
    val scroll = rememberScrollState()
    val long = !whole && (open || scroll.maxValue in 1 until Int.MAX_VALUE)
    GroupCard(Modifier.padding(top = 12.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text("AI の日記", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 4.dp))
            if (summary.isNotBlank()) Text(summary, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(bottom = 12.dp))
            // 高さを切るためだけの scroll（指では動かさない。はみ出しているかは maxValue で分かる）
            Box(if (open) Modifier else Modifier.heightIn(max = 220.dp).verticalScroll(scroll, enabled = false)) { MarkdownText(diary) }
        }
        if (long) {
            RowDivider()
            FoldRow(if (open) "折りたたむ" else "全文を読む", open) { open = !open }
        }
    }
}

/** 時刻順の列の1行: 左に時刻、右に中身（渡した Modifier を付けると、1行目が時刻とそろう） */
@Composable
private fun LogRow(time: String, modifier: Modifier = Modifier, content: @Composable RowScope.(Modifier) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).then(modifier).padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(time, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.widthIn(min = 44.dp).alignByBaseline())
        content(Modifier.weight(1f).alignByBaseline())
    }
}

/** 自動の記録: 種類のアイコンと、控えめな1行。済ませたタスクは押すと詳細 */
@Composable
private fun AutoRow(item: DiaryItem.Auto, onOpenTask: (String) -> Unit, onNameStay: (StayView) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    LogRow(
        item.time ?: "--:--",
        when {
            item.taskId != null -> Modifier.clickable(onClickLabel = "タスクの詳細を開く") { onOpenTask(item.taskId) }
            item.stay != null -> Modifier.clickable(onClickLabel = "場所の名前を変更") { onNameStay(item.stay) }
            else -> Modifier
        },
    ) { modifier ->
        val (icon, label) = when (item.kind) {
            AutoKind.Wake -> AppIcons.Sunny to null
            AutoKind.Bedtime -> AppIcons.DarkMode to null
            AutoKind.Done -> AppIcons.Check to "完了したタスク"
            AutoKind.Event -> AppIcons.CalendarToday to "予定"
            AutoKind.Stay -> AppIcons.LocationOn to "滞在場所"
        }
        val style = MaterialTheme.typography.bodyMedium
        val line = with(LocalDensity.current) { style.lineHeight.toDp() }
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.height(line), contentAlignment = Alignment.Center) { Icon(icon, contentDescription = label, tint = muted, modifier = Modifier.size(16.dp)) }
            Text(item.text, style = style, color = muted)
        }
    }
}

/** 一言: 濃い字の行。習慣の値の訂正の行（API が足した「訂正: 気分 4」など）は、自動の記録と同じ薄さで出す。どちらも長押しで直す・消す */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteRow(n: DiaryNote, onLongClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val press = Modifier.secondaryClick(onClick = onLongClick).combinedClickable(onClick = {}, onLongClick = onLongClick, onLongClickLabel = "編集・削除")
    LogRow(n.time.orEmpty(), press) { modifier ->
        if (isHabitFix(n)) Text(n.text, style = type.bodyMedium, color = c.onSurfaceVariant, modifier = modifier)
        else Column(modifier) {
            Text(n.text, style = type.bodyLarge, fontWeight = FontWeight.Medium)
            if (n.processed) StatusText("反映済")
        }
    }
}

/** とどまった場所の名前を直す */
@Composable
private fun StayNameDialog(stay: StayView, names: List<String>, onOk: (String) -> Unit, onDismiss: () -> Unit) {
    val field = remember(stay) { TextFieldState().apply { setTextAndPlaceCursorAtEnd(stay.name) } }
    AppDialog("場所の名前", onDismiss, ok = "変更", onOk = { onOk(field.text.toString()) }, okEnabled = field.text.isNotBlank()) {
        // 自宅の登録は変えない（StayLog.learned）
        DialogField(field, "名前", help = if (stay.name == HOME_NAME) "今回のみ変更します（自宅の登録は変わりません）" else "変更すると、次回からもこの場所はこの名前で記録されます")
        // 押すと上の欄に入る。次からの名前にもなるので、「変更」を押すまで決めない
        if (names.isNotEmpty()) Field("候補") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                names.forEach { n -> AppButton(n, { field.setTextAndPlaceCursorAtEnd(n) }, kind = Kind.Quiet, size = ButtonSize.Chip) }
            }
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
    AppDialog(
        if (n.time != null) "${n.time} の一言" else "一言", onDismiss,
        ok = "保存", onOk = { vm.editNote(day, n, field.text.toString()); onDismiss() }, okEnabled = field.text.isNotBlank(),
    ) {
        DialogField(field, "一言", help = if (n.processed) "日記に反映済みです。編集すると再反映されます" else null, lines = TextFieldLineLimits.MultiLine(maxHeightInLines = 8))
        if (n.processed) LinkButton("削除の訂正を追加", { vm.addRemoval(day, n); onDismiss() }, Modifier.offset(x = (-8).dp))
        else DeleteLink(if (confirmDelete) "本当に削除" else "削除") { if (confirmDelete) { vm.deleteNote(day, n); onDismiss() } else confirmDelete = true }
    }
}

/** ダイアログの中の「削除」。字の左端を、上の欄とそろえる */
@Composable
private fun DeleteLink(text: String, onClick: () -> Unit) = LinkButton(text, onClick, Modifier.offset(x = (-8).dp), color = MaterialTheme.colorScheme.error)

/** 自分で入れる値（気分・運動・勉強）がそろったか。起床・就寝・睡眠は時計から入り、就寝はその日のうちには入らない */
internal fun habitsEntered(h: Habits): Boolean = h.mood != null && h.exercise != null && h.studyH != null

/** 畳んだときの1行 */
internal fun habitsLine(h: Habits): String = listOf(
    "気分 ${h.mood ?: "--"}",
    "運動 ${h.exercise?.let { if (it) "あり" else "なし" } ?: "--"}",
    "勉強 ${h.studyH?.let(::hours) ?: "--"}",
    "睡眠 ${h.sleep?.let(::hours) ?: "--"}",
).joinToString("　")

/**
 * 習慣の値（要件 2 の日記タブ）: 気分 1〜5・運動 ○×・勉強時間（0.5 時間刻み）。起床・就寝はタップで直す。畳むと1行。
 * どれも直す・消すと、API が手動欄に「訂正: 〜」を足す（diary スキルが計算した値より優先する。構築方針 決定事項42）。
 * 睡眠時間は表示だけ（diary スキルが就寝と起床から計算し直すので、直すときは起床・就寝を直す）。
 */
@Composable
private fun HabitsCard(vm: DiaryViewModel, day: LocalDate, h: Habits, isToday: Boolean, open: Boolean, onToggle: () -> Unit) {
    var editingTime by remember(day) { mutableStateOf<String?>(null) }   // "wake" か "bedtime"
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val label = MaterialTheme.typography.bodyMedium
    GroupCard {
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = if (open) "折りたたむ" else "開いて編集", onClick = onToggle).heightIn(min = 44.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (open) {
                Text(if (isToday) "今日の記録" else "この日の記録", style = MaterialTheme.typography.labelMedium, color = muted, modifier = Modifier.weight(1f))
                Icon(AppIcons.ExpandLess, contentDescription = null, tint = muted, modifier = Modifier.size(ICON))
            } else {
                Text(habitsLine(h), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
                Text("編集", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.accentText, modifier = Modifier.padding(start = 8.dp))
            }
        }
        if (open) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("気分", style = label, color = muted, modifier = Modifier.padding(top = 10.dp))
                Column(Modifier.weight(1f)) {
                    Segments(Modifier.fillMaxWidth()) {
                        (1..5).forEach { v ->
                            Choice("$v", h.mood == v, Modifier.weight(1f)) {
                                val nv = if (h.mood == v) null else v   // 同じ値をもう一度押したら空に戻す
                                vm.setHabit(day, "mood", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(mood = nv) }
                            }
                        }
                    }
                    Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
                        Text("低い", style = MaterialTheme.typography.labelMedium, color = muted, modifier = Modifier.weight(1f))
                        Text("良い", style = MaterialTheme.typography.labelMedium, color = muted)
                    }
                }
            }
            // 字が大きくて入りきらなければ、勉強が次の行に折れる
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("運動", style = label, color = muted)
                    Segments {
                        listOf(true to "運動した", false to "運動しなかった").forEach { (v, text) ->
                            Choice(text, h.exercise == v, Modifier.width(44.dp), icon = if (v) AppIcons.Circle else AppIcons.Close) {
                                val nv = if (h.exercise == v) null else v
                                vm.setHabit(day, "exercise", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(exercise = nv) }
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val study = h.studyH
                    Text("勉強", style = label, color = muted)
                    Stepper(
                        study?.let(::hours) ?: "--",
                        onMinus = {
                            // 0 からさらに押すと空に戻す（消せる訂正の行がなければ「訂正: 勉強 空」）
                            val nv = study?.let { if (it <= 0.0) null else (it - 0.5).coerceAtLeast(0.0) }
                            vm.setHabit(day, "study_h", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(studyH = nv) }
                        },
                        onPlus = {
                            val nv = (study ?: 0.0) + 0.5
                            vm.setHabit(day, "study_h", JsonPrimitive(nv)) { it.copy(studyH = nv) }
                        },
                        minusLabel = "勉強を 0.5 時間減らす", plusLabel = "勉強を 0.5 時間増やす",
                        minusEnabled = study != null, height = 40.dp, large = false,
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 12.dp), color = MaterialTheme.colorScheme.outlineVariant)
            StatColumns(listOf(
                Stat(h.wake ?: "--:--", "起床", onClick = { editingTime = "wake" }, editable = true),
                Stat(h.bedtime ?: "--:--", "就寝", onClick = { editingTime = "bedtime" }, editable = true),
                Stat(h.sleep?.let(::hours) ?: "--", "睡眠"),
            ))
        }
    }
    editingTime?.let { key ->
        TimeEditDialog(
            title = if (key == "wake") "起床時刻を変更" else "就寝時刻を変更",
            initial = if (key == "wake") h.wake else h.bedtime,
            onSave = { t ->
                vm.setHabit(day, key, t?.let { JsonPrimitive(it) } ?: JsonNull) { if (key == "wake") it.copy(wake = t) else it.copy(bedtime = t) }
                editingTime = null
            },
            onDismiss = { editingTime = null },
        )
    }
}

internal fun hours(v: Double): String = if (v == v.toLong().toDouble()) "${v.toLong()}h" else "${v}h"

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
    AppDialog(title, onDismiss, ok = "保存", onOk = { parsed?.let(onSave) }, okEnabled = parsed != null) {
        DialogField(field, "例 7:30", help = "日記の手動欄にも「訂正」の行が追加され、スマートウォッチの記録より優先されます")
        if (initial != null) DeleteLink("削除") { onSave(null) }
    }
}
