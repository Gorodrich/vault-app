package ch.dri56.vault.android.work

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import ch.dri56.vault.android.VaultApplication
import java.util.concurrent.TimeUnit

/** 作業ブロックが変わった知らせ（FCM）を受けて、開始の通知の予約を合わせる（要件 4.56） */
class BlockSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = when {
        (applicationContext as VaultApplication).container.refreshBlockAlarms() -> Result.success()
        runAttemptCount < MAX_RETRY -> Result.retry()
        else -> Result.failure()   // 次の知らせか、アプリを開いたときに合う
    }

    companion object {
        private const val WORK_NAME = "block_sync"
        private const val MAX_RETRY = 6

        /** [urgent]（high で届いた）なら急ぎの作業にする（公式「message priority」の書き方）。前の作業は新しいものに替える */
        fun enqueue(context: Context, urgent: Boolean) {
            val request = OneTimeWorkRequestBuilder<BlockSyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .apply { if (urgent) setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST) }
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}
