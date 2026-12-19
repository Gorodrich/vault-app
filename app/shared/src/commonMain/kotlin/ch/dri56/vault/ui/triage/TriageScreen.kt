package ch.dri56.vault.ui.triage

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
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
import ch.dri56.vault.ui.today.dayTitle
import ch.dri56.vault.ui.today.summaryText
import kotlinx.coroutines.launch
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Instant

/** 朝の振り分け（全画面）。waitingOnly なら待ちの一覧だけ */
@Composable
fun TriageScreen(container: AppContainer, waitingOnly: Boolean, onClose: () -> Unit) {
    val vm = viewModel(key = "triage-$waitingOnly") { TriageViewModel(container.api, waitingOnly) }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (waitingOnly) "待ちの一覧" else "朝の振り分け・${dayTitle(vm.day)}",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClose) { Text("閉じる") }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (vm.step) {
                Step.Loading -> LoadingStep(vm)
                Step.Summary -> SummaryStep(vm)
                Step.Cards -> CardsStep(vm)
                Step.Waiting -> WaitingStep(vm, onClose)
                Step.End -> EndStep(vm, onClose)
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
        if (s.auto.isNotBlank()) {
            HorizontalDivider()
            Text(s.auto.trim(), style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = vm::start) { Text("始める") }
    }
}

// ---------- カード ----------

@Composable
private fun CardsStep(vm: TriageViewModel) {
    var tapped by remember { mutableStateOf<TriageCard?>(null) }
    Column(Modifier.fillMaxSize()) {
        Text("残り ${vm.deck.size} 枚", style = MaterialTheme.typography.bodyMedium)
        Box(Modifier.weight(1f).fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
            vm.deck.getOrNull(1)?.let { next ->
                key(next.task.id) { TaskCard(next, Modifier.graphicsLayer { scaleX = 0.95f; scaleY = 0.95f; alpha = 0.6f }) }
            }
            vm.deck.firstOrNull()?.let { top ->
                key(top.task.id) { SwipeCard(top, onSwipe = vm::swipe, onTap = { tapped = top }) }
            }
        }
        // スワイプと同じ操作のボタン（片手で届かないときや、誤スワイプを避けたいとき）
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            OutlinedButton(onClick = { vm.swipe(Swipe.Left) }) { Text("← 保留") }
            OutlinedButton(onClick = { vm.swipe(Swipe.Up) }) { Text("↑ 済み") }
            OutlinedButton(onClick = { vm.swipe(Swipe.Down) }) { Text("↓ 取りやめ") }
            Button(onClick = { vm.swipe(Swipe.Right) }) { Text("今日 →") }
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
            onDue = { due -> vm.changeDue(card, due); tapped = null },
            onDismiss = { tapped = null },
        )
    }
}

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
private fun SwipeCard(card: TriageCard, onSwipe: (Swipe) -> Unit, onTap: () -> Unit) {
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
                hint.label,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CardActionsDialog(card: TriageCard, today: LocalDate, onDue: (LocalDate?) -> Unit, onDismiss: () -> Unit) {
    var picking by remember { mutableStateOf(false) }
    var confirmUnset by remember { mutableStateOf(false) }
    if (picking) {
        val todayMillis = today.atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds()
        val state = rememberDatePickerState(
            initialSelectedDateMillis = today.plus(DatePeriod(days = 1)).atStartOfDayIn(TimeZone.UTC).toEpochMilliseconds(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis >= todayMillis
            },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        state.selectedDateMillis?.let {
                            onDue(Instant.fromEpochMilliseconds(it).toLocalDateTime(TimeZone.UTC).date)
                        }
                    },
                    enabled = state.selectedDateMillis != null,
                ) { Text("この日にする") }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text("やめる") } },
        ) { DatePicker(state) }
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(card.task.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (confirmUnset) {
                    Text("期限を外して寝かせる（台帳の「## 未完了」の末尾へ移り、元の期限が注記に残る）。今日の振り分けからは外れる。")
                } else {
                    Text("期限を変えたものは、今日の振り分けから外れる。")
                    card.task.due?.let { Text("今の期限 $it") }
                    TextButton(onClick = { onDue(today.plus(DatePeriod(days = 1))) }) { Text("明日にする") }
                    TextButton(onClick = { onDue(today.plus(DatePeriod(days = 7))) }) { Text("1週間後にする") }
                    TextButton(onClick = { picking = true }) { Text("日付を選ぶ…") }
                    if (card.task.due != null) {
                        TextButton(onClick = { confirmUnset = true }) { Text("期限を外して寝かせる…") }
                    }
                }
            }
        },
        confirmButton = {
            if (confirmUnset) TextButton(onClick = { onDue(null) }) { Text("外す") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("やめる") } },
    )
}

// ---------- 待ちの一覧（要件 2「待ちの一覧」: スワイプなし、OK だけ。期限切れは赤） ----------

@Composable
private fun WaitingStep(vm: TriageViewModel, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Text("待ち ${vm.waiting.size} 件", style = MaterialTheme.typography.titleMedium)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(vm.waiting, key = { it.id }) { t ->
                WaitingRow(t, vm.day, onUnwait = { vm.unwait(t) }, onReject = { vm.rejectUnwait(t) })
                HorizontalDivider()
            }
        }
        Button(onClick = { if (vm.waitingOnly) onClose() else vm.finishWaiting() }, modifier = Modifier.fillMaxWidth()) {
            Text("OK")
        }
    }
}

@Composable
private fun WaitingRow(t: TaskView, today: LocalDate, onUnwait: () -> Unit, onReject: () -> Unit) {
    val overdue = t.due?.let { runCatching { LocalDate.parse(it) < today }.getOrDefault(false) } == true
    val color = if (overdue) MaterialTheme.colorScheme.error else Color.Unspecified
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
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
private fun EndStep(vm: TriageViewModel, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("おわり", style = MaterialTheme.typography.headlineSmall)
        Text("振り分けた ${vm.sortedCount} 枚・今日やる ${vm.planCount} 件")
        if (vm.failed.isNotEmpty()) {
            Text("⚠ 送れていない ${vm.failed.size} 件。この画面を閉じると失われる", color = MaterialTheme.colorScheme.error)
            Button(onClick = vm::retryFailed) { Text("もう一度送る") }
        }
        Spacer(Modifier.weight(1f))
        Button(onClick = onClose, modifier = Modifier.fillMaxWidth(), enabled = vm.sending == 0) {
            Text(if (vm.sending == 0) "今日へ戻る" else "送っています…")
        }
    }
}

/** 下に、送っている・送れなかった・食い違いの知らせを出す */
@Composable
private fun SendStatus(vm: TriageViewModel) {
    if (vm.sending == 0 && vm.failed.isEmpty() && vm.notices.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (vm.sending > 0) Text("送っています（${vm.sending}）", style = MaterialTheme.typography.bodySmall)
        if (vm.failed.isNotEmpty()) {
            Text(
                "送れていない ${vm.failed.size} 件（${vm.failed.last().label}）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        vm.notices.takeLast(3).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
