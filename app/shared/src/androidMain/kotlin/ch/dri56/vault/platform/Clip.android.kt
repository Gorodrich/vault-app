package ch.dri56.vault.platform

import android.content.ClipData
import androidx.compose.ui.platform.ClipEntry

internal actual fun textClip(text: String): ClipEntry = ClipEntry(ClipData.newPlainText("Vault", text))
