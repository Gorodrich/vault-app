package ch.dri56.vault.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import ch.dri56.vault.App
import ch.dri56.vault.android.files.readShare
import ch.dri56.vault.android.notify.AndroidBlockAlarms
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as VaultApplication).container
        // 共有から開いたとき（作り直し＝画面の回転などのときは、もう受け取っているので読まない）
        val fromShare = intent?.action == Intent.ACTION_SEND
        if (fromShare && savedInstanceState == null) {
            lifecycleScope.launch { container.pendingShare.value = readShare(this@MainActivity, intent) }
        }
        // 夜の締めの声かけの通知から開いた（要件 4.29）
        if (savedInstanceState == null) openFromNotification(intent)
        // 共有から開いた画面は、共有の受け口を終えたら閉じて、共有した元のアプリに戻る
        setContent { App(container, onShareFinished = { if (fromShare) finish() }) }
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
}
