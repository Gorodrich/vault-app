package ch.dri56.vault

import ch.dri56.vault.data.settings.SettingsRepository
import ch.dri56.vault.data.settings.createSettingsDataStore
import ch.dri56.vault.data.update.AppUpdater
import ch.dri56.vault.data.update.UpdateStep
import ch.dri56.vault.platform.SecretStore
import ch.dri56.vault.platform.UpdatePlatform
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

internal class FakeUpdates(override val version: String? = "0.1.73") : UpdatePlatform {
    override val suffix = ".msi"
    override val folder: String = File(Files.createTempDirectory("vault-up").toFile(), "updates").path
    override val canCancelInstall = false
    var installed: ByteArray? = null
    var problem: String? = null
    override fun prepare() = problem
    override suspend fun install(path: String): String {
        installed = File(path).readBytes()
        return "入れた"
    }
}

/** GitHub の代わりの小さなサーバーで、確認からダウンロードまでを通す */
class UpdaterTest {
    private val file = ByteArray(300_000) { (it % 251).toByte() }
    private var digest = "sha256:" + MessageDigest.getInstance("SHA-256").digest(file).joinToString("") { "%02x".format(it) }
    private var status = 200
    private var hits = 0
    private var now = 1_000_000_000L
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/latest") { x ->
            hits++
            val b = """{"tag_name":"v0.1.74","body":"x","assets":[{"name":"Vault-0.1.74.msi","size":${file.size},"digest":"$digest","browser_download_url":"${base()}/moved"}]}""".encodeToByteArray()
            x.sendResponseHeaders(status, b.size.toLong()); x.responseBody.use { it.write(b) }
        }
        createContext("/moved") { x -> x.responseHeaders.add("Location", "/file"); x.sendResponseHeaders(302, -1); x.close() }
        createContext("/file") { x -> x.sendResponseHeaders(200, file.size.toLong()); x.responseBody.use { it.write(file) } }
        start()
    }
    private fun base() = "http://127.0.0.1:${server.address.port}"
    private val settings = SettingsRepository(
        createSettingsDataStore(Files.createTempDirectory("vault-up").toFile()),
        object : SecretStore { override fun encrypt(plain: String) = plain; override fun decrypt(sealed: String) = sealed },
    )
    private fun updater(p: UpdatePlatform) = AppUpdater(settings, p, CoroutineScope(SupervisorJob() + Dispatchers.Default), base() + "/latest") { now }
    private suspend fun AppUpdater.idle() = withTimeout(10_000) { state.first { it.step == UpdateStep.Idle } }

    @AfterTest
    fun stop() = server.stop(0)

    @Test
    fun looksOnceADayAndRemembers() = runBlocking {
        updater(FakeUpdates()).autoCheck()
        // 開き直しても、読みに行かずに出す
        val again = updater(FakeUpdates()).apply { autoCheck() }
        assertEquals("0.1.74", again.state.value.release?.version)
        assertEquals(1, hits)
        now += 24 * 60 * 60_000L
        again.autoCheck()
        assertEquals(2, hits)
        // 更新した後は出さない
        assertNull(updater(FakeUpdates("0.1.74")).apply { autoCheck() }.state.value.release)
    }

    @Test
    fun downloadsAndChecksTheFile() = runBlocking {
        val p = FakeUpdates()
        val u = updater(p).apply { autoCheck(); install() }
        assertEquals("入れた", u.idle().message)
        assertContentEquals(file, p.installed)
        assertTrue(File(p.folder).list()!!.isEmpty())
    }

    @Test
    fun refusesABrokenFile() = runBlocking {
        digest = "sha256:" + "0".repeat(64)
        val p = FakeUpdates()
        val u = updater(p).apply { autoCheck(); install() }
        assertTrue("壊れている" in u.idle().message!!)
        assertNull(p.installed)
    }

    @Test
    fun asksForPermissionBeforeDownloading() = runBlocking {
        val p = FakeUpdates().apply { problem = "許可して" }
        val u = updater(p).apply { autoCheck(); install() }
        assertEquals("許可して", u.state.value.message)
        assertNull(p.installed)
    }

    @Test
    fun failuresAreSilentOnlyWhenAutomatic() = runBlocking {
        status = 403
        val u = updater(FakeUpdates()).apply { autoCheck() }
        assertNull(u.state.value.message)
        u.check()
        assertTrue("上限" in u.idle().message!!)
        assertFalse(u.state.value.busy)
    }
}
