package ch.dri56.vault.ui.parts

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.card

// どの画面でも使う部品（デザインの共通のルールは docs/design/gemini/README.md、決めたことは要件 4.38）

/** 角丸の枠つきのカード。中の余白は使うところで付ける */
@Composable
internal fun GroupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.card,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) { Column(content = content) }
}

/** 状態の小さな札（押せない） */
@Composable
internal fun StatusPill(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    content: Color = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    Surface(color = container, contentColor = content, shape = CircleShape, modifier = modifier) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(14.dp)) }
            Text(text, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

/** 期限・プロジェクトなどの札（押せない） */
@Composable
internal fun FactChip(
    text: String,
    icon: ImageVector? = null,
    container: Color = MaterialTheme.colorScheme.card,
    content: Color = MaterialTheme.colorScheme.onSurface,
    border: Boolean = true,
) {
    Surface(
        color = container,
        contentColor = content,
        shape = RoundedCornerShape(8.dp),
        border = if (border) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(16.dp)) }
            Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** 小さなアイコンと控えめな1行（待ち・開始日などの補足） */
@Composable
internal fun IconText(icon: ImageVector?, text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, contentDescription = null, tint = color, modifier = Modifier.size(16.dp)) }
        Text(text, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

/** 選ぶ値の1つ（気分の数字・運動の ○×）。[icon] があれば文字の代わりに、[showText] なら文字と並べて出す */
@Composable
internal fun Choice(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    showText: Boolean = false,
    height: Dp = 40.dp,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Surface(
        selected = selected,
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) c.primaryContainer else c.card,
        contentColor = if (selected) c.onPrimaryContainer else c.onSurface,
        border = BorderStroke(1.dp, if (selected) c.primary else c.outlineVariant),
        modifier = modifier.height(height),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                icon?.let { Icon(it, contentDescription = if (showText) null else text, modifier = Modifier.size(20.dp)) }
                if (icon == null || showText) Text(text, style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

/** 戻る画面の上の段: 戻る・題・右端の操作。[onBack] が null なら（一覧の隣に出しているとき）、戻るを出さない */
@Composable
internal fun BackTopBar(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, contentDescription = "戻る") }
        else Spacer(Modifier.size(width = 8.dp, height = 48.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
        )
        actions()
    }
}

/** 一言の入力欄（今日・日記）。相談の入力欄と同じ、丸い1つの枠 */
@Composable
internal fun NoteInputBar(state: TextFieldState, onSend: () -> Unit, modifier: Modifier = Modifier) {
    val clear = Color.Transparent
    Surface(
        color = MaterialTheme.colorScheme.card,
        shape = RoundedCornerShape(28.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(verticalAlignment = Alignment.Bottom) {
            TextField(
                state = state,
                placeholder = { Text("一言を残す${sendHint()}") },
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = clear,
                    unfocusedContainerColor = clear,
                    focusedIndicatorColor = clear,
                    unfocusedIndicatorColor = clear,
                ),
                modifier = Modifier.weight(1f).padding(start = 8.dp).sendOnEnter(
                    composing = { state.composition != null },
                    onNewLine = {
                        state.edit {
                            val at = selection.min
                            replace(at, selection.max, "\n")
                            placeCursorBeforeCharAt(at + 1)
                        }
                    },
                    onSend = { if (state.text.isNotBlank()) onSend() },
                ).escLeavesField(),
            )
            FilledIconButton(onClick = onSend, enabled = state.text.isNotBlank(), modifier = Modifier.padding(6.dp).size(44.dp)) {
                Icon(AppIcons.Send, contentDescription = "一言を送る", modifier = Modifier.size(22.dp))
            }
        }
    }
}

/** 一覧で、隣に詳細を出している行の塗り */
@Composable
internal fun Modifier.selectedFill(selected: Boolean): Modifier =
    if (selected) background(MaterialTheme.colorScheme.secondaryContainer) else this
