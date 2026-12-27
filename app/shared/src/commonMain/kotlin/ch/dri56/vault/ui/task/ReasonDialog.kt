package ch.dri56.vault.ui.task

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** 台帳の注記の理由の長さの上限（task_cards.clean_reason と API の max_length） */
const val REASON_MAX = 300

/** 入力欄の文字を送る形にする（前後の空白を除き、空なら null） */
fun reasonOrNull(text: String): String? = text.trim().take(REASON_MAX).ifEmpty { null }

/**
 * タスクの操作の理由を聞く（済み・取りやめ・戻す・承認・却下・期限の変更・期限を外す。要件 1節の課題）。
 * Discord のボタンの入力欄（routine_bot の ReasonModal）と同じく、空でも送れる。
 * 理由は台帳の行の注記 （本人・済 YYYY-MM-DD: 理由） に残り、Claude が完了の理由として読む。
 */
@Composable
fun ReasonDialog(
    title: String,
    ok: String,
    onOk: (String?) -> Unit,
    onDismiss: () -> Unit,
    note: String? = null,
    initial: String = "",
) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it.take(REASON_MAX) },
                    label = { Text("理由・根拠（空でも可）") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onOk(reasonOrNull(text)) }) { Text(ok) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}
