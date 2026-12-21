package ch.dri56.vault.ui.task

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.DayClock
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.sync.Op
import ch.dri56.vault.data.sync.OpSender
import ch.dri56.vault.ui.triage.statusLabel
import kotlinx.coroutines.launch
import ch.dri56.vault.data.api.ChatView
import ch.dri56.vault.ui.chat.shortTime
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.datetime.LocalDate
import ch.dri56.vault.data.calendar.Block
import ch.dri56.vault.data.calendar.CalResult
import ch.dri56.vault.data.calendar.GoogleCalendar

class TaskDetailViewModel(
    private val api: VaultApi,
    private val sender: OpSender,
    val id: String,
    days: DayClock,
    private val calendar: GoogleCalendar,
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
            block = (calendar.blocks(today) as? CalResult.Ok)?.value?.firstOrNull { it.taskId == id }
        }
    }

    /** 今日のタイムラインから外す（専用カレンダーの予定を消す。タスクはそのまま） */
    fun removeBlock() {
        val b = block ?: return
        busy = true
        viewModelScope.launch {
            message = when (val r = calendar.removeBlock(b.eventId)) {
                is CalResult.Ok -> { block = null; "タイムラインから外した（帯に戻る）" }
                CalResult.NeedsConsent -> "外せなかった: Google の許可が足りない（設定でつなぎ直す）"
                CalResult.NotConnected -> "外せなかった: 専用カレンダーがない"
                is CalResult.Failed -> "外せなかった: ${r.message}"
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
                ApiResult.NotConfigured -> loadError = "API につながっていない。設定で接続を入れる"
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
                is ApiResult.Ok -> "${op.label}: 済んだ"
                is ApiResult.Conflict -> "${op.label}: ${r.message}" + (r.task?.let { "（今: ${statusLabel(it)}）" } ?: "")
                is ApiResult.Failure ->
                    if (r.retryable) "${op.label}: つながらないので送信待ちに入れた（つながったら送る）。${r.message}"
                    else "${op.label}: ${r.message}"
                ApiResult.NotConfigured -> "${op.label}: 送信待ちに入れた（設定で接続を入れると送る）"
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
@OptIn(ExperimentalLayoutApi::class)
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row { TextButton(onClick = onBack) { Text("← 戻る") } }
        val t = vm.task
        if (t == null) {
            Text(vm.loadError ?: "読み込み中…")
            if (vm.loadError != null) TextButton(onClick = vm::load) { Text("再読み込み") }
            return@Column
        }
        Text(t.title, style = MaterialTheme.typography.headlineSmall)
        Text(statusLabel(t) + if (t.archived) "（アーカイブ）" else "", style = MaterialTheme.typography.labelLarge)
        Facts(t)

        // 印（待ち・待ち解除候補・完了候補）
        t.wait?.let { w ->
            Text("待ち（${w.since} から）: ${w.what}", style = MaterialTheme.typography.bodyMedium)
        }
        t.unwaitCandidate?.let { c ->
            Text("待ちを外す候補（${c.date}）: ${c.reason}", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.run { Op.Unwait(it) } }, enabled = !vm.busy) { Text("待ちを外す") }
                OutlinedButton(onClick = { vm.run { Op.RejectUnwait(it) } }, enabled = !vm.busy) { Text("まだ待つ") }
            }
        }
        t.candidate?.let { c ->
            Text("完了候補（${c.date}）: ${c.reason}", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { ask = Ask.approve }, enabled = !vm.busy) { Text("承認して済みにする") }
                OutlinedButton(onClick = { ask = Ask.reject }, enabled = !vm.busy) { Text("却下") }
            }
        }

        HorizontalDivider()
        // 操作（要件 2: 相談する・済み・取りやめ・期限の変更・期限を外す・待ちの印）
        if (t.status == "open" && !t.archived) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { ask = if (t.candidate != null) Ask.approve else Ask.done }, enabled = !vm.busy) { Text("済み") }
                OutlinedButton(onClick = { ask = Ask.cancel }, enabled = !vm.busy) { Text("取りやめ") }
                OutlinedButton(onClick = { dialog = Dialog.PickDue }, enabled = !vm.busy) { Text("期限を変える") }
                if (t.due != null) {
                    OutlinedButton(onClick = { ask = Ask.unsetDue }, enabled = !vm.busy) { Text("期限を外す") }
                }
                if (t.wait == null) {
                    OutlinedButton(onClick = { dialog = Dialog.Wait }, enabled = !vm.busy) { Text("待ちの印") }
                } else {
                    OutlinedButton(onClick = { vm.run { Op.Unwait(it) } }, enabled = !vm.busy) { Text("待ちを外す") }
                }
            }
        } else if (!t.archived) {
            OutlinedButton(onClick = { ask = Ask.reopen }, enabled = !vm.busy) { Text("未完了に戻す") }
        }
        OutlinedButton(onClick = ::consult, enabled = !consulting) { Text(if (consulting) "相談する…" else "相談する") }
        vm.block?.let { b ->
            OutlinedButton(onClick = vm::removeBlock, enabled = !vm.busy) {
                Text("タイムラインから外す（${b.start.hour.toString().padStart(2, '0')}:${b.start.minute.toString().padStart(2, '0')}〜）")
            }
        }
        if (vm.busy) Text("送っています…", style = MaterialTheme.typography.bodySmall)
        vm.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }

        HorizontalDivider()
        if (t.links.isNotEmpty()) {
            Text("関連", style = MaterialTheme.typography.titleSmall)
            t.links.forEach { Text("[[${it}]]", style = MaterialTheme.typography.bodyMedium) }
        }
        if (t.events.isNotEmpty()) {
            Text("アプリからの操作", style = MaterialTheme.typography.titleSmall)
            t.events.forEach { e -> Text("${eventLabel(e.kind)}　${e.at.replace('T', ' ').take(16)}", style = MaterialTheme.typography.bodySmall) }
        }
        Text("台帳の行", style = MaterialTheme.typography.titleSmall)
        SelectionContainer { Text(t.body, style = MaterialTheme.typography.bodySmall) }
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
            title = { Text("前の相談がある") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    chats.forEach { c ->
                        TextButton(onClick = { pastChats = null; onConsult(c.id) }) {
                            Text("${shortTime(c.updatedAt)} の相談を開く" + if (c.running) "（返事を作っています）" else "")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pastChats = null; onConsult(null) }) { Text("新しく始める") } },
            dismissButton = { TextButton(onClick = { pastChats = null }) { Text("やめる") } },
        )
    }
}

