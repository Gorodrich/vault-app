package ch.dri56.vault.ui.share

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.sync.Op
import ch.dri56.vault.platform.SharedContent
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.VaultTheme
import ch.dri56.vault.ui.theme.card
import kotlinx.coroutines.launch
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** 送った結果。[done] なら終わり（送り先を片付けて「閉じる」だけにする）、違えば選び直せる */
private data class ShareResult(val text: String, val done: Boolean, val title: String = "共有しました")

/**
 * 共有の受け口（要件 2節・4.45）: ほかのアプリの「共有」で受け取ったものの送り先を選ぶ。元のアプリの上に下から出るシート。
 * - 相談する: 新しい会話に、文字は入力欄、ファイルは添付にして開く（送るのは本人）
 * - 一言にする: 文字を今日の手動欄に足す（送信待ちを通す。今日タブの一言と同じ）
 * - 資料として置く: ファイルを Vault の 20_資料/新規/ に置く（取り込みは Vault の ingest）。ingest がファイルを扱うので、ファイルだけ
 *
 * [content] が null の間は、まだ読んでいる途中。[onFinished] で画面（ShareActivity）を閉じる
 */
@OptIn(ExperimentalUuidApi::class, ExperimentalMaterial3Api::class)
@Composable
fun ShareSheet(container: AppContainer, content: SharedContent?, onConsult: () -> Unit, onFinished: () -> Unit) = VaultTheme {
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ShareResult?>(null) }
    // PDF 以外の大きいファイルは、一度確かめてから置く（Obsidian Sync の容量。4.20）
    var sizeWarned by remember { mutableStateOf(false) }
    // 資料として置くのを送り直すときは、同じ Idempotency-Key（同じファイルが2つ置かれないように）
    val inboxKey = remember { Uuid.random().toString() }
    val scope = rememberCoroutineScope()
    // 送っている間は、外を触っただけで閉じない（閉じるとファイルを送るのが途中で止まる）。やめるなら ✕
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || !busy })

    fun note(text: String) {
        busy = true
        scope.launch {
            val r = container.sender.submit(Op.Note(container.days.today(), text)).await()
            result = when (r) {
                is ApiResult.Ok -> ShareResult("今日の一言にしました", true)
                is ApiResult.Failure ->
                    if (r.retryable) ShareResult("オフラインのため送信待ちに入れました。接続後に送信します", true, "あとで送ります")
                    else ShareResult("送信できませんでした: ${r.message}", false)
                is ApiResult.Conflict -> ShareResult("送信できませんでした: ${r.message}", false)
                ApiResult.NotConfigured -> ShareResult("送信待ちに入れました。設定で接続先を入力すると送信されます", true, "あとで送ります")
            }
            busy = false
        }
    }

    fun inbox(file: ch.dri56.vault.platform.PickedFile) {
        if (needsSizeWarning(file.name, file.mime, file.size) && !sizeWarned) {
            sizeWarned = true
            return
        }
        busy = true
        scope.launch {
            result = when (val r = container.api.inbox(file, inboxKey)) {
                is ApiResult.Ok -> ShareResult("資料として保存しました（${r.value.path}）", true)
                is ApiResult.Failure -> ShareResult("保存できませんでした: ${r.message}", false)
                is ApiResult.Conflict -> ShareResult("保存できませんでした: ${r.message}", false)
                ApiResult.NotConfigured -> ShareResult("API に未接続です。設定から接続先を入力してください", false)
            }
            busy = false
        }
    }

    ModalBottomSheet(onDismissRequest = onFinished, sheetState = sheet, containerColor = MaterialTheme.colorScheme.background) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val finished = result?.takeIf { it.done }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    finished?.title ?: "共有先を選ぶ",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f).padding(start = 4.dp),
                )
                IconButton(onClick = onFinished) { Icon(AppIcons.Close, contentDescription = "閉じる") }
            }
            if (content == null) {
                Text("読み込み中…", modifier = Modifier.padding(start = 4.dp, bottom = 16.dp))
                return@Column
            }
            content.file?.let { f ->
                Preview(if (f.mime.startsWith("image/")) AppIcons.Image else AppIcons.Description, f.name, "${kindLabel(f.name, f.mime)}・${sizeLabel(f.size)}", f.thumb)
            }
            content.text?.let { t ->
                val p = sharedText(t)
                Preview(if (p.link) AppIcons.Language else AppIcons.Description, p.title, p.detail)
            }
            content.error?.let { Band(it, ok = false) }

            if (finished != null) {
                Band(finished.text, ok = true)
                Button(onClick = onFinished, modifier = Modifier.fillMaxWidth()) { Text("閉じる") }
                return@Column
            }
            result?.let { Band(it.text, ok = false) }
            val text = content.text
            val file = content.file
            if (text == null && file == null) {
                if (content.error == null) Band("共有できる内容がありませんでした", ok = false)
                return@Column
            }
            Text(
                "送り先",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp, top = 6.dp),
            )
            Target(
                AppIcons.Chat,
                "相談する",
                if (file != null) "添付して、メッセージを添えて Claude に送信します" else "Claude との相談に読み込み、メッセージを添えて送信します",
                enabled = !busy,
                main = true,
                onClick = onConsult,
            )
            if (text != null) Target(AppIcons.EditNote, "一言にする", "今日の日記に時刻付きで記録します", enabled = !busy) { note(text) }
            if (file != null) {
                if (sizeWarned) Band(
                    "PDF 以外で 5MB を超えています。保存すると Obsidian Sync の容量（全体 1GB）を消費し、1ファイルの上限（5MB）も超えるため" +
                        "同期されない可能性があります。Vault の git の履歴にも残ります。Claude に読ませるだけなら「相談する」が向いています。",
                    ok = false,
                )
                Target(
                    AppIcons.Folder,
                    if (sizeWarned) "それでも資料として保存" else "資料として保存",
                    "資料フォルダに保存し、後で Claude が整理します",
                    enabled = !busy,
                ) { inbox(file) }
            }
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("送信中…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // 使えない送り先は、押せないボタンで並べずに1行で知らせる
            val hint = when {
                file == null -> "「資料として保存」は、ファイルを共有したときに利用できます"
                text == null -> "「一言にする」は、文字を共有したときに使えます"
                else -> null
            }
            hint?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
        }
    }
}

