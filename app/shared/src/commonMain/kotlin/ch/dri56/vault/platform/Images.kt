package ch.dri56.vault.platform

import androidx.compose.ui.graphics.ImageBitmap

/** JPEG・PNG などの中身を絵にする。読めなければ null */
internal expect fun decodeImage(bytes: ByteArray): ImageBitmap?
