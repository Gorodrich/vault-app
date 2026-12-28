package ch.dri56.vault

import ch.dri56.vault.data.update.isNewer
import ch.dri56.vault.data.update.parseRelease
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdateParseTest {
    private val text = """{"tag_name":"v0.1.74","body":"- 直した\n","draft":false,"assets":[
        {"name":"vault-0.1.74.apk","size":10,"digest":"sha256:ab","browser_download_url":"https://x/a.apk","id":1},
        {"name":"Vault-0.1.74.msi","size":20,"digest":null,"browser_download_url":"https://x/a.msi"}]}"""

    @Test
    fun picksTheFileForThisDevice() {
        val apk = parseRelease(text, ".apk")!!
        assertEquals(listOf("0.1.74", "- 直した", "vault-0.1.74.apk", "ab"), listOf(apk.version, apk.notes, apk.fileName, apk.sha256))
        assertNull(parseRelease(text, ".msi")!!.sha256)
        assertNull(parseRelease(text, ".deb"))
    }

    @Test
    fun comparesAsNumbers() {
        assertTrue(isNewer("0.1.100", "0.1.99"))
        assertTrue(isNewer("0.2", "0.1.99"))
        assertFalse(isNewer("0.1.73", "0.1.73"))
        assertFalse(isNewer("0.1.72", "0.1.73"))
    }
}
