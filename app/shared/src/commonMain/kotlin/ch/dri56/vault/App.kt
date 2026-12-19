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
import ch.dri56.vault.ui.settings.ConnectionSettingsScreen
import ch.dri56.vault.ui.today.TodayScreen
import kotlinx.serialization.Serializable

// 下のタブ4つ（要件 2「大枠」）。行き先は型つき（Navigation 2.x）
@Serializable object TodayRoute
@Serializable object ProjectsRoute
@Serializable object DiaryRoute
@Serializable object ChatRoute
@Serializable object SettingsRoute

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

        Scaffold(
            bottomBar = {
                NavigationBar {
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
                    TodayScreen(container, onOpenSettings = { navController.navigate(SettingsRoute) })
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
