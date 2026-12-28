package ch.dri56.vault.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import ch.dri56.vault.data.api.ChatView
import ch.dri56.vault.data.api.ChatsResponse
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.platform.ScrollBar
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.LocalRefresh
import ch.dri56.vault.ui.parts.selectedFill
import ch.dri56.vault.ui.parts.IconText
import ch.dri56.vault.ui.parts.StatusPill
import ch.dri56.vault.ui.projects.InsetDivider
import ch.dri56.vault.ui.theme.AppIcons
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

/** 返事を作っている会話があるとき、一覧を読み直す間隔 */
private const val POLL_MS = 5_000L

/** 相談タブの会話の一覧（要件 2節の相談タブ・4.44）。新しく話した順 */
class ChatListViewModel(private val api: VaultApi, private val days: DayClock) : ViewModel() {
    var chats by mutableStateOf<List<ChatView>?>(null)
        private set
    /** 「今日やる」のうち、まだ済んでいないもの */
    var plan by mutableStateOf<List<TaskView>>(emptyList())
        private set
    var today by mutableStateOf(days.today())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    /** 引っ張って更新している間（開いたときの読み直しでは出さない） */
    var pulling by mutableStateOf(false)
        private set

    // 会話から戻っても絞り込みを残すため、ここに置く
    internal var filter by mutableStateOf<ChatFilter>(ChatFilter.All)
    var searching by mutableStateOf(false)
        private set
    var query by mutableStateOf("")

    fun openSearch() {
        searching = true
    }

    fun closeSearch() {
        searching = false
        query = ""
    }

    fun pull() {
        pulling = true
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val list = async { api.chats() }
            // 今日やるタスクは添え物なので、読めなくても知らせない（前のものを残す）
            launch {
                today = days.refresh()
                (api.daySummary(today) as? ApiResult.Ok)?.let { plan = it.value.planTasks }
            }
            take(list.await())
            pulling = false
        }
    }

    /** 画面を出している間、返事を作っている会話があれば読み直す（作り終わったことが分かるように） */
    fun watch(): Job = viewModelScope.launch {
        while (true) {
            delay(POLL_MS)
            if (chats.orEmpty().any { it.running }) take(api.chats())
        }
    }

    private fun take(r: ApiResult<ChatsResponse>) {
        when (r) {
            is ApiResult.Ok -> { chats = r.value.chats; error = null }
            else -> error = failureText(r)
        }
    }
}

/**
 * 相談タブ: 会話の一覧。日のまとまりごとに1枚のカード。
 * [onNewChat] はタスクの番号と、入力欄に入れておく文を渡す（どちらもなければ空の相談）。
 * [selected] は隣に出している会話。その状態（[shown]）が変わったら、一覧も読み直す
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatListScreen(container: AppContainer, onOpenChat: (String) -> Unit, onNewChat: (taskId: String?, draft: String?) -> Unit, selected: String? = null, shown: ChatView? = null) {
    val vm = viewModel { ChatListViewModel(container.api, container.days) }
    LifecycleResumeEffect(LocalRefresh.current) {
        vm.refresh()
        val watching = vm.watch()
        onPauseOrDispose { watching.cancel() }
    }
    // 隣の会話を始めた・送った・返事が終わった
    LaunchedEffect(shown?.id, shown?.status, shown?.running, shown?.remoteUrl) { if (shown != null) vm.refresh() }
    val chats = vm.chats
    val lines = remember(chats, vm.filter, vm.query) { filterChats(chats.orEmpty(), vm.filter, vm.query) }
    val sections = remember(lines, vm.today) { chatSections(lines, vm.today) }
    val narrowed = vm.filter != ChatFilter.All || vm.query.isNotBlank()
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            ListHead(vm, canSearch = !chats.isNullOrEmpty())
            PullToRefreshBox(isRefreshing = vm.pulling, onRefresh = vm::pull, modifier = Modifier.fillMaxSize()) {
                // 下の余白は、最後の行が「新しい相談」のボタンに隠れないように
                val list = rememberLazyListState()
                val fresh = remember(vm.plan, chats, narrowed) { if (narrowed) emptyList() else tasksWithoutChat(vm.plan, chats.orEmpty()) }
                // タスクは会話より後に届くことがある。一番上を見ているときは、上に足した段が画面の外に隠れないようにする
                DisposableEffect(fresh.isNotEmpty()) {
                    if (list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0) list.requestScrollToItem(0)
                    onDispose { }
                }
                LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 96.dp)) {
                    vm.error?.let { e ->
                        item(key = "error") {
                            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(e, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                                TextButton(onClick = vm::refresh) { Text("再読み込み") }
                            }
                        }
                    }
                    if (chats == null) {
                        if (vm.error == null) item(key = "loading") { Text("読み込み中…", modifier = Modifier.padding(horizontal = 16.dp)) }
                        return@LazyColumn
                    }
                    if (chats.isEmpty()) {
                        item(key = "guide") {
                            StartGuide(
                                title = "何から相談しますか？",
                                tasks = vm.plan,
                                today = vm.today,
                                onTask = { onNewChat(it.id, null) },
                                onPrompt = { onNewChat(null, it.text) },
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                        return@LazyColumn
                    }
                    if (fresh.isNotEmpty()) item(key = "plan") { PlanStrip(fresh, vm.today, onClick = { onNewChat(it.id, null) }) }
                    if (sections.isEmpty()) item(key = "none") {
                        Text(
                            "一致する会話がありません",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                        )
                    }
                    sections.forEach { s ->
                        item(key = "h-${s.title}") { SectionLabel(s.title, Modifier.padding(horizontal = 16.dp)) }
                        item(key = "c-${s.title}") {
                            GroupCard(Modifier.padding(horizontal = 16.dp)) {
                                s.lines.forEachIndexed { i, l ->
                                    // 作成中の行は、下の動く棒が区切りになる
                                    if (i > 0 && !s.lines[i - 1].chat.running) InsetDivider()
                                    ChatRow(l, l.chat.id == selected, onClick = { onOpenChat(l.chat.id) })
                                }
                            }
                        }
                    }
                }
                ScrollBar(list, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        }
        ExtendedFloatingActionButton(
            onClick = { onNewChat(null, null) },
            icon = { Icon(AppIcons.Add, contentDescription = "新しい相談") },
            text = { Text("新しい相談") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }
}

/** 見出し・検索・絞り込み（一覧を動かしても残す） */
@Composable
private fun ListHead(vm: ChatListViewModel, canSearch: Boolean) {
    if (vm.searching) {
        val focus = remember { FocusRequester() }
        // 会話から戻ったときは、キーボードを出さない
        LaunchedEffect(Unit) { if (vm.query.isEmpty()) focus.requestFocus() }
        OutlinedTextField(
            value = vm.query,
            onValueChange = { vm.query = it },
            placeholder = { Text("タイトル・プロジェクト名で検索", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(AppIcons.Search, contentDescription = null) },
            trailingIcon = { IconButton(onClick = vm::closeSearch) { Icon(AppIcons.Close, contentDescription = "検索を閉じる") } },
            singleLine = true,
            shape = CircleShape,
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp).focusRequester(focus),
        )
    } else Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("相談", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
        if (canSearch) IconButton(onClick = vm::openSearch) { Icon(AppIcons.Search, contentDescription = "検索") }
    }
    val chats = vm.chats.orEmpty()
    val filters = remember(chats) {
        buildList {
            add(ChatFilter.All to "すべて")
            if (chats.any { it.taskId != null }) add(ChatFilter.Tasks to "タスク")
            chatProjects(chats).forEach { add(ChatFilter.Project(it) to it) }
        }
    }
    if (filters.size > 1) LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(filters) { (f, label) ->
            FilterChip(selected = vm.filter == f, onClick = { vm.filter = f }, label = { Text(label) })
        }
    }
}

