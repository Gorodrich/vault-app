package ch.dri56.vault.desktop

import ch.dri56.vault.platform.SecretStore
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.Win32Exception
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * サービストークンの暗号化の PC の側。中身は Android と同じ AES 256 ビットの GCM で、鍵を1つのファイルに置く。
 * - Windows: 鍵のファイルを DPAPI で包む。同じ PC の同じ利用者でないと開けない
 * - Linux: 本人だけが読めるファイル（600）にする。キーリングは、ない・閉じている環境があるので頼らない
 * 保存する形は Android と同じ: Base64( IV の長さ 1 バイト ＋ IV ＋ 暗号文と認証タグ )
 */
internal class KeyFileSecretStore(dir: File) : SecretStore {
    private val file = File(dir, "secret.key")
    private var cached: SecretKeySpec? = null

    override fun encrypt(plain: String): String {
        val iv = ByteArray(IV_BYTES).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(TAG_BITS, iv))
        return Base64.getEncoder().encodeToString(byteArrayOf(iv.size.toByte()) + iv + cipher.doFinal(plain.toByteArray()))
    }

    override fun decrypt(sealed: String): String? = try {
        val bytes = Base64.getDecoder().decode(sealed)
        val end = 1 + bytes[0]
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, existing() ?: return null, GCMParameterSpec(TAG_BITS, bytes.copyOfRange(1, end)))
        String(cipher.doFinal(bytes, end, bytes.size - end))
    } catch (_: GeneralSecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IndexOutOfBoundsException) {
        null
    }

    @Synchronized
    private fun existing(): SecretKeySpec? {
        cached?.let { return it }
        if (!file.exists()) return null
        val raw = try {
            file.readBytes().let { if (isWindows) Crypt32Util.cryptUnprotectData(it) else it }
        } catch (_: Win32Exception) {
            return null   // ほかの PC・利用者のファイル。設定し直してもらう
        }
        return if (raw.size == KEY_BYTES) SecretKeySpec(raw, "AES").also { cached = it } else null
    }

    @Synchronized
    private fun key(): SecretKeySpec = existing() ?: run {
        val raw = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
        // 書いている途中で落ちても、壊れた鍵を残さない
        val tmp = File(file.path + ".tmp").toPath()
        Files.deleteIfExists(tmp)
        if (isWindows) Files.write(tmp, Crypt32Util.cryptProtectData(raw))
        else {
            Files.createFile(tmp, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            Files.write(tmp, raw)
        }
        Files.move(tmp, file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        SecretKeySpec(raw, "AES").also { cached = it }
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_BITS = 128
        const val IV_BYTES = 12
        const val KEY_BYTES = 32
    }
}
