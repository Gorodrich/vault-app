package ch.dri56.vault.ui.task

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.DayClock
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.ChatView
import ch.dri56.vault.data.api.TaskEvent
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.calendar.Block
import ch.dri56.vault.data.calendar.CalResult
import ch.dri56.vault.data.calendar.VaultCalendar
import ch.dri56.vault.data.sync.Op
import ch.dri56.vault.data.sync.OpSender
import ch.dri56.vault.data.sync.durationText
import ch.dri56.vault.platform.ScrollBar
import ch.dri56.vault.ui.chat.shortTime
import ch.dri56.vault.ui.parts.BackTopBar
import ch.dri56.vault.ui.parts.FactChip
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.StatusPill
import ch.dri56.vault.ui.parts.isOverdue
import ch.dri56.vault.ui.parts.shortDate
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.card
import ch.dri56.vault.ui.triage.statusLabel
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime

class TaskDetailViewModel(
    private val api: VaultApi,
    private val sender: OpSender,
    val id: String,
    days: DayClock,
    private val calendar: VaultCalendar,
) : ViewModel() {
    val today: LocalDate = days.today()
    /** 今日のタイムラインのこのタスクのブロック（要件 4.26。あれば「タイムラインから外す」を出す） */
    var block by mutableStateOf<Block?>(null)
        private set
    var task by mutableStateOf<TaskView?>(null)
        private set
    var loadError by mutableStateOf<String?>(null)
        private set
    /** 直前の操作の結果 */
    var message by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    init {
        load()
        viewModelScope.launch {
            block = (calendar.day(today).blocks as? CalResult.Ok)?.value?.firstOrNull { it.taskId == id }
        }
    }

    /** 今日のタイムラインから外す（専用カレンダーの予定を消す。タスクはそのまま） */
    fun removeBlock() {
        val b = block ?: return
        busy = true
        viewModelScope.launch {
            message = when (val r = calendar.removeBlock(b.eventId)) {
                is CalResult.Ok -> { block = null; "タイムラインから外しました（「今日やる」に戻ります）" }
                CalResult.NeedsConsent -> "外せませんでした: Google 連携が切れています（常時稼働機で再連携してください）"
                CalResult.NotConnected -> "外せませんでした: 専用カレンダーがありません"
                is CalResult.Failed -> "外せませんでした: ${r.message}"
            }
            busy = false
        }
    }

    fun load() {
        viewModelScope.launch {
            when (val r = api.task(id)) {
                is ApiResult.Ok -> { task = r.value; loadError = null }
                is ApiResult.Failure -> loadError = r.message
                is ApiResult.Conflict -> loadError = r.message
                ApiResult.NotConfigured -> loadError = "API に未接続です。設定から接続先を入力してください"
            }
        }
    }

    /** 書き込みは OpSender に渡し、結果を待って読み直す（events も新しくなる） */
    fun run(make: (TaskView) -> Op) {
        val t = task ?: return
        val op = make(t)
        busy = true
        message = null
        viewModelScope.launch {
            message = when (val r = sender.submit(op).await()) {
                is ApiResult.Ok -> "${op.label}: 完了しました"
                is ApiResult.Conflict -> "${op.label}: ${r.message}" + (r.task?.let { "（現在: ${statusLabel(it)}）" } ?: "")
                is ApiResult.Failure ->
                    if (r.retryable) "${op.label}: オフラインのため送信待ちに入れました（接続後に送信されます）。${r.message}"
                    else "${op.label}: ${r.message}"
                ApiResult.NotConfigured -> "${op.label}: 送信待ちに入れました（設定で接続先を入力すると送信されます）"
            }
            busy = false
            load()
        }
    }
}

/**
 * タスクの詳細（要件 2）。「相談する」は相談タブに会話を開く（onConsult(会話の id)。null なら新しい会話）。
 * 同じタスクの会話が前にあれば、それを開くか新しく始めるかを選ぶ（2節）。
 */
