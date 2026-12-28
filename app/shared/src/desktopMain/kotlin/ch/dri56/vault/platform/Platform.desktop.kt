package ch.dri56.vault.platform

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.ClipEntry
import java.awt.datatransfer.StringSelection
import org.jetbrains.skia.Image

internal actual val isDesktop: Boolean = true

@OptIn(ExperimentalComposeUiApi::class)
internal actual fun textClip(text: String): ClipEntry = ClipEntry(StringSelection(text))

internal actual fun decodeImage(bytes: ByteArray): ImageBitmap? =
    runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

@Composable
private fun barStyle() = defaultScrollbarStyle().copy(
    unhoverColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f),
    hoverColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
)

@Composable
internal actual fun ScrollBar(state: ScrollState, modifier: Modifier) =
    VerticalScrollbar(rememberScrollbarAdapter(state), modifier, style = barStyle())

@Composable
internal actual fun ScrollBar(state: LazyListState, modifier: Modifier) =
    VerticalScrollbar(rememberScrollbarAdapter(state), modifier, style = barStyle())
