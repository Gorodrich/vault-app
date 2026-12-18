package ch.dri56.probe

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.TimeUnit

/** 記録を始める（行動の変化の登録と、生きているかの定期記録）。画面の「記録を始める」と再起動のあとに呼ぶ。 */
object Recording {
    fun start(context: Context) {
        Transitions.register(context)
        HeartbeatWorker.schedule(context)
    }
}

/** Activity Recognition の Transition API（公式: location/transitions）。 */
object Transitions {
    private val types = listOf(
        DetectedActivity.STILL,
        DetectedActivity.WALKING,
        DetectedActivity.RUNNING,
        DetectedActivity.ON_BICYCLE,
        DetectedActivity.IN_VEHICLE,
    )

    private fun pendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, 0,
            Intent(context, TransitionReceiver::class.java),
            // システムが結果を書き込むので MUTABLE。宛先は自分の受け口に固定している
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )

    @SuppressLint("MissingPermission") // 許可は画面で確かめてから呼ぶ。無ければ失敗として記録される
    fun register(context: Context) {
        val transitions = types.flatMap { type ->
            listOf(ActivityTransition.ACTIVITY_TRANSITION_ENTER, ActivityTransition.ACTIVITY_TRANSITION_EXIT).map {
                ActivityTransition.Builder().setActivityType(type).setActivityTransition(it).build()
            }
        }
        ActivityRecognition.getClient(context)
            .requestActivityTransitionUpdates(ActivityTransitionRequest(transitions), pendingIntent(context))
            .addOnSuccessListener { ProbeLog.write(context, "transition-registered") }
            .addOnFailureListener { ProbeLog.write(context, "transition-register-failed", detail = it.toString()) }
    }

    fun name(type: Int) = when (type) {
        DetectedActivity.STILL -> "STILL"
        DetectedActivity.WALKING -> "WALKING"
        DetectedActivity.RUNNING -> "RUNNING"
        DetectedActivity.ON_BICYCLE -> "ON_BICYCLE"
        DetectedActivity.IN_VEHICLE -> "IN_VEHICLE"
        else -> type.toString()
    }
}

/** 行動の変化を受けて記録する。STILL が始まったら10分後にとどまった場所を取る予約をし、終わったら取り消す。 */
class TransitionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        for (e in result.transitionEvents) {
            val enter = e.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER
            // 出来事が起きた時刻（受け取った時刻との差で、検出の遅れが分かる）
            val eventAt = System.currentTimeMillis() -
                (SystemClock.elapsedRealtimeNanos() - e.elapsedRealTimeNanos) / 1_000_000
            ProbeLog.write(
                context, "activity",
                detail = "${Transitions.name(e.activityType)} ${if (enter) "enter" else "exit"} event_at=${ProbeLog.iso(eventAt)}",
            )
            if (e.activityType == DetectedActivity.STILL) {
                if (enter) StayWorker.schedule(context) else StayWorker.cancel(context)
            }
        }
    }
}

/** STILL が10分続いたら現在地を1回取り、「とどまった」として記録する。 */
class StayWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val ctx = applicationContext
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ProbeLog.write(ctx, "stay-failed", detail = "no location permission")
            return Result.success()
        }
        return try {
            val task = LocationServices.getFusedLocationProviderClient(ctx)
                .getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, CancellationTokenSource().token)
            val loc = Tasks.await(task, 60, TimeUnit.SECONDS)
            val detail = if (loc == null) "location=null" else
                "lat=%.5f lon=%.5f acc=%.0f fix_at=%s".format(loc.latitude, loc.longitude, loc.accuracy, ProbeLog.iso(loc.time))
            ProbeLog.write(ctx, "stay", detail = detail)
            Result.success()
        } catch (e: Exception) {
            ProbeLog.write(ctx, "stay-failed", detail = e.toString())
            Result.success()
        }
    }

    companion object {
        private const val NAME = "stay-check"

        fun schedule(context: Context) {
            val req = OneTimeWorkRequestBuilder<StayWorker>().setInitialDelay(10, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, req)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}

/** 15分ごと（WorkManager の最短）に1行記録する。途切れた時間帯が「止められていた」時間。 */
class HeartbeatWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        ProbeLog.write(applicationContext, "heartbeat")
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<HeartbeatWorker>(15, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork("heartbeat", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}

/** 再起動のあと、行動の変化の登録をやり直す。 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        ProbeLog.write(context, "boot")
        Recording.start(context)
    }
}
