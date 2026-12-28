package ch.dri56.vault.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.core.FileStorage
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesFileSerializer
import java.io.File

internal fun createSettingsDataStore(dataDir: File): DataStore<Preferences> =
    createDataStore(FileStorage(serializer = PreferencesFileSerializer, produceFile = { File(dataDir, SETTINGS_FILE_NAME) }))
