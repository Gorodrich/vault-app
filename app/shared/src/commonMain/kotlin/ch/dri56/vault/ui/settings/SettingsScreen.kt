package ch.dri56.vault.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldLabelPosition
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import ch.dri56.vault.AppContainer
import ch.dri56.vault.data.JST
import ch.dri56.vault.data.activityDay
import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.ApiStatus
import ch.dri56.vault.data.api.ClaudeSignIn
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.calendar.CalResult
import ch.dri56.vault.data.calendar.CalendarEntry
import ch.dri56.vault.data.calendar.GoogleCalendar
import ch.dri56.vault.data.calendar.OWN_CALENDAR_NAME
import ch.dri56.vault.data.calendar.defaultIds
import ch.dri56.vault.data.notify.BlockReminder
import ch.dri56.vault.data.notify.parseHm
import ch.dri56.vault.data.settings.DEFAULT_NIGHT_TIME
import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.platform.CALENDAR_OWN_SCOPES
import ch.dri56.vault.platform.CalendarTokenResult
import ch.dri56.vault.ui.parts.BackTopBar
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.StatusPill
import ch.dri56.vault.ui.projects.FoldRow
import ch.dri56.vault.ui.projects.InsetDivider
import ch.dri56.vault.ui.theme.AppIcons
import kotlin.time.Clock
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime

/** サーバーにつながっているか（設定を開いたとき・戻ったときに GET /v1/status で確かめる） */
internal enum class Link { Checking, Connected, Failed, NotSet }

/** 知らせの1行。[ok] なら緑、違えば赤の帯で出す */
internal data class Notice(val text: String, val ok: Boolean)

/** 通信の失敗の文は「つながらない（…）」で始まるので、重ねて書かない */
internal fun notConnected(message: String): String = if (message.startsWith("つながらない")) message else "つながらない: $message"

