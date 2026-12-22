package ch.dri56.vault.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.activityDay
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.calendar.CalResult
import ch.dri56.vault.data.calendar.CalendarEntry
import ch.dri56.vault.data.calendar.GoogleCalendar
import ch.dri56.vault.data.calendar.defaultIds
import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.platform.CalendarTokenResult
import ch.dri56.vault.data.notify.BlockReminder
import ch.dri56.vault.data.notify.parseHm
import ch.dri56.vault.data.settings.DEFAULT_NIGHT_TIME
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.material3.Switch
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LifecycleResumeEffect
import ch.dri56.vault.platform.CALENDAR_OWN_SCOPES
import ch.dri56.vault.data.calendar.OWN_CALENDAR_NAME
import androidx.compose.foundation.clickable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.Alignment
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus

/** 設定の「接続」（要件 2「設定」）。期限・通知は後の版で足す */
class ConnectionViewModel(
    private val settings: SettingsRepository,
    private val api: VaultApi,
) : ViewModel() {
    var baseUrl by mutableStateOf("")
    var clientId by mutableStateOf("")
    /** 空のまま保存すると、保存済みのシークレットを変えない */
    val clientSecret = TextFieldState()
    var tokenIssuedOn by mutableStateOf("")
    var hasSecret by mutableStateOf(false)
        private set
    var loaded by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            val f = settings.loadForm()
            baseUrl = f.baseUrl
            clientId = f.clientId
            tokenIssuedOn = f.tokenIssuedOn
            hasSecret = f.hasSecret
            loaded = true
        }
    }

    private fun problem(): String? = when {
        !baseUrl.trim().startsWith("https://") -> "URL は https:// で始める"
        clientId.isBlank() -> "Client ID を入れる"
        clientSecret.text.isBlank() && !hasSecret -> "Client Secret を入れる"
        tokenIssuedOn.isNotBlank() && runCatching { LocalDate.parse(tokenIssuedOn.trim()) }.isFailure ->
            "発行日は YYYY-MM-DD で書く"
        else -> null
    }

    /** 保存してから /v1/status で試す */
    fun saveAndTest() {
        problem()?.let { message = it; return }
        viewModelScope.launch {
            busy = true
            val secret = clientSecret.text.toString()
            settings.saveConnection(baseUrl, clientId, secret, tokenIssuedOn)
            if (secret.isNotBlank()) hasSecret = true
            clientSecret.clearText()
            message = "保存した。試しています…"
            message = when (val r = api.status()) {
                is ApiResult.Ok -> {
                    val s = r.value
                    // API の今日は、寝るまで（朝の処理が済むまで）4時の決め方より1日前になる
                    val day = activityDay()
                    val ok = s.today == day.toString() || s.today == day.minus(DatePeriod(days = 1)).toString()
                    buildString {
                        append("保存した。つながった（API ${s.version}、今日 ${s.today}")
                        append(if (s.readOnly) "、書き込みは止めてある" else "、書き込みできる")
                        append(if (s.vaultReachable) "）" else "、Vault が見えない）")
                        if (!ok) append("\n⚠ アプリの今日（$day）と食い違う。端末の時計を確かめる")
                    }
                }
                is ApiResult.Failure -> "保存した。つながらない: ${r.message}"
                is ApiResult.Conflict -> "保存した。つながらない: ${r.message}"   // GET では起きない
                ApiResult.NotConfigured -> "保存できていない"
            }
            busy = false
        }
    }
}

