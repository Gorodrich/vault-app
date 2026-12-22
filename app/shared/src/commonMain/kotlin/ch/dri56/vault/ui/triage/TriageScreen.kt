package ch.dri56.vault.ui.triage

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.offset
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.api.Card as TriageCard
import ch.dri56.vault.data.api.TaskView
import ch.dri56.vault.ui.MarkdownText
import ch.dri56.vault.ui.noteBody
import ch.dri56.vault.ui.task.DuePickerDialog
import ch.dri56.vault.ui.task.ReasonDialog
import ch.dri56.vault.ui.today.dayTitle
import ch.dri56.vault.ui.today.summaryText
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlin.math.abs
import kotlin.math.roundToInt

/** 朝の振り分け・夜の締め（全画面）。waitingOnly なら待ちの一覧だけ */
@Composable
fun TriageScreen(container: AppContainer, waitingOnly: Boolean, night: Boolean, onOpenTask: (String) -> Unit, onClose: () -> Unit) {
    val vm = viewModel(key = "triage-$waitingOnly-$night") { TriageViewModel(container.api, container.sender, waitingOnly, night, container.days) }
    val pending by container.sender.pendingCount.collectAsState(initial = 0)
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                when {
                    waitingOnly -> "待ちの一覧"
                    night -> "夜の締め・${dayTitle(vm.day)}"
                    else -> "朝の振り分け・${dayTitle(vm.day)}"
                },
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClose) { Text("閉じる") }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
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
        SendStatus(vm)
    }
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
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(summaryText(s), style = MaterialTheme.typography.bodyLarge)
        Text("カード ${vm.deck.size} 枚・待ち ${vm.waiting.size} 件", style = MaterialTheme.typography.bodyLarge)
        if (s.plan.isNotEmpty() || s.hold.isNotEmpty()) {
            Text("今日すでに振り分けたもの: 今日やる ${s.plan.size}・保留 ${s.hold.size}", style = MaterialTheme.typography.bodyMedium)
        }
        val auto = noteBody(s.auto)
        if (auto.isNotEmpty()) {
            HorizontalDivider()
            MarkdownText(auto)
        }
        Button(onClick = vm::start) { Text("始める") }
    }
}

// ---------- カード ----------

