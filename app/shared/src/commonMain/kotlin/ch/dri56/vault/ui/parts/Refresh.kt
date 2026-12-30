package ch.dri56.vault.ui.parts

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ch.dri56.vault.platform.isDesktop
import ch.dri56.vault.ui.theme.AppIcons

/** 一覧の読み直し: スマホ・タブレットは引っ張って、PC は見出しの [RefreshButton] で（ホイールで意図せず始まるため。要件 4.63） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RefreshBox(refreshing: Boolean, onRefresh: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    if (isDesktop) Box(Modifier.fillMaxSize(), content = content)
    else PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize(), content = content)
}

/** 見出しの右端の再読み込み。PC だけに出す */
@Composable
internal fun RefreshButton(refreshing: Boolean, onRefresh: () -> Unit) {
    if (isDesktop) IconButton(onClick = onRefresh, enabled = !refreshing) {
        if (refreshing) CircularProgressIndicator(Modifier.size(ICON), strokeWidth = 2.dp)
        else Icon(AppIcons.Refresh, contentDescription = "再読み込み", modifier = Modifier.size(ICON))
    }
}