/** 設定の「接続・期限」（要件 2「設定」・4.43） */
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
    /** 保存してある URL と発行日（書きかけの欄ではなく、今つながっている先と期限を出すため） */
    var savedUrl by mutableStateOf("")
        private set
    var savedIssuedOn by mutableStateOf("")
        private set
    var loaded by mutableStateOf(false)
        private set
    /** 入力欄を開いているか。まだ設定していなければ、はじめから開く */
    var editing by mutableStateOf(false)
    internal var link by mutableStateOf(Link.Checking)
        private set
    /** つながらないわけ */
    var linkError by mutableStateOf<String?>(null)
        private set
    var signIn by mutableStateOf<ClaudeSignIn?>(null)
        private set
    /** 「保存して試す」の結果 */
    internal var notice by mutableStateOf<Notice?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    private var checking: Job? = null

    init {
        viewModelScope.launch {
            val f = settings.loadForm()
            baseUrl = f.baseUrl
            clientId = f.clientId
            tokenIssuedOn = f.tokenIssuedOn
            hasSecret = f.hasSecret
            savedUrl = f.baseUrl
            savedIssuedOn = f.tokenIssuedOn
            editing = !f.hasSecret || f.clientId.isBlank()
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

    /** つながっているかを確かめる（保存して試している間は何もしない） */
    fun check() {
        if (busy) return
        checking?.cancel()
        checking = viewModelScope.launch {
            if (link != Link.Connected) link = Link.Checking
            show(api.status())
        }
    }

    private fun show(r: ApiResult<ApiStatus>) {
        linkError = null
        when (r) {
            is ApiResult.Ok -> { link = Link.Connected; signIn = r.value.claudeSignIn }
            is ApiResult.Failure -> { link = Link.Failed; linkError = r.message }
            is ApiResult.Conflict -> { link = Link.Failed; linkError = r.message }   // GET では起きない
            ApiResult.NotConfigured -> link = Link.NotSet
        }
    }

    /** 保存してから /v1/status で試す */
    fun saveAndTest() {
        if (busy) return
        problem()?.let { notice = Notice(it, ok = false); return }
        checking?.cancel()
        busy = true
        viewModelScope.launch {
            val secret = clientSecret.text.toString()
            settings.saveConnection(baseUrl, clientId, secret, tokenIssuedOn)
            if (secret.isNotBlank()) hasSecret = true
            clientSecret.clearText()
            savedUrl = baseUrl
            savedIssuedOn = tokenIssuedOn
            notice = null
            // つなぐ先が変わったかもしれないので、前の値は出さない
            signIn = null
            link = Link.Checking
            val r = api.status()
            show(r)
            notice = when (r) {
                is ApiResult.Ok -> {
                    val s = r.value
                    // API の今日は、寝るまで（朝の処理が済むまで）4時の決め方より1日前になる
                    val day = activityDay()
                    val sameDay = s.today == day.toString() || s.today == day.minus(DatePeriod(days = 1)).toString()
                    Notice(
                        buildString {
                            append("保存した。つながった（API ${s.version}、今日 ${s.today}")
                            append(if (s.readOnly) "、書き込みは止めてある" else "、書き込みできる")
                            append(if (s.vaultReachable) "）" else "、Vault が見えない）")
                            if (!sameDay) append("\nアプリの今日（$day）と食い違う。端末の時計を確かめる")
                        },
                        ok = sameDay && s.vaultReachable,
                    )
                }
                is ApiResult.Failure -> Notice("保存した。${notConnected(r.message)}", ok = false)
                is ApiResult.Conflict -> Notice("保存した。${notConnected(r.message)}", ok = false)   // GET では起きない
                ApiResult.NotConfigured -> Notice("保存できていない", ok = false)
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
    if (!vm.loaded) return
    SectionTitle("Google カレンダー", instant = vm.on)
    GroupCard {
        if (!vm.on || vm.needsConsent) CardPart {
            Muted("予定を読むだけ（今日の要約の予定の数・日記の列）。カレンダーの一覧と予定を読む許可を頼む。")
            Button(onClick = consent) { Text(if (vm.on) "つなぎ直す" else "Google カレンダーにつなぐ") }
        }
        if (vm.on) vm.calendars.forEach { c ->
            val checked = c.id in vm.chosen
            Row(
                Modifier.fillMaxWidth()
                    .toggleable(value = checked, role = Role.Checkbox, onValueChange = { vm.toggle(c.id) })
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = checked, onCheckedChange = null)
                Text(c.name + if (c.primary) "（メイン）" else "", style = MaterialTheme.typography.bodyLarge)
            }
            InsetDivider()
        }
        // 専用カレンダー（3b。要件 4.26）: タイムラインのブロックはここにだけ書く
        if (vm.on && !vm.needsConsent && (vm.ownReady != null || vm.ownMessage != null)) CardPart {
            when (vm.ownReady) {
                true -> Muted("作業ブロックは専用カレンダー「$OWN_CALENDAR_NAME」にだけ書き込む。")
                false -> Muted("今日のタイムラインにタスクを置くための、このアプリだけが書くカレンダー「$OWN_CALENDAR_NAME」を作る。アプリが作ったカレンダーにだけ書く許可を足して頼む。")
                null -> Unit
            }
            vm.ownMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (vm.ownReady == false || vm.ownMessage?.contains("許可") == true) {
                Button(onClick = ownConsent) { Text("専用カレンダーを作る") }
            }
        }
        vm.message?.let { CardPart { Text(it, style = MaterialTheme.typography.bodySmall) } }
        if (vm.on) Row(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp)) {
            TextButton(onClick = vm::loadList) { Text("一覧を読み直す") }
            TextButton(
                onClick = vm::disconnect,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
            ) { Text("外す") }
        }
    }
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
    val wanted = on || vm.nightOn
    SectionTitle("通知", instant = true)
    GroupCard {
        if (wanted && !allowed) NoticeBand(
            Notice("通知が許可されていない（端末の設定で許可する）", ok = false),
            Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
        )
        SwitchRow(
            "作業ブロックの開始",
            "今日置いたブロックの開始時刻に通知",
            checked = on && allowed,
            onChange = { want -> if (want) { asking = "block"; ask() } else vm.setBlock(false) },
        )
        InsetDivider()
        // 夜の締めの声かけ（要件 2・4.29）
        SwitchRow(
            "夜の締めの声かけ",
            "済んでいる日は通知しない",
            checked = vm.nightOn && allowed,
            onChange = { want -> if (want) { asking = "night"; ask() } else vm.setNight(false) },
        ) {
            Surface(
                onClick = { pickTime = true },
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.semantics { contentDescription = "声かけの時刻 ${vm.nightTime}。押すと変えられる" },
            ) {
                Text(vm.nightTime, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
            }
        }
        if (wanted && allowed && !exact) {
            InsetDivider()
            CardPart {
                Text("時刻どおりに出す許可がないので、最大10分ほど遅れうる", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = alarms::openExactAlarmSettings) { Text("「アラームとリマインダー」を開く") }
            }
        }
        vm.message?.let {
            InsetDivider()
            CardPart { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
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

/** 部分の見出し。[instant] は「保存して試す」が要る接続と区別するための添え書き */
@Composable
private fun SectionTitle(text: String, instant: Boolean = false, top: Dp = 20.dp) {
    Text(
        text + if (instant) "（変更はすぐ反映）" else "",
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = top, bottom = 8.dp).semantics { heading() },
    )
}

/** カードの中の一区切り */
@Composable
private fun CardPart(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
private fun Muted(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun NoticeBand(n: Notice, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Surface(
        color = if (n.ok) c.tertiaryContainer else c.errorContainer,
        contentColor = if (n.ok) c.onTertiaryContainer else c.onErrorContainer,
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(if (n.ok) AppIcons.Check else AppIcons.Warning, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(n.text, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** オン・オフの1行。[extra] はスイッチの左に置くもの（時刻） */
@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit, extra: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Muted(detail)
        }
        extra()
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.semantics { contentDescription = title })
    }
}

@Composable
private fun LinkPill(link: Link) {
    val c = MaterialTheme.colorScheme
    when (link) {
        Link.Checking -> StatusPill("確認中")
        Link.Connected -> StatusPill("接続中", icon = AppIcons.Check, container = c.tertiaryContainer, content = c.onTertiaryContainer)
        Link.Failed -> StatusPill("未接続", container = c.errorContainer, content = c.onErrorContainer)
        Link.NotSet -> StatusPill("未設定", container = c.errorContainer, content = c.onErrorContainer)
    }
}

/** 期限のタイル。[e] が null なら [none] を出す */
@Composable
private fun ExpiryTile(title: String, e: Expiry?, none: String, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val warn = e?.warn == true
    val muted = if (warn) c.onErrorContainer else c.onSurfaceVariant
    Surface(color = if (warn) c.errorContainer else c.surfaceContainer, shape = RoundedCornerShape(12.dp), modifier = modifier) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = muted)
            Text(
                e?.text ?: "—",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = when { warn -> c.onErrorContainer; e == null -> c.onSurfaceVariant; else -> c.onTertiaryContainer },
            )
            Text(e?.detail ?: none, style = MaterialTheme.typography.bodySmall, color = muted)
        }
    }
}

@Composable
private fun ConnectionCard(vm: ConnectionViewModel) {
    val today = Clock.System.now().toLocalDateTime(JST).date
    SectionTitle("接続・期限", top = 8.dp)
    GroupCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("サーバー接続", style = MaterialTheme.typography.titleSmall)
                    Muted(hostOf(vm.savedUrl))
                }
                LinkPill(vm.link)
            }
            // 「保存して試す」の結果を出している間は、同じことを二度書かない
            if (vm.linkError != null && vm.notice == null) {
                NoticeBand(Notice(notConnected(vm.linkError.orEmpty()), ok = false))
                TextButton(onClick = vm::check) { Text("もう一度確かめる") }
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExpiryTile(
                    "Claude ログイン",
                    signInExpiry(vm.signIn, today),
                    none = when (vm.link) {
                        Link.Checking -> "確認中"
                        Link.Connected -> "サーバーで読めない"
                        else -> "つながると出る"
                    },
                    Modifier.weight(1f).fillMaxHeight(),
                )
                ExpiryTile("接続トークン", tokenExpiry(vm.savedIssuedOn, today), none = "発行日を入れると出る", Modifier.weight(1f).fillMaxHeight())
            }
        }
        InsetDivider()
        FoldRow("接続設定を編集", vm.editing) { vm.editing = !vm.editing }
        if (vm.editing) ConnectionFields(vm)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConnectionFields(vm: ConnectionViewModel) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Muted("Bitwarden からコピーして貼り付ける（端末の中で暗号化して保存）。ここの変更は、下のボタンを押すと反映される。")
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
        // 保存済みの値は出さず、保存済みであることだけを札で出す
        val saved = vm.hasSecret && vm.clientSecret.text.isEmpty()
        OutlinedSecureTextField(
            state = vm.clientSecret,
            labelPosition = TextFieldLabelPosition.Attached(alwaysMinimize = true),
            label = { Text("CF-Access-Client-Secret") },
            placeholder = { Text(if (vm.hasSecret) "変えるときだけ" else "貼り付ける") },
            trailingIcon = if (saved) {
                { StatusPill("保存済み", Modifier.padding(end = 12.dp), container = MaterialTheme.colorScheme.tertiaryContainer, content = MaterialTheme.colorScheme.onTertiaryContainer) }
            } else null,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = vm.tokenIssuedOn,
            onValueChange = { vm.tokenIssuedOn = it },
            label = { Text("トークンの発行日（YYYY-MM-DD）") },
            supportingText = { Text("期限は発行日から1年として数える") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = vm::saveAndTest, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (vm.busy) "試しています…" else "保存して試す")
        }
        vm.notice?.let { NoticeBand(it) }
    }
}

/** 設定（要件 2「設定」・4.43）: 接続・期限、Google カレンダー、通知の3枚のカード */
@Composable
fun ConnectionSettingsScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { ConnectionViewModel(container.settings, container.api) }
    LifecycleResumeEffect(Unit) {
        vm.check()
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        BackTopBar("設定", onBack)
        if (!vm.loaded) return@Column
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            ConnectionCard(vm)
            CalendarSettings(container)
            NotifySettings(container)
        }
    }
}