/** 設定の「Google カレンダー」（要件 2「設定」・4.24）: つなぐ・タイムラインに出すカレンダーを選ぶ・外す */
class CalendarSettingsViewModel(
    private val settings: SettingsRepository,
    private val calendar: GoogleCalendar,
) : ViewModel() {
    var on by mutableStateOf(false)
        private set
    var loaded by mutableStateOf(false)
        private set
    var calendars by mutableStateOf<List<CalendarEntry>>(emptyList())
        private set
    /** 選んでいるカレンダー（まだ選んでいなければ、メインと Google カレンダーで表示中のもの） */
    var chosen by mutableStateOf<Set<String>>(emptySet())
        private set
    var message by mutableStateOf<String?>(null)
        private set
    /** 同意をし直す必要がある（取り消された・スコープが足りない） */
    var needsConsent by mutableStateOf(false)
        private set
    /** 専用カレンダー（3b）: 作ってあるか。null はまだ確かめていない */
    var ownReady by mutableStateOf<Boolean?>(null)
        private set
    var ownMessage by mutableStateOf<String?>(null)
        private set

    init {
        viewModelScope.launch {
            on = settings.calendar.first().on
            loaded = true
            if (on) {
                loadList()
                checkOwn()
            }
        }
    }

    fun onConsent(r: CalendarTokenResult) {
        when (r) {
            is CalendarTokenResult.Ok -> viewModelScope.launch {
                settings.setCalendarOn(true)
                on = true
                needsConsent = false
                message = null
                loadList()
                checkOwn()
            }
            CalendarTokenResult.NeedsConsent -> message = "同意が取れなかった"
            is CalendarTokenResult.Failed -> message = r.message
        }
    }

    fun loadList() {
        viewModelScope.launch {
            message = "カレンダーの一覧を読んでいます…"
            when (val r = calendar.calendars(refresh = true)) {
                is CalResult.Ok -> {
                    calendars = r.value
                    chosen = settings.calendar.first().ids ?: defaultIds(r.value)
                    message = null
                }
                CalResult.NeedsConsent -> { needsConsent = true; message = "Google の許可が外れている。つなぎ直す" }
                is CalResult.Failed -> message = "読めない: ${r.message}"
                CalResult.NotConnected -> message = null
            }
        }
    }

    /** 覚えている専用カレンダーが Google 側にまだあるか（消されていたら覚えを消す） */
    fun checkOwn() {
        viewModelScope.launch {
            if (settings.calendar.first().ownId == null) { ownReady = false; return@launch }
            when (val r = calendar.checkOwnCalendar()) {
                is CalResult.Ok -> { ownReady = true; ownMessage = null }
                CalResult.NotConnected -> { ownReady = false; ownMessage = "専用カレンダーが見つからない（Google 側で消した？）。作り直せる" }
                CalResult.NeedsConsent -> { ownReady = true; ownMessage = "専用カレンダーに書く許可が外れている。もう一度「作る」を押すと頼み直す" }
                is CalResult.Failed -> { ownReady = true; ownMessage = "確かめられない: ${r.message}" }
            }
        }
    }

    /** 「専用カレンダーを作る」の同意の後。作ってあれば（許可を頼み直しただけなら）作らない */
    fun onOwnConsent(r: CalendarTokenResult) {
        when (r) {
            is CalendarTokenResult.Ok -> viewModelScope.launch {
                if (settings.calendar.first().ownId != null && calendar.checkOwnCalendar() is CalResult.Ok) {
                    ownReady = true
                    ownMessage = null
                    return@launch
                }
                ownMessage = "作っています…"
                when (val c = calendar.createOwnCalendar()) {
                    is CalResult.Ok -> { ownReady = true; ownMessage = "作った。今日タブの「今日やる」の行の左の印を引っ張ると、タイムラインに置ける"; loadList() }
                    CalResult.NeedsConsent -> ownMessage = "許可が足りない"
                    is CalResult.Failed -> ownMessage = "作れなかった: ${c.message}"
                    CalResult.NotConnected -> ownMessage = null
                }
            }
            CalendarTokenResult.NeedsConsent -> ownMessage = "同意が取れなかった"
            is CalendarTokenResult.Failed -> ownMessage = r.message
        }
    }

    fun toggle(id: String) {
        chosen = if (id in chosen) chosen - id else chosen + id
        val ids = chosen
        viewModelScope.launch { settings.setCalendarIds(ids) }
    }

    fun disconnect() {
        viewModelScope.launch {
            settings.setCalendarOn(false)
            on = false
            calendars = emptyList()
            chosen = emptySet()
            message = "外した（予定を出さない）。Google 側の許可は、Google アカウントの「サードパーティのアプリとサービス」で外せる"
        }
    }
}

