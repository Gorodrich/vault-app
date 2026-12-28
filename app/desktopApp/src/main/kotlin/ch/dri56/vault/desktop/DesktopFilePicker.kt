package ch.dri56.vault.desktop

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import ch.dri56.vault.platform.FilePicker
import ch.dri56.vault.platform.MAX_FILE_BYTES
import ch.dri56.vault.platform.PickedFile
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Image as AwtImage
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private typealias OnPicked = (PickedFile?, String?) -> Unit

/** 添付（📎・ドロップ・貼り付け）の PC の側 */
internal class DesktopFilePicker : FilePicker {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Composable
    override fun rememberLauncher(onPicked: OnPicked): () -> Unit {
        val picked by rememberUpdatedState(onPicked)
        val inScreen = rememberCoroutineScope()
        return {
            inScreen.launch {
                val dialog = FileDialog(null as Frame?, "添付するファイルを選択", FileDialog.LOAD).apply { isMultipleMode = true }
                withContext(Dispatchers.IO) { dialog.isVisible = true }   // 閉じるまで戻らない
                readAll(dialog.files.toList(), picked)
            }
        }
    }

    override fun paste(onPicked: OnPicked): Boolean {
        val content = try {
            Toolkit.getDefaultToolkit().systemClipboard.getContents(null)
        } catch (_: IllegalStateException) {
            return false   // ほかのアプリが使っている途中
        } ?: return false
        return receive(content, onPicked)
    }

    @OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
    @Composable
    override fun dropTarget(onHover: (Boolean) -> Unit, onPicked: OnPicked): Modifier {
        val hover by rememberUpdatedState(onHover)
        val picked by rememberUpdatedState(onPicked)
        val target = remember {
            object : DragAndDropTarget {
                override fun onEntered(event: DragAndDropEvent) = hover(true)
                override fun onExited(event: DragAndDropEvent) = hover(false)
                override fun onEnded(event: DragAndDropEvent) = hover(false)
                override fun onDrop(event: DragAndDropEvent): Boolean {
                    hover(false)
                    return receive(event.awtTransferable) { f, e -> picked(f, e) }
                }
            }
        }
        return Modifier.dragAndDropTarget(
            shouldStartDragAndDrop = { e -> e.awtTransferable.let { it.isDataFlavorSupported(DataFlavor.javaFileListFlavor) || it.isDataFlavorSupported(DataFlavor.imageFlavor) } },
            target = target,
        )
    }

    /** ファイルか画像なら受け取って true。文字もあるもの（表計算の表など）は文字として扱い、受け取らない */
    private fun receive(t: Transferable, onPicked: OnPicked): Boolean {
        try {
            if (t.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                val files = (t.getTransferData(DataFlavor.javaFileListFlavor) as List<*>).filterIsInstance<File>()
                if (files.isEmpty()) return false
                scope.launch { readAll(files, onPicked) }
                return true
            }
            if (t.isDataFlavorSupported(DataFlavor.imageFlavor) && !t.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                val image = t.getTransferData(DataFlavor.imageFlavor) as AwtImage
                scope.launch { onPicked(withContext(Dispatchers.IO) { imageFile(image) }, null) }
                return true
            }
        } catch (_: IOException) {
        } catch (_: UnsupportedFlavorException) { }
        return false
    }

    private suspend fun readAll(files: List<File>, onPicked: OnPicked) = files.forEach { f ->
        val r = withContext(Dispatchers.IO) { runCatching { readFile(f) } }
        onPicked(r.getOrNull(), r.exceptionOrNull()?.let { "ファイルを読み込めませんでした（${it.message}）" })
    }
}

internal fun readFile(f: File): PickedFile {
    if (f.isDirectory) error("フォルダーは添付できません")
    if (f.length() > MAX_FILE_BYTES) error("ファイルサイズが大きすぎます（上限 ${MAX_FILE_BYTES / 1024 / 1024}MB）")
    val bytes = f.readBytes()
    val mime = Files.probeContentType(f.toPath()) ?: "application/octet-stream"
    return PickedFile(f.name, mime, bytes, if (mime.startsWith("image/")) thumbnail(ImageIO.read(ByteArrayInputStream(bytes))) else null)
}

/** 貼り付けた画像（スクリーンショットなど）を PNG にする */
private fun imageFile(image: AwtImage): PickedFile {
    val b = BufferedImage(image.getWidth(null), image.getHeight(null), BufferedImage.TYPE_INT_ARGB)
    b.createGraphics().run {
        drawImage(image, 0, 0, null)
        dispose()
    }
    val bytes = ByteArrayOutputStream().also { ImageIO.write(b, "png", it) }.toByteArray()
    val at = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    return PickedFile("貼り付け-$at.png", "image/png", bytes, thumbnail(b))
}

/** 小さな絵（短いほうの辺が 200px ほど）。読めない形式（HEIC など）なら null */
private fun thumbnail(image: BufferedImage?): ImageBitmap? {
    if (image == null) return null
    val scale = (200.0 / minOf(image.width, image.height)).coerceAtMost(1.0)
    val w = (image.width * scale).toInt().coerceAtLeast(1)
    val h = (image.height * scale).toInt().coerceAtLeast(1)
    val small = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
    small.createGraphics().run {
        drawImage(image.getScaledInstance(w, h, AwtImage.SCALE_SMOOTH), 0, 0, null)
        dispose()
    }
    return small.toComposeImageBitmap()
}
