package ch.dri56.vault.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ch.dri56.vault.data.DayClock
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.shortDate
import ch.dri56.vault.ui.projects.InsetDivider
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
    gemini: Boolean = false,
) {
    Column(modifier.fillMaxWidth()) {
        GuideHead(title, "ノートやタスクを参照して回答します")
        if (tasks.isNotEmpty()) {
            SectionLabel("今日やるタスクから話す")
            GroupCard {
                tasks.take(START_TASKS).forEachIndexed { i, t ->
                    if (i > 0) InsetDivider()
                    Row(
                        Modifier.fillMaxWidth().clickable { onTask(t) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TaskLines(t, today, Modifier.weight(1f))
                        Icon(AppIcons.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        SectionLabel("よく使う質問")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PROMPTS.filter { !gemini || !it.needsCalendar }.forEach { p -> SuggestionChip(onClick = { onPrompt(p) }, label = { Text(p.label) }) }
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
                if (onClear != null) IconButton(onClick = onClear) { Icon(AppIcons.Close, contentDescription = "タスクを外す") }
            }
        }
    }
}

@Composable
private fun GuideHead(title: String, note: String) {
    val c = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(color = c.primaryContainer, contentColor = c.primary, shape = CircleShape) {
            Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) { Icon(AppIcons.Chat, contentDescription = null) }
        }
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(note, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun TaskLines(t: TaskView, today: LocalDate, modifier: Modifier) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(AppIcons.TaskAlt, contentDescription = null, tint = muted, modifier = Modifier.size(20.dp))
        Column {
            Text(t.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            taskNote(t, today)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}