@Composable
fun TaskDetailScreen(container: AppContainer, id: String, onBack: () -> Unit, onConsult: (String?) -> Unit) {
    val vm = viewModel(key = "task-$id") { TaskDetailViewModel(container.api, container.sender, id, container.days, container.calendar) }
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    // 理由を聞いてから送る操作（Discord のボタンと同じ。要件 1節の課題）
    var ask by remember { mutableStateOf<Ask?>(null) }
    // 同じタスクの前の会話（「相談する」を押したときに読む。あれば選ぶ画面を出す）
    var pastChats by remember { mutableStateOf<List<ChatView>?>(null) }
    var consulting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun consult() {
        consulting = true
        scope.launch {
            val mine = (container.api.chats() as? ApiResult.Ok)?.value?.chats.orEmpty().filter { it.taskId == id }
            consulting = false
            // 一覧を読めなかったときも、新しい会話は始められる
            if (mine.isEmpty()) onConsult(null) else pastChats = mine
        }
    }
    val t = vm.task
    val open = t != null && t.status == "open" && !t.archived
    Column(Modifier.fillMaxSize()) {
        BackTopBar("", onBack) {
            if (t != null && open) MoreMenu(
                canUnsetDue = t.due != null,
                enabled = !vm.busy,
                onCancel = { ask = Ask.cancel },
                onUnsetDue = { ask = Ask.unsetDue },
            )
        }
        if (t == null) {
            Column(Modifier.padding(16.dp)) {
                Text(vm.loadError ?: "読み込み中…")
                if (vm.loadError != null) TextButton(onClick = vm::load) { Text("再読み込み") }
            }
            return@Column
        }
        val scroll = rememberScrollState()
        Box(Modifier.weight(1f)) {
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp).padding(top = 4.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Header(t, open, vm.today)
                // AI の判断と待ち（あるときだけ）
                t.candidate?.let { c ->
                    InsightCard("AI 完了候補（${shortDate(c.date, vm.today)}）", c.reason) {
                        if (open) {
                            Button(onClick = { ask = Ask.approve }, enabled = !vm.busy) { Text("承認して済みにする") }
                            CardButton("却下", enabled = !vm.busy) { ask = Ask.reject }
                        }
                    }
                }
                t.unwaitCandidate?.let { c ->
                    InsightCard("待ちを外す候補（${shortDate(c.date, vm.today)}）", c.reason) {
                        if (open) {
                            CardButton("待ちを外す", enabled = !vm.busy) { vm.run { Op.Unwait(it) } }
                            CardButton("まだ待つ", enabled = !vm.busy) { vm.run { Op.RejectUnwait(it) } }
                        }
                    }
                }
                t.wait?.let { w ->
                    GroupCard { IconLine(AppIcons.Schedule, "${shortDate(w.since, vm.today)} から待ち", w.what) }
                }
                val memo = remember(t.body, t.title, t.links) { taskMemo(t.body, t.title, t.links) }
                MemoCard(memo)
                if (open || t.estimate != null) GroupCard {
                    IconLine(
                        AppIcons.Schedule,
                        if (t.estimate != null && !t.estimate.user) "所要時間（Claude の見積もり）" else "所要時間",
                        t.estimate?.let { (if (it.user) "" else "約") + durationText(it.minutes) } ?: "未設定",
                    ) {
                        if (open) TextButton(onClick = { dialog = Dialog.Estimate }, enabled = !vm.busy) { Text(if (t.estimate == null) "設定" else "変える") }
                    }
                }
                vm.block?.let { b -> BlockCard(b, enabled = !vm.busy, onRemove = vm::removeBlock) }
                if (t.links.isNotEmpty()) GroupCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CardTitle("関連するノート")
                        t.links.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    }
                }
                HistoryCard(memo.notes, t.events, vm.today)
                LedgerLine(t.body)
            }
            ScrollBar(scroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        // 下の操作（親指の届くところ）。よく使うものを下に、補助をその上に置く
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            (if (vm.busy) "送信中…" else vm.message)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            if (open) DockRow {
                DockButton("期限を変える", AppIcons.CalendarToday, DockStyle.Outlined, !vm.busy) { dialog = Dialog.PickDue }
                when {
                    t.wait == null -> DockButton("待ちにする", AppIcons.Schedule, DockStyle.Outlined, !vm.busy) { dialog = Dialog.Wait }
                    // 待ちを外す候補があるときは、カードの「待ちを外す」だけにする
                    t.unwaitCandidate == null -> DockButton("待ちを外す", AppIcons.Schedule, DockStyle.Outlined, !vm.busy) { vm.run { Op.Unwait(it) } }
                }
            }
            DockRow {
                when {
                    // 完了候補があるときは、カードの「承認して済みにする」だけにする
                    open && t.candidate == null -> DockButton("済み", AppIcons.Check, DockStyle.Filled, !vm.busy) { ask = Ask.done }
                    !open && !t.archived -> DockButton("未完了に戻す", AppIcons.Undo, DockStyle.Outlined, !vm.busy) { ask = Ask.reopen }
                }
                DockButton(if (consulting) "相談する…" else "相談する", AppIcons.Chat, DockStyle.Tonal, !consulting, ::consult)
            }
        }
    }

    when (dialog) {
        Dialog.PickDue -> DuePickerDialog(
            vm.today,
            onPick = { d -> dialog = null; ask = Ask.due(d) },
            onDismiss = { dialog = null },
        )
        Dialog.Wait -> WaitDialog(
            onOk = { what -> dialog = null; vm.run { Op.Wait(it, what) } },
            onDismiss = { dialog = null },
        )
        Dialog.Estimate -> EstimateDialog(
            t?.estimate?.minutes,
            onOk = { m -> dialog = null; vm.run { Op.SetEstimate(it, m) } },
            onDismiss = { dialog = null },
        )
        null -> Unit
    }
    ask?.let { a ->
        ReasonDialog(
            title = a.title,
            ok = a.ok,
            note = a.note,
            initial = a.initial,
            onOk = { reason -> ask = null; vm.run { t -> a.make(t, reason) } },
            onDismiss = { ask = null },
        )
    }
    pastChats?.let { chats ->
        AlertDialog(
            onDismissRequest = { pastChats = null },
            title = { Text("以前の相談があります") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    chats.forEach { c ->
                        TextButton(onClick = { pastChats = null; onConsult(c.id) }) {
                            Text("${shortTime(c.updatedAt)} の相談を開く" + if (c.running) "（回答を生成中）" else "")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pastChats = null; onConsult(null) }) { Text("新しく始める") } },
            dismissButton = { TextButton(onClick = { pastChats = null }) { Text("キャンセル") } },
        )
    }
}

