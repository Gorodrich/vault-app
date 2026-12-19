package ch.dri56.vault

import android.content.Context
import ch.dri56.vault.data.db.createVaultDatabase

fun createAppContainer(context: Context): AppContainer =
    AppContainer(
        database = createVaultDatabase(context),
    )
