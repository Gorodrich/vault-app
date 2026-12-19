package ch.dri56.vault.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.FileStorage
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferencesFileSerializer

/** Android 公式の「Set up DataStore for KMP」の Android の書き方 */
internal fun createSettingsDataStore(context: Context): DataStore<Preferences> =
    createDataStore(
        storage = FileStorage(
            serializer = PreferencesFileSerializer,
            produceFile = { context.applicationContext.filesDir.resolve(SETTINGS_FILE_NAME) },
        ),
    )
