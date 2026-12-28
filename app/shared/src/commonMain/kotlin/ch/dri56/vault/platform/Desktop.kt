package ch.dri56.vault.platform

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Windows・Linux で動いているか（要件 4.58）。操作の案内など、PC だけで変えるところに使う */
internal expect val isDesktop: Boolean

/** 縦のスクロールバー。Android では何も出さない */
@Composable
internal expect fun ScrollBar(state: ScrollState, modifier: Modifier)

@Composable
internal expect fun ScrollBar(state: LazyListState, modifier: Modifier)