private enum class Dialog { PickDue, Wait, Estimate }

/** 理由を聞く操作。make は理由（空なら null）から送る Op を作る */
private class Ask(
    val title: String,
    val ok: String,
    val note: String? = null,
    val initial: String = "",
    val make: (TaskView, String?) -> Op,
) {
    companion object {
        val done = Ask("済みにする", "済みにする") { t, r -> Op.Action(t, "done", r) }
        /** 完了候補のあるタスクの済み（Discord の「承認」と同じく、既定の文は「候補の根拠どおり」） */
        val approve = Ask("完了候補を承認して済みにする", "承認する", initial = "候補の根拠どおり") { t, r -> Op.Action(t, "done", r) }
        val reject = Ask("完了候補を却下する", "却下する", note = "未完了のまま残ります。") { t, r -> Op.RejectCandidate(t, r) }
        val cancel = Ask("取りやめにする", "取りやめにする", note = "あとから「未完了に戻す」で元に戻せます。") { t, r -> Op.Action(t, "cancel", r) }
        val reopen = Ask("未完了に戻す", "戻す") { t, r -> Op.Action(t, "reopen", r) }
        val unsetDue = Ask(
            "期限を外す", "外す",
            note = "台帳の「## 未完了」末尾へ移動し、元の期限が注記に残ります。",
        ) { t, r -> Op.Due(t, null, r) }
        fun due(d: LocalDate) = Ask("期限を $d にする", "変える") { t, r -> Op.Due(t, d, r) }
    }
}

