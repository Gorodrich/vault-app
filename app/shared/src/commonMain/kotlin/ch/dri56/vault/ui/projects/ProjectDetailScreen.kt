package ch.dri56.vault.ui.projects

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.Milestone
import ch.dri56.vault.data.api.ProjectDetail
import ch.dri56.vault.data.api.Research
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.platform.ScrollBar
import ch.dri56.vault.ui.parts.BackTopBar
import ch.dri56.vault.ui.parts.FoldRow
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.ICON
import ch.dri56.vault.ui.parts.IconText
import ch.dri56.vault.ui.parts.LinkButton
import ch.dri56.vault.ui.parts.LocalRefresh
import ch.dri56.vault.ui.parts.RowDivider
import ch.dri56.vault.ui.parts.SectionLabel
import ch.dri56.vault.ui.parts.StatusText
import ch.dri56.vault.ui.parts.isOverdue
import ch.dri56.vault.ui.parts.plainNote
import ch.dri56.vault.ui.parts.readable
import ch.dri56.vault.ui.parts.shortDate
import ch.dri56.vault.ui.parts.taskIdsIn
import ch.dri56.vault.ui.parts.withoutLeadingDate
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.accent
import ch.dri56.vault.ui.theme.accentText
import ch.dri56.vault.ui.theme.card
import ch.dri56.vault.ui.theme.onAccent
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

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
                ApiResult.NotConfigured -> error = "API に未接続です。設定から接続先を入力してください"
            }
        }
    }
}

/** マイルストーンを日付の順に並べ、「次」（最初のまだのもの）の位置を添える。なければ -1 */
internal fun orderedMilestones(list: List<Milestone>): Pair<List<Milestone>, Int> {
    val sorted = list.sortedBy { it.date }
    return sorted to sorted.indexOfFirst { !it.done }
}

/** 状態の欄のうち、点と日付で分からないことだけ。「済」「未」「済（同じ日付）」なら null */
internal fun milestoneNote(m: Milestone): String? =
    m.state.trim().takeIf { s -> s.replace(m.date, "").filter { it !in "（）() " } !in listOf("", "済", "未") }

