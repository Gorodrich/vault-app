package ch.dri56.vault.data.db

import androidx.room3.Room
import java.io.File

internal fun createVaultDatabase(dataDir: File): VaultDatabase =
    buildVaultDatabase(Room.databaseBuilder<VaultDatabase>(name = File(dataDir, "vault.db").absolutePath))
