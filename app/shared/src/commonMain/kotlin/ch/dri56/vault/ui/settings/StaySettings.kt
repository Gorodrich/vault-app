package ch.dri56.vault.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.JST
import ch.dri56.vault.data.location.Place
import ch.dri56.vault.data.location.StayEvent
import ch.dri56.vault.data.location.StayRecorder
import ch.dri56.vault.platform.LocationPlatform
import ch.dri56.vault.platform.textClip
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.projects.InsetDivider
import kotlin.math.roundToInt
import kotlin.time.Instant
import kotlinx.coroutines.launch
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime

/** これより粗い位置では、自宅を登録しない（m） */
private const val HOME_MAX_ERROR = 60.0

/** 設定の「とどまった場所」（要件 4.52）: 自宅の登録、記録のオン・オフ、名前を付けた場所 */
class StaySettingsViewModel(internal val recorder: StayRecorder, private val location: LocationPlatform) : ViewModel() {
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)

    init {
        viewModelScope.launch { recorder.load() }
    }

    fun setHome() {
        if (busy) return
        busy = true
        message = "現在地を取得中…"
        viewModelScope.launch {
            val fix = location.current(precise = true, maxAgeMs = 0)
            message = when {
                fix == null -> "現在地を取得できませんでした。端末の位置情報がオンか確認して、もう一度お試しください"
                fix.acc > HOME_MAX_ERROR -> "位置精度が低いため登録しませんでした（誤差 約${fix.acc.roundToInt()}m）。窓の近くなどで再度お試しください"
                else -> {
                    recorder.setHome(fix)
                    "自宅を登録しました（誤差 約${fix.acc.roundToInt()}m）"
                }
            }
            busy = false
        }
    }

    fun turn(on: Boolean) {
        viewModelScope.launch {
            recorder.turn(on)
            message = if (on) "オンにしました。10分以上滞在すると日記タブに表示されます" else null
        }
    }

    fun forget(place: Place) {
        viewModelScope.launch { recorder.forget(place) }
    }
}

@Composable
internal fun StaySettings(container: AppContainer) {
    val vm = viewModel { StaySettingsViewModel(container.stays, container.location) }
    val log = vm.recorder.log.collectAsState().value ?: return
    val problem by vm.recorder.problem.collectAsState()
    val askHere = container.location.rememberPermission(background = false) { ok ->
        if (ok) vm.setHome() else vm.message = "「正確な位置情報」が許可されませんでした。端末の設定で許可すると登録できます"
    }
    val askAlways = container.location.rememberPermission(background = true) { ok ->
        if (ok) vm.turn(true) else vm.message = "必要な権限が不足しています。端末の設定で位置情報を「常に許可」、および「身体活動」を許可するとオンにできます"
    }
    // 画面に戻るたびに、許可の状態を読み直す（端末の設定から戻ったとき）
    var tick by remember { mutableStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    val allowed = remember(tick, log.on) { container.location.allowed() }
    val trouble = remember(tick, log.on) { if (log.on) container.location.trouble() else null }
    var showing by remember { mutableStateOf(false) }
    // 許可が戻っていたら、知らせの登録をやり直す
    LaunchedEffect(allowed) { if (allowed) vm.recorder.resume() }
    var replacing by remember { mutableStateOf(false) }
    val home = log.home

    SectionTitle("滞在場所", instant = home != null)
    GroupCard {
        if (home == null) {
            CardPart {
                Muted("10分以上滞在した場所を日記タブに自動で表示します。自宅の住所を外部に出さないよう、先に自宅を登録してください（座標は端末外に送信せず、「自宅」という名前のみ送信します）。")
                Button(onClick = askHere, enabled = !vm.busy) { Text("現在地を自宅として登録") }
            }
        } else {
            if (log.on && !allowed) NoticeBand(
                Notice("位置情報の「常に許可」または「身体活動」が許可されていないため記録できません", ok = false),
                Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
            )
            trouble?.let {
                NoticeBand(Notice(stayTrouble(it), ok = false), Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp))
            }
            SwitchRow(
                "滞在場所の記録",
                "10分以上滞在した場所を日記タブに表示します。持ち歩く端末のみオンにしてください" +
                    if (allowed) "" else "（権限画面では位置情報を「常に許可」にしてください）",
                checked = log.on && allowed,
                onChange = { want -> if (want) askAlways() else vm.turn(false) },
            )
            if (log.events.isNotEmpty()) {
                InsetDivider()
                PlaceRow("記録の様子", "記録漏れの原因確認用ログです。位置情報は含まれず、端末外にも送信されません", "見る", enabled = true) { showing = true }
            }
            InsetDivider()
            PlaceRow("自宅", "登録済み（名前のみ送信）", "再登録", enabled = !vm.busy) { replacing = true }
            log.places.filterNot { it.home }.forEach { p ->
                InsetDivider()
                PlaceRow(p.name, "名前を付けた場所（名前のみ送信）", "削除", enabled = !vm.busy) { vm.forget(p) }
            }
        }
        val waiting = log.stays.count { !it.sent }
        if (waiting > 0 && problem != null) {
            InsetDivider()
            CardPart { Text("未送信の記録 $waiting 件: $problem", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        }
        vm.message?.let {
            InsetDivider()
            CardPart { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (showing) EventsDialog(log.events) { showing = false }
    if (replacing) AlertDialog(
        onDismissRequest = { replacing = false },
        title = { Text("現在地を自宅として登録") },
        text = { Text("現在の登録を上書きします。離れた場所の場合、以前の自宅は「前の自宅」として残ります（住所は表示されません）。") },
        confirmButton = { TextButton(onClick = { replacing = false; askHere() }) { Text("登録する") } },
        dismissButton = { TextButton(onClick = { replacing = false }) { Text("キャンセル") } },
    )
}

internal fun stayTrouble(why: String) = "${why}のため、滞在場所の記録が漏れる可能性があります"

internal fun eventLine(e: StayEvent): String {
    val t = Instant.fromEpochMilliseconds(e.at).toLocalDateTime(JST)
    return "${t.month.number}/${t.day} ${t.time.toString().take(5)} ${e.text}"
}

/** 記録の様子。新しい順に見せ、写すときは古い順 */
@Composable
private fun EventsDialog(events: List<StayEvent>, onClose: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("記録の様子") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(events.asReversed()) { Text(eventLine(it), style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = { scope.launch { clipboard.setClipEntry(textClip(events.joinToString("\n", transform = ::eventLine))) } }) { Text("コピー") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("閉じる") } },
    )
}

@Composable
private fun PlaceRow(name: String, detail: String, action: String, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmall)
            Muted(detail)
        }
        TextButton(onClick = onClick, enabled = enabled) { Text(action) }
    }
}
