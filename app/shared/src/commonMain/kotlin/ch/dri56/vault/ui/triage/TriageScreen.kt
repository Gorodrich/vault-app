package ch.dri56.vault.ui.triage

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.api.Card as TriageCard
import ch.dri56.vault.data.api.DiaryDraft
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.data.calendar.CalEvent
import ch.dri56.vault.ui.MarkdownText
import ch.dri56.vault.ui.diary.hours
import ch.dri56.vault.ui.noteBody
import ch.dri56.vault.ui.parts.AppButton
import ch.dri56.vault.ui.parts.ButtonPair
import ch.dri56.vault.ui.parts.ButtonSize
import ch.dri56.vault.ui.parts.CandidateBox
import ch.dri56.vault.ui.parts.Choice
import ch.dri56.vault.ui.parts.FIELD_SHAPE
import ch.dri56.vault.ui.parts.Field
import ch.dri56.vault.ui.parts.FoldRow
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.ICON
import ch.dri56.vault.ui.parts.Kind
import ch.dri56.vault.ui.parts.LinkButton
import ch.dri56.vault.ui.parts.NumberedLine
import ch.dri56.vault.ui.parts.PlainIconButton
import ch.dri56.vault.ui.parts.RoundAction
import ch.dri56.vault.ui.parts.RowDivider
import ch.dri56.vault.ui.parts.SectionLabel
import ch.dri56.vault.ui.parts.Segments
import ch.dri56.vault.ui.parts.Stat
import ch.dri56.vault.ui.parts.StatColumns
import ch.dri56.vault.ui.parts.Stepper
import ch.dri56.vault.ui.parts.ThinProgress
import ch.dri56.vault.ui.parts.fieldColors
import ch.dri56.vault.ui.parts.isOverdue
import ch.dri56.vault.ui.parts.shortDate
import ch.dri56.vault.ui.task.DuePickerDialog
import ch.dri56.vault.ui.task.ReasonDialog
import ch.dri56.vault.ui.task.codeText
import ch.dri56.vault.ui.task.taskMemo
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.theme.accent
import ch.dri56.vault.ui.theme.added
import ch.dri56.vault.ui.theme.card
import ch.dri56.vault.ui.theme.onAccent
import ch.dri56.vault.ui.theme.well
import ch.dri56.vault.ui.today.dayHeading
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
    Row(Modifier.heightIn(min = 60.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            if (vm.waitingOnly) "待ちの一覧" else if (vm.night) "夜の締め" else "朝の振り分け",
            style = MaterialTheme.typography.titleLarge, maxLines = 1, modifier = Modifier.weight(1f),
        )
        Text(
            listOfNotNull(
                if (vm.sending > 0) "送信中（${vm.sending}）" else null,
                if (vm.queued > 0) "送信待ち ${vm.queued}" else null,
                when {
                    vm.night || vm.waitingOnly || vm.step == Step.Loading || vm.step == Step.Summary -> dayHeading(vm.day)
                    vm.step == Step.Cards -> "${vm.cardNumber} / ${vm.cardTotal}"
                    vm.step == Step.Waiting -> "最後の確認"
                    else -> null
                },
            ).joinToString("・"),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        PlainIconButton(AppIcons.Close, "閉じる", onClose)
    }
}

/** 夜の4つの段のどこにいるか。飛ばした段も済みの印になる */
@Composable
private fun NightSteps(step: Step) {
    val colors = MaterialTheme.colorScheme
    val steps = listOf(Step.Cards to "やり残し", Step.Habits to "習慣", Step.Draft to "日記", Step.End to "完了")
    val now = steps.indexOfFirst { it.first == step }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        steps.forEachIndexed { i, (_, label) ->
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().height(4.dp).background(if (i <= now) colors.primary else colors.well, CircleShape))
                Text(
                    label, maxLines = 1,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (i == now) FontWeight.SemiBold else null,
                    color = if (i == now) colors.onSurface else colors.onSurfaceVariant,
                    modifier = Modifier.semantics { if (i < now) stateDescription = "済み" },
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
    AppButton(text, onClick, Modifier.fillMaxWidth(), size = ButtonSize.Big)
}

/** 数字を横に並べたカード（要約・終わり） */
@Composable
private fun Numbers(vararg stats: Stat) {
    GroupCard { StatColumns(stats.toList(), Modifier.padding(vertical = 14.dp)) }
}

@Composable
private fun LoadingStep(vm: TriageViewModel) {
    val err = vm.loadError
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (err == null) {
            Text("読み込み中…")
        } else {
            Text(err)
            LinkButton("再読み込み", vm::load)
        }
    }
}

