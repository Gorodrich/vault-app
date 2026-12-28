package ch.dri56.vault.android.push

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import ch.dri56.vault.android.MainActivity
import ch.dri56.vault.android.VaultApplication
import ch.dri56.vault.android.notify.AndroidBlockAlarms
import ch.dri56.vault.android.work.BlockSyncWorker
import ch.dri56.vault.platform.PushPlatform
import com.google.firebase.FirebaseApp
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import org.json.JSONException
import org.json.JSONObject

class AndroidPushPlatform(private val context: Context) : PushPlatform {
    override val available: Boolean get() = FirebaseApp.getApps(context).isNotEmpty()
    override val deviceName: String get() = "${Build.MANUFACTURER} ${Build.MODEL}"

    override fun newKey(): String = Base64.getEncoder().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })

    override fun clearChat(chatId: String) = NotificationManagerCompat.from(context).cancel(chatId, ChatNotifier.ID)
}

/**
 * FCM の受け口（要件 4.51）。登録は FID（インストール ID）で行い、起動のたびに SDK が onRegistered を呼ぶ。
 * 公式（message-priority）に従い、受けたらすぐ通知を出し、ネットワークは使わない。
 */
class VaultMessagingService : FirebaseMessagingService() {
    override fun onRegistered(installationId: String) {
        (application as VaultApplication).container.pushRegistered(installationId)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        // 画面には何も出さず、裏でブロックを読み直す（要件 4.56）
        if (message.data["kind"] == "blocks") BlockSyncWorker.enqueue(this, urgent = message.data["urgent"] == "1")
        else ChatNotifier.receive(this, message.data["box"])
    }
}

/** 相談の返事の通知。会話ごとに1つで、新しい返事が前の通知を置き換える */
object ChatNotifier {
    const val ID = 1
    private const val CHANNEL = "chat_reply"
    private const val WATCHING_MS = 3_000L

    fun ensureChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "相談の返信", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "相談の回答が完了・中断したとき"
            }
        )
    }

    /** box は API の push.py の seal が包んだもの。開けなければ（鍵が変わったなど）、中身なしで知らせる */
    fun receive(context: Context, box: String?) {
        val container = (context.applicationContext as VaultApplication).container
        if (!container.blockAlarms.notificationsAllowed()) return
        val m = box?.let { open(runBlocking { container.push.key() }, it) }
        val chatId = m?.optString("chat_id")?.takeIf { it.isNotEmpty() }
        val text = m?.optString("text").orEmpty()
        val watching = chatId != null && chatId == container.push.visibleChat
        ensureChannel(context)
        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (chatId != null) intent.putExtra(AndroidBlockAlarms.EXTRA_OPEN, "chat").putExtra(AndroidBlockAlarms.EXTRA_ID, chatId)
        val body = when {
            m?.optString("status") == "error" -> "回答を生成できませんでした" + if (text.isEmpty()) "" else ": $text"
            text.isEmpty() -> "回答が届きました"
            else -> text
        }
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle(m?.optString("title")?.takeIf { it.isNotEmpty() } ?: "相談")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setContentIntent(
                PendingIntent.getActivity(
                    context, (chatId ?: "chat").hashCode(), intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            )
            .setAutoCancel(true)
            // その会話を見ている間も出しはする（出さないことが続くと、FCM に優先度を下げられる）が、音は出さず、すぐ消す
            .apply { if (watching) setSilent(true).setTimeoutAfter(WATCHING_MS) }
            .build()
        NotificationManagerCompat.from(context).notify(chatId, ID, n)
    }

    private fun open(key: String?, box: String): JSONObject? = try {
        val raw = Base64.getDecoder().decode(box)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(Base64.getDecoder().decode(key!!), "AES"), GCMParameterSpec(128, raw, 0, 12))
        JSONObject(String(cipher.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8))
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    } catch (e: NullPointerException) {
        null
    } catch (e: JSONException) {
        null
    }
}
