package ch.dri56.vault.data.db

import android.content.Context
import androidx.room3.Room

/** Room の型は shared の外に出さない */
internal fun createVaultDatabase(context: Context): VaultDatabase {
    val appContext = context.applicationContext
    val dbFile = appContext.getDatabasePath("vault.db")
    return buildVaultDatabase(
        Room.databaseBuilder<VaultDatabase>(context = appContext, name = dbFile.absolutePath),
    )
}
