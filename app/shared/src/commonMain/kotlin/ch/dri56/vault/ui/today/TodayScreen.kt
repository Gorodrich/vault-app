package ch.dri56.vault.ui.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
            }
        }
    }
}

@Composable
fun TodayScreen(container: AppContainer, onOpenSettings: () -> Unit) {
    val vm = viewModel { TodayViewModel(container.api) }
    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(dayTitle(vm.day), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onOpenSettings) { Text("⚙", style = MaterialTheme.typography.titleLarge) }
        }
        SummaryLine(vm.summary, onRetry = vm::refresh, onOpenSettings = onOpenSettings)
    }
}

/** 要約1行（要件 2 の今日タブ）。予定の数は Google カレンダーをつなぐ版で足す */
@Composable
private fun SummaryLine(state: SummaryState, onRetry: () -> Unit, onOpenSettings: () -> Unit) {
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
        is SummaryState.Loaded -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(summaryText(state.summary), style = MaterialTheme.typography.bodyLarge)
            if (!state.summary.morningDone) {
                Text("朝の振り分け（未）", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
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
