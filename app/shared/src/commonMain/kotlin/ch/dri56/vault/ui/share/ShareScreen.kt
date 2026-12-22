package ch.dri56.vault.ui.share

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.sync.Op
import ch.dri56.vault.platform.SharedContent
import kotlinx.coroutines.launch
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * 共有の受け口（要件 2節）: ほかのアプリの「共有」で受け取ったものの送り先を選ぶ。
 * - 相談する: 新しい会話に、文字は入力欄、ファイルは添付にして開く（送るのは本人）
 * - 一言にする: 文字を今日の手動欄に足す（送信待ちを通す。今日タブの一言と同じ）
 * - 資料として置く: ファイルを Vault の 20_資料/新規/ に置く（取り込みは Vault の ingest）。ingest がファイルを扱うので、ファイルだけ
 */
@OptIn(ExperimentalUuidApi::class)
@Composable
fun ShareScreen(container: AppContainer, onConsult: () -> Unit, onFinished: () -> Unit) {
    val share by container.pendingShare.collectAsState()
    // 送ったあとも結果を出し続けるため、最初に受け取ったものを覚えておく
    val content: SharedContent? = remember { share } ?: share
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // 資料として置くのを送り直すときは、同じ Idempotency-Key（同じファイルが2つ置かれないように）
    val inboxKey = remember { Uuid.random().toString() }
    // PDF 以外の大きいファイルは、一度確かめてから置く（Obsidian Sync の容量。4.20）
    var sizeWarned by remember { mutableStateOf(false) }

    fun finish() {
        container.pendingShare.value = null
        onFinished()
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        TextButton(onClick = ::finish) { Text("← やめる") }
        Text("共有されたもの", style = MaterialTheme.typography.titleLarge)
        if (content == null) {
            Text("読み込み中…")
            return@Column
        }
        content.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        content.file?.let { f -> Text("📎 ${f.name}（${sizeLabel(f.size)}）", style = MaterialTheme.typography.bodyLarge) }
        content.text?.let { t -> Text(t.take(1000) + if (t.length > 1000) "…" else "", style = MaterialTheme.typography.bodyMedium) }

        if (!done) {
            Text("送り先", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
            Button(onClick = onConsult, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("相談する") }
            OutlinedButton(
                onClick = {
                    val text = content.text ?: return@OutlinedButton
                    busy = true
                    scope.launch {
                        val r = container.sender.submit(Op.Note(container.days.today(), text)).await()
                        result = when (r) {
                            is ApiResult.Ok -> "今日の一言にした"
                            is ApiResult.Failure -> if (r.retryable) "つながらないので送信待ちに入れた（つながったら送る）" else "送れなかった: ${r.message}"
                            is ApiResult.Conflict -> "送れなかった: ${r.message}"
                            ApiResult.NotConfigured -> "送信待ちに入れた（設定で接続を入れると送る）"
                        }
                        done = r is ApiResult.Ok || (r is ApiResult.Failure && r.retryable) || r == ApiResult.NotConfigured
                        busy = false
                    }
                },
                enabled = !busy && content.text != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (content.text == null) "一言にする（文字だけ）" else "一言にする") }
            OutlinedButton(
                onClick = {
                    val file = content.file ?: return@OutlinedButton
                    if (needsSizeWarning(file.name, file.mime, file.size) && !sizeWarned) {
                        sizeWarned = true
                        return@OutlinedButton
                    }
                    busy = true
                    scope.launch {
                        when (val r = container.api.inbox(file, inboxKey)) {
                            is ApiResult.Ok -> { result = "資料として置いた: ${r.value.path}（取り込みは Vault の ingest）"; done = true }
                            is ApiResult.Failure -> result = "置けなかった: ${r.message}"
                            is ApiResult.Conflict -> result = "置けなかった: ${r.message}"
                            ApiResult.NotConfigured -> result = "API につながっていない。設定で接続を入れる"
                        }
                        busy = false
                    }
                },
                enabled = !busy && content.file != null,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    when {
                        content.file == null -> "資料として置く（ファイルだけ）"
                        sizeWarned -> "それでも資料として置く"
                        else -> "資料として置く"
                    },
                )
            }
            if (sizeWarned) {
                Text(
                    "PDF 以外で 5MB を超えている。Vault に置くと Obsidian Sync の容量（全体 1GB）を使い、" +
                        "Sync の1ファイルの上限（5MB）を超えるので同期されないかもしれない。Vault の git の履歴にも残る。" +
                        "Claude に読ませるだけなら「相談する」で添付にする。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        if (busy) Text("送っています…", style = MaterialTheme.typography.bodySmall)
        result?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (done) Button(onClick = ::finish) { Text("閉じる") }
    }
}

/** Obsidian Sync Standard の1ファイルの上限（https://obsidian.md/help/sync/plans） */
internal const val SYNC_FILE_LIMIT = 5 * 1024 * 1024

/** 資料として置く前に確かめるか: PDF 以外で Sync の1ファイルの上限を超えるもの（PDF は Sync にも Vault の git にも乗らない） */
internal fun needsSizeWarning(name: String, mime: String, size: Int): Boolean =
    size > SYNC_FILE_LIMIT && mime != "application/pdf" && !name.lowercase().endsWith(".pdf")

internal fun sizeLabel(bytes: Int): String = when {
    bytes >= 1024 * 1024 -> "${bytes / 1024 / 1024}MB"
    bytes >= 1024 -> "${bytes / 1024}KB"
    else -> "${bytes}B"
}