@Composable
private fun CardsStep(vm: TriageViewModel, onOpenTask: (String) -> Unit) {
    var tapped by remember { mutableStateOf<TriageCard?>(null) }
    var dueAsk by remember { mutableStateOf<DueAsk?>(null) }
    Column(Modifier.fillMaxSize()) {
        Text(
            if (vm.night) "やり残し ${vm.deck.size} 枚（右＝明日やる・左＝保留で明日の朝のカードに）" else "残り ${vm.deck.size} 枚",
            style = MaterialTheme.typography.bodyMedium,
        )
        Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
            vm.deck.getOrNull(1)?.let { next ->
                key(next.task.id) { TaskCard(next, Modifier.graphicsLayer { scaleX = 0.95f; scaleY = 0.95f; alpha = 0.6f }) }
            }
            vm.deck.firstOrNull()?.let { top ->
                key(top.task.id) { SwipeCard(top, label = vm::label, onSwipe = vm::swipe, onTap = { tapped = top }) }
            }
        }
        // スワイプと同じ操作のボタン（片手で届かないときや、誤スワイプを避けたいとき）
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            OutlinedButton(onClick = { vm.swipe(Swipe.Left) }, contentPadding = swipeButtonPadding) { SwipeButtonText("← 保留") }
            OutlinedButton(onClick = { vm.swipe(Swipe.Up) }, contentPadding = swipeButtonPadding) { SwipeButtonText("↑ 済み") }
            OutlinedButton(onClick = { vm.swipe(Swipe.Down) }, contentPadding = swipeButtonPadding) { SwipeButtonText("↓ 取りやめ") }
            Button(onClick = { vm.swipe(Swipe.Right) }, contentPadding = swipeButtonPadding) { SwipeButtonText(if (vm.night) "明日 →" else "今日 →") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = vm::undo, enabled = vm.canUndo) { Text("↶ 1枚戻す") }
            Spacer(Modifier.weight(1f))
            Text("タップで期限を変える", style = MaterialTheme.typography.bodySmall)
        }
    }
    tapped?.let { card ->
        CardActionsDialog(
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
            title = if (a.due == null) "期限を外して寝かせる" else "期限を ${a.due} にする",
            ok = if (a.due == null) "外す" else "変える",
            note = (if (a.due == null) "台帳の「## 未完了」の末尾へ移り、元の期限が注記に残る。" else "") +
                "今日の振り分けからは外れる。",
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

/** 4つのボタンがスマホの幅に1行で並ぶよう、左右の余白を既定の 24dp から詰める */
private val swipeButtonPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)

@Composable
private fun SwipeButtonText(text: String) = Text(text, maxLines = 1, softWrap = false)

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
private fun SwipeCard(card: TriageCard, label: (Swipe) -> String, onSwipe: (Swipe) -> Unit, onTap: () -> Unit) {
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
        TaskCard(card)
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
    "started" -> "🛫 開始日を過ぎた"
    "held" -> "前に保留にした"
    "weekly" -> "週1回の見直し"
    "plan" -> "今日やると決めた"
    else -> reason
}

@Composable
private fun TaskCard(card: TriageCard, modifier: Modifier = Modifier) {
    val t = card.task
    Card(
        modifier.fillMaxWidth().height(320.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                reasonLabel(card.reason),
                style = MaterialTheme.typography.labelLarge,
                color = if (card.reason == "overdue") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            )
            Text(t.title, style = MaterialTheme.typography.headlineSmall)
            t.due?.let { Text("期限 $it", style = MaterialTheme.typography.bodyMedium) }
            t.start?.let { Text("🛫 $it", style = MaterialTheme.typography.bodyMedium) }
            listOfNotNull(t.project?.let { "📁 $it" }, t.group).takeIf { it.isNotEmpty() }?.let {
                Text(it.joinToString("・"), style = MaterialTheme.typography.bodyMedium)
            }
            t.candidate?.let { Text("完了候補: ${it.reason}", style = MaterialTheme.typography.bodySmall) }
        }
    }
}

// ---------- タップの操作（期限の変更・期限を外して寝かせる） ----------

@Composable
private fun CardActionsDialog(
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
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(card.task.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("期限を変えたものは、今日の振り分けから外れる。")
                card.task.due?.let { Text("今の期限 $it") }
                TextButton(onClick = { onDue(today.plus(DatePeriod(days = 1))) }) { Text("明日にする…") }
                TextButton(onClick = { onDue(today.plus(DatePeriod(days = 7))) }) { Text("1週間後にする…") }
                TextButton(onClick = { picking = true }) { Text("日付を選ぶ…") }
                if (card.task.due != null) {
                    TextButton(onClick = { onDue(null) }) { Text("期限を外して寝かせる…") }
                }
                HorizontalDivider()
                TextButton(onClick = onOpenTask) { Text("タスクの詳細を開く") }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("やめる") } },
    )
}

// ---------- 待ちの一覧（要件 2「待ちの一覧」: スワイプなし、OK だけ。期限切れは赤） ----------

@Composable
private fun WaitingStep(vm: TriageViewModel, onOpenTask: (String) -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Text("待ち ${vm.waiting.size} 件", style = MaterialTheme.typography.titleMedium)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(vm.waiting, key = { it.id }) { t ->
                WaitingRow(t, vm.day, onOpen = { onOpenTask(t.id) }, onUnwait = { vm.unwait(t) }, onReject = { vm.rejectUnwait(t) })
                HorizontalDivider()
            }
        }
        Button(onClick = { if (vm.waitingOnly) onClose() else vm.finishWaiting() }, modifier = Modifier.fillMaxWidth()) {
            Text("OK")
        }
    }
}

