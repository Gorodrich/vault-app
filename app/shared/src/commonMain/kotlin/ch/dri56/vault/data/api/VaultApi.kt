package ch.dri56.vault.data.api

import ch.dri56.vault.data.location.StayApi
import ch.dri56.vault.data.settings.Connection
import ch.dri56.vault.data.settings.SettingsRepository
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.plugins.sse.SSEClientException
import io.ktor.client.plugins.sse.sse
import io.ktor.client.plugins.timeout
import io.ktor.client.request.url
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.encodeURLPathPart
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.time.Instant

/** API の呼び出しの結果。画面はこれを見て文を出す */
sealed interface ApiResult<out T> {
    data class Ok<T>(val value: T) : ApiResult<T>

    /** 設定の「接続」がまだそろっていない */
    data object NotConfigured : ApiResult<Nothing>

    /**
     * 失敗。retryable は「同じ操作（同じ Idempotency-Key）を後で送り直せば通りうる」
     * （つながらない・5xx。503 は書き込みを止めてある・ロックが取れない）
     */
    data class Failure(val message: String, val retryable: Boolean = false) : ApiResult<Nothing>

    /** 409: 操作した時点からタスクが変わっていた（例 Discord で先に済みにした）。上書きせず、今のタスクを見せる（要件 3.1） */
    data class Conflict(val message: String, val task: TaskView?) : ApiResult<Nothing>
}

/**
 * 常時稼働機の API（要件 3）のクライアント。
 * どの要求にも Cloudflare Access のサービストークンのヘッダ（CF-Access-Client-Id・CF-Access-Client-Secret）を付ける（3.1）。
 * エンジンは指定せず、androidMain の依存にある OkHttp が使われる（Ktor は依存にあるエンジンを自動で選ぶ）。
 */
class VaultApi internal constructor(private val settings: SettingsRepository) : ChatApi, CalendarApi, StayApi {
    // API が項目を足しても、アプリが古いままで読めるようにする
    private val json = Json { ignoreUnknownKeys = true }

