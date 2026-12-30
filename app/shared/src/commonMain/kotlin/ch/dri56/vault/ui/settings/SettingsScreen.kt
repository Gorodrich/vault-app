package ch.dri56.vault.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.rememberCoroutineScope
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
import ch.dri56.vault.data.api.CalendarEntry
import ch.dri56.vault.data.api.OwnState
import ch.dri56.vault.data.calendar.VaultCalendar
import ch.dri56.vault.data.notify.BlockReminder
import ch.dri56.vault.data.notify.ExpiryReminder
import ch.dri56.vault.data.notify.PushRegistrar
import ch.dri56.vault.data.notify.parseHm
import ch.dri56.vault.data.settings.DEFAULT_NIGHT_TIME
import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.platform.ScrollBar
import ch.dri56.vault.platform.isDesktop
import ch.dri56.vault.ui.parts.BackTopBar
import ch.dri56.vault.ui.parts.GroupCard
import ch.dri56.vault.ui.parts.LocalEnterSends
import ch.dri56.vault.ui.parts.LocalRefresh
import ch.dri56.vault.ui.parts.StatusPill
import ch.dri56.vault.ui.projects.FoldRow
import ch.dri56.vault.ui.projects.InsetDivider
import ch.dri56.vault.ui.theme.AppIcons
import ch.dri56.vault.ui.update.UpdateSettings
import kotlin.time.Clock
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime

/** サーバーにつながっているか（設定を開いたとき・戻ったときに GET /v1/status で確かめる） */
internal enum class Link { Checking, Connected, Failed, NotSet }

/** 知らせの1行。[ok] なら緑、違えば赤の帯で出す */
internal data class Notice(val text: String, val ok: Boolean)

/** 通信の失敗の文は「接続できません（…）」で始まるので、重ねて書かない */
internal fun notConnected(message: String): String = if (message.startsWith("接続できません")) message else "接続できません: $message"

/** 設定の「接続・期限」（要件 2「設定」・4.43） */
class ConnectionViewModel(
    private val settings: SettingsRepository,
    private val api: VaultApi,
    private val expiry: ExpiryReminder,
    private val push: PushRegistrar,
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
        !baseUrl.trim().startsWith("https://") -> "URL は https:// から入力してください"
        clientId.isBlank() -> "Client ID を入力してください"
        clientSecret.text.isBlank() && !hasSecret -> "Client Secret を入力してください"
        tokenIssuedOn.isNotBlank() && runCatching { LocalDate.parse(tokenIssuedOn.trim()) }.isFailure ->
            "発行日は YYYY-MM-DD 形式で入力してください"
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

    private suspend fun show(r: ApiResult<ApiStatus>) {
        linkError = null
        when (r) {
            is ApiResult.Ok -> { link = Link.Connected; signIn = r.value.claudeSignIn }
            is ApiResult.Failure -> { link = Link.Failed; linkError = r.message }
            is ApiResult.Conflict -> { link = Link.Failed; linkError = r.message }   // GET では起きない
            ApiResult.NotConfigured -> link = Link.NotSet
        }
        // 発行日を変えたときも、ここで通知の予約が合う
        expiry.sync(signIn)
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
                            append("保存して接続しました（API ${s.version}・今日 ${s.today}")
                            append(if (s.readOnly) "・読み取り専用" else "・書き込み可")
                            append(if (s.vaultReachable) "）" else "・Vault が見つかりません）")
                            if (!sameDay) append("\nアプリの今日（$day）と一致しません。端末の時刻を確認してください")
                        },
                        ok = sameDay && s.vaultReachable,
                    )
                }
                is ApiResult.Failure -> Notice("保存しました。${notConnected(r.message)}", ok = false)
                is ApiResult.Conflict -> Notice("保存しました。${notConnected(r.message)}", ok = false)   // GET では起きない
                ApiResult.NotConfigured -> Notice("保存できませんでした", ok = false)
            }
            busy = false
            // つなぐ先が変わったかもしれないので、通知の宛先も登録し直す
            if (r is ApiResult.Ok) push.sync()
        }
    }
}

