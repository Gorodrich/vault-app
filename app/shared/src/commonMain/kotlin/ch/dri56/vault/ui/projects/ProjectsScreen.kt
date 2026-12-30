package ch.dri56.vault.ui.projects

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.DayClock
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.ProjectSummary
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.platform.ScrollBar
import ch.dri56.vault.platform.isDesktop
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.IconText
import ch.dri56.vault.ui.parts.LocalRefresh
import ch.dri56.vault.ui.parts.RefreshBox
import ch.dri56.vault.ui.parts.RefreshButton
import ch.dri56.vault.ui.parts.StatusPill
import ch.dri56.vault.ui.parts.daysSince
import ch.dri56.vault.ui.parts.isDueSoon
import ch.dri56.vault.ui.parts.isOverdue
import ch.dri56.vault.ui.parts.plainNote
import ch.dri56.vault.ui.parts.selectedFill
import ch.dri56.vault.ui.parts.shortDate
import ch.dri56.vault.ui.theme.AppIcons
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

/** 「その他」（API の OTHER_GROUP と同じ） */
const val OTHER_GROUP = "その他"

/** group ひとつ分: 進行中のプロジェクトと、進行中のプロジェクトに入らない未完了のタスク */
data class GroupView(val group: String, val projects: List<ProjectSummary>, val looseTasks: List<TaskView>)

/**
 * プロジェクトタブ（要件 2）: 大分類（group）→ プロジェクト → タスク。
 * 未完了のタスク全体の一覧もここで兼ねる。どのプロジェクトにも入らないタスクは、group ごとの「単発のタスク」に出す。
 * 📁 のプロジェクトが進行中でない（一覧にない）タスクも、ここに 📁 つきで出す。
 */