    private val client = HttpClient {
        // Access を通れないと、ログインの画面へのリダイレクト（HTML）が返る。追いかけずに失敗として扱う
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 10_000
        }
        install(ContentNegotiation) { json(json) }
        // 相談の出力（GET /v1/chats/{id}/events）。切れたときの開き直しは ChatViewModel が Last-Event-ID を付けて行う
        install(SSE)
    }

    /** GET /v1/days/{date}/summary（今日の要約） */
    suspend fun daySummary(date: LocalDate): ApiResult<DaySummary> = get("/v1/days/$date/summary")

    /** GET /v1/days/{date}/diary（日記タブ） */
    suspend fun diary(date: LocalDate): ApiResult<DiaryResponse> = get("/v1/days/$date/diary")

    /** GET /v1/days/{date}/diary-draft（その日の最後の日記の下書きの頼みと結果） */
    suspend fun diaryDraft(date: LocalDate): ApiResult<DiaryDraft> = get("/v1/days/$date/diary-draft")

    /** GET /v1/days/{date}/today-draft（朝の提案の、最後の頼みと結果。形は日記の下書きと同じ） */
    suspend fun todayDraft(date: LocalDate): ApiResult<DiaryDraft> = get("/v1/days/$date/today-draft")

    /** GET /v1/status（設定の「接続を試す」） */
    suspend fun status(): ApiResult<ApiStatus> = get("/v1/status")

    /** PUT /v1/devices/{fid}（プッシュ通知の宛先を登録する。同じものを何度送ってもよい） */
    suspend fun putDevice(fid: String, body: DeviceBody): ApiResult<DeviceResponse> =
        write(HttpMethod.Put, "/v1/devices/$fid", body, fid)

    /** DELETE /v1/devices/{fid} */
    suspend fun deleteDevice(fid: String): ApiResult<Unit> = write<Unit?, Unit>(HttpMethod.Delete, "/v1/devices/$fid", null, fid)

    /** PUT /v1/stays/{id}（とどまった場所。いつも全部を送るので、同じものを何度送ってもよい） */
    override suspend fun putStay(id: String, body: StayBody, key: String): ApiResult<StayView> =
        write(HttpMethod.Put, "/v1/stays/$id", body, key)

    /** PATCH /v1/stays/{id}（名前を直す） */
    override suspend fun renameStay(id: String, name: String, key: String): ApiResult<StayView> =
        write(HttpMethod.Patch, "/v1/stays/$id", StayRenameBody(name), key)

    /** GET /v1/days/{date}/cards */
    suspend fun cards(date: LocalDate, kind: String): ApiResult<CardsResponse> =
        get("/v1/days/$date/cards?kind=$kind")

    // ---------- 書き込み。key は Idempotency-Key（送り直すときは同じものを使う。要件 3.1） ----------

    /** PUT /v1/days/{date}/plan（plan・hold を、送った一覧で置き換える） */
    suspend fun putPlan(date: LocalDate, plan: List<String>, hold: List<String>, key: String): ApiResult<Unit> =
        write<PlanBody, Unit>(HttpMethod.Put, "/v1/days/$date/plan", PlanBody(plan, hold), key)

    /** PUT /v1/days/{date}/triage/{kind}（振り分けを終えた印） */
    suspend fun putTriageDone(date: LocalDate, kind: String, key: String): ApiResult<Unit> =
        write<Unit?, Unit>(HttpMethod.Put, "/v1/days/$date/triage/$kind", null, key)

    /** POST /v1/tasks/{id}/done・cancel・reopen。at は本人が操作した時刻 */
    suspend fun taskAction(id: String, action: String, at: Instant, key: String): ApiResult<TaskView?> =
        write<ActionBody, TaskResponse>(HttpMethod.Post, "/v1/tasks/$id/$action", ActionBody(at = at.toString()), key)
            .map { it.task }

    /** PUT /v1/tasks/{id}/due。due が null なら期限を外して寝かせる（unset_due） */
    suspend fun putDue(id: String, due: LocalDate?, at: Instant, key: String): ApiResult<TaskView?> =
        write<DueBody, TaskResponse>(HttpMethod.Put, "/v1/tasks/$id/due", DueBody(due?.toString(), at.toString()), key)
            .map { it.task }

    /** GET /v1/tasks?status=open（未完了のタスク全体。group・プロジェクトつき） */
    suspend fun openTasks(): ApiResult<TasksResponse> = get("/v1/tasks?status=open")

    /** GET /v1/tasks?status=all（済み・取りやめも含む台帳全体。アーカイブは含まない） */
    suspend fun allTasks(): ApiResult<TasksResponse> = get("/v1/tasks?status=all")

    /** GET /v1/projects（group ごとの進行中のプロジェクト） */
    suspend fun projects(): ApiResult<ProjectsResponse> = get("/v1/projects")

    /** GET /v1/projects/{name}（名前は URL の中なので符号化する） */
    suspend fun project(name: String): ApiResult<ProjectDetail> = get("/v1/projects/${name.encodeURLPathPart()}")

    /** GET /v1/tasks/{id}（タスクの詳細。events つき） */
    suspend fun task(id: String): ApiResult<TaskView> = get("/v1/tasks/$id")

    /** PUT /v1/tasks/{id}/wait（待ちの印を付ける。what は「相手・何を」） */
    suspend fun putWait(id: String, what: String, at: Instant, key: String): ApiResult<TaskView?> =
        write<WaitBody, TaskResponse>(HttpMethod.Put, "/v1/tasks/$id/wait", WaitBody(what, at.toString()), key).map { it.task }

    /** DELETE /v1/tasks/{id}/candidate（完了候補を却下する） */
    suspend fun deleteCandidate(id: String, key: String): ApiResult<TaskView?> =
        write<Unit?, TaskResponse>(HttpMethod.Delete, "/v1/tasks/$id/candidate", null, key).map { it.task }

    /** DELETE /v1/tasks/{id}/wait（待ちの印を外す。待ち解除候補の印も消える） */
    suspend fun deleteWait(id: String, key: String): ApiResult<TaskView?> =
        write<Unit?, TaskResponse>(HttpMethod.Delete, "/v1/tasks/$id/wait", null, key).map { it.task }

    /** DELETE /v1/tasks/{id}/unwait-candidate（待ちを外す候補を退ける。待ちは続く） */
    suspend fun deleteUnwaitCandidate(id: String, key: String): ApiResult<TaskView?> =
        write<Unit?, TaskResponse>(HttpMethod.Delete, "/v1/tasks/$id/unwait-candidate", null, key).map { it.task }

    // ---------- 予定と作業ブロック（要件 4.48）。オンラインのときだけ使う（送信待ちには入れない） ----------

    /** GET /v1/calendar（つながっているか、カレンダーの一覧と選択、専用カレンダー） */
    override suspend fun calendarSettings(): ApiResult<CalendarSettingsResponse> = get("/v1/calendar")

    /** PUT /v1/calendar/selection（予定を出すカレンダー。全部の端末で共通） */
    override suspend fun putCalendarSelection(ids: List<String>, key: String): ApiResult<Unit> =
        write<SelectionBody, Unit>(HttpMethod.Put, "/v1/calendar/selection", SelectionBody(ids), key)

    /** POST /v1/calendar/own（専用カレンダーを用意する。もうあればそれを使う） */
    override suspend fun ensureOwnCalendar(key: String): ApiResult<OwnCalendarResponse> =
        write<Unit?, OwnCalendarResponse>(HttpMethod.Post, "/v1/calendar/own", null, key)

    /** GET /v1/days/{date}/calendar（予定とブロック） */
    override suspend fun dayCalendar(date: LocalDate, forAlarms: Boolean): ApiResult<DayCalendarResponse> {
        val fid = if (forAlarms && settings.blockNotify.first()) settings.pushFid() else null
        return get("/v1/days/$date/calendar", fid)
    }

    /** POST /v1/days/{date}/blocks（タスクを時間に置く） */
    override suspend fun postBlock(date: LocalDate, body: BlockBody, key: String): ApiResult<BlockResponse> =
        write(HttpMethod.Post, "/v1/days/$date/blocks", body, key)

    /** PATCH /v1/blocks/{id}（動かす・長さを変える） */
    override suspend fun patchBlock(eventId: String, body: SpanBody, key: String): ApiResult<BlockResponse> =
        write(HttpMethod.Patch, "/v1/blocks/${eventId.encodeURLPathPart()}", body, key)

    /** DELETE /v1/blocks/{id}（タイムラインから外す） */
    override suspend fun deleteBlock(eventId: String, key: String): ApiResult<Unit> =
        write<Unit?, Unit>(HttpMethod.Delete, "/v1/blocks/${eventId.encodeURLPathPart()}", null, key)

    // ---------- 相談（要件 2節の相談タブ・4.17）。オンラインのときだけ使う（送信待ちには入れない） ----------

    /** GET /v1/chats（新しく話した順） */
    suspend fun chats(): ApiResult<ChatsResponse> = get("/v1/chats")

    /** GET /v1/chats/{id} */
    override suspend fun chat(id: String): ApiResult<ChatView> = get<ChatResponse>("/v1/chats/$id").map { it.chat }

    /** POST /v1/chats（新しい会話を始める。返事は API が作り始める）。taskId はタスクの詳細の「相談する」から */
    override suspend fun newChat(text: String, taskId: String?, model: ChatModel, key: String): ApiResult<ChatView> =
        write<NewChatBody, ChatResponse>(HttpMethod.Post, "/v1/chats", NewChatBody(text, taskId, model.agent, model.id), key).map { it.chat }

    /** POST /v1/chats/{id}/messages（続きを送る）。返事を作っている間は Conflict */
    override suspend fun sendChatMessage(id: String, text: String, key: String): ApiResult<ChatView> =
        write<MessageBody, ChatResponse>(HttpMethod.Post, "/v1/chats/$id/messages", MessageBody(text), key).map { it.chat }

    /** POST /v1/chats/{id}/stop（返事を作るのを止める） */
    override suspend fun stopChat(id: String, key: String): ApiResult<StopResponse> =
        write<Unit?, StopResponse>(HttpMethod.Post, "/v1/chats/$id/stop", null, key)

    /**
     * POST /v1/chats/{id}/remote（Claude アプリで続ける）。常時稼働機が対話の claude を起動し、
     * claude.ai/code の URL が画面に出るまで待つ（約8秒、長くて40秒）ので、この要求だけ長く待つ
     */
    override suspend fun startRemote(id: String): ApiResult<RemoteResponse> {
        val conn = settings.connection.first() ?: return ApiResult.NotConfigured
        return call {
            client.request(conn.baseUrl + "/v1/chats/$id/remote") {
                method = HttpMethod.Post
                access(conn)
                timeout { requestTimeoutMillis = 60_000L }
            }
        }
    }

    /** DELETE /v1/chats/{id}/remote（アプリに戻す。常時稼働機の対話の claude を終える） */
    override suspend fun endRemote(id: String, key: String): ApiResult<EndRemoteResponse> =
        write<Unit?, EndRemoteResponse>(HttpMethod.Delete, "/v1/chats/$id/remote", null, key)

    /**
     * GET /v1/chats/{id}/events（SSE）。after の次から受ける。API は、返事が終わって送り切ったら閉じるので、そこで流れも終わる。
     * つながらない・切れた・断られたときは ChatStreamException（retryable なら、受けた最後の seq から開き直せばよい）。
     * 空のコメント（`: ping`）は API が15秒ごとに送るので、60秒なにも来なければ切れたとみなす。
     */
    override fun chatEvents(id: String, after: Int): Flow<ChatEvent> = channelFlow {
        val conn = settings.connection.first() ?: throw ChatStreamException("API に未接続です。設定から接続先を入力してください", false)
        try {
            client.sse(request = {
                url(conn.baseUrl + "/v1/chats/$id/events")
                access(conn)
                if (after > 0) header("Last-Event-ID", after.toString())
                timeout {
                    requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS
                    socketTimeoutMillis = 60_000
                }
            }) {
                incoming.collect { e ->
                    val data = e.data ?: return@collect
                    val obj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: return@collect
                    val seq = obj["seq"]?.jsonPrimitive?.int ?: e.id?.toIntOrNull() ?: return@collect
                    val body = obj["data"] as? JsonObject ?: JsonObject(emptyMap())
                    val at = obj["at"]?.jsonPrimitive?.contentOrNull ?: ""
                    send(ChatEvent(seq, e.event ?: "message", at, body))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SSEClientException) {
            val status = e.response?.status?.value
            throw when {
                status == null -> ChatStreamException("接続が切れました（${e.message ?: e.cause?.message ?: "SSE"}）", true)
                status in 300..399 || status == 401 || status == 403 ->
                    ChatStreamException("Cloudflare Access の認証に失敗しました（$status）。設定のサービストークンを確認してください", false)
                status == 404 -> ChatStreamException("会話が見つかりません（404）", false)
                else -> ChatStreamException("API エラー（$status）", status >= 500)
            }
        } catch (e: Exception) {
            throw ChatStreamException("接続できません（${e.message ?: e::class.simpleName}）", true)
        }
    }

    /** POST /v1/uploads（相談の添付を常時稼働機に置く。返ったパスをメッセージに書いて読ませる） */
    override suspend fun upload(file: ch.dri56.vault.platform.PickedFile): ApiResult<UploadResult> = sendFile("/v1/uploads", file, null)

    /** GET /v1/uploads/{日付}/{置き場}/thumb（送った画像の小さな絵。添付は30日で消える） */
    override suspend fun uploadThumb(ref: String): ByteArray? {
        val conn = settings.connection.first() ?: return null
        return try {
            val r = client.get(conn.baseUrl + "/v1/uploads/$ref/thumb") { access(conn) }
            if (r.status.value == 200 && r.contentType()?.match(ContentType.Image.Any) == true) r.body<ByteArray>() else null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /** POST /v1/inbox（共有の「資料として置く」。Vault の 20_資料/新規/ に置く） */
    suspend fun inbox(file: ch.dri56.vault.platform.PickedFile, key: String): ApiResult<InboxResult> = sendFile("/v1/inbox", file, key)

    /** ファイルを multipart で送る。名前は欄 name でも送る（filename の非 ASCII の書き方に頼らない。routers/files.py） */
    private suspend inline fun <reified T> sendFile(path: String, file: ch.dri56.vault.platform.PickedFile, key: String?): ApiResult<T> {
        val conn = settings.connection.first() ?: return ApiResult.NotConfigured
        return call {
            client.submitFormWithBinaryData(
                url = conn.baseUrl + path,
                formData = formData {
                    append("name", file.name)
                    append("file", file.bytes, Headers.build {
                        append(HttpHeaders.ContentType, file.mime)
                        append(HttpHeaders.ContentDisposition, "filename=\"upload\"")
                    })
                },
            ) {
                access(conn)
                if (key != null) header("Idempotency-Key", key)
                // 50MB までを遅い回線で送ることがあるので、この要求だけ長く待つ
                timeout { requestTimeoutMillis = 5 * 60_000L }
            }
        }
    }

    /**
     * 送信待ちから送る（data/sync/OpSender）。method・path・本文は送信待ちの表に入れたときのまま。
     * 応答にタスクがあれば返す（plan・triage の応答には無いので null）。
     */
    internal suspend fun sendRaw(method: String, path: String, body: String?, key: String): ApiResult<TaskView?> {
        val conn = settings.connection.first() ?: return ApiResult.NotConfigured
        return call<TaskResponse> {
            client.request(conn.baseUrl + path) {
                this.method = HttpMethod.parse(method)
                access(conn)
                header("Idempotency-Key", key)
                // 文字列のまま送る（ContentNegotiation に通さない）
                if (body != null) setBody(TextContent(body, ContentType.Application.Json))
            }
        }.map { it.task }
    }

    private suspend inline fun <reified B, reified T> write(method: HttpMethod, path: String, body: B, key: String): ApiResult<T> {
        val conn = settings.connection.first() ?: return ApiResult.NotConfigured
        return call {
            client.request(conn.baseUrl + path) {
                this.method = method
                access(conn)
                header("Idempotency-Key", key)
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
            }
        }
    }

    private suspend inline fun <reified T> get(path: String, device: String? = null): ApiResult<T> {
        val conn = settings.connection.first() ?: return ApiResult.NotConfigured
        return call {
            client.get(conn.baseUrl + path) {
                access(conn)
                if (device != null) header("X-Vault-Device", device)
            }
        }
    }

    private suspend inline fun <reified T> call(send: () -> HttpResponse): ApiResult<T> {
        val response = try {
            send()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ApiResult.Failure("接続できません（${e.message ?: e::class.simpleName}）", retryable = true)
        }
        val status = response.status.value
        return when {
            status in 300..399 || status == 401 || status == 403 ->
                ApiResult.Failure("Cloudflare Access の認証に失敗しました（$status）。設定のサービストークンを確認してください")
            status == 409 -> {
                val e = errorOf(response)
                ApiResult.Conflict(e?.detail?.text() ?: "タスクが他で更新されています", e?.task)
            }
            status !in 200..299 ->
                ApiResult.Failure(
                    "API エラー $status（${errorOf(response)?.detail?.text() ?: ""}）",
                    retryable = status >= 500,
                )
            T::class == Unit::class -> {
                @Suppress("UNCHECKED_CAST")
                ApiResult.Ok(Unit as T)
            }
            response.contentType()?.match(ContentType.Application.Json) != true ->
                ApiResult.Failure("API 以外の応答が返りました（${response.contentType()}）。URL を確認してください")
            else -> try {
                ApiResult.Ok(response.body<T>())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ApiResult.Failure("応答を読み込めませんでした（${e.message}）")
            }
        }
    }

    private suspend fun errorOf(response: HttpResponse): ErrorBody? =
        runCatching { json.decodeFromString<ErrorBody>(response.bodyAsText()) }.getOrNull()
}

/** 相談の出力を受けられなかった。retryable なら、受けた最後の seq から開き直せばよい */
class ChatStreamException(message: String, val retryable: Boolean) : Exception(message)

/** FastAPI の detail は文字列か、検証のエラーの一覧 */
private fun JsonElement.text(): String = ((this as? JsonPrimitive)?.contentOrNull ?: toString()).take(200)

inline fun <T, R> ApiResult<T>.map(f: (T) -> R): ApiResult<R> = when (this) {
    is ApiResult.Ok -> ApiResult.Ok(f(value))
    is ApiResult.Failure -> this
    is ApiResult.Conflict -> this
    ApiResult.NotConfigured -> ApiResult.NotConfigured
}

private fun io.ktor.client.request.HttpRequestBuilder.access(conn: Connection) {
    header("CF-Access-Client-Id", conn.clientId)
    header("CF-Access-Client-Secret", conn.clientSecret)
}