/** プロジェクトの詳細（要件 2: 概要、現状、次の一手、最後に動いた日、マイルストーン、関連タスク）。[onBack] が null なら、一覧の隣に出している */
@Composable
fun ProjectDetailScreen(container: AppContainer, name: String, onOpenTask: (String) -> Unit, onBack: (() -> Unit)?) {
    val vm = viewModel(key = "project-$name") { ProjectDetailViewModel(container.api, name) }
    // タスクの詳細で済ませて戻ったときにも新しくする
    LifecycleResumeEffect(LocalRefresh.current) {
        vm.refresh()
        onPauseOrDispose { }
    }
    val today = container.days.today()
    var showClosed by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberScrollState()
    val titleBottom = remember { mutableIntStateOf(0) }
    // 名前が上に隠れたら、上の段に出す
    val titleHidden by remember { derivedStateOf { scroll.value > 0 && scroll.value >= titleBottom.intValue } }
    Column(Modifier.fillMaxSize()) {
        // 一覧の隣では、どれを開いているかは左の塗りで分かるので、上の段を出さない
        if (onBack != null) {
            BackTopBar(if (titleHidden) name else "", onBack)
            HorizontalDivider(color = if (titleHidden) MaterialTheme.colorScheme.outlineVariant else Color.Transparent)
        }
        Box(Modifier.weight(1f)) {
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).readable().padding(horizontal = 16.dp).padding(top = if (onBack != null) 4.dp else 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    name,
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.onSizeChanged { titleBottom.intValue = it.height },
                )
                vm.error?.let { e ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(e, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                        LinkButton("再読み込み", vm::refresh)
                    }
                }
                val p = vm.project ?: run {
                    if (vm.error == null) Text("読み込み中…")
                    return@Column
                }
                Facts(p, today)
                if (p.summary.isNotBlank()) {
                    Text(p.summary, style = MaterialTheme.typography.bodyLarge)
                }
                NextCard(p, today, onOpenTask)
                GroupCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CardHead("現状", p.currentUpdated.takeIf { it.isNotBlank() }?.let { "${shortDate(it, today)} 更新" })
                        SelectionContainer {
                            Text(plainNote(p.current).ifBlank { "（未記入）" }, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                if (p.milestones.isNotEmpty()) MilestoneCard(p.milestones, today)

                val open = p.tasks.filter { it.status == "open" }.sortedWith(compareBy(nullsLast()) { it.due })
                val closed = p.tasks.filter { it.status != "open" }.sortedByDescending { it.done ?: it.cancelled ?: "" }
                val nextIds = taskIdsIn(p.next)
                SectionLabel("タスク（未完了 ${open.size}）")
                if (open.isNotEmpty()) GroupCard {
                    open.forEachIndexed { i, t ->
                        if (i > 0) RowDivider()
                        TaskRow(t, today, onClick = { onOpenTask(t.id) }, isNext = t.id in nextIds)
                    }
                }
                if (closed.isNotEmpty()) GroupCard {
                    FoldRow("済み・取りやめ（${closed.size}）", showClosed) { showClosed = !showClosed }
                    if (showClosed) closed.forEach { t ->
                        RowDivider()
                        TaskRow(t, today, onClick = { onOpenTask(t.id) })
                    }
                }
                if (p.research.isNotEmpty()) {
                    SectionLabel("相談記録（${p.research.size}）")
                    GroupCard {
                        p.research.forEachIndexed { i, r ->
                            if (i > 0) RowDivider()
                            ResearchRow(r, today)
                        }
                    }
                }
            }
            ScrollBar(scroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
}

@Composable
private fun Facts(p: ProjectDetail, today: LocalDate) {
    val colors = MaterialTheme.colorScheme
    Text(
        buildAnnotatedString {
            append(p.group)
            p.deadline.takeIf { it.isNotBlank() }?.let {
                val late = isOverdue(it, today)
                append("　")
                withStyle(SpanStyle(color = if (late) colors.error else colors.onSurfaceVariant)) { append("締め切り ${shortDate(it, today)}" + if (late) "（期限切れ）" else "") }
            }
            p.lastMoved?.let { append("　最後に動いた日 ${shortDate(it, today)}") }
        },
        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
    )
}

/**
 * 次の一手。文が指すタスク（🆔）が1つならカード全体を押すと開き、2つ以上なら下に1行ずつ並べる。
 * タスクを指していなければ、押せない
 */
@Composable
private fun NextCard(p: ProjectDetail, today: LocalDate, onOpenTask: (String) -> Unit) {
    val ids = taskIdsIn(p.next)
    val colors = MaterialTheme.colorScheme
    val content = @Composable {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("次の一手", style = MaterialTheme.typography.labelMedium, color = colors.onAccent.copy(alpha = 0.85f))
            // 長い文は太くすると読みにくいので、短いときだけ大きくする
            val text = plainNote(p.next).ifBlank { "（なし）" }
            val short = text.length <= 60
            Text(
                text,
                style = if (short) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
            )
            if (ids.size == 1) NextTaskLine(taskState(p.tasks.firstOrNull { it.id == ids[0] }, today) ?: "タスクを開く")
            else ids.forEach { id ->
                val t = p.tasks.firstOrNull { it.id == id }
                NextTaskLine(
                    listOfNotNull(t?.title ?: "タスクを開く", taskState(t, today)).joinToString("・"),
                    Modifier.clickable { onOpenTask(id) }.heightIn(min = 48.dp),
                )
            }
        }
    }
    val shape = RoundedCornerShape(20.dp)
    if (ids.size == 1) {
        Surface(onClick = { onOpenTask(ids[0]) }, color = colors.accent, contentColor = colors.onAccent, shape = shape, modifier = Modifier.fillMaxWidth(), content = content)
    } else {
        Surface(color = colors.accent, contentColor = colors.onAccent, shape = shape, modifier = Modifier.fillMaxWidth(), content = content)
    }
}

/** 次の一手が指すタスクの今（期限か、もう終わっているか） */
private fun taskState(t: TaskView?, today: LocalDate): String? = when {
    t == null -> null
    t.status == "done" -> "このタスクは済み"
    t.status == "cancelled" -> "このタスクは取りやめ"
    t.due != null -> (if (isOverdue(t.due, today)) "期限切れ " else "期限 ") + shortDate(t.due, today)
    else -> null
}

@Composable
private fun NextTaskLine(text: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Icon(AppIcons.ChevronRight, contentDescription = null, modifier = Modifier.size(ICON))
    }
}

@Composable
private fun CardHead(title: String, note: String?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** 縦の線と点で、今がどのあたりかを見せる */
@Composable
private fun MilestoneCard(list: List<Milestone>, today: LocalDate) {
    val (sorted, next) = remember(list) { orderedMilestones(list) }
    GroupCard {
        Column(Modifier.padding(16.dp)) {
            CardHead("マイルストーン", "${sorted.count { it.done }} / ${sorted.size} 済み")
            Spacer(Modifier.height(8.dp))
            sorted.forEachIndexed { i, m -> MilestoneRow(m, i == next, i == sorted.lastIndex, today) }
        }
    }
}

@Composable
private fun MilestoneRow(m: Milestone, isNext: Boolean, last: Boolean, today: LocalDate) {
    val colors = MaterialTheme.colorScheme
    val muted = colors.onSurfaceVariant
    val late = !m.done && isOverdue(m.date, today)
    Row(
        Modifier.fillMaxWidth().drawBehind {
            val x = (NODE / 2 + 2.dp).toPx()
            if (!last) drawLine(muted.copy(alpha = 0.4f), Offset(x, NODE.toPx()), Offset(x, size.height), 1.dp.toPx())
        }.padding(bottom = if (last) 0.dp else 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.padding(horizontal = 2.dp).size(NODE).then(
                when {
                    m.done -> Modifier.background(muted, CircleShape)
                    isNext -> Modifier.border(5.dp, colors.accent, CircleShape)
                    else -> Modifier.border(1.5.dp, muted, CircleShape)
                },
            ),
            contentAlignment = Alignment.Center,
        ) { if (m.done) Icon(AppIcons.Check, contentDescription = "済み", tint = colors.card, modifier = Modifier.size(13.dp)) }
        Column(Modifier.weight(1f)) {
            Text(
                shortDate(m.date, today) + (if (isNext) "・次" else "") + if (late) "・期限切れ" else "",
                style = MaterialTheme.typography.labelMedium,
                color = if (late) colors.error else if (isNext) colors.accentText else muted,
            )
            Text(
                plainNote(m.content),
                style = if (isNext) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                color = if (m.done) muted else colors.onSurface,
            )
            milestoneNote(m)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = muted) }
        }
    }
}

private val NODE = 16.dp

/** 相談記録。ファイル名の頭の日付は除き、更新日を右に出す（押しても開かない） */
@Composable
private fun ResearchRow(r: Research, today: LocalDate) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(withoutLeadingDate(r.name), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (r.updated.isNotBlank()) IconText(null, shortDate(r.updated, today), Modifier.padding(top = 4.dp))
        }
        if (r.summary.isNotBlank()) Text(plainNote(r.summary), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        if (r.status.isNotBlank()) StatusText(r.status)
    }
}

