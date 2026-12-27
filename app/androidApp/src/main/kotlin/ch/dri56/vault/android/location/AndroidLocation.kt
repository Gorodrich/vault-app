package ch.dri56.vault.android.location

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.PowerManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import ch.dri56.vault.android.VaultApplication
import ch.dri56.vault.data.location.ROUGH
import ch.dri56.vault.data.location.STAY_MS
import ch.dri56.vault.platform.Fix
import ch.dri56.vault.platform.LocationPlatform
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * とどまった場所の記録（要件 4.52）の端末の側。位置をずっと取り続けず、
 * 「止まった・動いた」の知らせ（Activity Recognition の Transition API）を受けたときに、WorkManager で少し待ってから1回取る。
 * 知らせが来ないことがあるので、15分ごと（WorkManager の最短）にも1回確かめる。
 * 13T の試験（experiments/probe）で、アプリを閉じていても動くことを確かめた組み合わせ。
 */
class AndroidLocation(private val context: Context) : LocationPlatform {
    private fun has(vararg permissions: String) =
        permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    override fun allowed(): Boolean = has(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        Manifest.permission.ACTIVITY_RECOGNITION,
    )

    override fun trouble(): String? = when {
        !context.getSystemService(LocationManager::class.java).isLocationEnabled -> "端末の位置情報がオフ"
        context.getSystemService(PowerManager::class.java).isPowerSaveMode -> "バッテリーセーバーがオン"
        else -> null
    }

    @Composable
    override fun rememberPermission(background: Boolean, onResult: (Boolean) -> Unit): () -> Unit {
        // 「常に許可」は、使用中の許可が取れた後でないと頼めない（公式「Request background location」）
        val always = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onResult(allowed()) }
        val first = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            when {
                !background -> onResult(has(Manifest.permission.ACCESS_FINE_LOCATION))
                allowed() -> onResult(true)
                has(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACTIVITY_RECOGNITION) ->
                    always.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                else -> onResult(false)
            }
        }
        val location = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        return { first.launch(if (background) location + Manifest.permission.ACTIVITY_RECOGNITION else location) }
    }

    @SuppressLint("MissingPermission")   // 許可は上で確かめる
    override suspend fun current(precise: Boolean, maxAgeMs: Long): Fix? = withContext(Dispatchers.IO) {
        if (!has(Manifest.permission.ACCESS_FINE_LOCATION)) return@withContext null
        val cancel = CancellationTokenSource()
        try {
            val priority = if (precise) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY
            val request = CurrentLocationRequest.Builder().setPriority(priority).setMaxUpdateAgeMillis(maxAgeMs).setDurationMillis(30_000).build()
            val task = LocationServices.getFusedLocationProviderClient(context).getCurrentLocation(request, cancel.token)
            Tasks.await(task, 45, TimeUnit.SECONDS)?.let {
                val age = (SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos) / 1_000_000
                Fix(it.latitude, it.longitude, it.accuracy.toDouble(), System.currentTimeMillis() - age)
            }
        } catch (_: Exception) {
            null   // 位置がオフ・時間切れなど。呼んだ側がやり直す
        } finally {
            cancel.cancel()
        }
    }

    @SuppressLint("MissingPermission")
    override fun start() {
        if (!allowed()) return
        val transitions = listOf(ActivityTransition.ACTIVITY_TRANSITION_ENTER, ActivityTransition.ACTIVITY_TRANSITION_EXIT).map {
            ActivityTransition.Builder().setActivityType(DetectedActivity.STILL).setActivityTransition(it).build()
        }
        ActivityRecognition.getClient(context).requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), pending())
            .addOnFailureListener { e ->
                val stays = (context.applicationContext as VaultApplication).container.stays
                CoroutineScope(Dispatchers.Default).launch { stays.note("知らせを登録できなかった: ${e.message}") }
            }
        StayWorker.everyQuarter(context)
    }

    @SuppressLint("MissingPermission")
    override fun stop() {
        if (has(Manifest.permission.ACTIVITY_RECOGNITION)) ActivityRecognition.getClient(context).removeActivityTransitionUpdates(pending())
        StayWorker.cancelAll(context)
    }

    private fun pending(): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, StayReceiver::class.java),
        // 結果をシステムが書き込むので MUTABLE。宛先は自分の受け口に固定している
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )
}

