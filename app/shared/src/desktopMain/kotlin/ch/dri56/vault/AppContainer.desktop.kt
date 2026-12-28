package ch.dri56.vault

import ch.dri56.vault.data.db.createVaultDatabase
import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.data.settings.createSettingsDataStore
import ch.dri56.vault.platform.BlockAlarms
import ch.dri56.vault.platform.FilePicker
import ch.dri56.vault.platform.LocationPlatform
import ch.dri56.vault.platform.OutboxScheduler
import ch.dri56.vault.platform.PushPlatform
import ch.dri56.vault.platform.SecretStore
import ch.dri56.vault.platform.UpdatePlatform
import java.io.File

/** 1つのフォルダ [dataDir] につき1回だけ呼ぶ（DataStore は同じファイルに2つ作ると壊れる。二重の起動は desktopApp が防ぐ） */
fun createAppContainer(
    dataDir: File,
    secretStore: SecretStore,
    outboxScheduler: OutboxScheduler,
    filePicker: FilePicker,
    blockAlarms: BlockAlarms,
    pushPlatform: PushPlatform,
    location: LocationPlatform,
    updates: UpdatePlatform,
): AppContainer =
    AppContainer(
        database = createVaultDatabase(dataDir),
        settings = SettingsRepository(createSettingsDataStore(dataDir), secretStore),
        outboxScheduler = outboxScheduler,
        filePicker = filePicker,
        blockAlarms = blockAlarms,
        pushPlatform = pushPlatform,
        location = location,
        updates = updates,
    )
