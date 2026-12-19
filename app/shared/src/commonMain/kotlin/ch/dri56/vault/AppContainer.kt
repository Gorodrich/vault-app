package ch.dri56.vault

import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.db.VaultDatabase
import ch.dri56.vault.data.settings.SettingsRepository

/**
 * 部品を組み立てる場所（要件 4.1。DI のライブラリは使わない）。
 * Android では shared の androidMain にある createAppContainer() が作る。
 * Android 専用の部品（platform/ の SecretStore など）は、androidApp が createAppContainer へ引数で渡す。
 * Room などライブラリの型は shared の外に見せない（internal）。
 */
class AppContainer internal constructor(
    internal val database: VaultDatabase,
    internal val settings: SettingsRepository,
) {
    internal val api = VaultApi(settings)
}
