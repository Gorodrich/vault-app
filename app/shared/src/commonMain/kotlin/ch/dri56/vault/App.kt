package ch.dri56.vault

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import ch.dri56.vault.data.api.ChatView
import ch.dri56.vault.ui.chat.ChatListScreen
import ch.dri56.vault.ui.chat.ChatScreen
import ch.dri56.vault.ui.diary.DiaryScreen
import ch.dri56.vault.ui.parts.CenteredWhenWide
import ch.dri56.vault.ui.parts.ListDetail
import ch.dri56.vault.ui.parts.LocalEnterSends
import ch.dri56.vault.ui.parts.LocalRefresh
import ch.dri56.vault.ui.parts.isTabletWindow
import ch.dri56.vault.ui.parts.isWideWindow
import ch.dri56.vault.ui.parts.rememberListDetailState
import ch.dri56.vault.ui.projects.ProjectDetailScreen
import ch.dri56.vault.ui.projects.ProjectsScreen
import ch.dri56.vault.ui.settings.ConnectionSettingsScreen
import ch.dri56.vault.ui.task.TaskDetailScreen
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.VaultTheme
import ch.dri56.vault.ui.today.TodayScreen
import ch.dri56.vault.ui.triage.TriageScreen
import ch.dri56.vault.ui.update.UpdateBar
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.Serializable

// 下のタブ4つ（要件 2「大枠」）。行き先は型つき（Navigation 2.x）
@Serializable object TodayRoute
@Serializable object ProjectsRoute
@Serializable object DiaryRoute
@Serializable object ChatRoute
@Serializable object SettingsRoute
/** 朝の振り分け・夜の締め（全画面）。waitingOnly なら待ちの一覧だけ（今日タブの「待ち N」から） */
@Serializable data class TriageRoute(val waitingOnly: Boolean = false, val night: Boolean = false)
/** タスクの詳細（どのタブからも開く） */
@Serializable data class TaskRoute(val id: String)
/** プロジェクトの詳細 */
@Serializable data class ProjectRoute(val name: String)
/** 1つの会話（チャット）。id が null なら新しい会話（taskId があればタスクから始めた相談） */
@Serializable data class ChatThreadRoute(val id: String? = null, val taskId: String? = null, val fromShare: Boolean = false, val draft: String? = null)

private data class Tab(val label: String, val icon: ImageVector, val on: ImageVector, val route: Any)

private val tabs = listOf(
    Tab("今日", AppIcons.Sunny, AppIcons.SunnyBold, TodayRoute),
    Tab("プロジェクト", AppIcons.GridView, AppIcons.GridViewBold, ProjectsRoute),
    Tab("日記", AppIcons.Edit, AppIcons.EditBold, DiaryRoute),
    Tab("相談", AppIcons.Chat, AppIcons.ChatBold, ChatRoute),
)

/** 外（PC のショートカットキーなど）からの操作。はじめの4つは tabs と同じ順 */
enum class AppCommand { Today, Projects, Diary, Chat, Settings, Refresh, ConsultShared }

/** 全画面で出すもの（朝の振り分け・設定・詳細）。タブを隠す */
private fun NavDestination?.isFullScreen(): Boolean =
    listOf(TriageRoute::class, SettingsRoute::class, TaskRoute::class, ProjectRoute::class, ChatThreadRoute::class).any { this?.hasRoute(it) == true }

