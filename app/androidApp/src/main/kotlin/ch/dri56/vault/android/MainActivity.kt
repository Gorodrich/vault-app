package ch.dri56.vault.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import ch.dri56.vault.App
import ch.dri56.vault.android.notify.AndroidBlockAlarms

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as VaultApplication).container
        // 共有の受け口（ShareActivity）の「相談する」から開いたとき。戻ると、共有した元のアプリに戻る
        val fromShare = intent?.getBooleanExtra(EXTRA_SHARE, false) == true
        // 夜の締めの声かけの通知から開いた（要件 4.29）
        if (savedInstanceState == null) openFromNotification(intent)
        setContent { App(container, fromShare = fromShare, onExit = ::finish) }
    }

    /** アプリが開いている間に通知をタップしたとき */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openFromNotification(intent)
    }

    private fun openFromNotification(intent: Intent?) {
        if (intent?.getStringExtra(AndroidBlockAlarms.EXTRA_OPEN) == "night") {
            intent.removeExtra(AndroidBlockAlarms.EXTRA_OPEN)
            (application as VaultApplication).container.pendingOpenNight.value = true
        }
    }

    companion object {
        /** true なら、共有で受け取ったもの（container.pendingShare）を入れた新しい相談だけを開く */
        const val EXTRA_SHARE = "share"
    }
}
