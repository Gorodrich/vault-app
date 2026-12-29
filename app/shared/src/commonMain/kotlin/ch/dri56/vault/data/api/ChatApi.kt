package ch.dri56.vault.data.api

import ch.dri56.vault.platform.PickedFile
import kotlinx.coroutines.flow.Flow

/** 1つの会話（チャット）の画面が使う API。画面の動きを、本物の API なしで試せるように VaultApi から分けた */
interface ChatApi {
    suspend fun chat(id: String): ApiResult<ChatView>
    suspend fun newChat(text: String, taskId: String?, model: ChatModel, key: String): ApiResult<ChatView>
    suspend fun sendChatMessage(id: String, text: String, key: String): ApiResult<ChatView>
    suspend fun stopChat(id: String, key: String): ApiResult<StopResponse>
    suspend fun startRemote(id: String): ApiResult<RemoteResponse>
    suspend fun endRemote(id: String, key: String): ApiResult<EndRemoteResponse>
    fun chatEvents(id: String, after: Int): Flow<ChatEvent>
    suspend fun upload(file: PickedFile): ApiResult<UploadResult>

    /** 送った画像の小さな絵（JPEG）。[ref] は「日付/置き場」。消えた・画像でない・つながらないときは null */
    suspend fun uploadThumb(ref: String): ByteArray?
}
