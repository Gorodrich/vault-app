package ch.dri56.vault

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import ch.dri56.vault.ui.chat.ChatListScreen
import ch.dri56.vault.ui.chat.ChatScreen
import ch.dri56.vault.ui.diary.DiaryScreen
import ch.dri56.vault.ui.parts.CenteredWhenWide
import ch.dri56.vault.ui.parts.isWideWindow
import ch.dri56.vault.ui.projects.ProjectDetailScreen
import ch.dri56.vault.ui.projects.ProjectsScreen
import ch.dri56.vault.ui.settings.ConnectionSettingsScreen
import ch.dri56.vault.ui.task.TaskDetailScreen
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.VaultTheme
import ch.dri56.vault.ui.today.TodayScreen
import ch.dri56.vault.ui.triage.TriageScreen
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

private data class Tab(val label: String, val icon: ImageVector, val route: Any)

private val tabs = listOf(
    Tab("今日", AppIcons.Sunny, TodayRoute),
    Tab("プロジェクト", AppIcons.GridView, ProjectsRoute),
    Tab("日記", AppIcons.EditNote, DiaryRoute),
    Tab("相談", AppIcons.Chat, ChatRoute),
)

/** [fromShare] なら、共有で受け取ったものを入れた新しい相談から始める（戻ると [onExit] で閉じ、共有した元のアプリに戻る） */
@Composable
fun App(container: AppContainer, fromShare: Boolean = false, onExit: () -> Unit = {}) {
    VaultTheme {
        val navController = rememberNavController()
        val backStackEntry by navController.currentBackStackEntryAsState()
        val current = backStackEntry?.destination
        // 夜の締めの声かけの予約を設定に合わせる（再起動・更新の後も、開けば入る）
        LaunchedEffect(Unit) { container.reminder.syncNight() }
        // 期限が近いことの通知も同じ（つながらなくても、前に読めた期限で入れる）
        LaunchedEffect(Unit) { container.expiry.sync() }
        // 相談の返事のプッシュ通知の宛先（前に登録できなかった分・許可が変わった分もここで合う）
        LaunchedEffect(Unit) { container.push.sync() }
        LaunchedEffect(Unit) {
            container.stays.resume()
            container.stays.send()
        }
        // 相談の返事の通知から開いたら、その会話を開く（もう開いていれば、そのまま）
        LaunchedEffect(Unit) {
            container.pendingOpenChat.collect { id ->
                if (id != null) {
                    container.pendingOpenChat.value = null
                    if (container.push.openChat != id) navController.navigate(ChatThreadRoute(id = id))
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
        val fullScreen = listOf(TriageRoute::class, SettingsRoute::class, TaskRoute::class, ProjectRoute::class, ChatThreadRoute::class).any { current?.hasRoute(it) == true }
        // 広い画面（Pad 5 の横）では、タブを下でなく左端に出して、高さを中身に譲る（要件 4.57）
        val wide = isWideWindow()
        fun openTab(tab: Tab) = navController.navigate(tab.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
        Scaffold(
            bottomBar = {
                if (!fullScreen && !wide) NavigationBar {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = current?.hasRoute(tab.route::class) == true,
                            onClick = { openTab(tab) },
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            },
        ) { padding ->
            // 下のタブ・画面の端の分は取ったと伝える（キーボードを出したとき、imePadding が二重に空けないように）
            Row(Modifier.padding(padding).consumeWindowInsets(padding)) {
                if (!fullScreen && wide) NavigationRail(Modifier.padding(start = 8.dp), containerColor = Color.Transparent, windowInsets = WindowInsets(0.dp)) {
                    Spacer(Modifier.weight(1f))
                    tabs.forEach { tab ->
                        NavigationRailItem(
                            selected = current?.hasRoute(tab.route::class) == true,
                            onClick = { openTab(tab) },
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(tab.label) },
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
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
                        ProjectsScreen(
                            container,
                            onOpenProject = { navController.navigate(ProjectRoute(it)) },
                            onOpenTask = { navController.navigate(TaskRoute(it)) },
                        )
                    }
                    composable<ProjectRoute> { entry ->
                        ProjectDetailScreen(
                            container,
                            entry.toRoute<ProjectRoute>().name,
                            onOpenTask = { navController.navigate(TaskRoute(it)) },
                            onBack = { navController.popBackStack() },
                        )
                    }
                    composable<DiaryRoute> {
                        DiaryScreen(container, onOpenTask = { navController.navigate(TaskRoute(it)) })
                    }
                    composable<ChatRoute> {
                        ChatListScreen(
                            container,
                            onOpenChat = { navController.navigate(ChatThreadRoute(id = it)) },
                            onNewChat = { taskId, draft -> navController.navigate(ChatThreadRoute(taskId = taskId, draft = draft)) },
                        )
                    }
                    composable<ChatThreadRoute> { entry ->
                        val route = entry.toRoute<ChatThreadRoute>()
                        ChatScreen(container, route.id, route.taskId, route.fromShare, route.draft, onBack = {
                            if (navController.previousBackStackEntry == null) onExit() else navController.popBackStack()
                        })
                    }
                }
            }
        }
    }
}
