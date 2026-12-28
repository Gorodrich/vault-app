package ch.dri56.vault.ui.parts

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.serialization.Serializable

/** 右の列にまだ何も出していない */
@Serializable internal object PaneEmptyRoute

/** 一覧と詳細（要件 4.57）の、詳細の側に何を出しているか。回転・タブの行き来でも残る */
internal class ListDetailState(val nav: NavHostController, open: MutableState<Boolean>) {
    /** 詳細を出しているか（1列のときは、一覧の代わりに詳細を出す） */
    var open by open
    /** これから出すもの。1列で一覧だけのときは、詳細の側がまだないので、できてから移る */
    var pending by mutableStateOf<Any?>(null)

    /** 詳細に出す（前に出していたものと入れ替える） */
    fun show(route: Any) {
        pending = route
        open = true
    }

    fun close() {
        nav.popBackStack(PaneEmptyRoute, inclusive = false)
    }
}

@Composable
internal fun rememberListDetailState(): ListDetailState {
    val nav = rememberNavController()
    val open = rememberSaveable { mutableStateOf(false) }
    return remember(nav, open) { ListDetailState(nav, open) }
}

private val LIST_MAX = 480.dp

/**
 * 広い画面では左に一覧・右に詳細、1列では どちらか片方だけを出す。
 * [onCover] は、1列で詳細を出している間 true（下のタブを隠すため）
 */
@Composable
internal fun ListDetail(
    state: ListDetailState,
    emptyText: String,
    onCover: (Boolean) -> Unit,
    list: @Composable () -> Unit,
    details: NavGraphBuilder.() -> Unit,
) {
    val wide = isWideWindow()
    val cover = !wide && state.open
    DisposableEffect(cover) {
        onCover(cover)
        onDispose { onCover(false) }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // 一覧は広げても読みやすくならないので、大きなウィンドウでは詳細に幅を譲る（Pad 5 では 2:3 のまま）
        val roomy = wide && maxWidth * 0.4f > LIST_MAX
        Row(Modifier.fillMaxSize()) {
            if (!cover) Box((if (roomy) Modifier.width(LIST_MAX) else Modifier.weight(2f)).fillMaxHeight()) { list() }
            if (wide) VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (wide || state.open) {
                NavHost(
                    navController = state.nav,
                    startDestination = PaneEmptyRoute,
                    modifier = Modifier.weight(3f).fillMaxHeight(),
                    enterTransition = { EnterTransition.None },
                    exitTransition = { ExitTransition.None },
                ) {
                    composable<PaneEmptyRoute> {
                        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                            if (wide) Text(emptyText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                        }
                    }
                    details()
                }
                val entry by state.nav.currentBackStackEntryAsState()
                LaunchedEffect(entry) {
                    val e = entry ?: return@LaunchedEffect
                    if (state.pending == null) state.open = !e.destination.hasRoute<PaneEmptyRoute>()
                }
                LaunchedEffect(state.pending) {
                    state.pending?.let { route ->
                        state.nav.navigate(route) { popUpTo<PaneEmptyRoute>() }
                        state.pending = null
                    }
                }
            }
        }
    }
}
