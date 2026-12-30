package ch.dri56.vault.ui.parts

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.accent
import ch.dri56.vault.ui.theme.accentText
import ch.dri56.vault.ui.theme.card
import ch.dri56.vault.ui.theme.picked
import ch.dri56.vault.ui.theme.switchOff
import ch.dri56.vault.ui.theme.well

// どの画面でも使う部品（見た目の決まりは要件 4.64。色は theme/VaultTheme.kt）

/** 線のアイコンの大きさ（タブと操作の丸だけ 24） */
internal val ICON = 18.dp

/** 角丸のカード。枠線はなく、地との明るさの差だけで見せる。中の余白は使うところで付ける */
@Composable
internal fun GroupCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(color = MaterialTheme.colorScheme.card, shape = RoundedCornerShape(20.dp), modifier = modifier.fillMaxWidth()) { Column(content = content) }
}

/** カードの並びの上に付ける小さな見出し */
@Composable
internal fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 4.dp, end = 4.dp, top = 16.dp, bottom = 8.dp),
    )
}

// ---- ボタン ----

/** 主な操作（黒。1画面に1つ）・ほかの操作（灰色）・カードの中の灰色の面の上（面の色） */
internal enum class Kind { Main, Quiet, Plane }

/** 画面の下・カードとダイアログの中・カードの中の小さいもの・札 */
internal enum class ButtonSize(val height: Dp, val corner: Dp) { Big(52.dp, 16.dp), Medium(48.dp, 12.dp), Small(40.dp, 10.dp), Chip(36.dp, 10.dp) }

@Composable
internal fun AppButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: Kind = Kind.Main,
    size: ButtonSize = ButtonSize.Medium,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    trailing: ImageVector? = null,
) {
    val c = MaterialTheme.colorScheme
    val main = kind == Kind.Main
    val type = MaterialTheme.typography
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(size.corner),
        color = when (kind) { Kind.Main -> c.primary; Kind.Quiet -> c.well; Kind.Plane -> c.card },
        contentColor = if (main) c.onPrimary else c.onSurface,
        modifier = modifier.heightIn(min = size.height).alpha(if (enabled) 1f else 0.4f),
    ) {
        Row(
            Modifier.heightIn(min = size.height).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(ICON)) }
            Text(
                text,
                style = when (size) {
                    ButtonSize.Big -> if (main) type.titleMedium else type.titleMedium.copy(fontWeight = type.labelLarge.fontWeight)
                    ButtonSize.Medium -> (if (main) type.titleSmall else type.labelLarge).copy(fontSize = 15.sp)
                    ButtonSize.Small -> if (main) type.titleSmall else type.labelLarge
                    ButtonSize.Chip -> type.labelLarge
                },
                maxLines = if (size == ButtonSize.Chip) 1 else 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f, fill = false),
            )
            trailing?.let { Icon(it, contentDescription = null, modifier = Modifier.size(ICON)) }
        }
    }
}

/** 文字だけのボタン（藍。消すなどは [color] を赤に） */
@Composable
internal fun LinkButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.accentText,
) {
    TextButton(
        onClick, modifier.widthIn(min = 1.dp), enabled,   // 短い文字が、既定の最小の幅の真ん中に寄らないように
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = color),
        contentPadding = PaddingValues(horizontal = 8.dp),
    ) { Text(text) }
}

/** 等幅の2つのボタン（左がやめる・右が進む） */
@Composable
internal fun ButtonPair(modifier: Modifier = Modifier, left: @Composable (Modifier) -> Unit, right: @Composable (Modifier) -> Unit) {
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        left(Modifier.weight(1f).fillMaxHeight())
        right(Modifier.weight(1f).fillMaxHeight())
    }
}

/** 並べて使う丸い操作のボタン。主な操作だけ黒 */
@Composable
internal fun RoundAction(text: String, icon: ImageVector, modifier: Modifier = Modifier, main: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, enabled = enabled, color = Color.Transparent, contentColor = c.onSurface, shape = RoundedCornerShape(16.dp),
        modifier = modifier.alpha(if (enabled) 1f else 0.4f),
    ) {
        Column(Modifier.padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(56.dp).background(if (main) c.primary else c.well, CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = if (main) c.onPrimary else c.onSurface, modifier = Modifier.size(24.dp))
            }
            Text(text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp), maxLines = 2, textAlign = TextAlign.Center)
        }
    }
}

