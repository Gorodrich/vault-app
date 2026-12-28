package ch.dri56.vault

import ch.dri56.vault.data.api.ChatView
import ch.dri56.vault.data.notify.finishedChats
import ch.dri56.vault.data.notify.replyText
import kotlin.test.Test
import kotlin.test.assertEquals

/** PC で、返事が終わった会話を見分ける（要件 4.58） */
class PollerTest {
    private fun chat(id: String, at: String, status: String = "done", role: String? = "assistant", remote: String? = null) =
        ChatView(id, id, status = status, createdAt = "0", updatedAt = at, running = status == "running", lastRole = role, remoteUrl = remote)

    private fun ids(before: List<ChatView>?, now: List<ChatView>) = finishedChats(before, now).map { it.id }

    @Test
    fun nothingOnTheFirstLook() = assertEquals(emptyList(), ids(null, listOf(chat("a", "1"))))

    @Test
    fun runningToDone() {
        assertEquals(listOf("a"), ids(listOf(chat("a", "1", "running", "user")), listOf(chat("a", "2"))))
        assertEquals(listOf("a"), ids(listOf(chat("a", "1", "running", "user")), listOf(chat("a", "2", "error"))))
    }

    @Test
    fun shortReplyBetweenLooks() {
        assertEquals(listOf("a", "b"), ids(listOf(chat("a", "1")), listOf(chat("a", "2"), chat("b", "2"))))
    }

    @Test
    fun quietOnes() {
        val before = listOf(chat("a", "1"), chat("b", "1", "running"), chat("c", "1", remote = "https://x"))
        // 変わらない・本人が止めた・Claude アプリから戻した
        assertEquals(emptyList(), ids(before, listOf(chat("a", "1"), chat("b", "2", "stopped"), chat("c", "2"))))
    }

    @Test
    fun text() {
        assertEquals("回答が届きました", replyText(chat("a", "1")))
        assertEquals("回答を生成できませんでした", replyText(chat("a", "1", "error")))
        assertEquals("はい", replyText(chat("a", "1").copy(lastPreview = "はい")))
    }
}
