package ch.dri56.vault.android.files

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import ch.dri56.vault.platform.FilePicker
import ch.dri56.vault.platform.MAX_FILE_BYTES
import ch.dri56.vault.platform.PickedFile
import ch.dri56.vault.platform.SharedContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
            if (out.size() > MAX_FILE_BYTES) error("大きすぎる（${MAX_FILE_BYTES / 1024 / 1024}MB まで）")
        }
        out.toByteArray()
    } ?: error("開けない")
    PickedFile(name, mime, bytes)
}

/** ほかのアプリの「共有」（ACTION_SEND）の中身。文字は EXTRA_TEXT（題 EXTRA_SUBJECT があれば前に付ける）、ファイルは EXTRA_STREAM */
suspend fun readShare(context: Context, intent: Intent): SharedContent? {
    if (intent.action != Intent.ACTION_SEND) return null
    val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
    val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    val joined = listOfNotNull(subject?.takeIf { it.isNotBlank() && text?.contains(it) != true }, text).joinToString("\n").ifBlank { null }
    val uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
    if (uri == null) return SharedContent(joined, null)
    val file = withContext(Dispatchers.IO) { readUri(context, uri, intent.type) }
    return SharedContent(joined, file.getOrNull(), file.exceptionOrNull()?.let { "ファイルを読めない（${it.message}）" })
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
                onPicked(r.getOrNull(), r.exceptionOrNull()?.let { "ファイルを読めない（${it.message}）" })
            }
        }
        return { launcher.launch("*/*") }
    }
}