@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp),
    )
}

/** 今日やるタスクのうち、まだ相談のないもの。押すとそのタスクの相談を始める */
@Composable
private fun PlanStrip(tasks: List<TaskView>, today: LocalDate, onClick: (TaskView) -> Unit) {
    Column {
        SectionLabel("今日やるタスクから相談", Modifier.padding(horizontal = 16.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(tasks, key = { it.id }) { t ->
                GroupCard(Modifier.width(240.dp)) {
                    Column(Modifier.fillMaxWidth().clickable { onClick(t) }.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Text(t.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            taskNote(t, today) ?: "単発のタスク",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatRow(l: ChatLine, selected: Boolean, onClick: () -> Unit) {
    val c = l.chat
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().selectedFill(selected).clickable(onClick = onClick)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (c.taskId != null) Icon(AppIcons.TaskAlt, contentDescription = "タスクの相談", tint = muted, modifier = Modifier.padding(top = 2.dp).size(20.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(c.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                previewLine(c)?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val pill = hasPill(c)
                if (pill || c.isGemini || c.project != null) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (pill) ChatPill(c)
                    if (c.isGemini) StatusPill("Gemini")
                    c.project?.let { IconText(AppIcons.Folder, it, Modifier.weight(1f, fill = false)) }
                }
            }
            Text(l.time, style = MaterialTheme.typography.bodySmall, color = muted, modifier = Modifier.padding(top = 2.dp))
        }
        if (c.running) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
    }
}

private fun hasPill(c: ChatView): Boolean = c.running || c.remoteUrl != null || c.status in setOf("error", "interrupted", "stopped")

/** 会話の状態の札。ふつうに終わったものには出さない */
@Composable
private fun ChatPill(c: ChatView) {
    val s = MaterialTheme.colorScheme
    when {
        c.running -> StatusPill("回答を生成中", icon = AppIcons.Sync, container = s.primaryContainer, content = s.onPrimaryContainer)
        c.remoteUrl != null -> StatusPill("Claude アプリで継続中", icon = AppIcons.OpenInNew, container = s.tertiaryContainer, content = s.onTertiaryContainer)
        c.status == "error" -> StatusPill("失敗", icon = AppIcons.Warning, container = s.errorContainer, content = s.onErrorContainer)
        c.status == "interrupted" -> StatusPill("途中で終了", icon = AppIcons.Warning, container = s.errorContainer, content = s.onErrorContainer)
        c.status == "stopped" -> StatusPill("停止")
    }
}
