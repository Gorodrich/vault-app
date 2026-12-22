package ch.dri56.vault.android

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import ch.dri56.vault.android.files.readShare
import ch.dri56.vault.platform.SharedContent
import ch.dri56.vault.ui.share.ShareSheet
import kotlinx.coroutines.launch

/**
 * 共有の受け口（要件 4.45）。地が透明の画面で、共有した元のアプリの上にシートだけを出す。閉じると元のアプリに戻る。
 * 回転や明暗の切り替えで作り直さない（manifest の configChanges）ので、受け取ったものと結果はここに持つ
 */
class ShareActivity : ComponentActivity() {
    private var content by mutableStateOf<SharedContent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val container = (application as VaultApplication).container
        lifecycleScope.launch { content = readShare(this@ShareActivity, intent) ?: SharedContent(null, null) }
        setContent {
            ShareSheet(
                container,
                content,
                onConsult = {
                    container.pendingShare.value = content
                    startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SHARE, true))
                    finish()
                },
                onFinished = ::finish,
            )
        }
    }
}
