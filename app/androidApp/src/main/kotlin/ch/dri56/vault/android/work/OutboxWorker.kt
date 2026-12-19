package ch.dri56.vault.android.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ch.dri56.vault.android.VaultApplication
import ch.dri56.vault.platform.OutboxScheduler
import java.util.concurrent.TimeUnit

/**
 * 送信待ちを送る作業（要件 4.1）。ネットにつながっているときだけ動く。
 * 送れなかったら retry を返し、WorkManager が間を空けて（既定は指数で 30 秒から）また動かす。
 */
class OutboxWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as VaultApplication).container
        return if (container.sendOutbox()) Result.success() else Result.retry()
    }
}

class WorkManagerOutboxScheduler(private val context: Context) : OutboxScheduler {
    override fun scheduleWhenOnline() {
        val request = OneTimeWorkRequestBuilder<OutboxWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        // 待っている作業があれば、それに任せる（1つの作業が表の全部を送る）
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.KEEP, request)
    }

    private companion object {
        const val WORK_NAME = "outbox"
    }
}
