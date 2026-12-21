package ch.dri56.vault.android

import android.app.Application
import ch.dri56.vault.AppContainer
import ch.dri56.vault.android.calendar.AndroidCalendarAuth
import ch.dri56.vault.android.files.AndroidFilePicker
import ch.dri56.vault.android.notify.AndroidBlockAlarms
import ch.dri56.vault.android.secure.KeystoreSecretStore
import ch.dri56.vault.android.work.WorkManagerOutboxScheduler
import ch.dri56.vault.createAppContainer

class VaultApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = createAppContainer(this, KeystoreSecretStore(), WorkManagerOutboxScheduler(this), AndroidFilePicker(), AndroidCalendarAuth(this), AndroidBlockAlarms(this))
        AndroidBlockAlarms.ensureChannel(this)
    }
}