// ---- 札 ----

/** 状態の小さな文字（押せない）。面は塗らず、色を持つのは失敗・接続中など意味のあるときだけ */
@Composable
internal fun StatusText(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant, strong: Boolean = false) {
    val type = MaterialTheme.typography
    Text(text, style = if (strong) type.titleSmall else type.labelMedium, color = color, maxLines = 1, modifier = modifier)
}

/** 小さなアイコンと控えめな1行（待ち・開始日などの補足） */
@Composable
internal fun IconText(icon: ImageVector?, text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, contentDescription = null, tint = color, modifier = Modifier.size(14.dp)) }
        Text(text, style = MaterialTheme.typography.bodySmall, color = color)
    }
}

/** 番号つきの行の番号（丸で囲まない） */
@Composable
internal fun NumberedLine(n: Int, text: AnnotatedString, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("$n", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(16.dp))
        Text(text, style = MaterialTheme.typography.bodyLarge)
    }
}

// ---- 選ぶ ----

/** 横に並んだ選ぶ値をまとめる、沈んだ面。中に [Choice] を並べる */
@Composable
internal fun Segments(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.background(MaterialTheme.colorScheme.well, RoundedCornerShape(12.dp)).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically, content = content,
    )
}

/** [Segments] の中の1つ（気分の数字・運動の ○×）。[icon] があれば文字の代わりに、[showText] なら文字と並べて出す。選択中は面が浮く */
@Composable
internal fun Choice(
    text: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    showText: Boolean = false,
    height: Dp = 32.dp,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier.height(height)
            .then(if (selected) Modifier.border(1.dp, c.onSurface.copy(alpha = 0.08f), shape) else Modifier)
            .clip(shape)
            .background(if (selected) c.picked else Color.Transparent)
            .toggleable(value = selected, role = Role.RadioButton, onValueChange = { onClick() }),
        contentAlignment = Alignment.Center,
    ) {
        val color = if (selected) c.onSurface else c.onSurfaceVariant
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Icon(it, contentDescription = if (showText) null else text, tint = color, modifier = Modifier.size(ICON)) }
            val type = MaterialTheme.typography
            if (icon == null || showText) Text(text, style = (if (selected) type.titleSmall else type.labelLarge).copy(fontSize = 15.sp), color = color)
        }
    }
}

/** 絞り込み・候補の札。選択中は白い面 */
@Composable
internal fun PickChip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Surface(
        selected = selected, onClick = onClick, shape = RoundedCornerShape(10.dp),
        color = if (selected) c.picked else c.well, contentColor = c.onSurface, modifier = modifier.height(36.dp),
    ) {
        Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text(text, style = if (selected) type.titleSmall else type.labelLarge, maxLines = 1)
        }
    }
}

/** 入り切りのスイッチ。オンは藍 */
@Composable
internal fun Toggle(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    val x by animateDpAsState(if (checked) 20.dp else 4.dp)
    Box(
        modifier.clip(CircleShape).background(if (checked) c.accent else c.switchOff)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .size(width = 44.dp, height = 28.dp),
        contentAlignment = Alignment.CenterStart,
    ) { Box(Modifier.offset(x = x).size(20.dp).background(Color.White, CircleShape)) }
}

// ---- 数字 ----

/** 値がないとき（"--"・"--:--"）は数字の幅にそろえない。そろえると、線の間が空いて見える */
private fun TextStyle.forValue(value: String): TextStyle = if (value.startsWith("-")) copy(fontFeatureSettings = null) else this

/** 数字とラベル1組。[onClick] があれば押せる */
internal class Stat(val value: String, val label: String, val alert: Boolean = false, val onClick: (() -> Unit)? = null, val editable: Boolean = false)

