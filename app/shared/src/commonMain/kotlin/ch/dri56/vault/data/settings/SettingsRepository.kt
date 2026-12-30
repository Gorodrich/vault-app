package ch.dri56.vault.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Storage
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import ch.dri56.vault.data.api.ClaudeSignIn
import ch.dri56.vault.data.location.StayStore
import ch.dri56.vault.platform.SecretStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal const val SETTINGS_FILE_NAME = "settings.preferences_pb"

/** Android 公式の「Set up DataStore for KMP」の書き方。ファイルの場所だけ androidMain が決める */
internal fun createDataStore(storage: Storage<Preferences>): DataStore<Preferences> =
    DataStoreFactory.create(storage = storage)

/** API への接続（要件 2「設定」の「接続」）。秘密は復号した後の値 */
data class Connection(
    /** 例 https://vault.56dri.ch（末尾の / なし。/v1/… はクライアントが足す） */
    val baseUrl: String,
    val clientId: String,
    val clientSecret: String,
)

/** 設定の画面に出す値。シークレットは出さず、保存済みかだけ持つ */
data class ConnectionForm(
    val baseUrl: String,
    val clientId: String,
    val hasSecret: Boolean,
    /** サービストークンの発行日（YYYY-MM-DD）。期限の通知（1か月前）に使う */
    val tokenIssuedOn: String,
)

const val DEFAULT_BASE_URL = "https://vault.56dri.ch"

/** 夜の締めの声かけの既定の時刻（要件 2 の例） */
const val DEFAULT_NIGHT_TIME = "22:30"

/**
 * 設定（要件 4.3 の data/settings/）。秘密でない値は DataStore にそのまま、
 * サービストークン（ID・シークレット）は SecretStore で暗号化した文字列だけを置く。
 */