/** 止まった・動いたの知らせと、端末の再起動・アプリの更新（登録が消えるのでやり直す）を受ける */
class StayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as VaultApplication
        val stays = app.container.stays
        val events = if (ActivityTransitionResult.hasResult(intent)) ActivityTransitionResult.extractResult(intent)?.transitionEvents.orEmpty() else null
        val done = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                if (events == null) {
                    stays.resume()
                    return@launch
                }
                for (e in events) {
                    if (e.activityType != DetectedActivity.STILL) continue
                    // 起きた時刻（知らせは遅れて届くことがある）
                    val ago = (SystemClock.elapsedRealtimeNanos() - e.elapsedRealTimeNanos) / 1_000_000
                    val at = System.currentTimeMillis() - ago
                    if (e.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER) {
                        if (stays.still(at)) StayWorker.afterStill(app, (STAY_MS - ago).coerceAtLeast(0))
                    } else {
                        StayWorker.cancelStill(app)
                        if (stays.moved(at)) StayWorker.afterMove(app)
                    }
                }
            } finally {
                done.finish()
            }
        }
    }
}

/** 位置を1回取って、記録を進める */
class StayWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as VaultApplication).container
        if (inputData.getBoolean(KEY_CHECK, false)) {
            // 電池を使う取り方は、ふだんの取り方で取れないか、判定に使えないほど粗いときだけ
            val seen = container.location.current(precise = false, maxAgeMs = STAY_MS)?.takeIf { it.acc <= ROUGH }
                ?: container.location.current(precise = true, maxAgeMs = STAY_MS)
            container.stays.checked(seen)
            return Result.success()
        }
        val moved = inputData.getBoolean(KEY_MOVED, false)
        // ふだんは電池を使わない取り方で足りる（13T の屋内で誤差10〜20m）。粗いときだけ取り直す。
        // 裏で新しく取れるのは1時間に数回だけ（公式「Background location limits」。13T でも最大約10分前の位置が返った）なので、
        // 止まってから・動き始めてからの位置なら、前に取ったものでも使う（使えるかは、取った時刻を見て StayLog が決める）
        val rough = container.location.current(precise = false, maxAgeMs = if (moved) JUST_NOW_MS else STAY_MS)
        val fix = if (rough != null && rough.acc <= GOOD_ENOUGH_M) rough
        else listOfNotNull(container.location.current(precise = true, maxAgeMs = FRESH_MS), rough).minByOrNull { it.acc }
            // 離れたかどうかは新しい位置で見る。取れないときだけ、前のもの（そのときまで居たことは分かる）
            ?: if (moved) container.location.current(precise = false, maxAgeMs = MOVED_MS) else null
        if (fix == null && runAttemptCount < MAX_RETRIES) return Result.retry()
        if (moved) {
            // 自分が動いている間は KEEP では入らないので、後ろにつなぐ
            if (container.stays.checkedAfterMove(fix)) afterMove(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        } else if (fix != null && !container.stays.arrived(fix) && runAttemptCount < MAX_RETRIES) {
            return Result.retry()
        }
        return Result.success()
    }

    companion object {
        private const val STILL = "stay-still"
        private const val MOVED = "stay-moved"
        private const val CHECK = "stay-check"
        private const val KEY_MOVED = "moved"
        private const val KEY_CHECK = "check"
        private const val GOOD_ENOUGH_M = 50.0
        private const val MAX_RETRIES = 5
        private const val FRESH_MS = 60_000L
        private const val JUST_NOW_MS = 5L * 60_000
        private const val MOVED_MS = 20L * 60_000

        private fun request(moved: Boolean, delayMs: Long) = OneTimeWorkRequestBuilder<StayWorker>()
            .setInputData(workDataOf(KEY_MOVED to moved))
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setBackoffCriteria(BackoffPolicy.LINEAR, 2, TimeUnit.MINUTES)
            .build()

        fun afterStill(context: Context, delayMs: Long) {
            WorkManager.getInstance(context).enqueueUniqueWork(STILL, ExistingWorkPolicy.KEEP, request(false, delayMs))
        }

        /** もう待っていれば、それに任せる（手に取るたびに先へ延ばさない） */
        fun afterMove(context: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP) {
            WorkManager.getInstance(context).enqueueUniqueWork(MOVED, policy, request(true, MOVED_MS))
        }

        /** もう予約してあれば、そのまま */
        fun everyQuarter(context: Context) {
            val request = PeriodicWorkRequestBuilder<StayWorker>(15, TimeUnit.MINUTES).setInputData(workDataOf(KEY_CHECK to true)).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(CHECK, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancelStill(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(STILL)
        }

        fun cancelAll(context: Context) {
            cancelStill(context)
            WorkManager.getInstance(context).cancelUniqueWork(MOVED)
            WorkManager.getInstance(context).cancelUniqueWork(CHECK)
        }
    }
}
