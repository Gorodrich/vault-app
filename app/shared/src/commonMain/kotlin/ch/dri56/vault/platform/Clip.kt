package ch.dri56.vault.platform

import androidx.compose.ui.platform.ClipEntry

/** 文字を写すときの中身（ClipEntry の作り方は OS ごとに違う） */
internal expect fun textClip(text: String): ClipEntry
