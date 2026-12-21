package ch.dri56.vault

import android.content.Context
import ch.dri56.vault.data.db.createVaultDatabase
import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.data.settings.createSettingsDataStore
import ch.dri56.vault.platform.BlockAlarms
import ch.dri56.vault.platform.CalendarAuth
import ch.dri56.vault.platform.FilePicker
import ch.dri56.vault.platform.OutboxScheduler
import ch.dri56.vault.platform.SecretStore

/** 1つのアプリで1回だけ呼ぶ（DataStore は同じファイルに2つ作ると壊れる） */
fun createAppContainer(
    context: Context,
    secretStore: SecretStore,
    outboxScheduler: OutboxScheduler,
    filePicker: FilePicker,
    calendarAuth: CalendarAuth,
    blockAlarms: BlockAlarms,
): AppContainer =
    AppContainer(
        database = createVaultDatabase(context),
        settings = SettingsRepository(createSettingsDataStore(context), secretStore),
        outboxScheduler = outboxScheduler,
        filePicker = filePicker,
        calendarAuth = calendarAuth,
        blockAlarms = blockAlarms,
    )
