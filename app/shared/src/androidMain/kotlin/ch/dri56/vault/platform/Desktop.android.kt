package ch.dri56.vault.platform

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

internal actual val isDesktop: Boolean = false

@Composable
internal actual fun ScrollBar(state: ScrollState, modifier: Modifier) = Unit

@Composable
internal actual fun ScrollBar(state: LazyListState, modifier: Modifier) = Unit
