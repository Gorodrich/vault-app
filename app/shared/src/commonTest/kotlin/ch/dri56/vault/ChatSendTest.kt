package ch.dri56.vault

import ch.dri56.vault.data.api.ApiResult
import ch.dri56.vault.data.api.ChatApi
import ch.dri56.vault.data.api.ChatEvent
import ch.dri56.vault.data.api.ChatModel
import ch.dri56.vault.data.api.ChatView
import ch.dri56.vault.data.api.EndRemoteResponse
import ch.dri56.vault.data.api.RemoteResponse
import ch.dri56.vault.data.api.StopResponse
import ch.dri56.vault.data.api.UploadResult
import ch.dri56.vault.platform.PickedFile
import ch.dri56.vault.ui.chat.ChatViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 送る・止めるときの画面の動き（偽の API。応答と出力の列を試験から流す） */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatSendTest {
    private val dispatcher = StandardTestDispatcher()

    @BeforeTest
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun view(running: Boolean) =
        ChatView("c1", "題", status = if (running) "running" else "done", createdAt = "", updatedAt = "", running = running)

    private fun ev(seq: Int, kind: String, vararg data: Pair<String, String>) =
        ChatEvent(seq, kind, "", JsonObject(data.associate { (k, v) -> k to JsonPrimitive(v) }))

    private inner class FakeApi : ChatApi {
        var reply = CompletableDeferred<ApiResult<ChatView>>()
        val sent = mutableListOf<Pair<String, String>>()   // 文 と Idempotency-Key
        val tasks = mutableListOf<String?>()
        val models = mutableListOf<ChatModel>()
        val stream = Channel<ChatEvent>(Channel.UNLIMITED)
        var now = view(running = false)
        var stopped = true

        override suspend fun newChat(text: String, taskId: String?, model: ChatModel, key: String): ApiResult<ChatView> {
            sent += text to key
            tasks += taskId
            models += model
            return reply.await()
        }
        override suspend fun sendChatMessage(id: String, text: String, key: String) = newChat(text, null, ChatModel.Opus55, key)
        override suspend fun chat(id: String) = ApiResult.Ok(now)
        override fun chatEvents(id: String, after: Int): Flow<ChatEvent> = stream.consumeAsFlow()
        override suspend fun stopChat(id: String, key: String) = ApiResult.Ok(StopResponse(stopped = stopped, chat = now))
        override suspend fun upload(file: PickedFile) = ApiResult.Ok(UploadResult("/x/uploads/2026-12-22/ab/${file.name}", file.name, file.size))
        override suspend fun uploadThumb(ref: String): ByteArray? {
            asked += ref
            return null
        }
        val asked = mutableListOf<String>()
        override suspend fun startRemote(id: String): ApiResult<RemoteResponse> = error("使わない")
        override suspend fun endRemote(id: String, key: String): ApiResult<EndRemoteResponse> = error("使わない")
    }

    @Test
    fun showsMessageAtOnceAndReplacesItWithTheRealOne() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = ChatViewModel(api, null, null)
        vm.input = "相談"
        vm.send()
        // 応答の前から出ていて、入力欄は空いている
        assertEquals("相談", vm.outgoing)
        assertEquals("", vm.input)
        assertTrue(vm.sending)
        api.reply.complete(ApiResult.Ok(view(running = true)))
        testScheduler.advanceUntilIdle()
        assertFalse(vm.sending)
        assertTrue(vm.running)
        assertEquals("相談", vm.outgoing)   // 本物が届くまでは残す
        api.stream.send(ev(1, "user", "text" to "相談"))
        testScheduler.advanceUntilIdle()
        assertNull(vm.outgoing)
        assertEquals(1, vm.events.size)
        api.stream.send(ev(2, "end", "status" to "done"))
        api.stream.close()
        testScheduler.advanceUntilIdle()
        assertFalse(vm.running)
    }

    @Test
    fun failureRestoresDraftAndResendUsesSameKey() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = ChatViewModel(api, null, null)
        vm.attach(PickedFile("a.txt", "text/plain", ByteArray(3)))
        testScheduler.advanceUntilIdle()
        vm.input = "これ見て"
        vm.send()
        assertTrue(vm.attachments.isEmpty())
        api.reply.complete(ApiResult.Failure("つながらない", retryable = true))
        testScheduler.advanceUntilIdle()
        assertNull(vm.outgoing)
        assertEquals("これ見て", vm.input)
        assertEquals(listOf("a.txt"), vm.attachments.map { it.file.name })
        assertEquals("送信できませんでした: つながらない", vm.error)
        // 同じ文のまま送り直すと同じ鍵、書き足すと別の鍵
        api.reply = CompletableDeferred(ApiResult.Failure("つながらない", retryable = true))
        vm.send()
        testScheduler.advanceUntilIdle()
        assertEquals(api.sent[0], api.sent[1])
        vm.input += "。急ぎ"
        vm.send()
        testScheduler.advanceUntilIdle()
        assertNotEquals(api.sent[1].second, api.sent[2].second)
    }

    @Test
    fun textTypedWhileSendingIsKeptOnFailure() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = ChatViewModel(api, null, null)
        vm.input = "1つ目"
        vm.send()
        vm.input = "2つ目"
        api.reply.complete(ApiResult.Failure("つながらない"))
        testScheduler.advanceUntilIdle()
        assertEquals("1つ目\n2つ目", vm.input)
    }

    @Test
    fun thumbIsAskedOnceAndGoneOnesStayAsNames() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = ChatViewModel(api, null, null)
        vm.loadThumb("2026-12-22/ab12cd34")
        vm.loadThumb("2026-12-22/ab12cd34")
        assertFalse("2026-12-22/ab12cd34" in vm.thumbs)   // 読んでいる間
        testScheduler.advanceUntilIdle()
        vm.loadThumb("2026-12-22/ab12cd34")
        testScheduler.advanceUntilIdle()
        assertEquals(1, api.asked.size)
        assertTrue("2026-12-22/ab12cd34" in vm.thumbs)
        assertNull(vm.thumbs["2026-12-22/ab12cd34"])
    }

    @Test
    fun chosenTaskIsSentAndChangesTheKey() = runTest(dispatcher) {
        val api = FakeApi()
        val vm = ChatViewModel(api, null, null)
        assertTrue(vm.fresh)
        vm.input = "進め方"
        vm.send()
        assertFalse(vm.fresh)
        api.reply.complete(ApiResult.Failure("つながらない", retryable = true))
        testScheduler.advanceUntilIdle()
        assertTrue(vm.fresh)
        // 同じ文でも、タスクを選んだら別の頼みとして送る（前の頼みの応答が返らないように）
        vm.chooseTask("quiz03")
        vm.send()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(null, "quiz03"), api.tasks)
        assertNotEquals(api.sent[0].second, api.sent[1].second)
    }

    @Test
    fun modelIsRememberedAndFixedAfterSending() = runTest(dispatcher) {
        val api = FakeApi()
        val saved = mutableListOf<String>()
        val vm = ChatViewModel(api, null, null, loadModel = { "gemini" }, saveModel = { saved += it })
        testScheduler.advanceUntilIdle()
        assertEquals(ChatModel.Neon, vm.model)   // 前の版が覚えた相手
        vm.input = "相談"
        vm.send()
        api.reply.complete(ApiResult.Failure("つながらない", retryable = true))
        testScheduler.advanceUntilIdle()
        // モデルを替えたら、同じ文でも別の頼みとして送る
        vm.chooseModel(ChatModel.Sonnet56)
        api.reply = CompletableDeferred(ApiResult.Ok(view(running = true).copy(model = "claude-sonnet-5-6")))
        vm.send()
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(ChatModel.Neon, ChatModel.Sonnet56), api.models)
        assertNull(vm.error)
        assertNotEquals(api.sent[0].second, api.sent[1].second)
        vm.chooseModel(ChatModel.Helium)   // 送った後は変えられない
        testScheduler.advanceUntilIdle()
        assertFalse(vm.gemini)
        assertEquals(listOf("claude-sonnet-5-6"), saved)
    }

    @Test
    fun oldApiIgnoringTheModelIsTold() = runTest(dispatcher) {
        val api = FakeApi().apply { reply.complete(ApiResult.Ok(view(running = true))) }   // model を返さない
        val vm = ChatViewModel(api, null, null, loadModel = { "gemini-helium-high" })
        testScheduler.advanceUntilIdle()
        vm.input = "相談"
        vm.send()
        testScheduler.advanceUntilIdle()
        assertTrue(vm.error!!.contains("Gemini 4 Helium"))
        assertEquals("", vm.input)   // 送れてはいる
    }

    @Test
    fun geminiChatDoesNotContinueInClaude() = runTest(dispatcher) {
        val done = view(running = false).copy(sessionId = "s1")
        for (agent in listOf("claude", "gemini")) {
            val api = FakeApi().apply { now = done.copy(agent = agent); stream.close() }
            val vm = ChatViewModel(api, "c1", null)
            testScheduler.advanceUntilIdle()
            assertEquals(agent == "claude", vm.canContinueInClaude)
        }
    }

    @Test
    fun stoppingEndsWhenReplyEnds() = runTest(dispatcher) {
        val api = FakeApi().apply { now = view(running = true) }
        val vm = ChatViewModel(api, "c1", null)
        testScheduler.advanceUntilIdle()
        vm.stop()
        testScheduler.advanceUntilIdle()
        assertTrue(vm.stopping)
        api.now = view(running = false)
        api.stream.send(ev(1, "end", "status" to "stopped"))
        api.stream.close()
        testScheduler.advanceUntilIdle()
        assertFalse(vm.stopping)
        assertFalse(vm.running)
    }
}
