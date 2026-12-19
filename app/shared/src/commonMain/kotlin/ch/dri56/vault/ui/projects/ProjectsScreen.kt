package ch.dri56.vault.ui.projects

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.ProjectSummary
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.VaultApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** 「その他」（API の OTHER_GROUP と同じ） */
const val OTHER_GROUP = "その他"

/** group ひとつ分: 進行中のプロジェクトと、進行中のプロジェクトに入らない未完了のタスク */
data class GroupView(val group: String, val projects: List<ProjectSummary>, val looseTasks: List<TaskView>)

/**
 * プロジェクトタブ（要件 2）: 大分類（group）→ プロジェクト → タスク。
 * 未完了のタスク全体の一覧もここで兼ねる。どのプロジェクトにも入らないタスクは、group ごとの「その他（プロジェクトなし）」に出す。
 * 📁 のプロジェクトが進行中でない（一覧にない）タスクも、ここに 📁 つきで出す。
 */
class ProjectsViewModel(private val api: VaultApi) : ViewModel() {
    var groups by mutableStateOf<List<GroupView>?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun refresh() {
        viewModelScope.launch {
            val p = async { api.projects() }
            val t = async { api.openTasks() }
            val pr = p.await()
            val tr = t.await()
            if (pr !is ApiResult.Ok || tr !is ApiResult.Ok) {
                error = listOf(pr, tr).firstNotNullOfOrNull {
                    when (it) {
                        is ApiResult.Failure -> it.message
                        is ApiResult.Conflict -> it.message
                        ApiResult.NotConfigured -> "API につながっていない。設定で接続を入れる"
                        is ApiResult.Ok -> null
                    }
                } ?: "読み込めなかった"
                return@launch
            }
            error = null
            groups = buildGroups(pr.value.groups.map { it.group to it.projects }, tr.value.tasks)
        }
    }
}

internal fun buildGroups(projectGroups: List<Pair<String, List<ProjectSummary>>>, tasks: List<TaskView>): List<GroupView> {
    val active = projectGroups.flatMap { it.second }.map { it.name }.toSet()
    val loose = tasks.filter { it.project == null || it.project !in active }.groupBy { it.group ?: OTHER_GROUP }
    // group の順は API の順（タグ辞書の表の順、最後に「その他」）。API の一覧にない group は「その他」の前に足す
    val order = projectGroups.map { it.first }.toMutableList()
    loose.keys.filter { it !in order }.forEach { g ->
        val i = order.indexOf(OTHER_GROUP).takeIf { it >= 0 } ?: order.size
        order.add(i, g)
    }
    val byGroup = projectGroups.toMap()
    return order.map { g ->
        GroupView(g, byGroup[g].orEmpty(), loose[g].orEmpty().sortedWith(compareBy(nullsLast()) { it.due }))
    }.filter { it.projects.isNotEmpty() || it.looseTasks.isNotEmpty() }
}

@Composable
fun ProjectsScreen(container: AppContainer, onOpenProject: (String) -> Unit, onOpenTask: (String) -> Unit) {
    val vm = viewModel { ProjectsViewModel(container.api) }
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose { }
    }
    // 開いた「その他（プロジェクトなし）」の group
    val expanded = androidx.compose.runtime.remember { mutableStateSetOf<String>() }
    val groups = vm.groups
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("プロジェクト", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = vm::refresh) { Text("再読み込み") }
        }
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (groups == null) {
            if (vm.error == null) Text("読み込み中…")
            return@Column
        }
        LazyColumn(Modifier.fillMaxSize()) {
            groups.forEach { g ->
                item(key = "g-${g.group}") {
                    Text(
                        "${g.group}（${g.projects.size}）",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 16.dp, bottom = 4.dp),
                    )
                }
                items(g.projects, key = { "p-${it.name}" }) { p ->
                    ProjectRow(p, onClick = { onOpenProject(p.name) })
                    HorizontalDivider()
                }
                if (g.looseTasks.isNotEmpty()) {
                    val open = g.group in expanded
                    item(key = "l-${g.group}") {
                        Text(
                            (if (open) "▾ " else "▸ ") + "その他（プロジェクトなし）${g.looseTasks.size}",
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.fillMaxWidth()
                                .clickable { if (open) expanded -= g.group else expanded += g.group }
                                .padding(vertical = 10.dp),
                        )
                    }
                    if (open) {
                        items(g.looseTasks, key = { "t-${g.group}-${it.id}" }) { t ->
                            TaskRow(t, onClick = { onOpenTask(t.id) }, showProject = true)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectRow(p: ProjectSummary, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text("未完了 ${p.openTasks}", style = MaterialTheme.typography.bodySmall)
        }
        // 進捗は数字でなく「ここまで・次の一手」の短い文章（Vault 側の決定）
        if (p.current.isNotBlank()) {
            Text(p.current.trim(), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        } else if (p.summary.isNotBlank()) {
            Text(p.summary, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (p.next.isNotBlank()) {
            Text("次: ${p.next}", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        p.lastMoved?.let { Text("最後に動いた日 $it", style = MaterialTheme.typography.labelSmall) }
    }
}

/** タスクの1行（プロジェクトタブ・プロジェクトの詳細で使う） */
@Composable
internal fun TaskRow(t: TaskView, onClick: () -> Unit, showProject: Boolean = false) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                t.title,
                style = MaterialTheme.typography.bodyMedium,
                color = if (t.status == "open") MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
            )
            val sub = listOfNotNull(
                t.wait?.let { "待ち: ${it.what}" },
                t.project?.takeIf { showProject }?.let { "📁 $it" },
                t.start?.let { "🛫 $it" },
            )
            if (sub.isNotEmpty()) Text(sub.joinToString("・"), style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.padding(4.dp))
        Box { Text(t.due ?: t.done ?: t.cancelled ?: "", style = MaterialTheme.typography.bodySmall) }
    }
}
