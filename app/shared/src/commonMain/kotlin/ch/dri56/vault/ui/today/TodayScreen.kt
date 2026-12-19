package ch.dri56.vault.ui.today

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.activityDay
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.DaySummary
import ch.dri56.vault.data.api.VaultApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate

sealed interface SummaryState {
    data object Loading : SummaryState
    data object NotConfigured : SummaryState
    data class Loaded(val summary: DaySummary) : SummaryState
    data class Failed(val message: String) : SummaryState
}

class TodayViewModel(private val api: VaultApi) : ViewModel() {
    var day by mutableStateOf(activityDay())
        private set
    var summary by mutableStateOf<SummaryState>(SummaryState.Loading)
        private set
    private var job: Job? = null

    /** 画面に戻るたびに呼ぶ。朝4時をまたいだら日付も進む */
    fun refresh() {
        job?.cancel()
        job = viewModelScope.launch {
            val d = activityDay()
            if (d != day) summary = SummaryState.Loading
            day = d
            summary = when (val r = api.daySummary(d)) {
                is ApiResult.Ok -> SummaryState.Loaded(r.value)
                ApiResult.NotConfigured -> SummaryState.NotConfigured
                is ApiResult.Failure -> SummaryState.Failed(r.message)
                is ApiResult.Conflict -> SummaryState.Failed(r.message)   // GET では起きない
            }
        }
    }
}

@Composable
fun TodayScreen(
    container: AppContainer,
    onOpenSettings: () -> Unit,
    onOpenTriage: () -> Unit,
    onOpenWaiting: () -> Unit,
) {
    val vm = viewModel { TodayViewModel(container.api) }
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        container.sender.kick()   // 送信待ちがあれば送ってみる
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(dayTitle(vm.day), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onOpenSettings) { Text("⚙", style = MaterialTheme.typography.titleLarge) }
        }
        OutboxLine(container)
        SummaryLine(vm.summary, onRetry = vm::refresh, onOpenSettings = onOpenSettings, onOpenTriage = onOpenTriage, onOpenWaiting = onOpenWaiting)
    }
}

/**
 * 送信待ち（要件 4.1）: まだ送れていない数と、断られたもの（裏で送って 409・4xx になったもの）。
 * 送れていないものは、ネットにつながったら WorkManager が送る。
 */
@Composable
private fun OutboxLine(container: AppContainer) {
    val pending by container.sender.pendingCount.collectAsState(initial = 0)
    val rejected by container.sender.rejected.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    if (pending > 0) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "送信待ち $pending 件（つながったら送る）",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = container.sender::kick) { Text("今すぐ送る") }
        }
    }
    if (rejected.isNotEmpty()) {
        Column {
            rejected.takeLast(3).forEach {
                Text("⚠ ${it.label}: ${it.message ?: ""}", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { scope.launch { container.sender.clearRejected() } }) {
                Text(if (rejected.size > 3) "断られた ${rejected.size} 件を見たので消す" else "見たので消す")
            }
        }
    }
}

/** 要約1行（要件 2 の今日タブ）。予定の数は Google カレンダーをつなぐ版で足す */
@Composable
private fun SummaryLine(
    state: SummaryState,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTriage: () -> Unit,
    onOpenWaiting: () -> Unit,
) {
    when (state) {
        SummaryState.Loading -> Text("読み込み中…", style = MaterialTheme.typography.bodyMedium)
        SummaryState.NotConfigured -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text("API につながっていない。", style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onOpenSettings) { Text("設定で接続を入れる") }
        }
        is SummaryState.Failed -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(state.message, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onRetry) { Text("再読み込み") }
        }
        is SummaryState.Loaded -> Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "期限切れ ${state.summary.overdue} ・ 7日以内 ${state.summary.dueSoon} ・ ",
                    style = MaterialTheme.typography.bodyLarge,
                )
                // 「待ち N」をタップすると待ちの一覧（要件 2「待ちの一覧」）
                TextButton(onClick = onOpenWaiting) { Text("待ち ${state.summary.waiting}", style = MaterialTheme.typography.bodyLarge) }
            }
            // 朝の振り分けの入口。しなかった日は「（未）」を出し続ける。済んだ後も、残りのカードを見に入れる
            if (state.summary.morningDone) {
                TextButton(onClick = onOpenTriage) { Text("朝の振り分け（済）") }
            } else {
                Button(onClick = onOpenTriage) { Text("朝の振り分け（未）") }
            }
        }
    }
}

internal fun summaryText(s: DaySummary): String =
    "期限切れ ${s.overdue} ・ 7日以内 ${s.dueSoon} ・ 待ち ${s.waiting}"

private val weekdays = mapOf(
    DayOfWeek.MONDAY to "月", DayOfWeek.TUESDAY to "火", DayOfWeek.WEDNESDAY to "水", DayOfWeek.THURSDAY to "木",
    DayOfWeek.FRIDAY to "金", DayOfWeek.SATURDAY to "土", DayOfWeek.SUNDAY to "日",
)

internal fun dayTitle(d: LocalDate): String = "${d.month.ordinal + 1}月${d.day}日（${weekdays[d.dayOfWeek]}）"