/** 設定の「Google カレンダー」（要件 2「設定」・4.48）: 予定を出すカレンダーを選ぶ・専用カレンダーを用意する。どちらも全部の端末で共通 */
class CalendarSettingsViewModel(private val calendar: VaultCalendar) : ViewModel() {
    /** API が Google につながっているか。null はまだ読めていない */
    var connected by mutableStateOf<Boolean?>(null)
        private set
    var calendars by mutableStateOf<List<CalendarEntry>>(emptyList())
        private set
    var chosen by mutableStateOf<Set<String>>(emptySet())
        private set
    var own by mutableStateOf<OwnState?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    /** カレンダーの一覧を開いているか（名前が画面に映り込まず、下の設定にすぐ届くように、はじめは閉じておく） */
    var open by mutableStateOf(false)

    /** API に通っている選択（送れなかったら、ここに戻す） */
    private var saved: Set<String> = emptySet()
    private val saving = Mutex()

    init {
        load()
    }

    fun load() {
        if (busy) return
        busy = true
        message = "読み込み中…"
        viewModelScope.launch {
            message = saving.withLock { fetch() }
            busy = false
        }
    }

    /** 読み直す。出す文（なければ null）を返す */
    private suspend fun fetch(): String? = when (val r = calendar.settings()) {
        is ApiResult.Ok -> {
            connected = r.value.state == "ok"
            calendars = r.value.calendars
            saved = r.value.calendars.filter { it.selected }.map { it.id }.toSet()
            chosen = saved
            own = r.value.own
            when (r.value.state) {
                "ok" -> null
                "not_connected" -> "常時稼働機が Google と未連携です。連携するとどの端末でも予定が表示されます（手順は server/README.md）"
                "needs_auth" -> "Google の連携許可が切れています。常時稼働機で再連携してください（手順は server/README.md）"
                else -> "取得できませんでした: ${r.value.message}"
            }
        }
        is ApiResult.Failure -> "取得できませんでした: ${r.message}"
        is ApiResult.Conflict -> "取得できませんでした: ${r.message}"
        ApiResult.NotConfigured -> "上の「接続」を設定して保存すると利用できます"
    }

    fun toggle(id: String) {
        chosen = if (id in chosen) chosen - id else chosen + id
        viewModelScope.launch {
            // 続けて押したときに順番が入れ替わらないよう1つずつ、そのときの選択を送る
            saving.withLock {
                val ids = chosen
                if (ids == saved) return@withLock
                val r = calendar.select(ids)
                if (r is ApiResult.Ok) {
                    saved = ids
                    message = null
                } else {
                    chosen = saved
                    message = "選択を保存できませんでした: ${failText(r)}"
                }
            }
        }
    }

    fun ensureOwn() {
        if (busy) return
        busy = true
        message = "作成中…"
        viewModelScope.launch {
            val r = calendar.ensureOwn()
            message = if (r is ApiResult.Ok) {
                saving.withLock { fetch() }
                    ?: if (r.value.created) "作成しました。今日タブの「今日やる」各行の左ハンドルをドラッグすると、タイムラインに配置できます" else null
            } else {
                "作成できませんでした: ${failText(r)}"
            }
            busy = false
        }
    }

    private fun failText(r: ApiResult<*>): String = when (r) {
        is ApiResult.Failure -> r.message
        is ApiResult.Conflict -> r.message
        else -> "接続が未設定です"
    }
}

