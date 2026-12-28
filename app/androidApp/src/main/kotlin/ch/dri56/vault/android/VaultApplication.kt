package ch.dri56.vault.android

import android.app.Application
import ch.dri56.vault.AppContainer
import ch.dri56.vault.android.files.AndroidFilePicker
import ch.dri56.vault.android.location.AndroidLocation
import ch.dri56.vault.android.notify.AndroidBlockAlarms
import ch.dri56.vault.android.push.AndroidPushPlatform
import ch.dri56.vault.android.push.ChatNotifier
import ch.dri56.vault.android.secure.KeystoreSecretStore
import ch.dri56.vault.android.update.AndroidUpdates
import ch.dri56.vault.android.work.WorkManagerOutboxScheduler
import ch.dri56.vault.createAppContainer

class VaultApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = createAppContainer(this, KeystoreSecretStore(), WorkManagerOutboxScheduler(this), AndroidFilePicker(), AndroidBlockAlarms(this), AndroidPushPlatform(this), AndroidLocation(this), AndroidUpdates(this))
        AndroidBlockAlarms.ensureChannel(this)
        ChatNotifier.ensureChannel(this)
    }
}
