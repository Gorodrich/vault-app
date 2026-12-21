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

    init {
        viewModelScope.launch {
            on = settings.calendar.first().on
            loaded = true
            if (on) loadList()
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
    if (vm.on) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = vm::loadList) { Text("一覧を読み直す") }
            TextButton(onClick = vm::disconnect) { Text("外す") }
        }
    }
    vm.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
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
    }
}
