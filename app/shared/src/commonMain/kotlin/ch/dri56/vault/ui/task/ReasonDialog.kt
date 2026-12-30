package ch.dri56.vault.ui.task

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import ch.dri56.vault.ui.parts.AppDialog
import ch.dri56.vault.ui.parts.FIELD_SHAPE
import ch.dri56.vault.ui.parts.Field
import ch.dri56.vault.ui.parts.fieldColors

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
    AppDialog(title, onDismiss, ok, onOk = { onOk(reasonOrNull(text)) }) {
        note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Field("理由・根拠（空でも可）") {
            TextField(
                value = text, onValueChange = { text = it.take(REASON_MAX) }, minLines = 2,
                shape = FIELD_SHAPE, colors = fieldColors(), modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
