package ch.dri56.vault.platform

/**
 * 送信待ちを、ネットにつながったときに送るよう頼む（要件 4.1）。
 * Android では androidApp/work/ の実装（WorkManager の一度きりの作業。ネットワークの条件つき）を createAppContainer に渡す。
 * 送る中身は AppContainer.sendOutbox() が持つ。
 */
interface OutboxScheduler {
    fun scheduleWhenOnline()
}
