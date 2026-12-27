package ch.dri56.vault.ui.triage

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.api.Card as TriageCard
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.ui.MarkdownText
import ch.dri56.vault.ui.diary.hours
import ch.dri56.vault.ui.noteBody
import ch.dri56.vault.ui.parts.Choice
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.IconText
import ch.dri56.vault.data.api.DiaryDraft
import ch.dri56.vault.data.calendar.CalEvent
import ch.dri56.vault.ui.parts.StatusPill
import ch.dri56.vault.ui.parts.isOverdue
import ch.dri56.vault.ui.parts.shortDate
import ch.dri56.vault.ui.task.DuePickerDialog
import ch.dri56.vault.ui.task.ReasonDialog
import ch.dri56.vault.ui.task.codeText
import ch.dri56.vault.ui.task.taskMemo
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.card
import ch.dri56.vault.ui.today.dayTitle
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/** 朝の振り分け・夜の締め（全画面）。waitingOnly なら待ちの一覧だけ。主のボタンは、どの段でもいちばん下に置く */
@Composable
fun TriageScreen(container: AppContainer, waitingOnly: Boolean, night: Boolean, onOpenTask: (String) -> Unit, onClose: () -> Unit) {
    val vm = viewModel(key = "triage-$waitingOnly-$night") { TriageViewModel(container.api, container.sender, waitingOnly, night, container.days, container.calendar) }
    val pending by container.sender.pendingCount.collectAsState(initial = 0)
    Column(Modifier.fillMaxSize().imePadding()) {
        Header(vm, onClose)
        if (night && vm.step != Step.Loading) NightSteps(vm.step)
        Box(Modifier.weight(1f).fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp)) {
            when (vm.step) {
                Step.Loading -> LoadingStep(vm)
                Step.Summary -> SummaryStep(vm)
                Step.Cards -> CardsStep(vm, onOpenTask)
                Step.Waiting -> WaitingStep(vm, onOpenTask, onClose)
                Step.Habits -> HabitsStep(vm)
                Step.Draft -> DraftStep(vm)
                Step.End -> if (vm.night) NightEndStep(vm, pending, container.sender::kick, onClose)
                else EndStep(vm, pending, container.sender::kick, onClose)
            }
        }
        Notices(vm)
    }
}

/** 上の段。送っている途中・送信待ちは日付の横に出す（下に行を足すと、押している間にボタンが動くため） */
@Composable
private fun Header(vm: TriageViewModel, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (vm.waitingOnly) AppIcons.Schedule else if (vm.night) AppIcons.DarkMode else AppIcons.Sunny,
            contentDescription = null, tint = colors.primary, modifier = Modifier.padding(end = 12.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                if (vm.waitingOnly) "待ちの一覧" else if (vm.night) "夜の締め" else "朝の振り分け",
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            )
            Text(
                listOfNotNull(
                    dayTitle(vm.day),
                    if (vm.sending > 0) "送信中（${vm.sending}）" else null,
                    if (vm.queued > 0) "送信待ち ${vm.queued}" else null,
                ).joinToString("・"),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
            )
        }
        IconButton(onClick = onClose) { Icon(AppIcons.Close, contentDescription = "閉じる") }
    }
}

/** 夜の4つの段のどこにいるか。飛ばした段も済みの印になる */
@Composable
private fun NightSteps(step: Step) {
    val colors = MaterialTheme.colorScheme
    val steps = listOf(Step.Cards to "やり残し", Step.Habits to "習慣", Step.Draft to "日記", Step.End to "完了")
    val now = steps.indexOfFirst { it.first == step }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        steps.forEachIndexed { i, (_, label) ->
            if (i > 0) HorizontalDivider(Modifier.weight(1f), color = colors.outlineVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    i < now -> Icon(AppIcons.Check, contentDescription = "済み", tint = colors.onSurfaceVariant, modifier = Modifier.size(14.dp))
                    i == now -> Box(Modifier.size(9.dp).background(colors.primary, CircleShape))
                    else -> Box(Modifier.size(9.dp).border(1.5.dp, colors.outline, CircleShape))
                }
                Text(
                    label, maxLines = 1,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (i == now) FontWeight.Bold else null,
                    color = if (i == now) colors.primary else colors.onSurfaceVariant,
                )
            }
        }
    }
}