/** 縦積みの数字: 等幅の列の中央に、数字とラベルをそろえる（左に寄せると、区切り線の右にだけ寄って見える） */
@Composable
internal fun StatColumns(stats: List<Stat>, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        stats.forEachIndexed { i, s ->
            if (i > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(c.outlineVariant))
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).then(s.onClick?.let { Modifier.clickable(onClick = it) } ?: Modifier).padding(vertical = 2.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(s.value, style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp).forValue(s.value), color = if (s.alert) c.error else c.onSurface, maxLines = 1)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (s.editable) Spacer(Modifier.width(12.dp))   // 右の鉛筆の分。ラベルの中心を数字に合わせる
                    Text(s.label, style = MaterialTheme.typography.labelMedium, color = if (s.alert) c.error else c.onSurfaceVariant)
                    if (s.editable) Icon(AppIcons.Edit, contentDescription = "変更", tint = c.onSurfaceVariant, modifier = Modifier.size(12.dp))
                }
            }
        }
    }
}

// ---- 上の段・入力欄 ----

/** 戻る画面の上の段: 戻る・題・右端の操作。[onBack] が null なら（一覧の隣に出しているとき）、戻るを出さない */
@Composable
internal fun BackTopBar(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, sub: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.padding(horizontal = 4.dp).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) IconButton(onClick = onBack) { Icon(AppIcons.ArrowBack, contentDescription = "戻る", modifier = Modifier.size(ICON)) }
        else Spacer(Modifier.size(width = 12.dp, height = 48.dp))
        Column(Modifier.weight(1f).padding(end = 4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            sub?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        actions()
    }
}

/** 上の段・カードの中の、線のアイコンだけのボタン */
@Composable
internal fun PlainIconButton(icon: ImageVector, description: String?, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier) { Icon(icon, contentDescription = description, modifier = Modifier.size(ICON)) }
}

/** 下線のない入力欄の色。地は [container]（透明なら、まわりの面のまま） */
@Composable
internal fun fieldColors(container: Color = MaterialTheme.colorScheme.well): TextFieldColors {
    val clear = Color.Transparent
    val c = MaterialTheme.colorScheme
    return TextFieldDefaults.colors(
        focusedContainerColor = container, unfocusedContainerColor = container, disabledContainerColor = container, errorContainerColor = container,
        focusedIndicatorColor = clear, unfocusedIndicatorColor = clear, disabledIndicatorColor = clear, errorIndicatorColor = clear,
        focusedPlaceholderColor = c.onSurfaceVariant, unfocusedPlaceholderColor = c.onSurfaceVariant,
        cursorColor = c.accentText,
    )
}

internal val FIELD_SHAPE = RoundedCornerShape(12.dp)

/** 入力欄に付ける、上のラベルと下の補足 */
@Composable
internal fun Field(label: String?, modifier: Modifier = Modifier, help: String? = null, content: @Composable () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        label?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = muted) }
        content()
        help?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = muted) }
    }
}

/** 入力欄の右下の送るボタン。書いてあるときだけ黒 */
@Composable
internal fun SendButton(description: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, corner: Dp = 8.dp, icon: ImageVector = AppIcons.ArrowUpward) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(corner),
        color = if (enabled) c.primary else c.well, contentColor = if (enabled) c.onPrimary else c.onSurfaceVariant,
        modifier = modifier.size(36.dp),
    ) { Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = description, modifier = Modifier.size(ICON)) } }
}