/** [fromShare] なら、共有で受け取ったものを入れた新しい相談から始める（戻ると [onExit] で閉じ、共有した元のアプリに戻る） */
@Composable
fun App(container: AppContainer, fromShare: Boolean = false, commands: Flow<AppCommand> = emptyFlow(), onExit: () -> Unit = {}) {
    var refresh by remember { mutableStateOf(0) }
    val enterSends by container.settings.enterSends.collectAsState(false)
    VaultTheme { CompositionLocalProvider(LocalRefresh provides refresh, LocalEnterSends provides enterSends) {
        val navController = rememberNavController()
        val backStackEntry by navController.currentBackStackEntryAsState()
        val current = backStackEntry?.destination
        // 広い画面（Pad 5 の横）では、タブを下でなく左端に出して、高さを中身に譲る（要件 4.57）
        val wide = isWideWindow()
        val tablet by rememberUpdatedState(isTabletWindow())
        // 1列で、タブの中の詳細が一覧に代わって出ている間
        var covered by remember { mutableStateOf(false) }
        // 相談タブの詳細に出したい会話（通知から）
        var chatToShow by remember { mutableStateOf<String?>(null) }
        fun openTab(tab: Tab) = navController.navigate(tab.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
        LaunchedEffect(commands) {
            commands.collect { c ->
                val at = navController.currentDestination
                when (c) {
                    AppCommand.Refresh -> refresh++
                    AppCommand.Settings -> if (at?.hasRoute(SettingsRoute::class) != true) navController.navigate(SettingsRoute)
                    AppCommand.ConsultShared -> navController.navigate(ChatThreadRoute(fromShare = true))
                    // 振り分けや詳細の途中では、押し間違いで抜けないようにする
                    else -> if (!at.isFullScreen()) openTab(tabs[c.ordinal])
                }
            }
        }
        // 夜の締めの声かけの予約を設定に合わせる（再起動・更新の後も、開けば入る）
        LaunchedEffect(Unit) { container.reminder.syncNight() }
        // 期限が近いことの通知も同じ（つながらなくても、前に読めた期限で入れる）
        LaunchedEffect(Unit) { container.expiry.sync() }
        // 相談の返事のプッシュ通知の宛先（前に登録できなかった分・許可が変わった分もここで合う）
        LaunchedEffect(Unit) { container.push.sync() }
        // 新しい版が出ていないか（1日1回まで。要件 4.59）
        LaunchedEffect(Unit) { container.updater.run() }
        LaunchedEffect(Unit) {
            container.stays.resume()
            container.stays.send()
        }
        // 相談の返事の通知から開いたら、その会話を開く（もう開いていれば、そのまま）
        LaunchedEffect(Unit) {
            container.pendingOpenChat.collect { id ->
                if (id != null) {
                    container.pendingOpenChat.value = null
                    val at = navController.currentDestination
                    when {
                        container.push.openChat == id -> Unit
                        // タブを見ているときは相談タブの中に出す。全画面の途中なら、戻れるように上に重ねる
                        tablet && !at.isFullScreen() -> {
                            chatToShow = id
                            if (at?.hasRoute(ChatRoute::class) != true) openTab(tabs.first { it.route == ChatRoute })
                        }
                        else -> navController.navigate(ChatThreadRoute(id = id))
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            container.pendingOpenSettings.collect { open ->
                if (open) {
                    container.pendingOpenSettings.value = false
                    navController.navigate(SettingsRoute) { launchSingleTop = true }
                }
            }
        }
        // 夜の締めの声かけの通知から開いたら、夜の締めを開く
        LaunchedEffect(Unit) {
            container.pendingOpenNight.collect { open ->
                if (open) {
                    container.pendingOpenNight.value = false
                    navController.navigate(TriageRoute(night = true))
                }
            }
        }
        // 全画面の流れ（朝の振り分け）・設定・詳細の画面では、下のタブを隠す
        val fullScreen = current.isFullScreen() || covered
        Scaffold(
            topBar = { if (!fullScreen) UpdateBar(container.updater) },
            bottomBar = {
                if (!fullScreen && !wide) Row(Modifier.fillMaxWidth().navigationBarsPadding().height(64.dp).selectableGroup()) {
                    tabs.forEach { tab -> TabItem(tab, current?.hasRoute(tab.route::class) == true, Modifier.weight(1f).fillMaxHeight()) { openTab(tab) } }
                }
            },
        ) { padding ->
            // 下のタブ・画面の端の分は取ったと伝える（キーボードを出したとき、imePadding が二重に空けないように）
            Row(Modifier.padding(padding).consumeWindowInsets(padding)) {
                if (!fullScreen && wide) Column(Modifier.width(84.dp).fillMaxHeight().selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
                    tabs.forEach { tab -> TabItem(tab, current?.hasRoute(tab.route::class) == true, Modifier.fillMaxWidth().height(64.dp)) { openTab(tab) } }
                }
                NavHost(
                    navController = navController,
                    startDestination = if (fromShare) ChatThreadRoute(fromShare = true) else TodayRoute,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                ) {
                    composable<TodayRoute> {
                        TodayScreen(
                            container,
                            onOpenSettings = { navController.navigate(SettingsRoute) },
                            onOpenTask = { navController.navigate(TaskRoute(it)) },
                            onOpenTriage = { navController.navigate(TriageRoute()) },
                            onOpenWaiting = { navController.navigate(TriageRoute(waitingOnly = true)) },
                            onOpenNight = { navController.navigate(TriageRoute(night = true)) },
                        )
                    }
                    composable<TriageRoute> { entry ->
                        val route = entry.toRoute<TriageRoute>()
                        CenteredWhenWide {
                            TriageScreen(
                                container,
                                route.waitingOnly,
                                route.night,
                                onOpenTask = { navController.navigate(TaskRoute(it)) },
                                onClose = { navController.popBackStack() },
                            )
                        }
                    }
                    composable<TaskRoute> { entry ->
                        val taskId = entry.toRoute<TaskRoute>().id
                        CenteredWhenWide {
                            TaskDetailScreen(
                                container,
                                taskId,
                                onBack = { navController.popBackStack() },
                                // 戻るでタスクに戻れる（2節）
                                onConsult = { chatId -> navController.navigate(ChatThreadRoute(id = chatId, taskId = taskId)) },
                            )
                        }
                    }
                    composable<SettingsRoute> {
                        CenteredWhenWide {
                            ConnectionSettingsScreen(container, onBack = { navController.popBackStack() })
                        }
                    }
                    composable<ProjectsRoute> {
                        val pane = rememberListDetailState()
                        val shown by pane.nav.currentBackStackEntryAsState()
                        val selected = shown?.takeIf { it.destination.hasRoute<ProjectRoute>() }?.toRoute<ProjectRoute>()?.name
                        ListDetail(
                            pane,
                            emptyText = "プロジェクトを選ぶと、ここに詳細が表示されます",
                            onCover = { covered = it },
                            list = {
                                ProjectsScreen(
                                    container,
                                    onOpenProject = {
                                        if (!tablet) navController.navigate(ProjectRoute(it)) else if (it != selected) pane.show(ProjectRoute(it))
                                    },
                                    onOpenTask = { navController.navigate(TaskRoute(it)) },
                                    selected = selected,
                                )
                            },
                        ) {
                            composable<ProjectRoute> { entry ->
                                ProjectDetailScreen(
                                    container,
                                    entry.toRoute<ProjectRoute>().name,
                                    onOpenTask = { navController.navigate(TaskRoute(it)) },
                                    onBack = if (isWideWindow()) null else pane::close,
                                )
                            }
                        }
                    }
                    composable<ProjectRoute> { entry ->
                        CenteredWhenWide {
                            ProjectDetailScreen(
                                container,
                                entry.toRoute<ProjectRoute>().name,
                                onOpenTask = { navController.navigate(TaskRoute(it)) },
                                onBack = { navController.popBackStack() },
                            )
                        }
                    }
                    composable<DiaryRoute> {
                        DiaryScreen(container, onOpenTask = { navController.navigate(TaskRoute(it)) })
                    }
                    composable<ChatRoute> {
                        val pane = rememberListDetailState()
                        // 右に出している会話。新しい相談は、送って会話ができてから番号が決まる
                        var openId by remember { mutableStateOf<String?>(null) }
                        var openChat by remember { mutableStateOf<ChatView?>(null) }
                        LaunchedEffect(pane.open) { if (!pane.open) { openId = null; openChat = null } }
                        fun open(route: ChatThreadRoute) = if (tablet) pane.show(route) else navController.navigate(route)
                        LaunchedEffect(chatToShow) {
                            chatToShow?.let { open(ChatThreadRoute(id = it)) }
                            chatToShow = null
                        }
                        ListDetail(
                            pane,
                            emptyText = "会話を選ぶと、ここに表示されます",
                            onCover = { covered = it },
                            list = {
                                ChatListScreen(
                                    container,
                                    onOpenChat = { if (it != openId) open(ChatThreadRoute(id = it)) },
                                    onNewChat = { taskId, draft -> open(ChatThreadRoute(taskId = taskId, draft = draft)) },
                                    selected = openId,
                                    shown = openChat,
                                )
                            },
                        ) {
                            composable<ChatThreadRoute> { entry ->
                                val route = entry.toRoute<ChatThreadRoute>()
                                ChatScreen(
                                    container, route.id, route.taskId, route.fromShare, route.draft,
                                    onBack = if (isWideWindow()) null else pane::close,
                                    onChat = { id, chat -> openId = id; openChat = chat },
                                )
                            }
                        }
                    }
                    composable<ChatThreadRoute> { entry ->
                        val route = entry.toRoute<ChatThreadRoute>()
                        CenteredWhenWide {
                            ChatScreen(container, route.id, route.taskId, route.fromShare, route.draft, onBack = {
                                if (navController.previousBackStackEntry == null) onExit() else navController.popBackStack()
                            })
                        }
                    }
                }
            }
        }
    } }
}

/** 下・左端のタブの1つ。選んでいるものは、濃い字と太い線のアイコン */
@Composable
private fun TabItem(tab: Tab, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).selectable(selected, role = Role.Tab, onClick = onClick),
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(if (selected) tab.on else tab.icon, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
        Text(
            tab.label, color = color, maxLines = 1,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium),
        )
    }
}