private enum class Dialog { PickDue, Wait }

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
        val reject = Ask("完了候補を却下する", "却下する", note = "未完了のまま残る。") { t, r -> Op.RejectCandidate(t, r) }
        val cancel = Ask("取りやめにする", "取りやめにする", note = "後で「未完了に戻す」で戻せる。") { t, r -> Op.Action(t, "cancel", r) }
        val reopen = Ask("未完了に戻す", "戻す") { t, r -> Op.Action(t, "reopen", r) }
        val unsetDue = Ask(
            "期限を外して寝かせる", "外す",
            note = "台帳の「## 未完了」の末尾へ移り、元の期限が注記に残る。",
        ) { t, r -> Op.Due(t, null, r) }
        fun due(d: LocalDate) = Ask("期限を $d にする", "変える") { t, r -> Op.Due(t, d, r) }
    }
}

@Composable
private fun Facts(t: TaskView) {
    val lines = listOfNotNull(
        t.due?.let { "期限 $it" },
        t.start?.let { "🛫 $it" },
        t.project?.let { "📁 $it" },
        t.group?.let { "group $it" },
        t.tags.takeIf { it.isNotEmpty() }?.joinToString(" "),
    )
    lines.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
}

private fun eventLabel(kind: String) = when (kind) {
    "done" -> "済み"
    "cancelled" -> "取りやめ"
    "reopen" -> "未完了に戻す"
    else -> kind
}

/** 待ちの印 〔待ち YYYY-MM-DD: 相手・何を〕。日付は API が付ける */
@Composable
private fun WaitDialog(onOk: (String) -> Unit, onDismiss: () -> Unit) {
    var what by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("待ちの印を付ける") },
        text = {
            OutlinedTextField(
                value = what,
                onValueChange = { what = it },
                label = { Text("相手・何を（例: 田中さん・見積もりの返事）") },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onOk(what.trim()) }, enabled = what.isNotBlank()) { Text("付ける") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("やめる") } },
    )
}