/** 一言の入力欄（今日・日記） */
@Composable
internal fun NoteInputBar(state: TextFieldState, onSend: () -> Unit, modifier: Modifier = Modifier) {
    Surface(color = MaterialTheme.colorScheme.card, shape = RoundedCornerShape(16.dp), modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.Bottom) {
            TextField(
                state = state,
                placeholder = { Text("一言を残す${sendHint()}") },
                lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
                colors = fieldColors(Color.Transparent),
                contentPadding = PaddingValues(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
                modifier = Modifier.weight(1f).heightIn(min = 52.dp).sendOnEnter(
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
            SendButton("一言を送る", enabled = state.text.isNotBlank(), onClick = onSend, modifier = Modifier.padding(8.dp))
        }
    }
}

// ---- 進み具合 ----

/** 細い棒で出す進み具合。[progress] が null なら、終わりのわからない作業中 */
@Composable
internal fun ThinProgress(modifier: Modifier = Modifier, progress: (() -> Float)? = null) {
    val c = MaterialTheme.colorScheme
    val m = modifier.fillMaxWidth().height(4.dp)
    if (progress == null) androidx.compose.material3.LinearProgressIndicator(m, color = c.primary, trackColor = c.well)
    else androidx.compose.material3.LinearProgressIndicator(progress, m, color = c.primary, trackColor = c.well, gapSize = 0.dp, drawStopIndicator = {})
}

/** 一覧で、隣に詳細を出している行の塗り */
@Composable
internal fun Modifier.selectedFill(selected: Boolean): Modifier =
    if (selected) background(MaterialTheme.colorScheme.well) else this

/** 一覧で、隣に詳細を出しているカードの印（藍の縁） */
@Composable
internal fun Modifier.selectedRing(selected: Boolean): Modifier =
    if (selected) border(2.dp, MaterialTheme.colorScheme.accent, RoundedCornerShape(20.dp)) else this

/** −・値・＋ を1つの面に並べたもの（勉強の時間） */
@Composable
internal fun Stepper(
    value: String, onMinus: () -> Unit, onPlus: () -> Unit, minusLabel: String, plusLabel: String,
    modifier: Modifier = Modifier, minusEnabled: Boolean = true, height: Dp = 48.dp, large: Boolean = true,
) {
    val type = MaterialTheme.typography
    Row(modifier.background(MaterialTheme.colorScheme.well, RoundedCornerShape(12.dp)).height(height), verticalAlignment = Alignment.CenterVertically) {
        PlainIconButton(AppIcons.Remove, minusLabel, onMinus, enabled = minusEnabled)
        Text(value, style = (if (large) type.titleLarge else type.titleMedium).forValue(value), textAlign = TextAlign.Center, maxLines = 1, modifier = if (large) Modifier.weight(1f) else Modifier)
        PlainIconButton(AppIcons.Add, plusLabel, onPlus)
    }
}

/** 「〇〇候補」など、AI の判断と根拠を入れる一段沈んだ面 */
@Composable
internal fun CandidateBox(title: String, reason: String, modifier: Modifier = Modifier, buttons: (@Composable () -> Unit)? = null) {
    Surface(color = MaterialTheme.colorScheme.well, shape = RoundedCornerShape(12.dp), modifier = modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(reason, style = MaterialTheme.typography.bodyMedium)
            buttons?.let { Box(Modifier.padding(top = 12.dp)) { it() } }
        }
    }
}

/** 押すと開く・畳む行（カードの中）。[late] は中にある期限切れの数（閉じていても気づけるように） */
@Composable
internal fun FoldRow(text: String, open: Boolean, modifier: Modifier = Modifier, strong: Boolean = false, late: Int = 0, onClick: () -> Unit) {
    val type = MaterialTheme.typography
    Row(
        modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = if (open) "折りたたむ" else "開く", onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = if (strong) type.titleMedium else type.bodyLarge, modifier = Modifier.weight(1f).padding(end = 8.dp))
        if (late > 0) LateText("期限切れ $late", Modifier.padding(end = 12.dp))
        Icon(if (open) AppIcons.ExpandLess else AppIcons.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(ICON))
    }
}

/** カードの中の行の区切り */
@Composable
internal fun RowDivider() {
    androidx.compose.material3.HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

/** 期限切れの印（赤い文字だけ） */
@Composable
internal fun LateText(text: String, modifier: Modifier = Modifier) = StatusText(text, modifier, MaterialTheme.colorScheme.error, strong = true)

/** 「項目　値」の行（カードの中）。[onClick] があれば押せて、右に印が付く */
@Composable
internal fun FactRow(label: String, value: String, valueColor: Color = MaterialTheme.colorScheme.onSurface, onClick: (() -> Unit)? = null) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = muted)
        Text(value, style = MaterialTheme.typography.labelLarge.copy(fontSize = 16.sp, lineHeight = 24.sp), color = valueColor, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        if (onClick != null) Icon(AppIcons.ChevronRight, contentDescription = null, tint = muted, modifier = Modifier.size(ICON))
    }
}
