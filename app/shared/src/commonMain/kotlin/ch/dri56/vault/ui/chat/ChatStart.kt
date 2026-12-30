package ch.dri56.vault.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ch.dri56.vault.data.DayClock
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.ui.parts.AppButton
import ch.dri56.vault.ui.parts.ButtonSize
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.ICON
import ch.dri56.vault.ui.parts.Kind
import ch.dri56.vault.ui.parts.PlainIconButton
import ch.dri56.vault.ui.parts.RowDivider
import ch.dri56.vault.ui.parts.SectionLabel
import ch.dri56.vault.ui.parts.shortDate
import ch.dri56.vault.ui.theme.AppIcons
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

/** 話し始めに出す「今日やる」のタスクの数 */
private const val START_TASKS = 3

/** 新しい相談の画面に出すもの: 今日やるタスクと、[taskId] から来たときのそのタスク */
class ChatStartViewModel(api: VaultApi, days: DayClock, taskId: String?) : ViewModel() {
    var plan by mutableStateOf<List<TaskView>>(emptyList())
        private set
    var today by mutableStateOf(days.today())
        private set
    /** このタスクについて話す（null ならタスクなし） */
    var task by mutableStateOf<TaskView?>(null)

    init {
        // 読めなくても相談は始められるので、失敗は知らせない
        viewModelScope.launch {
            if (taskId != null) (api.task(taskId) as? ApiResult.Ok)?.let { task = it.value }
            else {
                today = days.refresh()
                (api.daySummary(today) as? ApiResult.Ok)?.let { plan = it.value.planTasks }
            }
        }
    }
}

/** タスクに添える1行: プロジェクト、なければ期限。どちらもなければ null */
internal fun taskNote(t: TaskView, today: LocalDate): String? = t.project ?: t.due?.let { "期限 ${shortDate(it, today)}" }

/** 話し始めの案内（新しい相談と、会話が1つもない一覧で使う） */
@Composable
internal fun StartGuide(
    title: String,
    tasks: List<TaskView>,
    today: LocalDate,
    onTask: (TaskView) -> Unit,
    onPrompt: (Prompt) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        GuideHead(title, "ノートやタスクを参照して回答します")
        if (tasks.isNotEmpty()) {
            SectionLabel("今日やるタスクから話す")
            GroupCard {
                tasks.take(START_TASKS).forEachIndexed { i, t ->
                    if (i > 0) RowDivider()
                    Row(
                        Modifier.fillMaxWidth().clickable { onTask(t) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TaskLines(t, today, Modifier.weight(1f))
                        Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(ICON))
                    }
                }
            }
        }
        SectionLabel("よく使う質問")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PROMPTS.forEach { p -> AppButton(p.label, { onPrompt(p) }, kind = Kind.Quiet, size = ButtonSize.Chip) }
        }
    }
}

/** タスクを選んだ後の案内。[onClear] が null なら外せない（タスクの詳細から来たとき） */
@Composable
internal fun TaskGuide(task: TaskView, today: LocalDate, onClear: (() -> Unit)?, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        GuideHead("このタスクについて話す", "送信すると、タスクの内容も一緒に共有されます")
        GroupCard {
            Row(
                Modifier.padding(start = 16.dp, end = if (onClear == null) 16.dp else 4.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TaskLines(task, today, Modifier.weight(1f))
                if (onClear != null) PlainIconButton(AppIcons.Close, "タスクを外す", onClear)
            }
        }
    }
}

@Composable
private fun GuideHead(title: String, note: String) {
    Column(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(note, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TaskLines(t: TaskView, today: LocalDate, modifier: Modifier) {
    Column(modifier) {
        Text(t.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        taskNote(t, today)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}
