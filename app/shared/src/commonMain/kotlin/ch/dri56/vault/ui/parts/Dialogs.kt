package ch.dri56.vault.ui.parts

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import ch.dri56.vault.ui.theme.accent
import ch.dri56.vault.ui.theme.accentText
import ch.dri56.vault.ui.theme.card
import ch.dri56.vault.ui.theme.onAccent

/** ダイアログ: 題・中身・等幅の2つのボタン。[ok] が null なら、やめるボタンだけ。[cancel] が null なら、進むボタンだけ */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppDialog(
    title: String,
    onDismiss: () -> Unit,
    ok: String?,
    onOk: () -> Unit,
    okEnabled: Boolean = true,
    cancel: String? = "キャンセル",
    onCancel: () -> Unit = onDismiss,
    content: @Composable ColumnScope.() -> Unit,
) {
    BasicAlertDialog(onDismissRequest = onDismiss) {
        Surface(color = MaterialTheme.colorScheme.card, shape = RoundedCornerShape(24.dp), modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth()) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge)
                CompositionLocalProvider(LocalTextStyle provides MaterialTheme.typography.bodyLarge) {
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
                }
                DialogButtons(ok, onOk, okEnabled, cancel, onCancel)
            }
        }
    }
}

@Composable
private fun DialogButtons(ok: String?, onOk: () -> Unit, okEnabled: Boolean, cancel: String?, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    when {
        ok != null && cancel != null -> ButtonPair(
            modifier,
            { AppButton(cancel, onCancel, it, Kind.Quiet) },
            { AppButton(ok, onOk, it, enabled = okEnabled) },
        )
        ok != null -> AppButton(ok, onOk, modifier.fillMaxWidth(), enabled = okEnabled)
        cancel != null -> AppButton(cancel, onCancel, modifier.fillMaxWidth(), Kind.Quiet)
    }
}

/** 日付を選ぶダイアログ */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppDatePicker(state: DatePickerState, ok: String, onOk: () -> Unit, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    BasicAlertDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(color = c.card, shape = RoundedCornerShape(24.dp), modifier = Modifier.width(360.dp)) {
            Column {
                DatePicker(
                    state,
                    modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    colors = DatePickerDefaults.colors(
                        containerColor = c.card, headlineContentColor = c.onSurface, navigationContentColor = c.onSurface,
                        selectedDayContainerColor = c.accent, selectedDayContentColor = c.onAccent,
                        selectedYearContainerColor = c.accent, selectedYearContentColor = c.onAccent,
                        todayContentColor = c.accentText, todayDateBorderColor = c.card, currentYearContentColor = c.accentText,
                        dividerColor = c.outlineVariant,
                    ),
                )
                DialogButtons(ok, onOk, state.selectedDateMillis != null, "キャンセル", onDismiss, Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 24.dp))
            }
        }
    }
}

/** ダイアログの中の入力欄 */
@Composable
internal fun DialogField(state: TextFieldState, label: String?, placeholder: String? = null, help: String? = null, lines: TextFieldLineLimits = TextFieldLineLimits.SingleLine) {
    Field(label, help = help) {
        TextField(
            state = state, placeholder = placeholder?.let { { Text(it) } }, lineLimits = lines, shape = FIELD_SHAPE, colors = fieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