@Composable
private fun SummaryStep(vm: TriageViewModel) {
    val s = vm.summary ?: return
    StepLayout(bottom = { MainButton(if (vm.deck.isEmpty()) "始める" else "始める（カード ${vm.deck.size} 枚）", vm::start) }) {
        Numbers(Stat("${s.overdue}", "期限切れ", alert = s.overdue > 0), Stat("${s.dueSoon}", "7日以内"), Stat("${vm.waiting.size}", "待ち"))
        if (s.plan.isNotEmpty() || s.hold.isNotEmpty()) {
            Text(
                "今日すでに振り分けたもの: 今日やる ${s.plan.size}・保留 ${s.hold.size}",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp),
            )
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
    Column {
        SectionLabel("今日の予定", Modifier.padding(top = 0.dp))
        GroupCard {
            events.sortedWith(compareBy({ !it.allDay }, { it.start })).forEachIndexed { i, e ->
                if (i > 0) RowDivider()
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (e.allDay) "終日" else e.start?.let { "${it.hour}:${it.minute.toString().padStart(2, '0')}" } ?: "",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(min = 44.dp),
                    )
                    Text(e.title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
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
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    when {
        p.placementError != null -> Text("タイムラインへの配置に失敗しました（自動で再試行します）: ${p.placementError}", style = MaterialTheme.typography.bodySmall)
        r == null || (r.placed == 0 && r.skipped.isEmpty()) -> Unit
        else -> Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (r.placed > 0) Text("${r.placed} 件をタイムラインに配置しました。今日タブで調整できます", style = style, color = muted)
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
            AppButton("振り分け結果から提案を作成", { vm.requestProposal(redo = true) }, Modifier.fillMaxWidth(), Kind.Quiet)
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
                    style = MaterialTheme.typography.titleMedium,
                )
                ThinProgress()
                Text("閉じてもバックグラウンドで続きます。完了後は今日タブの「朝」から見られます", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                if (vm.proposalNotPickedUp) {
                    Text("routine_bot がまだ受け取っていません。送信待ちのままか、obsidian の Bot が停止している可能性があります", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        p.status == "error" -> GroupCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("今日の提案を作成できませんでした", style = MaterialTheme.typography.titleMedium, color = colors.error)
                Text(p.summary.ifBlank { p.report }, style = MaterialTheme.typography.bodyMedium)
                if (vm.canPropose) AppButton("もう一度試す", { vm.requestProposal(redo = true) }, kind = Kind.Quiet, size = ButtonSize.Small)
            }
        }
        else -> {
            if (summaryWhenDone) GroupCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("今日の提案", style = MaterialTheme.typography.titleMedium)
                    MarkdownText(p.summary.ifBlank { p.report }.trim())
                }
            }
            PlacementNote(p)
            if (vm.canPropose) LinkButton("現在の振り分けで提案を再作成", { vm.requestProposal(redo = true) })
        }
    }
}

// ---------- カード ----------

@Composable
private fun CardsStep(vm: TriageViewModel, onOpenTask: (String) -> Unit) {
    var tapped by remember { mutableStateOf<TriageCard?>(null) }
    var dueAsk by remember { mutableStateOf<DueAsk?>(null) }
    Column(Modifier.fillMaxSize()) {
        CardProgress(vm.cardNumber, vm.cardTotal, count = vm.night)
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
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (vm.night) Arrangement.SpaceBetween else Arrangement.Center,
        ) {
            val muted = MaterialTheme.colorScheme.onSurfaceVariant
            TextButton(onClick = vm::undo, enabled = vm.canUndo, colors = ButtonDefaults.textButtonColors(contentColor = muted, disabledContentColor = muted.copy(alpha = 0.5f))) {
                Icon(AppIcons.Undo, contentDescription = null, modifier = Modifier.padding(end = 4.dp).size(ICON))
                Text("1枚戻す")
            }
            if (vm.night) Text(
                "保留にしたタスクは明日の朝のカードに表示されます",
                style = MaterialTheme.typography.bodySmall, color = muted, textAlign = TextAlign.End, modifier = Modifier.widthIn(max = 200.dp),
            )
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
private fun CardProgress(number: Int, total: Int, count: Boolean) {
    // 夜は上に4つの段の棒があるので、枚数は文字で出す。朝は1枚を1つの棒にする
    if (count) Row(Modifier.padding(horizontal = 4.dp)) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        Text("カード $number / $total", style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.weight(1f))
        Text(if (number < total) "あと ${total - number} 枚" else "最後の1枚", style = MaterialTheme.typography.bodyMedium, color = muted)
    } else if (total > MAX_CARD_BARS) ThinProgress { number / total.toFloat() }
    else Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val colors = MaterialTheme.colorScheme
        repeat(total) { i -> Box(Modifier.weight(1f).height(4.dp).background(if (i < number) colors.primary else colors.well, CircleShape)) }
    }
}

/** これより多いと1つの棒が細かくなりすぎるので、つながった1本にする */
private const val MAX_CARD_BARS = 24

/** 矢印の下に行き先の名前。4つの幅は同じ */
@Composable
private fun RowScope.SwipeButton(vm: TriageViewModel, dir: Swipe, icon: ImageVector) {
    RoundAction(vm.label(dir), icon, Modifier.weight(1f), main = dir == Swipe.Right) { vm.swipe(dir) }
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

/** 行き先の札を出す所: カードが出ていっても最後まで見える側 */
private fun Swipe.stampAt(): Alignment = when (this) {
    Swipe.Right -> Alignment.BottomStart
    Swipe.Left -> Alignment.BottomEnd
    Swipe.Up -> Alignment.BottomCenter
    Swipe.Down -> Alignment.TopCenter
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
        val colors = MaterialTheme.colorScheme
        TaskCard(card, today, lifted = offset.value != Offset.Zero)
        if (hint != null) {
            val main = hint == Swipe.Right
            Text(
                label(hint),
                color = if (main) colors.onAccent else colors.onPrimary,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .align(hint.stampAt())
                    .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 72.dp)
                    .background(if (main) colors.accent else colors.primary, RoundedCornerShape(10.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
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

/** カードの高さは、中身によらず空いている所いっぱい（めくっても動かない）。[lifted] は、つかんで動かしている間 */
@Composable
private fun TaskCard(card: TriageCard, today: LocalDate, modifier: Modifier = Modifier, lifted: Boolean = false) {
    val t = card.task
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.card,
        contentColor = colors.onSurface,
        shape = RoundedCornerShape(20.dp),
        shadowElevation = if (lifted) 12.dp else 0.dp,
        modifier = modifier.fillMaxSize(),
    ) {
        Column(Modifier.padding(24.dp)) {
            // 入りきらない分は切る（全部は、押して開くタスクの詳細で読める）
            Column(Modifier.weight(1f).clipToBounds()) {
                val late = card.reason == "overdue"
                Text(reasonLabel(card.reason), style = MaterialTheme.typography.titleSmall, color = if (late) colors.error else colors.onSurfaceVariant)
                Text(
                    t.title, style = MaterialTheme.typography.headlineSmall, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp, bottom = 20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    t.due?.let { CardFact(dueText(it, today), if (isOverdue(it, today)) colors.error else colors.onSurfaceVariant) }
                    t.start?.let { CardFact("開始 ${shortDate(it, today)}") }
                    listOfNotNull(t.project, t.group).takeIf { it.isNotEmpty() }?.let { CardFact(it.joinToString("・")) }
                    t.candidate?.let { CandidateBox("完了候補", it.reason, Modifier.padding(top = 8.dp)) }
                }
                val memo = remember(t.body, t.title) { taskMemo(t.body, t.title) }
                if (memo.lead.isNotEmpty() || memo.steps.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 24.dp), color = colors.outlineVariant)
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (memo.lead.isNotEmpty()) Text(codeText(memo.lead.joinToString("\n")), style = MaterialTheme.typography.bodyLarge)
                        memo.steps.forEachIndexed { i, s -> NumberedLine(i + 1, codeText(s)) }
                    }
                }
            }
            Text(
                "タップで期限変更・詳細表示",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
            )
        }
    }
}

@Composable
private fun CardFact(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                Text(card.task.title, style = MaterialTheme.typography.titleLarge)
                Text(
                    listOfNotNull(card.task.due?.let { "現在の${dueText(it, today)}。" }, "期限を変更すると、今日の振り分け対象から外れます。").joinToString(""),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val tomorrow = today.plus(DatePeriod(days = 1))
            val nextWeek = today.plus(DatePeriod(days = 7))
            SheetRow("明日にする", shortDate(tomorrow.toString(), today)) { onDue(tomorrow) }
            SheetDivider()
            SheetRow("1週間後にする", shortDate(nextWeek.toString(), today)) { onDue(nextWeek) }
            SheetDivider()
            SheetRow("日付を選ぶ") { picking = true }
            if (card.task.due != null) {
                SheetDivider()
                SheetRow("期限を外す") { onDue(null) }
            }
            SheetDivider()
            SheetRow("タスクの詳細を開く", onClick = onOpenTask)
        }
    }
}

@Composable
private fun SheetRow(text: String, note: String? = null, onClick: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(horizontal = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        if (note != null) Text(note, style = MaterialTheme.typography.bodyMedium, color = muted)
        else Icon(AppIcons.ChevronRight, contentDescription = null, tint = muted, modifier = Modifier.size(ICON))
    }
}

@Composable
private fun SheetDivider() {
    HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

// ---------- 待ちの一覧（要件 2「待ちの一覧」: スワイプなし、OK だけ。期限切れは赤） ----------

@Composable
private fun WaitingStep(vm: TriageViewModel, onOpenTask: (String) -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!vm.waitingOnly) ThinProgress { 0.9f }
        Text(
            "返信・対応を待っているタスク（${vm.waiting.size}件）",
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp),
        )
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
    val type = MaterialTheme.typography
    val late = isOverdue(t.due, today)
    GroupCard {
        Column(Modifier.fillMaxWidth().clickable(onClickLabel = "タスクの詳細を開く", onClick = onOpen).padding(16.dp)) {
            Text(
                buildAnnotatedString {
                    val days = t.waitDays?.let { if (it == 0) "今日から" else "${it}日待ち" }
                    days?.let { append(it) }
                    if (late) {
                        if (days != null) append("・")
                        withStyle(SpanStyle(color = colors.error)) { append("期限切れ") }
                    }
                },
                style = type.labelMedium, color = colors.onSurfaceVariant,
            )
            Text(t.title, style = type.titleMedium, modifier = Modifier.padding(vertical = 4.dp))
            t.wait?.let { Text(it.what, style = type.bodyMedium, color = colors.onSurfaceVariant) }
            t.due?.let { Text(dueText(it, today), style = type.bodyMedium, color = if (late) colors.error else colors.onSurfaceVariant) }
            t.unwaitCandidate?.let { c ->
                CandidateBox("待ちを外す候補（${shortDate(c.date, today)}）", c.reason, Modifier.padding(top = 12.dp)) {
                    ButtonPair(
                        left = { AppButton("待ちを外す", onUnwait, it, Kind.Plane, ButtonSize.Small) },
                        right = { AppButton("まだ待つ", onReject, it, Kind.Plane, ButtonSize.Small) },
                    )
                }
            }
        }
    }
}

// ---------- 終わり ----------

/** 終わりの段の中身: ひとこと・数・送信待ち */
@Composable
private fun EndBody(title: String, pending: Int, onRetry: () -> Unit, vararg stats: Stat) {
    Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Numbers(*stats)
        if (pending > 0) {
            Text("送信待ち $pending 件。接続後に自動で送信されます（画面を閉じても問題ありません）", style = MaterialTheme.typography.bodyMedium)
            AppButton("今すぐ送る", onRetry, kind = Kind.Quiet, size = ButtonSize.Small)
        }
    }
}

