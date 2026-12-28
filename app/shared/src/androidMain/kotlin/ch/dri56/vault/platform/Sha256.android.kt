package ch.dri56.vault.platform

import java.security.MessageDigest

internal actual class Sha256 {
    private val md = MessageDigest.getInstance("SHA-256")
    actual fun update(bytes: ByteArray, length: Int) = md.update(bytes, 0, length)
    actual fun hex(): String = md.digest().joinToString("") { "%02x".format(it) }
}