/** 中身は動かせて、主のボタンはいつも下にある形 */
@Composable
private fun StepLayout(bottom: @Composable ColumnScope.() -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), content = bottom)
    }
}

@Composable
private fun MainButton(text: String, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(text) }
}

/** 数字の小さなタイル（要約・終わり） */
@Composable
private fun RowScope.NumberTile(label: String, number: Int, alert: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (alert) colors.errorContainer else colors.card,
        contentColor = if (alert) colors.onErrorContainer else colors.onSurface,
        shape = RoundedCornerShape(16.dp),
        border = if (alert) null else BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier.weight(1f),
    ) {
        Column(Modifier.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$number", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

@Composable
private fun Tiles(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun LoadingStep(vm: TriageViewModel) {
    val err = vm.loadError
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (err == null) {
            Text("読み込み中…")
        } else {
            Text(err)
            TextButton(onClick = vm::load) { Text("再読み込み") }
        }
    }
}

@Composable
private fun SummaryStep(vm: TriageViewModel) {
    val s = vm.summary ?: return
    StepLayout(bottom = { MainButton(if (vm.deck.isEmpty()) "始める" else "始める（カード ${vm.deck.size} 枚）", vm::start) }) {
        Tiles {
            NumberTile("期限切れ", s.overdue, alert = s.overdue > 0)
            NumberTile("7日以内", s.dueSoon)
            NumberTile("待ち", vm.waiting.size)
        }
        if (s.plan.isNotEmpty() || s.hold.isNotEmpty()) {
            Text("今日すでに振り分けたもの: 今日やる ${s.plan.size}・保留 ${s.hold.size}", style = MaterialTheme.typography.bodyMedium)
        }
        val auto = noteBody(s.auto)
        if (auto.isEmpty() && vm.events.isNotEmpty()) EventsCard(vm.events)   // 提案ができた後は、その中に予定がある
        if (auto.isNotEmpty()) GroupCard { Box(Modifier.padding(16.dp)) { MarkdownText(auto) } }
        ProposalCard(vm, summaryWhenDone = false)
    }
}

/** 振り分けの前に見る今日の予定（時刻の順） */
@Composable
private fun EventsCard(events: List<CalEvent>) {
    val colors = MaterialTheme.colorScheme
    GroupCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("今日の予定", style = MaterialTheme.typography.titleSmall)
            events.sortedWith(compareBy({ !it.allDay }, { it.start })).forEach { e ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (e.allDay) "終日" else e.start?.let { "${it.hour}:${it.minute.toString().padStart(2, '0')}" } ?: "",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.widthIn(min = 44.dp),
                    )
                    Text(e.title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/** 時間割りをタイムラインに置いた結果（要件 4.54） */
@Composable
private fun PlacementNote(p: DiaryDraft) {
    val r = p.placement
    val style = MaterialTheme.typography.bodyMedium
    when {
        p.placementError != null -> Text("タイムラインへの配置に失敗しました（自動で再試行します）: ${p.placementError}", style = MaterialTheme.typography.bodySmall)
        r == null || (r.placed == 0 && r.skipped.isEmpty()) -> Unit
        else -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (r.placed > 0) Text("${r.placed} 件をタイムラインに配置しました。今日タブで調整できます", style = style)
            r.skipped.forEach { Text("配置できませんでした: ${it.title}（${it.reason}）", style = style, color = MaterialTheme.colorScheme.error) }
        }
    }
}

/**
 * 今日の提案（要件 4.53）: 作っている途中・失敗・できた。全文は要約の画面の「## 自動」欄に出るので、
 * 終わりの画面（[summaryWhenDone]）では要点だけを出す
 */
@Composable
private fun ProposalCard(vm: TriageViewModel, summaryWhenDone: Boolean) {
    val p = vm.proposal
    val colors = MaterialTheme.colorScheme
    if (p == null) {
        if (vm.summary?.morningDone == true && vm.canPropose) {
            OutlinedButton(onClick = { vm.requestProposal(redo = true) }, modifier = Modifier.fillMaxWidth()) { Text("振り分け結果から提案を作成") }
        }
        return
    }
    when {
        p.working -> GroupCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    when (p.status) {
                        "running" -> "Claude が今日の提案を作成中です"
                        "queued" -> "順番待ち中です（他の Claude の処理完了後に開始します）"
                        else -> "今日の提案をリクエスト中…"
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                LinearProgressIndicator(trackColor = colors.secondaryContainer, modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape))
                Text("閉じてもバックグラウンドで続きます。完了後は今日タブの「朝 済・提案」から見られます", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                if (vm.proposalNotPickedUp) {
                    Text("routine_bot がまだ受け取っていません。送信待ちのままか、obsidian の Bot が停止している可能性があります", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        p.status == "error" -> GroupCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("今日の提案を作成できませんでした", style = MaterialTheme.typography.titleSmall, color = colors.error)
                Text(p.summary.ifBlank { p.report }, style = MaterialTheme.typography.bodyMedium)
                if (vm.canPropose) OutlinedButton(onClick = { vm.requestProposal(redo = true) }) { Text("もう一度試す") }
            }
        }
        else -> {
            if (summaryWhenDone) GroupCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("今日の提案", style = MaterialTheme.typography.titleSmall, color = colors.primary)
                    MarkdownText(p.summary.ifBlank { p.report }.trim())
                }
            }
            PlacementNote(p)
            if (vm.canPropose) TextButton(onClick = { vm.requestProposal(redo = true) }) { Text("現在の振り分けで提案を再作成") }
        }
    }
}

// ---------- カード ----------

@Composable
private fun CardsStep(vm: TriageViewModel, onOpenTask: (String) -> Unit) {
    var tapped by remember { mutableStateOf<TriageCard?>(null) }
    var dueAsk by remember { mutableStateOf<DueAsk?>(null) }
    Column(Modifier.fillMaxSize()) {
        CardProgress(vm.cardNumber, vm.cardTotal)
        Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
            vm.deck.getOrNull(1)?.let { next ->
                key(next.task.id) { TaskCard(next, vm.day, Modifier.graphicsLayer { scaleX = 0.95f; scaleY = 0.95f; alpha = 0.6f }) }
            }
            vm.deck.firstOrNull()?.let { top ->
                key(top.task.id) { SwipeCard(top, vm.day, label = vm::label, onSwipe = vm::swipe, onTap = { tapped = top }) }
            }
        }
        // スワイプと同じ操作のボタン（片手で届かないときや、誤スワイプを避けたいとき）。矢印がスワイプの向き
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SwipeButton(vm, Swipe.Left, AppIcons.ArrowBack)
            SwipeButton(vm, Swipe.Up, AppIcons.ArrowUpward)
            SwipeButton(vm, Swipe.Down, AppIcons.ArrowDownward)
            SwipeButton(vm, Swipe.Right, AppIcons.ArrowForward)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = vm::undo, enabled = vm.canUndo) {
                Icon(AppIcons.Undo, contentDescription = null, modifier = Modifier.padding(end = 8.dp).size(18.dp))
                Text("1枚戻す")
            }
            Spacer(Modifier.weight(1f))
            if (vm.night) Text("保留にしたタスクは明日の朝のカードに表示されます", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    tapped?.let { card ->
        CardActionsSheet(
            card = card,
            today = vm.day,
            onDue = { due -> dueAsk = DueAsk(card, due); tapped = null },
            onOpenTask = { tapped = null; onOpenTask(card.task.id) },
            onDismiss = { tapped = null },
        )
    }
    // 理由を聞く（Discord のボタンと同じく空でも可。要件 1節の課題）
    dueAsk?.let { a ->
        ReasonDialog(
            title = if (a.due == null) "期限を外す" else "期限を ${a.due} にする",
            ok = if (a.due == null) "外す" else "変える",
            note = (if (a.due == null) "台帳の「## 未完了」末尾へ移動し、元の期限が注記に残ります。" else "") +
                "今日の振り分け対象から外れます。",
            onOk = { reason -> dueAsk = null; vm.changeDue(a.card, a.due, reason) },
            onDismiss = { dueAsk = null },
        )
    }
    vm.asking?.let { (card, dir) ->
        val approve = dir == Swipe.Up && card.task.candidate != null
        ReasonDialog(
            title = when {
                approve -> "「${card.task.title}」の完了候補を承認して済みにする"
                dir == Swipe.Up -> "「${card.task.title}」を済みにする"
                else -> "「${card.task.title}」を取りやめにする"
            },
            ok = when {
                approve -> "承認する"
                dir == Swipe.Up -> "済みにする"
                else -> "取りやめにする"
            },
            initial = if (approve) "候補の根拠どおり" else "",
            onOk = vm::answer,
            onDismiss = vm::cancelAsking,
        )
    }
}

/** 何枚目かと、進み具合の棒 */
@Composable
private fun CardProgress(number: Int, total: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row {
            Text("カード $number / $total", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(if (number < total) "あと ${total - number} 枚" else "最後の1枚", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ProgressBar((number - 1f) / total.coerceAtLeast(1))
    }
}

@Composable
private fun ProgressBar(progress: Float, modifier: Modifier = Modifier) {
    LinearProgressIndicator(
        progress = { progress },
        trackColor = MaterialTheme.colorScheme.secondaryContainer,
        gapSize = 0.dp,
        drawStopIndicator = {},
        modifier = modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
    )
}

/** 矢印の下に行き先の名前。4つの幅は同じ */
@Composable
private fun RowScope.SwipeButton(vm: TriageViewModel, dir: Swipe, icon: ImageVector) {
    val content: @Composable RowScope.() -> Unit = {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(vm.label(dir), maxLines = 1, softWrap = false)
        }
    }
    val modifier = Modifier.weight(1f).heightIn(min = 56.dp)
    val padding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
    val shape = RoundedCornerShape(16.dp)
    if (dir == Swipe.Right) Button({ vm.swipe(dir) }, modifier, shape = shape, contentPadding = padding, content = content)
    else OutlinedButton(
        { vm.swipe(dir) }, modifier, shape = shape, contentPadding = padding, content = content,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
    )
}

/** 期限の変更で理由を聞いている間の中身（due が null なら期限を外す） */
private data class DueAsk(val card: TriageCard, val due: LocalDate?)

private fun directionOf(o: Offset, threshold: Float): Swipe? = when {
    abs(o.x) >= abs(o.y) && o.x > threshold -> Swipe.Right
    abs(o.x) >= abs(o.y) && o.x < -threshold -> Swipe.Left
    abs(o.y) > abs(o.x) && o.y < -threshold -> Swipe.Up
    abs(o.y) > abs(o.x) && o.y > threshold -> Swipe.Down
    else -> null
}

private fun Swipe.color(): Color = when (this) {
    Swipe.Right -> Color(0xFF2E7D32)
    Swipe.Left -> Color(0xFF616161)
    Swipe.Up -> Color(0xFF1565C0)
    Swipe.Down -> Color(0xFFC62828)
}

@Composable
private fun SwipeCard(card: TriageCard, today: LocalDate, label: (Swipe) -> String, onSwipe: (Swipe) -> Unit, onTap: () -> Unit) {
    val scope = rememberCoroutineScope()
    val offset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    val threshold = with(LocalDensity.current) { 110.dp.toPx() }
    val hint = directionOf(offset.value, threshold * 0.5f)
    Box(
        Modifier
            .offset { IntOffset(offset.value.x.roundToInt(), offset.value.y.roundToInt()) }
            .graphicsLayer { rotationZ = offset.value.x / 60f }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = {
                        val dir = directionOf(offset.value, threshold)
                        scope.launch {
                            if (dir == null) {
                                offset.animateTo(Offset.Zero)
                            } else {
                                val far = 3000f
                                offset.animateTo(
                                    when (dir) {
                                        Swipe.Right -> Offset(far, offset.value.y)
                                        Swipe.Left -> Offset(-far, offset.value.y)
                                        Swipe.Up -> Offset(offset.value.x, -far)
                                        Swipe.Down -> Offset(offset.value.x, far)
                                    },
                                )
                                onSwipe(dir)
                            }
                        }
                    },
                    onDragCancel = { scope.launch { offset.animateTo(Offset.Zero) } },
                ) { change, drag ->
                    change.consume()
                    scope.launch { offset.snapTo(offset.value + drag) }
                }
            }
            .clickable(onClick = onTap),
    ) {
        TaskCard(card, today)
        if (hint != null) {
            Text(
                label(hint),
                color = Color.White,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(8.dp)
                    .background(hint.color(), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

internal fun reasonLabel(reason: String): String = when (reason) {
    "overdue" -> "期限切れ"
    "due_soon" -> "期限が近い"
    "next" -> "プロジェクトの次の一手"
    "started" -> "開始日を過ぎた"
    "held" -> "前に保留にした"
    "weekly" -> "週1回の見直し"
    "plan" -> "今日やると決めた"
    else -> reason
}

/** 期限の日付と、今日からの近さ */
internal fun dueText(due: String, today: LocalDate): String {
    val days = runCatching { today.daysUntil(LocalDate.parse(due)) }.getOrNull()
    val near = when {
        days == null -> ""
        days < 0 -> "（${-days}日過ぎ）"
        days == 0 -> "（今日）"
        days == 1 -> "（明日）"
        days <= 7 -> "（あと${days}日）"
        else -> ""
    }
    return "期限 ${shortDate(due, today)}$near"
}

/** カードの高さは、中身によらず同じ（めくっても動かない）。字の大きさには合わせる */
@Composable
private fun TaskCard(card: TriageCard, today: LocalDate, modifier: Modifier = Modifier) {
    val t = card.task
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.card,
        contentColor = colors.onSurface,
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 2.dp,
        modifier = modifier.fillMaxWidth().height((360 * LocalDensity.current.fontScale).dp),
    ) {
        Column(Modifier.padding(horizontal = 20.dp)) {
            // 入りきらない分は切る（全部は、押して開くタスクの詳細で読める）
            Column(Modifier.weight(1f).clipToBounds().padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val late = card.reason == "overdue"
                StatusPill(
                    reasonLabel(card.reason),
                    container = if (late) colors.errorContainer else colors.secondaryContainer,
                    content = if (late) colors.onErrorContainer else colors.onSecondaryContainer,
                )
                Text(t.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 4, overflow = TextOverflow.Ellipsis)
                t.due?.let { CardFact(AppIcons.CalendarToday, dueText(it, today), if (isOverdue(it, today)) colors.error else colors.onSurfaceVariant) }
                t.start?.let { CardFact(AppIcons.PlayArrow, "開始 ${shortDate(it, today)}") }
                listOfNotNull(t.project, t.group).takeIf { it.isNotEmpty() }?.let { CardFact(AppIcons.Folder, it.joinToString("・")) }
                t.candidate?.let { AiNote("完了候補", it.reason) }
                val memo = remember(t.body, t.title) { taskMemo(t.body, t.title) }
                (memo.lead + memo.steps.mapIndexed { i, s -> "${i + 1}. $s" }).takeIf { it.isNotEmpty() }?.let {
                    Text(codeText(it.joinToString("\n")), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(color = colors.outlineVariant)
            Text(
                "タップで期限変更・詳細表示",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun CardFact(icon: ImageVector, text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** AI の判断と根拠（緑の淡い枠） */
@Composable
private fun AiNote(title: String, reason: String) {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(title, style = MaterialTheme.typography.labelLarge)
            }
            Text(reason, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// ---------- タップの操作（期限の変更・期限を外して寝かせる） ----------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CardActionsSheet(
    card: TriageCard,
    today: LocalDate,
    onDue: (LocalDate?) -> Unit,
    onOpenTask: () -> Unit,
    onDismiss: () -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    if (picking) {
        DuePickerDialog(today, onPick = { onDue(it) }, onDismiss = { picking = false })
        return
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
            Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(card.task.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    listOfNotNull(card.task.due?.let { "現在の${dueText(it, today)}。" }, "期限を変更すると、今日の振り分け対象から外れます。").joinToString(""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val tomorrow = today.plus(DatePeriod(days = 1))
            val nextWeek = today.plus(DatePeriod(days = 7))
            SheetRow(AppIcons.Today, "明日にする", shortDate(tomorrow.toString(), today)) { onDue(tomorrow) }
            SheetRow(AppIcons.DateRange, "1週間後にする", shortDate(nextWeek.toString(), today)) { onDue(nextWeek) }
            SheetRow(AppIcons.CalendarToday, "日付を選ぶ") { picking = true }
            if (card.task.due != null) SheetRow(AppIcons.EventBusy, "期限を外す") { onDue(null) }
            HorizontalDivider(Modifier.padding(horizontal = 24.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
            SheetRow(AppIcons.TaskAlt, "タスクの詳細を開く", onClick = onOpenTask)
        }
    }
}

@Composable
private fun SheetRow(icon: ImageVector, text: String, note: String? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

// ---------- 待ちの一覧（要件 2「待ちの一覧」: スワイプなし、OK だけ。期限切れは赤） ----------

@Composable
private fun WaitingStep(vm: TriageViewModel, onOpenTask: (String) -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!vm.waitingOnly) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ProgressBar(0.9f, Modifier.weight(1f))
            Text("最後の確認", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Text("返信・対応を待っているタスク（${vm.waiting.size}件）", style = MaterialTheme.typography.titleMedium)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(vm.waiting, key = { it.id }) { t ->
                WaitingCard(t, vm.day, onOpen = { onOpenTask(t.id) }, onUnwait = { vm.unwait(t) }, onReject = { vm.rejectUnwait(t) })
            }
        }
        MainButton("OK") { if (vm.waitingOnly) onClose() else vm.finishWaiting() }
    }
}

@Composable
private fun WaitingCard(t: TaskView, today: LocalDate, onOpen: () -> Unit, onUnwait: () -> Unit, onReject: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val late = isOverdue(t.due, today)
    GroupCard {
        Column(Modifier.fillMaxWidth().clickable(onClickLabel = "タスクの詳細を開く", onClick = onOpen).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (late) StatusPill("期限切れ", container = colors.errorContainer, content = colors.onErrorContainer)
                t.waitDays?.let { StatusPill(if (it == 0) "今日から" else "${it}日待ち") }
            }
            Text(t.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            t.wait?.let { IconText(AppIcons.Schedule, it.what) }
            t.due?.let { IconText(AppIcons.CalendarToday, dueText(it, today), color = if (late) colors.error else colors.onSurfaceVariant) }
            t.unwaitCandidate?.let { c ->
                AiNote("待ちを外す候補（${shortDate(c.date, today)}）", c.reason)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(
                        onClick = onUnwait,
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer),
                        modifier = Modifier.weight(1f),
                    ) { Text("待ちを外す") }
                    OutlinedButton(onClick = onReject, modifier = Modifier.weight(1f)) { Text("まだ待つ") }
                }
            }
        }
    }
}

// ---------- 終わり ----------

/** 終わりの段の中身: 丸い印・ひとこと・数のタイル・送信待ち */
@Composable
private fun EndBody(icon: ImageVector, title: String, pending: Int, onRetry: () -> Unit, tiles: @Composable RowScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 64.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Surface(color = colors.tertiaryContainer, contentColor = colors.onTertiaryContainer, shape = CircleShape) {
            Icon(icon, contentDescription = null, modifier = Modifier.padding(20.dp).size(40.dp))
        }
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Tiles(tiles)
        if (pending > 0) {
            Text("送信待ち $pending 件。接続後に自動で送信されます（画面を閉じても問題ありません）", style = MaterialTheme.typography.bodyMedium)
            OutlinedButton(onClick = onRetry) { Text("今すぐ送る") }
        }
    }
}

@Composable
private fun EndStep(vm: TriageViewModel, pending: Int, onRetry: () -> Unit, onClose: () -> Unit) {
    StepLayout(bottom = {
        if (vm.added.isNotEmpty()) OutlinedButton(onClick = vm::sortAdded, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text("振り分け後に増えた ${vm.added.size} 件を見る")
        }
        MainButton("今日へ戻る", onClose)
    }) {
        EndBody(AppIcons.CheckCircle, "朝の振り分けが終わりました", pending, onRetry) {
            NumberTile("振り分けた", vm.sortedCount)
            NumberTile("今日やる", vm.planCount)
        }
        ProposalCard(vm, summaryWhenDone = true)
    }
}

// ---------- 夜: 習慣の値（まだ入っていないものだけ）・終わり ----------

/** 夜の締めで、開いたときに空だった習慣の値だけを聞く（要件 2 の日記タブ）。押すとすぐ送る（日記タブと同じ PATCH） */
@Composable
private fun HabitsStep(vm: TriageViewModel) {
    val h = vm.habits
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    StepLayout(
        bottom = {
            Text(
                "未入力のまま進めます。あとから日記タブで編集できます",
                style = MaterialTheme.typography.bodySmall, color = muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
            )
            MainButton("次へ", vm::habitsDone)
        },
    ) {
        Text("今日の記録（未入力の項目のみ）", style = MaterialTheme.typography.titleMedium)
        if ("mood" in vm.askHabits) HabitCard("気分") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (1..5).forEach { v ->
                    Choice("$v", h.mood == v, Modifier.weight(1f), height = 48.dp) {
                        val nv = if (h.mood == v) null else v
                        vm.setHabit("mood", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(mood = nv) }
                    }
                }
            }
            Row {
                Text("低い", style = MaterialTheme.typography.labelMedium, color = muted, modifier = Modifier.weight(1f))
                Text("良い", style = MaterialTheme.typography.labelMedium, color = muted)
            }
        }
        if ("exercise" in vm.askHabits) HabitCard("運動") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(true to "した", false to "しなかった").forEach { (v, label) ->
                    Choice(label, h.exercise == v, Modifier.weight(1f), icon = if (v) AppIcons.Circle else AppIcons.Close, showText = true, height = 48.dp) {
                        val nv = if (h.exercise == v) null else v
                        vm.setHabit("exercise", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(exercise = nv) }
                    }
                }
            }
        }
        if ("study_h" in vm.askHabits) HabitCard("勉強時間（その日の合計）") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                val study = h.studyH
                FilledTonalIconButton(onClick = {
                    val nv = study?.let { if (it <= 0.0) null else (it - 0.5).coerceAtLeast(0.0) }
                    vm.setHabit("study_h", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(studyH = nv) }
                }, enabled = study != null, modifier = Modifier.size(48.dp)) { Icon(AppIcons.Remove, contentDescription = "勉強を 0.5 時間減らす") }
                Text(
                    study?.let(::hours) ?: "--",
                    style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.widthIn(min = 104.dp),
                )
                FilledTonalIconButton(onClick = {
                    val nv = (study ?: 0.0) + 0.5
                    vm.setHabit("study_h", JsonPrimitive(nv)) { it.copy(studyH = nv) }
                }, modifier = Modifier.size(48.dp)) { Icon(AppIcons.Add, contentDescription = "勉強を 0.5 時間増やす") }
            }
        }
    }
}

@Composable
private fun HabitCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    GroupCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            content()
        }
    }
}

// ---------- 夜: 日記の下書き（構築方針 決定事項43） ----------

/**
 * routine_bot に diary を頼み、できた「## 日記」欄と要約を見せる。直すときは「訂正: 〜」を足して頼み直す（2節）。
 * diary は日記欄だけでなく習慣値・タスクの追加と完了・知識まで書くので、要約（summary）と全文（report）で何をしたかを見せる。
 */
@Composable
private fun DraftStep(vm: TriageViewModel) {
    LaunchedEffect(Unit) { vm.enterDraft() }
    val d = vm.draft
    val colors = MaterialTheme.colorScheme
    var fix by remember { mutableStateOf("") }
    StepLayout(bottom = {
        when {
            // 書いた訂正を、押し間違えて捨てないように、書いている間は先へ進むボタンと入れ替える
            d?.status == "done" && fix.isNotBlank() -> MainButton("修正指示を加えて再作成") { vm.requestDraft(fix); fix = "" }
            else -> MainButton(when (d?.status) { "done" -> "これでOK"; "error" -> "日記なしで先へ"; else -> "待たずに先へ" }, vm::draftDone)
        }
    }) {
        when {
            d == null -> Text("読み込み中…")
            d.working -> GroupCard {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        when (d.status) {
                            "running" -> "Claude が日記を作成中です"
                            "queued" -> "順番待ち中です（他の Claude の処理完了後に開始します）"
                            else -> "リクエスト中…"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    LinearProgressIndicator(trackColor = colors.secondaryContainer, modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape))
                    Text("目安は1〜2分です。閉じてもバックグラウンドで続き、日記タブから後で見られます", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    if (vm.notPickedUp) {
                        Text("routine_bot がまだ受け取っていません。送信待ちのままか、obsidian の Bot が停止している可能性があります", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            d.status == "error" -> Surface(
                color = colors.card, shape = RoundedCornerShape(16.dp), border = BorderStroke(1.dp, colors.error), modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("日記を作成できませんでした", style = MaterialTheme.typography.titleMedium, color = colors.error)
                    Text(d.summary.ifBlank { d.report }, style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton(onClick = { vm.requestDraft() }) { Text("もう一度試す") }
                }
            }
            d.status == "done" -> {
                if (vm.diaryText.isNotBlank()) GroupCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("日記の下書き", style = MaterialTheme.typography.titleSmall, color = colors.primary, modifier = Modifier.weight(1f))
                            StatusPill("作成済み", container = colors.tertiaryContainer, content = colors.onTertiaryContainer)
                        }
                        MarkdownText(vm.diaryText.trim())
                    }
                }
                if (d.summary.isNotBlank() || d.report.isNotBlank()) AiWorkCard(d.summary.trim(), d.report.trim())
                FixCard(fix, onChange = { fix = it })
            }
            // 頼みの状態が読めなかった（つながらないなど）
            else -> OutlinedButton(onClick = { vm.requestDraft() }) { Text("日記の下書きを作成") }
        }
        vm.draftError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

/** AI が日記のほかにしたこと。要約と、押すと開く全文 */
@Composable
private fun AiWorkCard(summary: String, report: String) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    GroupCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(AppIcons.Checklist, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Text("AI の処理内容", style = MaterialTheme.typography.titleSmall)
            }
            if (summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        if (report.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = colors.outlineVariant)
            if (open) Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) { MarkdownText(report) }
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.heightIn(min = 48.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(if (open) "折りたたむ" else "全文を見る（タスク・知識など）", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                Icon(if (open) AppIcons.ExpandLess else AppIcons.ExpandMore, contentDescription = null, tint = colors.primary)
            }
        }
    }
}

/** 直してほしいことを伝える欄。ふだんは1行に畳んでおく（読むのが主なので）。送るボタンは画面のいちばん下 */
@Composable
private fun FixCard(fix: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    GroupCard {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.heightIn(min = 52.dp).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(AppIcons.Edit, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            Text("修正してほしい点を伝える", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Icon(if (open) AppIcons.ExpandLess else AppIcons.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (open) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = fix,
                onValueChange = onChange,
                label = { Text("修正内容") },
                supportingText = { Text("入力すると下のボタンが「再作成」に変わります") },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** 夜の終わり。就寝は一言「就寝」で残す（時計の記録があればそちらが優先） */
@Composable
private fun NightEndStep(vm: TriageViewModel, pending: Int, onRetry: () -> Unit, onClose: () -> Unit) {
    StepLayout(
        bottom = {
            Text(
                "「寝る」で日記に「HH:MM 就寝」を追加します（スマートウォッチの記録が届いた場合はそちらが優先されます）",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = { vm.finishNight(sleep = false, onDone = onClose) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("記録せずに終える") }
            MainButton("寝る（就寝を記録して終える）") { vm.finishNight(sleep = true, onDone = onClose) }
        },
    ) {
        EndBody(AppIcons.DarkMode, "おつかれさま", pending, onRetry) {
            NumberTile("振り分けた", vm.sortedCount)
            NumberTile("明日やる", vm.tomorrowCount)
            NumberTile("保留", vm.heldCount)
        }
    }
}

/** 断られた・ほかの端末で先に変わっていた知らせ（めったに出ない）。いちばん下に出す */
@Composable
private fun Notices(vm: TriageViewModel) {
    if (vm.notices.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        vm.notices.takeLast(3).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