@Composable
private fun CalendarSettings(container: AppContainer) {
    val vm = viewModel { CalendarSettingsViewModel(container.calendar) }
    SectionTitle("Google カレンダー", instant = vm.connected == true)
    GroupCard {
        val connected = vm.connected == true
        if (connected) FoldRow("表示するカレンダー（${vm.chosen.size}件）", vm.open) { vm.open = !vm.open }
        if (connected && vm.open) {
            CardPart { Muted("予定を表示するカレンダーです。どの端末でも同じ選択が反映されます。") }
            vm.calendars.forEach { c ->
                val checked = c.id in vm.chosen
                Row(
                    Modifier.fillMaxWidth()
                        .toggleable(value = checked, role = Role.Checkbox, enabled = !vm.busy, onValueChange = { vm.toggle(c.id) })
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = checked, onCheckedChange = null)
                    Text(c.name + if (c.primary) "（メイン）" else "", style = MaterialTheme.typography.bodyLarge)
                }
                InsetDivider()
            }
            vm.own?.takeIf { it.state == "ok" }?.let { CardPart { Muted("作業ブロックは専用カレンダー「${it.name}」にのみ書き込まれます。") } }
        }
        // 専用カレンダー（要件 4.26）: タイムラインのブロックはここにだけ書く。用意が要るときは、一覧を閉じていても出す
        if (connected) {
            vm.own?.takeIf { it.state != "ok" }?.let { own ->
                InsetDivider()
                CardPart {
                    when (own.state) {
                        "no_calendar" -> {
                            Muted("タイムラインにタスクを配置するための専用カレンダー「${own.name}」がありません。")
                            Button(onClick = vm::ensureOwn, enabled = !vm.busy) { Text("専用カレンダーを作成") }
                        }
                        else -> Text(own.message ?: "専用カレンダーを確認できませんでした", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        vm.message?.let { CardPart { Text(it, style = MaterialTheme.typography.bodySmall) } }
        if (!connected || vm.open) Row(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp)) {
            TextButton(onClick = vm::load, enabled = !vm.busy) { Text("再読み込み") }
        }
    }
}

/** 設定の「通知」（要件 2「設定」・4.28）: 作業ブロックの開始の通知のオン・オフ */
class NotifySettingsViewModel(
    private val settings: SettingsRepository,
    private val reminder: BlockReminder,
    private val expiry: ExpiryReminder,
    private val push: PushRegistrar,
) : ViewModel() {
    var blockOn by mutableStateOf<Boolean?>(null)
        private set
    /** 夜の締めの声かけ: オンか・時刻（HH:MM） */
    var nightOn by mutableStateOf(false)
        private set
    var nightTime by mutableStateOf(DEFAULT_NIGHT_TIME)
        private set
    /** 相談の返事（要件 4.51） */
    var chatOn by mutableStateOf(false)
        private set
    /** 期限が近いこと（要件 4.50） */
    var expiryOn by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)

    init {
        viewModelScope.launch {
            expiryOn = settings.expiryNotify.first()
            chatOn = settings.chatNotify.first()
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
            message = if (on) "毎日 $time に夜の締めを通知します（完了済みの日は通知しません）" else null
        }
    }

    fun setChat(on: Boolean) {
        chatOn = on
        viewModelScope.launch {
            settings.setChatNotify(on)
            message = push.sync()
        }
    }

    fun setExpiry(on: Boolean) {
        expiryOn = on
        viewModelScope.launch {
            settings.setExpiryNotify(on)
            expiry.sync()
            message = null
        }
    }

    /** 通知の許可が取れた後で呼ぶ。登録すると API がすぐ知らせてきて予約が入る（要件 4.56）。登録できなければ、今日タブを開いたときに入る */
    fun setBlock(on: Boolean) {
        blockOn = on
        viewModelScope.launch {
            settings.setBlockNotify(on)
            if (!on) reminder.clear()
            val problem = push.sync()
            message = when {
                !on -> null
                problem == null -> "オンにしました"
                else -> "オンにしました。今日タブを開くと、以降の作業ブロック開始時に通知が予約されます（アプリを閉じている間の変更は反映されません: $problem）"
            }
        }
    }
}

@Composable
private fun NotifySettings(container: AppContainer) {
    val vm = viewModel { NotifySettingsViewModel(container.settings, container.reminder, container.expiry, container.push) }
    val alarms = container.blockAlarms
    // どちらのスイッチから頼んだか（許可が取れたら、そちらをオンにする）
    var asking by remember { mutableStateOf("block") }
    val ask = alarms.rememberNotificationPermission { ok ->
        if (!ok) vm.message = "通知が許可されませんでした。端末の設定から「通知」を許可するとオンにできます"
        else when (asking) {
            "night" -> vm.setNight(true)
            "expiry" -> vm.setExpiry(true)
            "chat" -> vm.setChat(true)
            else -> vm.setBlock(true)
        }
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
        if (isDesktop) {
            CardPart { Muted("アプリを起動している間（最小化中も含みます）に通知します。終了すると届きません。") }
            InsetDivider()
        }
        if (wanted && !allowed) NoticeBand(
            Notice("通知が許可されていません（端末の設定で許可してください）", ok = false),
            Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp),
        )
        SwitchRow(
            "作業ブロックの開始",
            "タイムラインに配置したブロックの開始時刻に通知します",
            checked = on && allowed,
            onChange = { want -> if (want) { asking = "block"; ask() } else vm.setBlock(false) },
        )
        InsetDivider()
        // 夜の締めの声かけ（要件 2・4.29）
        SwitchRow(
            "夜の締めの通知",
            "完了済みの日は通知しません",
            checked = vm.nightOn && allowed,
            onChange = { want -> if (want) { asking = "night"; ask() } else vm.setNight(false) },
        ) {
            Surface(
                onClick = { pickTime = true },
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.semantics { contentDescription = "通知時刻 ${vm.nightTime}。タップで変更できます" },
            ) {
                Text(vm.nightTime, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
            }
        }
        InsetDivider()
        // 相談の返事（要件 4.51）。これも既定がオン
        SwitchRow(
            "相談の返信",
            "回答が完了・中断したときに通知します",
            checked = vm.chatOn && allowed,
            onChange = { want -> if (want) { asking = "chat"; ask() } else vm.setChat(false) },
        )
        InsetDivider()
        // 期限が近いこと（要件 2・4.50）。既定がオンなので、許可がなくても上の赤い帯は出さない
        SwitchRow(
            "期限が近いとき",
            "Claude ログインの10日前・3日前、接続トークンの1か月前の朝9時に通知します",
            checked = vm.expiryOn && allowed,
            onChange = { want -> if (want) { asking = "expiry"; ask() } else vm.setExpiry(false) },
        )
        if (wanted && allowed && !exact) {
            InsetDivider()
            CardPart {
                Text("正確な時刻の通知が許可されていないため、最大10分ほど遅れることがあります", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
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
        title = { Text("夜の締めの通知時刻") },
        text = { TimeInput(state = state) },
        confirmButton = {
            TextButton(onClick = { onOk("${state.hour.toString().padStart(2, '0')}:${state.minute.toString().padStart(2, '0')}") }) { Text("設定") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("キャンセル") } },
    )
}

/** 部分の見出し。[instant] は「保存して試す」が要る接続と区別するための添え書き */
@Composable
internal fun SectionTitle(text: String, instant: Boolean = false, top: Dp = 20.dp) {
    Text(
        text + if (instant) "（即時反映）" else "",
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp, top = top, bottom = 8.dp).semantics { heading() },
    )
}

/** カードの中の一区切り */
@Composable
internal fun CardPart(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable
internal fun Muted(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun NoticeBand(n: Notice, modifier: Modifier = Modifier) {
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
internal fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit, extra: @Composable () -> Unit = {}) {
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
                TextButton(onClick = vm::check) { Text("再確認") }
            }
            Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ExpiryTile(
                    "Claude ログイン",
                    signInExpiry(vm.signIn, today),
                    none = when (vm.link) {
                        Link.Checking -> "確認中"
                        Link.Connected -> "取得できません"
                        else -> "接続後に表示"
                    },
                    Modifier.weight(1f).fillMaxHeight(),
                )
                ExpiryTile("接続トークン", tokenExpiry(vm.savedIssuedOn, today), none = "発行日を入力すると表示", Modifier.weight(1f).fillMaxHeight())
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
        Muted("Bitwarden からコピーして貼り付けてください（端末内で暗号化して保存されます）。下のボタンを押すと反映されます。")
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
            placeholder = { Text(if (vm.hasSecret) "変更時のみ入力" else "貼り付け") },
            trailingIcon = if (saved) {
                { StatusPill("保存済み", Modifier.padding(end = 12.dp), container = MaterialTheme.colorScheme.tertiaryContainer, content = MaterialTheme.colorScheme.onTertiaryContainer) }
            } else null,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = vm.tokenIssuedOn,
            onValueChange = { vm.tokenIssuedOn = it },
            label = { Text("トークンの発行日（YYYY-MM-DD）") },
            supportingText = { Text("有効期限は発行日から1年間として計算します") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = vm::saveAndTest, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) {
            Text(if (vm.busy) "接続確認中…" else "保存して接続確認")
        }
        vm.notice?.let { NoticeBand(it) }
    }
}

private fun shortcuts(enterSends: Boolean) = listOf(
    "Ctrl+1 〜 4" to "タブの切り替え",
    "Ctrl+," to "設定",
    "F5 / Ctrl+R" to "再読み込み",
    "Esc" to "戻る",
    (if (enterSends) "Enter" else "Ctrl+Enter") to "一言・相談の送信",
    (if (enterSends) "Ctrl+Enter / Shift+Enter" else "Enter") to "一言・相談の改行",
    "右クリック" to "済みにする・一言の編集",
    "ドロップ / Ctrl+V" to "相談にファイルや画像を添付",
)

/** 一言・相談を送るキーを選ぶ（PC だけ。要件 4.63） */
@Composable
private fun SendKeySettings(settings: SettingsRepository) {
    val scope = rememberCoroutineScope()
    val enterSends = LocalEnterSends.current
    SectionTitle("一言・相談の送信キー", instant = true)
    GroupCard(Modifier.selectableGroup()) {
        listOf(
            Triple(false, "Ctrl+Enter", "Enter で改行します"),
            Triple(true, "Enter", "Ctrl+Enter・Shift+Enter で改行します"),
        ).forEachIndexed { i, (value, key, detail) ->
            if (i > 0) InsetDivider()
            Row(
                Modifier.fillMaxWidth()
                    .selectable(selected = enterSends == value, role = Role.RadioButton, onClick = { scope.launch { settings.setEnterSends(value) } })
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = enterSends == value, onClick = null)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(key, style = MaterialTheme.typography.titleSmall)
                    Muted(detail)
                }
            }
        }
    }
}

/** PC の操作の一覧（要件 4.58） */
@Composable
private fun ShortcutList() {
    SectionTitle("キーボードとマウス")
    GroupCard {
        CardPart {
            shortcuts(LocalEnterSends.current).forEach { (key, what) ->
                Row {
                    Text(key, style = MaterialTheme.typography.titleSmall, modifier = Modifier.width(200.dp))
                    Text(what, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/** 設定（要件 2「設定」・4.43）: 接続・期限、Google カレンダー、通知、アプリの更新などのカード */
@Composable
fun ConnectionSettingsScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { ConnectionViewModel(container.settings, container.api, container.expiry, container.push) }
    LifecycleResumeEffect(LocalRefresh.current) {
        vm.check()
        onPauseOrDispose { }
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        BackTopBar("設定", onBack)
        if (!vm.loaded) return@Column
        val scroll = rememberScrollState()
        Box {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
                ConnectionCard(vm)
                CalendarSettings(container)
                NotifySettings(container)
                if (container.location.supported) StaySettings(container)
                UpdateSettings(container.updater)
                if (isDesktop) {
                    SendKeySettings(container.settings)
                    ShortcutList()
                }
            }
            ScrollBar(scroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
}
