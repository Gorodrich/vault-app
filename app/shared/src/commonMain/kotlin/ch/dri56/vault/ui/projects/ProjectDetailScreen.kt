package ch.dri56.vault.ui.projects

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.ProjectDetail
import ch.dri56.vault.data.api.VaultApi
import kotlinx.coroutines.launch

class ProjectDetailViewModel(private val api: VaultApi, val name: String) : ViewModel() {
    var project by mutableStateOf<ProjectDetail?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun refresh() {
        viewModelScope.launch {
            when (val r = api.project(name)) {
                is ApiResult.Ok -> { project = r.value; error = null }
                is ApiResult.Failure -> error = r.message
                is ApiResult.Conflict -> error = r.message
                ApiResult.NotConfigured -> error = "API につながっていない。設定で接続を入れる"
            }
        }
    }
}

/** プロジェクトの詳細（要件 2: 概要、現状、次の一手、最後に動いた日、マイルストーン、関連タスク） */
@Composable
fun ProjectDetailScreen(container: AppContainer, name: String, onOpenTask: (String) -> Unit, onBack: () -> Unit) {
    val vm = viewModel(key = "project-$name") { ProjectDetailViewModel(container.api, name) }
    // タスクの詳細で済ませて戻ったときにも新しくする
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose { }
    }
    var showClosed by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row { TextButton(onClick = onBack) { Text("← 戻る") } }
        Text(name, style = MaterialTheme.typography.headlineSmall)
        vm.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val p = vm.project ?: run {
            if (vm.error == null) Text("読み込み中…")
            return@Column
        }
        Text(
            listOfNotNull(p.group, p.deadline.takeIf { it.isNotBlank() }?.let { "締め切り $it" }, p.lastMoved?.let { "最後に動いた日 $it" })
                .joinToString("・"),
            style = MaterialTheme.typography.bodySmall,
        )
        if (p.summary.isNotBlank()) Text(p.summary, style = MaterialTheme.typography.bodyMedium)

        Section("現状" + if (p.currentUpdated.isNotBlank()) "（${p.currentUpdated}）" else "")
        Text(p.current.trim().ifBlank { "（まだ書かれていない）" }, style = MaterialTheme.typography.bodyMedium)

        Section("次の一手")
        Text(p.next.ifBlank { "（なし）" }, style = MaterialTheme.typography.bodyMedium)

        if (p.milestones.isNotEmpty()) {
            Section("マイルストーン")
            p.milestones.forEach { m ->
                Text(
                    "${if (m.done) "✓" else "・"} ${m.date}　${m.content}" + if (m.state.isNotBlank()) "（${m.state}）" else "",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (m.done) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface,
                )
            }
        }

        val open = p.tasks.filter { it.status == "open" }
        val closed = p.tasks.filter { it.status != "open" }.sortedByDescending { it.done ?: it.cancelled ?: "" }
        Section("タスク（未完了 ${open.size}）")
        open.sortedWith(compareBy(nullsLast()) { it.due }).forEach { t ->
            TaskRow(t, onClick = { onOpenTask(t.id) })
            HorizontalDivider()
        }
        if (closed.isNotEmpty()) {
            Text(
                (if (showClosed) "▾ " else "▸ ") + "済み・取りやめ ${closed.size}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth().clickable { showClosed = !showClosed }.padding(vertical = 8.dp),
            )
            if (showClosed) closed.forEach { t -> TaskRow(t, onClick = { onOpenTask(t.id) }) }
        }

        if (p.research.isNotEmpty()) {
            Section("相談記録")
            p.research.forEach { r ->
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text(r.name, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        listOf(r.updated, r.status, r.summary).filter { it.isNotBlank() }.joinToString("・"),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
}
