package ch.dri56.probe

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

/**
 * FCM の受け口。送信スクリプトは data メッセージ（seq・sent_at）を android.priority=high で送る。
 * 公式（message-priority）に従い、受けたらすぐ記録して通知を出し、ネットワークは使わない。
 */
class ProbeMessagingService : FirebaseMessagingService() {

    override fun onMessageReceived(message: RemoteMessage) {
        val seq = message.data["seq"] ?: ""
        val sentAt = message.data["sent_at"]?.toLongOrNull()
        ProbeLog.write(
            this, "fcm", seq, sentAt,
            "priority=${message.priority} original=${message.originalPriority}",
        )
        val delaySec = sentAt?.let { (System.currentTimeMillis() - it) / 1000.0 }
        Notifier.show(this, "受信 #$seq", delaySec?.let { "遅れ %.1f 秒".format(it) } ?: "送った時刻なし")
    }

    override fun onNewToken(token: String) {
        ProbeLog.write(this, "token", detail = "new token")
    }
}

/** 音もバイブもないチャンネルで、同じ ID の通知を上書きする（通知欄を埋めない）。 */
object Notifier {
    private const val CHANNEL_ID = "probe"
    private const val NOTIFICATION_ID = 1

    fun ensureChannel(context: Context) {
        val channel = NotificationChannel(CHANNEL_ID, "試験の受信", NotificationManager.IMPORTANCE_LOW)
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    fun show(context: Context, title: String, text: String) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ProbeLog.write(context, "notify-denied")
            return
        }
        ensureChannel(context)
        val n = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .build()
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n)
    }
}