class SettingsRepository internal constructor(
    private val store: DataStore<Preferences>,
    private val secrets: SecretStore,
) : StayStore {
    private object Keys {
        val baseUrl = stringPreferencesKey("api_base_url")
        val clientIdEnc = stringPreferencesKey("access_client_id_enc")
        val clientSecretEnc = stringPreferencesKey("access_client_secret_enc")
        val tokenIssuedOn = stringPreferencesKey("access_token_issued_on")
        val calendarOn = booleanPreferencesKey("calendar_on")
        val calendarIds = stringSetPreferencesKey("calendar_ids")
        val calendarOwnId = stringPreferencesKey("calendar_own_id")
        val blockNotify = booleanPreferencesKey("notify_block_start")
        val nightNotify = booleanPreferencesKey("notify_night")
        val nightTime = stringPreferencesKey("notify_night_time")
        val chatNotify = booleanPreferencesKey("notify_chat")
        val pushFid = stringPreferencesKey("push_fid")
        val pushKeyEnc = stringPreferencesKey("push_key_enc")
        val pushRegistered = booleanPreferencesKey("push_registered")
        val expiryNotify = booleanPreferencesKey("notify_expiry")
        val signInText = stringPreferencesKey("claude_sign_in_text")
        val signInUntil = stringPreferencesKey("claude_sign_in_until")
        val staysEnc = stringPreferencesKey("stays_enc")
        val enterSends = booleanPreferencesKey("enter_sends")
        val chatAgent = stringPreferencesKey("chat_agent")
        val updateCheckedAt = longPreferencesKey("update_checked_at")
        val updateFound = stringPreferencesKey("update_found")
        val updateHidden = stringPreferencesKey("update_hidden")
    }

    /** 一言・相談を Enter だけで送るか（PC。要件 4.63）。既定はオフ（Ctrl+Enter で送る） */
    val enterSends: Flow<Boolean> = store.data.map { p -> p[Keys.enterSends] == true }

    suspend fun setEnterSends(on: Boolean) {
        store.edit { p -> p[Keys.enterSends] = on }
    }

    /** 新しい相談で前に選んだモデルの ID（要件 4.62。前の版が覚えた claude・gemini のこともある）。まだ選んでいなければ null */
    suspend fun chatModel(): String? = store.data.first()[Keys.chatAgent]

    suspend fun saveChatModel(id: String) {
        store.edit { p -> p[Keys.chatAgent] = id }
    }

    /** アプリの更新（要件 4.59）: 最後に見に行った時刻（ミリ秒）と、そのときの GitHub の応答 */
    suspend fun updateCheckedAt(): Long? = store.data.first()[Keys.updateCheckedAt]

    suspend fun updateFound(): String? = store.data.first()[Keys.updateFound]

    suspend fun saveUpdate(json: String, at: Long) {
        store.edit { p ->
            p[Keys.updateFound] = json
            p[Keys.updateCheckedAt] = at
        }
    }

    /** 知らせを消した版 */
    suspend fun updateHidden(): String? = store.data.first()[Keys.updateHidden]

    suspend fun hideUpdate(version: String) {
        store.edit { p -> p[Keys.updateHidden] = version }
    }

    /** 夜の締めの声かけ（要件 2・4.29）: オンか、時刻（HH:MM。既定 22:30） */
    val night: Flow<Pair<Boolean, String>> = store.data.map { p -> (p[Keys.nightNotify] == true) to (p[Keys.nightTime] ?: DEFAULT_NIGHT_TIME) }

    suspend fun setNight(on: Boolean, time: String) {
        store.edit { p ->
            p[Keys.nightNotify] = on
            p[Keys.nightTime] = time
        }
    }

    /** 作業ブロックの開始の通知（要件 2「設定」の通知・4.28）。既定はオフ（オンにするときに通知の許可を頼む） */
    val blockNotify: Flow<Boolean> = store.data.map { p -> p[Keys.blockNotify] == true }

    suspend fun setBlockNotify(on: Boolean) {
        store.edit { p -> p[Keys.blockNotify] = on }
    }

    /** 相談の返事のプッシュ通知（要件 4.51）。既定はオン（通知の許可がなければ登録しない） */
    val chatNotify: Flow<Boolean> = store.data.map { p -> p[Keys.chatNotify] != false }

    suspend fun setChatNotify(on: Boolean) {
        store.edit { p -> p[Keys.chatNotify] = on }
    }

    /** FCM のインストール ID（宛先） */
    suspend fun pushFid(): String? = store.data.first()[Keys.pushFid]

    suspend fun savePushFid(fid: String) {
        store.edit { p -> p[Keys.pushFid] = fid }
    }

    /** 通知の中身を包む鍵（暗号化して置く） */
    suspend fun pushKey(): String? = store.data.first()[Keys.pushKeyEnc]?.let(secrets::decrypt)

    suspend fun savePushKey(key: String) {
        store.edit { p -> p[Keys.pushKeyEnc] = secrets.encrypt(key) }
    }

    /** API に登録してあるか（オフにしたとき、解除を送るかどうか） */
    suspend fun pushRegistered(): Boolean = store.data.first()[Keys.pushRegistered] == true

    suspend fun setPushRegistered(on: Boolean) {
        store.edit { p -> p[Keys.pushRegistered] = on }
    }

    /** とどまった場所の記録（要件 4.52）。登録した場所の座標が入るので、暗号化して置く */
    override suspend fun loadStays(): String? = store.data.first()[Keys.staysEnc]?.let(secrets::decrypt)

    override suspend fun saveStays(json: String) {
        store.edit { p -> p[Keys.staysEnc] = secrets.encrypt(json) }
    }

    /** 期限が近いことの通知（要件 4.50）。見落とすと困るので既定はオン（通知の許可がなければ出ない） */
    val expiryNotify: Flow<Boolean> = store.data.map { p -> p[Keys.expiryNotify] != false }

    suspend fun setExpiryNotify(on: Boolean) {
        store.edit { p -> p[Keys.expiryNotify] = on }
    }

    /** 最後に読めた、常時稼働機の Claude のログインの期限（つながらないときも通知を予約するため） */
    suspend fun lastSignIn(): ClaudeSignIn? {
        val p = store.data.first()
        return p[Keys.signInText]?.let { ClaudeSignIn(it, p[Keys.signInUntil]) }
    }

    suspend fun saveSignIn(s: ClaudeSignIn) {
        store.edit { p ->
            p[Keys.signInText] = s.text
            val until = s.until
            if (until == null) p.remove(Keys.signInUntil) else p[Keys.signInUntil] = until
        }
    }

    /**
     * 前の版（v0.1.50 まで。端末が Google に直接つないでいた）で選んだ、予定を出すカレンダー。なければ null。
     * 今は API が持つので、移したら消す（要件 4.48）
     */
    suspend fun legacyCalendarIds(): Set<String>? = store.data.first()[Keys.calendarIds]

    suspend fun clearLegacyCalendar() {
        store.edit { p ->
            p.remove(Keys.calendarOn)
            p.remove(Keys.calendarIds)
            p.remove(Keys.calendarOwnId)
        }
    }

    /** そろっていなければ null（今日タブは「設定で接続を入れる」を出す） */
    val connection: Flow<Connection?> = store.data.map { p ->
        val url = p[Keys.baseUrl] ?: return@map null
        val id = p[Keys.clientIdEnc]?.let(secrets::decrypt) ?: return@map null
        val secret = p[Keys.clientSecretEnc]?.let(secrets::decrypt) ?: return@map null
        Connection(url, id, secret)
    }

    suspend fun loadForm(): ConnectionForm {
        val p = store.data.first()
        return ConnectionForm(
            baseUrl = p[Keys.baseUrl] ?: DEFAULT_BASE_URL,
            clientId = p[Keys.clientIdEnc]?.let(secrets::decrypt).orEmpty(),
            hasSecret = p[Keys.clientSecretEnc]?.let(secrets::decrypt) != null,
            tokenIssuedOn = p[Keys.tokenIssuedOn].orEmpty(),
        )
    }

    /** clientSecret が空なら、保存済みのシークレットを変えない */
    suspend fun saveConnection(baseUrl: String, clientId: String, clientSecret: String, tokenIssuedOn: String) {
        store.edit { p ->
            p[Keys.baseUrl] = normalizeBaseUrl(baseUrl)
            p[Keys.clientIdEnc] = secrets.encrypt(clientId.trim())
            if (clientSecret.isNotBlank()) p[Keys.clientSecretEnc] = secrets.encrypt(clientSecret.trim())
            if (tokenIssuedOn.isBlank()) p.remove(Keys.tokenIssuedOn) else p[Keys.tokenIssuedOn] = tokenIssuedOn.trim()
        }
    }
}

internal fun normalizeBaseUrl(url: String): String = url.trim().trimEnd('/').removeSuffix("/v1")
