package ch.dri56.vault.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Storage
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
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

/**
 * Google カレンダーをつないだか・選んだカレンダー（null はまだ選んでいない）・
 * 専用カレンダーの ID（3b。まだ作っていなければ null）
 */
data class CalendarChoice(val on: Boolean, val ids: Set<String>?, val ownId: String? = null)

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
) {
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

    /**
     * Google カレンダー（要件 4.24）。on は設定の「つなぐ」で同意が取れたら true。
     * ids はタイムラインに出すカレンダーの ID。まだ選んでいなければ null（そのときは Google カレンダーで表示中のもの）
     */
    val calendar: Flow<CalendarChoice> = store.data.map { p -> CalendarChoice(p[Keys.calendarOn] == true, p[Keys.calendarIds], p[Keys.calendarOwnId]) }

    suspend fun setCalendarOn(on: Boolean) {
        store.edit { p ->
            p[Keys.calendarOn] = on
            if (!on) p.remove(Keys.calendarIds)
        }
    }

    suspend fun setCalendarIds(ids: Set<String>) {
        store.edit { p -> p[Keys.calendarIds] = ids }
    }

    /** 専用カレンダーの ID（calendars.insert が返したもの）。null で忘れる（本人が Google 側で消したとき） */
    suspend fun setCalendarOwnId(id: String?) {
        store.edit { p -> if (id == null) p.remove(Keys.calendarOwnId) else p[Keys.calendarOwnId] = id }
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
