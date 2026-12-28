package ch.dri56.vault.data.notify

import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.ChatView
import ch.dri56.vault.data.api.VaultApi
import ch.dri56.vault.data.settings.SettingsRepository
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** 返事を作っている会話があるとき・ないときの、見に行く間隔 */
private const val BUSY_MS = 10_000L
private const val IDLE_MS = 60_000L
private const val BLOCKS_MS = 3 * 60_000L

/**
 * 前に見たときから、返事が終わった会話。[before] が null（はじめて見た）なら何もない。
 * 短い返事は、見に行く間に始まって終わることがあるので、動いた時刻（updatedAt）と最後の発言でも見分ける
 */
internal fun finishedChats(before: List<ChatView>?, now: List<ChatView>): List<ChatView> {
    if (before == null) return emptyList()
    val old = before.associateBy { it.id }
    return now.filter { c ->
        val was = old[c.id]
        !c.running && c.remoteUrl == null && c.status in setOf("done", "error") && when {
            was?.running == true -> true
            c.status == "error" -> was?.updatedAt != c.updatedAt
            else -> c.lastRole == "assistant" && was?.updatedAt != c.updatedAt && was?.remoteUrl == null
        }
    }
}

/** 通知の本文（Android の相談の返事の通知と同じ言い方） */
internal fun replyText(c: ChatView): String = when {
    c.status == "error" -> "回答を生成できませんでした"
    c.lastPreview.isNullOrBlank() -> "回答が届きました"
    else -> c.lastPreview
}

/** プッシュ通知（FCM）が使えない PC で、代わりに API を見に行く（要件 4.58） */
internal class Poller(
    private val settings: SettingsRepository,
    private val api: VaultApi,
    private val push: PushRegistrar,
    private val refreshBlocks: suspend () -> Boolean,
) {
    suspend fun run(onReply: (id: String, title: String, text: String) -> Unit): Unit = coroutineScope {
        launch {
            settings.blockNotify.distinctUntilChanged().collectLatest { on ->
                while (on) {
                    refreshBlocks()
                    delay(BLOCKS_MS)
                }
            }
        }
        launch {
            settings.chatNotify.distinctUntilChanged().collectLatest { on ->
                var before: List<ChatView>? = null
                while (on) {
                    (api.chats() as? ApiResult.Ok)?.value?.chats?.let { now ->
                        // いま見ている会話は知らせない
                        finishedChats(before, now).filter { it.id != push.visibleChat }.forEach { onReply(it.id, it.title, replyText(it)) }
                        before = now
                    }
                    delay(if (before.orEmpty().any { it.running }) BUSY_MS else IDLE_MS)
                }
            }
        }
    }
}
