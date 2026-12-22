package ch.dri56.vault.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap

/**
 * 端末で選んだ・共有されたファイル（中身を読み込んだもの）。添付と資料の受け口（要件 2節）で使う。
 * thumb は画像のときの小さな絵（送る前の添付に出す。画像でない・読めないときは null）
 */
class PickedFile(val name: String, val mime: String, val bytes: ByteArray, val thumb: ImageBitmap? = null) {
    val size: Int get() = bytes.size
}

/** ほかのアプリの「共有」から受け取ったもの（文字か、ファイルか。両方のこともある） */
class SharedContent(val text: String?, val file: PickedFile?, val error: String? = null)

/** ファイルを選ぶ画面（Android の実装は androidApp/files/）。添付の 📎 で使う */
interface FilePicker {
    /** 押したら選ぶ画面を開く関数を返す。選んだら onPicked（やめたら null、読めなければ error） */
    @Composable
    fun rememberLauncher(onPicked: (PickedFile?, String?) -> Unit): () -> Unit
}

/** 添付・資料として送れる大きさの上限（API の routers/files.py の MAX_BYTES と同じ） */
const val MAX_FILE_BYTES = 50 * 1024 * 1024