/** 右上の ⋮。めったに使わない操作 */
@Composable
private fun MoreMenu(canUnsetDue: Boolean, enabled: Boolean, onCancel: () -> Unit, onUnsetDue: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) { Icon(AppIcons.MoreVert, contentDescription = "その他の操作") }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (canUnsetDue) DropdownMenuItem(
                text = { Text("期限を外す") },
                leadingIcon = { Icon(AppIcons.CalendarToday, contentDescription = null) },
                enabled = enabled,
                onClick = { expanded = false; onUnsetDue() },
            )
            DropdownMenuItem(
                text = { Text("取りやめ") },
                leadingIcon = { Icon(AppIcons.Close, contentDescription = null) },
                enabled = enabled,
                onClick = { expanded = false; onCancel() },
            )
        }
    }
}

/** 状態・題・期限などの札 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Header(t: TaskView, open: Boolean, today: LocalDate) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val state = when (t.status) {
            "done" -> "済み" + t.done?.let { " ${shortDate(it, today)}" }.orEmpty()
            "cancelled" -> "取りやめ" + t.cancelled?.let { " ${shortDate(it, today)}" }.orEmpty()
            else -> statusLabel(t)
        }
        StatusPill(state + if (t.archived) "（アーカイブ）" else "")
        Text(t.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            t.due?.let {
                val late = open && isOverdue(it, today)
                FactChip(
                    (if (late) "期限切れ " else "期限 ") + shortDate(it, today),
                    AppIcons.CalendarToday,
                    container = if (late) colors.errorContainer else colors.card,
                    content = if (late) colors.onErrorContainer else colors.onSurface,
                    border = !late,
                )
            }
            t.start?.let { FactChip("開始 ${shortDate(it, today)}", AppIcons.PlayArrow) }
            t.project?.let { FactChip(it, AppIcons.Folder) }
            (listOfNotNull(t.group) + t.tags).forEach {
                FactChip(it, container = colors.surfaceContainerHigh, content = colors.onSurfaceVariant, border = false)
            }
        }
    }
}

@Composable
private fun CardTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** AI の判断（緑の淡いカード）。根拠と、それに答えるボタン */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InsightCard(title: String, reason: String, buttons: @Composable () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(title, style = MaterialTheme.typography.titleSmall)
            }
            Text(reason, style = MaterialTheme.typography.bodyLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
        }
    }
}

/** 色つきのカードの中の、枠のボタン */
@Composable
private fun CardButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = MaterialTheme.colorScheme.card,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
    ) { Text(text) }
}

/** アイコンと2行の文（待ち・タイムライン） */
@Composable
private fun IconLine(icon: ImageVector, label: String, text: String, action: @Composable () -> Unit = {}) {
    Row(
        Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
        action()
    }
}

