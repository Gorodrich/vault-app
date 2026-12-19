package ch.dri56.vault

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import ch.dri56.vault.ui.settings.ConnectionSettingsScreen
import ch.dri56.vault.ui.today.TodayScreen
import ch.dri56.vault.ui.triage.TriageScreen
import kotlinx.serialization.Serializable

// 下のタブ4つ（要件 2「大枠」）。行き先は型つき（Navigation 2.x）
@Serializable object TodayRoute
@Serializable object ProjectsRoute
@Serializable object DiaryRoute
@Serializable object ChatRoute
@Serializable object SettingsRoute
/** 朝の振り分け（全画面）。waitingOnly なら待ちの一覧だけ（今日タブの「待ち N」から） */
@Serializable data class TriageRoute(val waitingOnly: Boolean = false)

private data class Tab(val label: String, val mark: String, val route: Any)

private val tabs = listOf(
    Tab("今日", "☀", TodayRoute),
    Tab("プロジェクト", "▦", ProjectsRoute),
    Tab("日記", "✎", DiaryRoute),
    Tab("相談", "✉", ChatRoute),
)

@Composable
fun App(container: AppContainer) {
    MaterialTheme {
        val navController = rememberNavController()
        val backStackEntry by navController.currentBackStackEntryAsState()
        val current = backStackEntry?.destination

        // 全画面の流れ（朝の振り分け）と設定では、下のタブを隠す
        val fullScreen = current?.hasRoute(TriageRoute::class) == true || current?.hasRoute(SettingsRoute::class) == true
        Scaffold(
            bottomBar = {
                if (!fullScreen) NavigationBar {
                    tabs.forEach { tab ->
                        val selected = current?.hasRoute(tab.route::class) == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Text(tab.mark) },
                            label = { Text(tab.label) },
                        )
                    }
                }
            },
        ) { padding ->
            NavHost(
                navController = navController,
                startDestination = TodayRoute,
                modifier = Modifier.padding(padding),
            ) {
                composable<TodayRoute> {
                    TodayScreen(
                        container,
                        onOpenSettings = { navController.navigate(SettingsRoute) },
                        onOpenTriage = { navController.navigate(TriageRoute()) },
                        onOpenWaiting = { navController.navigate(TriageRoute(waitingOnly = true)) },
                    )
                }
                composable<TriageRoute> { entry ->
                    val route = entry.toRoute<TriageRoute>()
                    TriageScreen(container, route.waitingOnly, onClose = { navController.popBackStack() })
                }
                composable<SettingsRoute> {
                    ConnectionSettingsScreen(container, onBack = { navController.popBackStack() })
                }
                composable<ProjectsRoute> { Placeholder("プロジェクト") }
                composable<DiaryRoute> { Placeholder("日記") }
                composable<ChatRoute> { Placeholder("相談") }
            }
        }
    }
}

@Composable
private fun Placeholder(title: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}