/** 受け取ったもの: 左に絵かアイコン、右に題と1〜3行 */
@Composable
private fun Preview(icon: ImageVector, title: String, detail: String?, thumb: ImageBitmap? = null) {
    val c = MaterialTheme.colorScheme
    GroupCard {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(color = c.primaryContainer, contentColor = c.primary, shape = RoundedCornerShape(10.dp)) {
                Box(Modifier.size(52.dp), contentAlignment = Alignment.Center) {
                    if (thumb != null) Image(thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    else Icon(icon, contentDescription = null)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

/** 送り先の1つ。[main] は藍色で目立たせる */
@Composable
private fun Target(icon: ImageVector, title: String, note: String, enabled: Boolean, main: Boolean = false, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        enabled = enabled,
        color = if (main) c.primaryContainer else c.card,
        contentColor = if (main) c.onPrimaryContainer else c.onSurface,
        shape = RoundedCornerShape(16.dp),
        border = if (main) null else BorderStroke(1.dp, c.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(
                color = if (main) c.primary else c.surfaceContainer,
                contentColor = if (main) c.onPrimary else c.onSurface,
                shape = RoundedCornerShape(10.dp),
            ) { Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp)) } }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(note, style = MaterialTheme.typography.bodySmall, color = if (main) c.onPrimaryContainer else c.onSurfaceVariant)
            }
            Icon(AppIcons.ChevronRight, contentDescription = null)
        }
    }
}

/** 結果・注意の帯。[ok] なら緑、違えば赤 */
@Composable
private fun Band(text: String, ok: Boolean) {
    val c = MaterialTheme.colorScheme
    Surface(
        color = if (ok) c.tertiaryContainer else c.errorContainer,
        contentColor = if (ok) c.onTertiaryContainer else c.onErrorContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (ok) AppIcons.CheckCircle else AppIcons.Warning, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
