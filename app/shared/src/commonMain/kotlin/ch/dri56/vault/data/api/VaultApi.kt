package ch.dri56.vault.data.api

import ch.dri56.vault.data.settings.Connection
import ch.dri56.vault.data.settings.SettingsRepository
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json

/** API の呼び出しの結果。画面はこれを見て文を出す */
sealed interface ApiResult<out T> {
    data class Ok<T>(val value: T) : ApiResult<T>

    /** 設定の「接続」がまだそろっていない */
    data object NotConfigured : ApiResult<Nothing>

    data class Failure(val message: String) : ApiResult<Nothing>
}

/**
 * 常時稼働機の API（要件 3）のクライアント。
 * どの要求にも Cloudflare Access のサービストークンのヘッダ（CF-Access-Client-Id・CF-Access-Client-Secret）を付ける（3.1）。
 * エンジンは指定せず、androidMain の依存にある OkHttp が使われる（Ktor は依存にあるエンジンを自動で選ぶ）。
 */
class VaultApi internal constructor(private val settings: SettingsRepository) {
    private val client = HttpClient {
        // Access を通れないと、ログインの画面へのリダイレクト（HTML）が返る。追いかけずに失敗として扱う
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 10_000
        }
        install(ContentNegotiation) {
            // API が項目を足しても、アプリが古いままで読めるようにする
            json(Json { ignoreUnknownKeys = true })
        }
    }

    /** GET /v1/days/{date}/summary（今日の要約） */
    suspend fun daySummary(date: LocalDate): ApiResult<DaySummary> = get("/v1/days/$date/summary")

    /** GET /v1/status（設定の「接続を試す」） */
    suspend fun status(): ApiResult<ApiStatus> = get("/v1/status")

    private suspend inline fun <reified T> get(path: String): ApiResult<T> {
        val conn = settings.connection.first() ?: return ApiResult.NotConfigured
        return call {
            client.get(conn.baseUrl + path) { access(conn) }
        }
    }

    private suspend inline fun <reified T> call(send: () -> HttpResponse): ApiResult<T> {
        val response = try {
            send()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ApiResult.Failure("つながらない（${e.message ?: e::class.simpleName}）")
        }
        val status = response.status.value
        return when {
            status in 300..399 || status == 401 || status == 403 ->
                ApiResult.Failure("Cloudflare Access に通らない（$status）。設定のサービストークンを確かめる")
            status !in 200..299 ->
                ApiResult.Failure("API の応答が $status（${detailOf(response)}）")
            response.contentType()?.match(ContentType.Application.Json) != true ->
                ApiResult.Failure("API ではない応答（${response.contentType()}）。URL を確かめる")
            else -> try {
                ApiResult.Ok(response.body<T>())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ApiResult.Failure("応答を読めない（${e.message}）")
            }
        }
    }

    private suspend fun detailOf(response: HttpResponse): String =
        runCatching { response.bodyAsText().take(200) }.getOrDefault("")
}

private fun io.ktor.client.request.HttpRequestBuilder.access(conn: Connection) {
    header("CF-Access-Client-Id", conn.clientId)
    header("CF-Access-Client-Secret", conn.clientSecret)
}