@Composable
private fun EndStep(vm: TriageViewModel, pending: Int, onRetry: () -> Unit, onClose: () -> Unit) {
    StepLayout(bottom = {
        if (vm.added.isNotEmpty()) AppButton("振り分け後に増えた ${vm.added.size} 件を見る", vm::sortAdded, Modifier.fillMaxWidth(), Kind.Quiet, ButtonSize.Big)
        MainButton("今日へ戻る", onClose)
    }) {
        EndBody("朝の振り分けが終わりました", pending, onRetry, Stat("${vm.sortedCount}", "振り分けた"), Stat("${vm.planCount}", "今日やる"))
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
                style = MaterialTheme.typography.bodyMedium, color = muted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth(),
            )
            MainButton("次へ", vm::habitsDone)
        },
    ) {
        Text("今日の記録（未入力の項目のみ）", style = MaterialTheme.typography.labelMedium, color = muted, modifier = Modifier.padding(horizontal = 4.dp))
        if ("mood" in vm.askHabits) HabitCard("気分") {
            Segments {
                (1..5).forEach { v ->
                    Choice("$v", h.mood == v, Modifier.weight(1f), height = 40.dp) {
                        val nv = if (h.mood == v) null else v
                        vm.setHabit("mood", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(mood = nv) }
                    }
                }
            }
            Row(Modifier.padding(horizontal = 4.dp)) {
                Text("低い", style = MaterialTheme.typography.labelMedium, color = muted, modifier = Modifier.weight(1f))
                Text("良い", style = MaterialTheme.typography.labelMedium, color = muted)
            }
        }
        if ("exercise" in vm.askHabits) HabitCard("運動") {
            Segments {
                listOf(true to "した", false to "しなかった").forEach { (v, label) ->
                    Choice(label, h.exercise == v, Modifier.weight(1f), height = 40.dp) {
                        val nv = if (h.exercise == v) null else v
                        vm.setHabit("exercise", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(exercise = nv) }
                    }
                }
            }
        }
        if ("study_h" in vm.askHabits) HabitCard("勉強時間（その日の合計）") {
            val study = h.studyH
            Stepper(
                study?.let(::hours) ?: "--",
                onMinus = {
                    val nv = study?.let { if (it <= 0.0) null else (it - 0.5).coerceAtLeast(0.0) }
                    vm.setHabit("study_h", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(studyH = nv) }
                },
                onPlus = {
                    val nv = (study ?: 0.0) + 0.5
                    vm.setHabit("study_h", JsonPrimitive(nv)) { it.copy(studyH = nv) }
                },
                minusLabel = "勉強を 0.5 時間減らす", plusLabel = "勉強を 0.5 時間増やす", minusEnabled = study != null,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun HabitCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    GroupCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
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
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        when (d.status) {
                            "running" -> "Claude が日記を作成中です"
                            "queued" -> "順番待ち中です（他の Claude の処理完了後に開始します）"
                            else -> "リクエスト中…"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    ThinProgress()
                    Text("目安は1〜2分です。閉じてもバックグラウンドで続き、日記タブから後で見られます", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    if (vm.notPickedUp) {
                        Text("routine_bot がまだ受け取っていません。送信待ちのままか、obsidian の Bot が停止している可能性があります", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            d.status == "error" -> GroupCard {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("日記を作成できませんでした", style = MaterialTheme.typography.titleMedium, color = colors.error)
                    Text(d.summary.ifBlank { d.report }, style = MaterialTheme.typography.bodyMedium)
                    AppButton("もう一度試す", { vm.requestDraft() }, kind = Kind.Quiet, size = ButtonSize.Small)
                }
            }
            d.status == "done" -> {
                if (vm.diaryText.isNotBlank()) GroupCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("日記の下書き", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            Text("作成済み", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                        }
                        MarkdownText(vm.diaryText.trim())
                    }
                }
                if (d.summary.isNotBlank() || d.report.isNotBlank()) AiWorkCard(d.summary.trim(), d.report.trim())
                FixCard(fix, onChange = { fix = it })
            }
            // 頼みの状態が読めなかった（つながらないなど）
            else -> AppButton("日記の下書きを作成", { vm.requestDraft() }, Modifier.fillMaxWidth(), Kind.Quiet)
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
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("AI の処理内容", style = MaterialTheme.typography.titleMedium)
            if (summary.isNotEmpty()) Text(summary, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        if (report.isNotEmpty()) {
            RowDivider()
            if (open) Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) { MarkdownText(report) }
            FoldRow(if (open) "折りたたむ" else "全文を見る（タスク・知識など）", open) { open = !open }
        }
    }
}

/** 直してほしいことを伝える欄。ふだんは1行に畳んでおく（読むのが主なので）。送るボタンは画面のいちばん下 */
@Composable
private fun FixCard(fix: String, onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    GroupCard {
        FoldRow("修正してほしい点を伝える", open) { open = !open }
        if (open) Field("修正内容", Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), help = "入力すると下のボタンが「再作成」に変わります") {
            TextField(value = fix, onValueChange = onChange, shape = FIELD_SHAPE, colors = fieldColors(), modifier = Modifier.fillMaxWidth())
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
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AppButton("記録せずに終える", { vm.finishNight(sleep = false, onDone = onClose) }, Modifier.fillMaxWidth(), Kind.Quiet, ButtonSize.Big)
            MainButton("寝る（就寝を記録して終える）") { vm.finishNight(sleep = true, onDone = onClose) }
        },
    ) {
        EndBody("おつかれさま", pending, onRetry, Stat("${vm.sortedCount}", "振り分けた"), Stat("${vm.tomorrowCount}", "明日やる"), Stat("${vm.heldCount}", "保留"))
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
