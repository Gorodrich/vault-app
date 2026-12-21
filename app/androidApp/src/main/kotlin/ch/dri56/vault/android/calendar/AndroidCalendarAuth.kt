package ch.dri56.vault.android.calendar

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import ch.dri56.vault.platform.CalendarAuth
import ch.dri56.vault.platform.CalendarTokenResult
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Google のデータへのアクセスの認可（要件 4.24。公式「Authorize access to Google user data」の書き方）。
 * AuthorizationClient はパッケージ名と署名の SHA-1 で Google Cloud の Android のクライアントと照らすので、
 * クライアント ID はコードに書かない。
 */
class AndroidCalendarAuth(private val appContext: Context) : CalendarAuth {

    private fun request(scopes: List<String>) =
        AuthorizationRequest.builder().setRequestedScopes(scopes.map(::Scope)).build()

    private fun AuthorizationResult.toResult(): CalendarTokenResult =
        accessToken?.let { CalendarTokenResult.Ok(it) } ?: CalendarTokenResult.Failed("トークンが空だった")

    override suspend fun token(scopes: List<String>): CalendarTokenResult = try {
        val r = Identity.getAuthorizationClient(appContext).authorize(request(scopes)).await()
        if (r.hasResolution()) CalendarTokenResult.NeedsConsent else r.toResult()
    } catch (e: Exception) {
        CalendarTokenResult.Failed("Google の認可に失敗（${e.message ?: e::class.simpleName}）")
    }

    override suspend fun clearToken(token: String) {
        runCatching {
            Identity.getAuthorizationClient(appContext).clearToken(ClearTokenRequest.builder().setToken(token).build()).await()
        }
    }

    @Composable
    override fun rememberConsent(scopes: List<String>, onResult: (CalendarTokenResult) -> Unit): () -> Unit {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
            onResult(
                try {
                    Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(res.data).toResult()
                } catch (e: Exception) {
                    // 同意の画面で戻ったときもここに来る
                    CalendarTokenResult.Failed("同意が取れなかった（${e.message ?: e::class.simpleName}）")
                }
            )
        }
        return {
            scope.launch {
                try {
                    val r = Identity.getAuthorizationClient(context).authorize(request(scopes)).await()
                    val pi = r.pendingIntent
                    if (r.hasResolution() && pi != null) {
                        launcher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
                    } else {
                        onResult(r.toResult())
                    }
                } catch (e: Exception) {
                    onResult(CalendarTokenResult.Failed("Google の認可に失敗（${e.message ?: e::class.simpleName}）"))
                }
            }
        }
    }
}

/** Play 開発者サービスの Task を待つ */
private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
    addOnSuccessListener { c.resume(it) }
    addOnFailureListener { c.resumeWithException(it) }
    addOnCanceledListener { c.cancel() }
}