@Composable
private fun WaitingRow(t: TaskView, today: LocalDate, onOpen: () -> Unit, onUnwait: () -> Unit, onReject: () -> Unit) {
    val overdue = t.due?.let { runCatching { LocalDate.parse(it) < today }.getOrDefault(false) } == true
    val color = if (overdue) MaterialTheme.colorScheme.error else Color.Unspecified
    Column(Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(t.title, style = MaterialTheme.typography.bodyLarge, color = color)
        val days = t.waitDays?.let { "${it}日" } ?: ""
        Text("${t.wait?.what ?: ""}　$days" + (t.due?.let { "　期限 $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = color)
        t.unwaitCandidate?.let { c ->
            Text("待ちを外す候補（${c.date}）: ${c.reason}", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onUnwait) { Text("待ちを外す") }
                OutlinedButton(onClick = onReject) { Text("まだ待つ") }
            }
        }
    }
}

// ---------- 終わり ----------

@Composable
private fun EndStep(vm: TriageViewModel, pending: Int, onRetry: () -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("おわり", style = MaterialTheme.typography.headlineSmall)
        Text("振り分けた ${vm.sortedCount} 枚・今日やる ${vm.planCount} 件")
        if (pending > 0) {
            Text("送信待ち $pending 件。つながったら自動で送る（閉じてもよい）")
            OutlinedButton(onClick = onRetry) { Text("今すぐ送る") }
        }
        Spacer(Modifier.weight(1f))
        Button(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text("今日へ戻る") }
    }
}

// ---------- 夜: 習慣の値（まだ入っていないものだけ）・終わり ----------

/** 夜の締めで、開いたときに空だった習慣の値だけを聞く（要件 2 の日記タブ）。押すとすぐ送る（日記タブと同じ PATCH） */
@Composable
private fun HabitsStep(vm: TriageViewModel) {
    val h = vm.habits
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("今日のこと（まだ入っていないものだけ）", style = MaterialTheme.typography.titleMedium)
        if ("mood" in vm.askHabits) {
            Text("気分")
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                (1..5).forEach { v ->
                    FilterChip(
                        selected = h.mood == v,
                        onClick = {
                            val nv = if (h.mood == v) null else v
                            vm.setHabit("mood", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(mood = nv) }
                        },
                        label = { Text("$v") },
                    )
                }
            }
        }
        if ("exercise" in vm.askHabits) {
            Text("運動")
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(true to "した", false to "しなかった").forEach { (v, label) ->
                    FilterChip(
                        selected = h.exercise == v,
                        onClick = {
                            val nv = if (h.exercise == v) null else v
                            vm.setHabit("exercise", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(exercise = nv) }
                        },
                        label = { Text(label) },
                    )
                }
            }
        }
        if ("study_h" in vm.askHabits) {
            Text("勉強時間（その日の合計）")
            Row(verticalAlignment = Alignment.CenterVertically) {
                val study = h.studyH
                TextButton(onClick = {
                    val nv = study?.let { if (it <= 0.0) null else (it - 0.5).coerceAtLeast(0.0) }
                    vm.setHabit("study_h", nv?.let { JsonPrimitive(it) } ?: JsonNull) { it.copy(studyH = nv) }
                }, enabled = study != null) { Text("−") }
                Text(study?.let { if (it == it.toLong().toDouble()) "${it.toLong()}h" else "${it}h" } ?: "--")
                TextButton(onClick = {
                    val nv = (study ?: 0.0) + 0.5
                    vm.setHabit("study_h", JsonPrimitive(nv)) { it.copy(studyH = nv) }
                }) { Text("＋") }
            }
        }
        Text("入れなくても先へ進める。あとから日記タブでも直せる", style = MaterialTheme.typography.bodySmall)
        Button(onClick = vm::habitsDone, modifier = Modifier.fillMaxWidth()) { Text("次へ") }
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
    var fix by remember { mutableStateOf("") }
    var showReport by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("日記の下書き", style = MaterialTheme.typography.titleMedium)
        when {
            d == null -> Text("読み込み中…")
            d.working -> {
                Text(
                    when (d.status) {
                        "running" -> "Claude が日記を書いています（1〜2分）"
                        "queued" -> "順番を待っています（ほかの Claude の作業の後）"
                        else -> "頼んでいます…"
                    },
                )
                if (vm.notPickedUp) {
                    Text("routine_bot がまだ受けていない。送信待ちのままか、obsidian の Bot が止まっているかもしれない", style = MaterialTheme.typography.bodySmall)
                }
                Text("閉じても Bot は続ける。日記タブで後から見られる", style = MaterialTheme.typography.bodySmall)
            }
            d.status == "error" -> {
                Text("作れなかった: ${d.summary.ifBlank { d.report }}", color = MaterialTheme.colorScheme.error)
                Button(onClick = { vm.requestDraft() }) { Text("もう一度頼む") }
            }
            d.status == "done" -> {
                if (vm.diaryText.isNotBlank()) {
                    Text(vm.diaryText.trim(), style = MaterialTheme.typography.bodyMedium)
                    HorizontalDivider()
                }
                if (d.summary.isNotBlank()) Text(d.summary.trim(), style = MaterialTheme.typography.bodySmall)
                if (d.report.isNotBlank()) {
                    TextButton(onClick = { showReport = !showReport }) { Text(if (showReport) "全文を閉じる" else "したことの全文（タスク・知識など）") }
                    if (showReport) Text(d.report.trim(), style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
                OutlinedTextField(
                    value = fix,
                    onValueChange = { fix = it },
                    label = { Text("直すこと（「訂正: 」として手動欄に足し、作り直す）") },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(onClick = { vm.requestDraft(fix); fix = "" }, enabled = fix.isNotBlank()) { Text("訂正を足して作り直す") }
            }
            else -> {
                // 頼みの状態が読めなかった（つながらないなど）
                Button(onClick = { vm.requestDraft() }) { Text("日記の下書きを頼む") }
            }
        }
        vm.draftError?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Spacer(Modifier.height(8.dp))
        Button(onClick = vm::draftDone, modifier = Modifier.fillMaxWidth()) {
            Text(if (d?.status == "done") "これでよい" else "待たずに先へ")
        }
    }
}

/** 夜の終わり。就寝は一言「就寝」で残す（時計の記録があればそちらが優先） */
@Composable
private fun NightEndStep(vm: TriageViewModel, pending: Int, onRetry: () -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("おつかれさま", style = MaterialTheme.typography.headlineSmall)
        Text("振り分けた ${vm.sortedCount} 枚・明日やる ${vm.tomorrowCount} 件・保留 ${vm.heldCount} 件")
        if (pending > 0) {
            Text("送信待ち $pending 件。つながったら自動で送る（閉じてもよい）")
            OutlinedButton(onClick = onRetry) { Text("今すぐ送る") }
        }
        Spacer(Modifier.weight(1f))
        Text("「寝る」で日記の手動欄に「HH:MM 就寝」を足す（時計の記録が届けば、そちらが使われる）", style = MaterialTheme.typography.bodySmall)
        Button(onClick = { vm.finishNight(sleep = true, onDone = onClose) }, modifier = Modifier.fillMaxWidth()) { Text("寝る（就寝を記録して終える）") }
        OutlinedButton(onClick = { vm.finishNight(sleep = false, onDone = onClose) }, modifier = Modifier.fillMaxWidth()) { Text("記録せずに終える") }
    }
}

/** 下に、送っている・送れなかった・食い違いの知らせを出す */
@Composable
private fun SendStatus(vm: TriageViewModel) {
    if (vm.sending == 0 && vm.queued == 0 && vm.notices.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (vm.sending > 0) Text("送っています（${vm.sending}）", style = MaterialTheme.typography.bodySmall)
        if (vm.queued > 0) Text("つながらないので送信待ちに入れた（${vm.queued}）", style = MaterialTheme.typography.bodySmall)
        vm.notices.takeLast(3).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