/** メモ・手順。題のほかに書いてあることがなければ出さない */
@Composable
private fun MemoCard(memo: TaskMemo) {
    if (memo.lead.isEmpty() && memo.steps.isEmpty()) return
    GroupCard {
        SelectionContainer {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CardTitle(if (memo.steps.isEmpty()) "メモ" else if (memo.lead.isEmpty()) "手順" else "メモ・手順")
                memo.lead.forEach { Text(codeText(it), style = MaterialTheme.typography.bodyLarge) }
                memo.steps.forEachIndexed { i, step ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            shape = CircleShape,
                        ) {
                            Box(Modifier.defaultMinSize(24.dp, 24.dp), contentAlignment = Alignment.Center) {
                                Text("${i + 1}", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        Text(codeText(step), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun BlockCard(b: Block, enabled: Boolean, onRemove: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        IconLine(AppIcons.Schedule, "今日のタイムラインに配置中", "${clock(b.start)} 〜 ${clock(b.end)}") {
            TextButton(
                onClick = onRemove,
                enabled = enabled,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
            ) { Text("外す") }
        }
    }
}

private fun clock(t: LocalDateTime) = "${t.hour.toString().padStart(2, '0')}:${t.minute.toString().padStart(2, '0')}"

/** 台帳の注記（理由つき）と、アプリからの操作の時刻 */
@Composable
private fun HistoryCard(notes: List<LedgerNote>, events: List<TaskEvent>, today: LocalDate) {
    if (notes.isEmpty() && events.isEmpty()) return
    GroupCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CardTitle("これまでの操作")
            notes.forEach { n ->
                Text(
                    "${shortDate(n.date, today)}${n.time?.let { " $it" }.orEmpty()}　${n.label}" + if (n.reason.isEmpty()) "" else "\n${n.reason}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            events.forEach { e ->
                Text(
                    "${shortDate(e.at.take(10), today)} ${e.at.drop(11).take(5)}　${eventLabel(e.kind)}（アプリから）",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

/** 台帳の元の行（題と手順に分ける前の文）。押すと開く */
@Composable
private fun LedgerLine(body: String) {
    var shown by remember { mutableStateOf(false) }
    Column {
        TextButton(
            onClick = { shown = !shown },
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
        ) {
            Text("台帳の元の行")
            Icon(if (shown) AppIcons.ExpandLess else AppIcons.ExpandMore, contentDescription = if (shown) "閉じる" else "開く")
        }
        if (shown) SelectionContainer {
            Text(body, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 12.dp))
        }
    }
}

private enum class DockStyle { Filled, Tonal, Outlined }

@Composable
private fun DockRow(content: @Composable RowScope.() -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

/** 下の操作のボタン。並んだ数で幅を等しく分ける */
@Composable
private fun RowScope.DockButton(text: String, icon: ImageVector, style: DockStyle, enabled: Boolean, onClick: () -> Unit) {
    val modifier = Modifier.weight(1f).heightIn(min = 48.dp)
    val padding = PaddingValues(horizontal = 12.dp)
    val label: @Composable RowScope.() -> Unit = {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Text(text, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
    }
    when (style) {
        DockStyle.Filled -> Button(onClick, modifier, enabled, contentPadding = padding, content = label)
        DockStyle.Tonal -> FilledTonalButton(
            onClick, modifier, enabled, contentPadding = padding, content = label,
            colors = ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        )
        DockStyle.Outlined -> OutlinedButton(onClick, modifier, enabled, contentPadding = padding, content = label)
    }
}

private fun eventLabel(kind: String) = when (kind) {
    "done" -> "済み"
    "cancelled" -> "取りやめ"
    "reopen" -> "未完了に戻す"
    else -> kind
}

/** 所要時間を決める（5分単位）。よく使う長さから選び、± で5分ずつ直す。外すと次の提案で Claude が見積もる */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EstimateDialog(current: Int?, onOk: (Int?) -> Unit, onDismiss: () -> Unit) {
    var minutes by remember { mutableStateOf(current ?: 30) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("所要時間") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { minutes -= 5 }, enabled = minutes > 5) { Text("−5分") }
                    Text(
                        durationText(minutes), style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { minutes += 5 }, enabled = minutes < 12 * 60) { Text("＋5分") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 45, 60, 90, 120).forEach { m -> OutlinedButton(onClick = { minutes = m }) { Text(durationText(m)) } }
                }
                Text(
                    "設定した時間は Claude によって上書きされません（配置済みブロックの長さは変わりません）",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (current != null) TextButton(onClick = { onOk(null) }) { Text("解除して Claude の見積もりに戻す") }
            }
        },
        confirmButton = { TextButton(onClick = { onOk(minutes) }) { Text("設定") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}

/** 待ちの印 〔待ち YYYY-MM-DD: 相手・何を〕。日付は API が付ける */
@Composable
private fun WaitDialog(onOk: (String) -> Unit, onDismiss: () -> Unit) {
    var what by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("待ちに設定") },
        text = {
            OutlinedTextField(
                value = what,
                onValueChange = { what = it },
                label = { Text("相手・内容") },
                supportingText = { Text("例: 田中さん・見積もりの返事") },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onOk(what.trim()) }, enabled = what.isNotBlank()) { Text("設定") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}