@Composable
private fun CalendarSettings(container: AppContainer) {
    val vm = viewModel { CalendarSettingsViewModel(container.settings, container.calendar) }
    val consent = container.calendarAuth.rememberConsent(onResult = vm::onConsent)
    val ownConsent = container.calendarAuth.rememberConsent(CALENDAR_OWN_SCOPES, onResult = vm::onOwnConsent)
    Text("Google カレンダー", style = MaterialTheme.typography.titleMedium)
    if (!vm.loaded) return
    if (!vm.on || vm.needsConsent) {
        Text(
            "予定を読むだけ（今日の要約の予定の数・日記の列）。カレンダーの一覧と予定を読む許可を頼む。",
            style = MaterialTheme.typography.bodySmall,
        )
        Button(onClick = consent) { Text(if (vm.on) "つなぎ直す" else "Google カレンダーにつなぐ") }
    }
    if (vm.on && vm.calendars.isNotEmpty()) {
        Text("出すカレンダー", style = MaterialTheme.typography.labelLarge)
        vm.calendars.forEach { c ->
            Row(
                Modifier.fillMaxWidth().clickable { vm.toggle(c.id) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = c.id in vm.chosen, onCheckedChange = { vm.toggle(c.id) })
                Text(c.name + if (c.primary) "（メイン）" else "", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (vm.on && !vm.needsConsent) {
        // 専用カレンダー（3b。要件 4.26）: タイムラインのブロックはここにだけ書く
        Text("専用カレンダー", style = MaterialTheme.typography.labelLarge)
        when (vm.ownReady) {
            null -> Unit
            true -> Text("「$OWN_CALENDAR_NAME」に今日のタイムラインのブロックを書く（ほかのカレンダーには書かない）", style = MaterialTheme.typography.bodySmall)
            false -> {
                Text(
                    "今日のタイムラインにタスクを置くための、このアプリだけが書くカレンダー「$OWN_CALENDAR_NAME」を作る。アプリが作ったカレンダーにだけ書く許可を足して頼む。",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (vm.ownReady == false || vm.ownMessage?.contains("許可") == true) {
            Button(onClick = ownConsent) { Text("専用カレンダーを作る") }
        }
        vm.ownMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
    if (vm.on) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = vm::loadList) { Text("一覧を読み直す") }
            TextButton(onClick = vm::disconnect) { Text("外す") }
        }
    }
    vm.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}

/** 設定の「通知」（要件 2「設定」・4.28）: 作業ブロックの開始の通知のオン・オフ */
class NotifySettingsViewModel(
    private val settings: SettingsRepository,
    private val reminder: BlockReminder,
) : ViewModel() {
    var blockOn by mutableStateOf<Boolean?>(null)
        private set
    /** 夜の締めの声かけ: オンか・時刻（HH:MM） */
    var nightOn by mutableStateOf(false)
        private set
    var nightTime by mutableStateOf(DEFAULT_NIGHT_TIME)
        private set
    var message by mutableStateOf<String?>(null)

    init {
        viewModelScope.launch {
            val (on, time) = settings.night.first()
            nightOn = on
            nightTime = time
            blockOn = settings.blockNotify.first()
        }
    }

    /** 夜の締めの声かけを変える（オンにするのは通知の許可が取れた後） */
    fun setNight(on: Boolean, time: String = nightTime) {
        nightOn = on
        nightTime = time
        viewModelScope.launch {
            settings.setNight(on, time)
            reminder.syncNight()
            message = if (on) "毎日 $time に夜の締めの声かけを出す（済んだ日は出さない）" else null
        }
    }

    /** 通知の許可が取れた後で呼ぶ。予約は次に今日タブを開いたときに入る */
    fun setBlock(on: Boolean) {
        blockOn = on
        viewModelScope.launch {
            settings.setBlockNotify(on)
            if (!on) reminder.clear()
            message = if (on) "オンにした。今日タブを開くと、これからのブロックの始まりに通知を予約する" else null
        }
    }
}

@Composable
private fun NotifySettings(container: AppContainer) {
    val vm = viewModel { NotifySettingsViewModel(container.settings, container.reminder) }
    val alarms = container.blockAlarms
    // どちらのスイッチから頼んだか（許可が取れたら、そちらをオンにする）
    var asking by remember { mutableStateOf("block") }
    val ask = alarms.rememberNotificationPermission { ok ->
        if (!ok) vm.message = "通知が許可されなかった。端末の設定の「通知」で許可するとオンにできる"
        else if (asking == "night") vm.setNight(true) else vm.setBlock(true)
    }
    var pickTime by remember { mutableStateOf(false) }
    // 画面に戻るたびに、許可の状態を読み直す（端末の設定から戻ったとき）
    var tick by remember { mutableStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    val on = vm.blockOn ?: return
    val allowed = remember(tick) { alarms.notificationsAllowed() }
    val exact = remember(tick) { alarms.canExact() }
    Text("通知", style = MaterialTheme.typography.titleMedium)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("作業ブロックの開始の通知", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = on && allowed, onCheckedChange = { want -> if (want) { asking = "block"; ask() } else vm.setBlock(false) })
    }
    Text("今日のタイムラインに置いたブロックの始まりに通知する（済みのものは出さない）。Google カレンダーで直接変えた分は、次にアプリを開いたときに入る。", style = MaterialTheme.typography.bodySmall)
    // 夜の締めの声かけ（要件 2・4.29）
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("夜の締めの声かけ", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = { pickTime = true }) { Text(vm.nightTime) }
        Switch(checked = vm.nightOn && allowed, onCheckedChange = { want -> if (want) { asking = "night"; ask() } else vm.setNight(false) })
    }
    Text("毎日この時刻に通知し、タップで夜の締めを開く。その日の夜の締めが済んでいれば出さない。", style = MaterialTheme.typography.bodySmall)
    if ((on || vm.nightOn) && !allowed) Text("通知が許可されていない（端末の設定で許可する）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    if ((on || vm.nightOn) && allowed && !exact) {
        Text("時刻どおりに出す許可がないので、最大10分ほど遅れうる", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = alarms::openExactAlarmSettings) { Text("「アラームとリマインダー」を開く") }
    }
    vm.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (pickTime) {
        val (h, m) = parseHm(vm.nightTime) ?: (22 to 30)
        NightTimeDialog(h, m, onOk = { t -> pickTime = false; vm.setNight(vm.nightOn, t) }, onDismiss = { pickTime = false })
    }
}

/** 夜の締めの声かけの時刻を選ぶ（24時間） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NightTimeDialog(hour: Int, minute: Int, onOk: (String) -> Unit, onDismiss: () -> Unit) {
    val state = rememberTimePickerState(initialHour = hour, initialMinute = minute, is24Hour = true)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("夜の締めの声かけの時刻") },
        text = { TimeInput(state = state) },
        confirmButton = {
            TextButton(onClick = { onOk("${state.hour.toString().padStart(2, '0')}:${state.minute.toString().padStart(2, '0')}") }) { Text("決める") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("やめる") } },
    )
}

@Composable
fun ConnectionSettingsScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { ConnectionViewModel(container.settings, container.api) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row {
            TextButton(onClick = onBack) { Text("← 戻る") }
        }
        Text("設定", style = MaterialTheme.typography.titleLarge)
        Text("接続", style = MaterialTheme.typography.titleMedium)
        Text(
            "サービストークンは Bitwarden からコピーして貼り付ける。端末の中で暗号化して保存する。",
            style = MaterialTheme.typography.bodySmall,
        )
        if (!vm.loaded) return@Column
        OutlinedTextField(
            value = vm.baseUrl,
            onValueChange = { vm.baseUrl = it },
            label = { Text("API の URL") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = vm.clientId,
            onValueChange = { vm.clientId = it },
            label = { Text("CF-Access-Client-Id") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedSecureTextField(
            state = vm.clientSecret,
            label = { Text("CF-Access-Client-Secret") },
            placeholder = { if (vm.hasSecret) Text("保存済み（変えるときだけ入れる）") },
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = vm.tokenIssuedOn,
            onValueChange = { vm.tokenIssuedOn = it },
            label = { Text("トークンの発行日（YYYY-MM-DD）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = vm::saveAndTest, enabled = !vm.busy) { Text("保存して試す") }
            OutlinedButton(onClick = onBack) { Text("閉じる") }
        }
        vm.message?.let { Text(it) }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        CalendarSettings(container)
        HorizontalDivider()
        NotifySettings(container)
    }
}