class ProjectsViewModel(private val api: VaultApi, private val days: DayClock) : ViewModel() {
    val today: LocalDate get() = days.today()
    /** 開いた「単発のタスク」の group。タスクの詳細から戻っても開いたままにするため、ここに置く */
    val expanded = mutableStateSetOf<String>()
    /** プロジェクトの名前 → 期限切れのタスクの数 */
    var overdue by mutableStateOf<Map<String, Int>>(emptyMap())
        private set
    /** 引っ張って・ボタンで更新している間（開いたときの読み直しでは出さない） */
    var pulling by mutableStateOf(false)
        private set
    var groups by mutableStateOf<List<GroupView>?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    fun pull() {
        pulling = true
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val p = async { api.projects() }
            val t = async { api.openTasks() }
            val pr = p.await()
            val tr = t.await()
            pulling = false
            if (pr !is ApiResult.Ok || tr !is ApiResult.Ok) {
                error = listOf(pr, tr).firstNotNullOfOrNull {
                    when (it) {
                        is ApiResult.Failure -> it.message
                        is ApiResult.Conflict -> it.message
                        ApiResult.NotConfigured -> "API に未接続です。設定から接続先を入力してください"
                        is ApiResult.Ok -> null
                    }
                } ?: "読み込めませんでした"
                return@launch
            }
            error = null
            groups = buildGroups(pr.value.groups.map { it.group to it.projects }, tr.value.tasks)
            overdue = overdueByProject(tr.value.tasks, today)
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

internal fun overdueByProject(tasks: List<TaskView>, today: LocalDate): Map<String, Int> =
    tasks.filter { it.project != null && isOverdue(it.due, today) }.groupingBy { it.project!! }.eachCount()

/** 最後に動いた日からこの日数たったプロジェクトには、時計の印を付ける */
private const val STALE_DAYS = 14

@Composable
fun ProjectsScreen(container: AppContainer, onOpenProject: (String) -> Unit, onOpenTask: (String) -> Unit, selected: String? = null) {
    val vm = viewModel { ProjectsViewModel(container.api, container.days) }
    LifecycleResumeEffect(LocalRefresh.current) {
        vm.refresh()
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxSize()) {
        // PC では、一覧を動かしても再読み込みのボタンが残るように、見出しを一覧の外に置く
        if (isDesktop) Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            ProjectsTitle(Modifier.weight(1f).padding(vertical = 12.dp))
            RefreshButton(vm.pulling, vm::pull)
        }
        RefreshBox(vm.pulling, vm::pull) { ProjectList(vm, onOpenProject, onOpenTask, selected) }
    }
}

@Composable
private fun ProjectsTitle(modifier: Modifier = Modifier) {
    Text("プロジェクト", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = modifier)
}

@Composable
private fun ProjectList(vm: ProjectsViewModel, onOpenProject: (String) -> Unit, onOpenTask: (String) -> Unit, selected: String?) {
    val groups = vm.groups
    val today = vm.today
    Box(Modifier.fillMaxSize()) {
        val list = rememberLazyListState()
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = if (isDesktop) 0.dp else 12.dp, bottom = 16.dp)) {
            if (!isDesktop) item(key = "title") { ProjectsTitle() }
            vm.error?.let { e ->
                item(key = "error") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(e, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                        TextButton(onClick = vm::refresh) { Text("再読み込み") }
                    }
                }
            }
            if (groups == null) {
                if (vm.error == null) item(key = "loading") { Text("読み込み中…", modifier = Modifier.padding(top = 12.dp)) }
                return@LazyColumn
            }
            groups.forEach { g ->
                item(key = "g-${g.group}") {
                    Text(
                        g.group + if (g.projects.isEmpty()) "" else "（${g.projects.size}）",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp),
                    )
                }
                item(key = "c-${g.group}") {
                    GroupCard {
                        g.projects.forEachIndexed { i, p ->
                            if (i > 0) InsetDivider()
                            ProjectRow(p, vm.overdue[p.name] ?: 0, today, p.name == selected, onClick = { onOpenProject(p.name) })
                        }
                        if (g.looseTasks.isNotEmpty()) {
                            if (g.projects.isNotEmpty()) InsetDivider()
                            val open = g.group in vm.expanded
                            FoldRow("単発のタスク（${g.looseTasks.size}）", open, late = g.looseTasks.count { isOverdue(it.due, today) }) {
                                if (open) vm.expanded -= g.group else vm.expanded += g.group
                            }
                            if (open) g.looseTasks.forEach { t ->
                                InsetDivider()
                                TaskRow(t, today, onClick = { onOpenTask(t.id) }, showProject = true)
                            }
                        }
                    }
                }
            }
        }
        ScrollBar(list, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

@Composable
internal fun InsetDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

/** 押すと開くまとまりの見出し。[late] は中にある期限切れの数（閉じていても気づけるように） */
@Composable
internal fun FoldRow(title: String, open: Boolean, late: Int = 0, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .clickable(onClickLabel = if (open) "閉じる" else "開く", role = Role.Button, onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
        if (late > 0) LatePill("期限切れ $late")
        Icon(if (open) AppIcons.ExpandLess else AppIcons.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun LatePill(text: String) {
    StatusPill(text, container = MaterialTheme.colorScheme.errorContainer, content = MaterialTheme.colorScheme.onErrorContainer)
}

@Composable
private fun ProjectRow(p: ProjectSummary, late: Int, today: LocalDate, selected: Boolean, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().selectedFill(selected).clickable(onClick = onClick).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(p.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (late > 0) LatePill("期限切れ $late")
            Text("未完了 ${p.openTasks}", style = MaterialTheme.typography.labelMedium, color = muted)
        }
        // 進捗は数字でなく「ここまで・次の一手」の短い文章（Vault 側の決定）
        val now = plainNote(p.current.ifBlank { p.summary })
        if (now.isNotEmpty()) Text(now, style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val next = plainNote(p.next)
        if (next.isNotEmpty()) Surface(
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(AppIcons.ArrowForward, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("次: $next", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        p.lastMoved?.let { moved ->
            val days = daysSince(moved, today)
            val stale = days != null && days >= STALE_DAYS
            IconText(
                if (stale) AppIcons.Schedule else null,
                "最後に動いた日 ${shortDate(moved, today)}" + when (days) { null -> ""; 0 -> "（今日）"; else -> "（${days}日前）" },
                color = if (stale) MaterialTheme.colorScheme.onSurface else muted,
            )
        }
    }
}

/** タスクの1行（プロジェクトタブ・プロジェクトの詳細で使う）。カードの中に置く */
@Composable
internal fun TaskRow(t: TaskView, today: LocalDate, onClick: () -> Unit, showProject: Boolean = false, isNext: Boolean = false) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val open = t.status == "open"
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(t.title, style = MaterialTheme.typography.bodyLarge, color = if (open) MaterialTheme.colorScheme.onSurface else muted)
            if (isNext) IconText(AppIcons.ArrowForward, "次の一手")
            t.wait?.let { IconText(AppIcons.Schedule, "待ち: ${it.what}") }
            t.project?.takeIf { showProject }?.let { IconText(AppIcons.Folder, it) }
            t.start?.takeIf { open }?.let { IconText(AppIcons.PlayArrow, "開始 ${shortDate(it, today)}") }
        }
        val due = t.due
        when {
            t.status == "cancelled" -> IconText(null, "取りやめ" + t.cancelled?.let { " ${shortDate(it, today)}" }.orEmpty())
            !open -> IconText(null, t.done?.let { shortDate(it, today) }.orEmpty())
            due == null -> Unit
            isOverdue(due, today) -> LatePill("期限切れ ${shortDate(due, today)}")
            isDueSoon(due, today) -> StatusPill(
                shortDate(due, today),
                container = MaterialTheme.colorScheme.primaryContainer,
                content = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            else -> IconText(null, shortDate(due, today))
        }
        Icon(AppIcons.ChevronRight, contentDescription = null, tint = muted, modifier = Modifier.size(20.dp))
    }
}
