package ch.dri56.vault.android.files

import android.content.Context
import android.content.Intent
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.IntentCompat
import ch.dri56.vault.platform.FilePicker
import ch.dri56.vault.platform.MAX_FILE_BYTES
import ch.dri56.vault.platform.PickedFile
import ch.dri56.vault.platform.SharedContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer

/** content:// の中身を読む（名前は OpenableColumns.DISPLAY_NAME）。大きすぎる・読めないときは例外の文 */
fun readUri(context: Context, uri: Uri, mimeHint: String? = null): Result<PickedFile> = runCatching {
    val resolver = context.contentResolver
    val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0) else null
    } ?: uri.lastPathSegment ?: "共有"
    val mime = resolver.getType(uri) ?: mimeHint ?: "application/octet-stream"
    val bytes = resolver.openInputStream(uri)?.use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > MAX_FILE_BYTES) error("ファイルサイズが大きすぎます（上限 ${MAX_FILE_BYTES / 1024 / 1024}MB）")
        }
        out.toByteArray()
    } ?: error("開けません")
    PickedFile(name, mime, bytes, if (mime.startsWith("image/")) thumbnail(bytes) else null)
}

/** 小さな絵の短いほうの辺のおよその大きさ（px） */
private const val THUMB_PX = 200

/** 画像の小さな絵。間引いて読むので、大きな写真でもメモリを使いすぎない（向きは ImageDecoder が直す）。読めなければ null */
private fun thumbnail(bytes: ByteArray): ImageBitmap? = runCatching {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
        decoder.setTargetSampleSize((minOf(info.size.width, info.size.height) / THUMB_PX).coerceAtLeast(1))
    }.asImageBitmap()
}.getOrNull()

/** ほかのアプリの「共有」（ACTION_SEND）の中身。文字は EXTRA_TEXT（題 EXTRA_SUBJECT があれば前に付ける）、ファイルは EXTRA_STREAM */
suspend fun readShare(context: Context, intent: Intent): SharedContent? {
    if (intent.action != Intent.ACTION_SEND) return null
    val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
    val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    val joined = listOfNotNull(subject?.takeIf { it.isNotBlank() && text?.contains(it) != true }, text).joinToString("\n").ifBlank { null }
    val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
    if (uri == null) return SharedContent(joined, null)
    val file = withContext(Dispatchers.IO) { readUri(context, uri, intent.type) }
    return SharedContent(joined, file.getOrNull(), file.exceptionOrNull()?.let { "ファイルを読み込めませんでした（${it.message}）" })
}

/** 添付の 📎: システムのファイルを選ぶ画面（GET_CONTENT。許可は要らない） */
class AndroidFilePicker : FilePicker {
    @Composable
    override fun rememberLauncher(onPicked: (PickedFile?, String?) -> Unit): () -> Unit {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri == null) {
                onPicked(null, null)
                return@rememberLauncherForActivityResult
            }
            scope.launch {
                val r = withContext(Dispatchers.IO) { readUri(context, uri) }
                onPicked(r.getOrNull(), r.exceptionOrNull()?.let { "ファイルを読み込めませんでした（${it.message}）" })
            }
        }
        return { launcher.launch("*/*") }
    }
}
