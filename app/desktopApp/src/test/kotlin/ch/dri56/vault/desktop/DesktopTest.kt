package ch.dri56.vault.desktop

import ch.dri56.vault.platform.BlockAlarm
import ch.dri56.vault.platform.ExpiryAlarm
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.time.OffsetDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopTest {
    private val dir: File = Files.createTempDirectory("vault-test").toFile()
    private fun at(t: String) = OffsetDateTime.parse("2026-12-${t}:00+09:00").toInstant().toEpochMilli()
    private var now = at("22T10:00")
    private val out = mutableListOf<Notice>()
    private fun alarms() = DesktopAlarms(dir, { now }) { out += it }

    @Test
    fun secretsSurviveARestart() {
        val sealed = KeyFileSecretStore(dir).encrypt("秘密 abc")
        assertFalse("abc" in sealed)
        assertNotEquals(sealed, KeyFileSecretStore(dir).encrypt("秘密 abc"))
        assertEquals("秘密 abc", KeyFileSecretStore(dir).decrypt(sealed))
        assertNull(KeyFileSecretStore(dir).decrypt("こわれた"))
        // 鍵がなくなったら、設定し直してもらう
        assertNull(KeyFileSecretStore(Files.createTempDirectory("vault-test").toFile()).decrypt(sealed))
    }

    @Test
    fun blockStartsOnceAndNotAfterALongSleep() {
        val a = alarms()
        a.replaceAll(listOf(BlockAlarm("a", "甲", at("22T10:30"), "本文"), BlockAlarm("b", "乙", at("22T12:00"), "")))
        a.tick()
        assertEquals(0, out.size)
        now = at("22T10:30")
        a.tick(); a.tick()
        assertEquals(listOf("▶ 甲"), out.map { it.title })
        now = at("22T15:00")   // スリープしていた
        a.tick()
        assertEquals(1, out.size)
    }

    @Test
    fun nightReminderSkipsAClosedDay() {
        val a = alarms()
        a.setNightReminder(22, 30)
        now = at("22T22:30"); a.tick(); a.tick()
        assertEquals(listOf(Open.Night), out.map { it.open })
        a.markNightDone("2026-12-23")
        now = at("23T22:30"); a.tick()
        assertEquals(1, out.size)
        now = at("24T22:30"); a.tick()
        assertEquals(2, out.size)
        a.setNightReminder(null)
        now = at("25T22:30"); a.tick()
        assertEquals(2, out.size)
    }

    @Test
    fun nightAfterMidnightBelongsToTheDayBefore() {
        val a = alarms()
        a.setNightReminder(0, 30)
        a.markNightDone("2026-12-22")
        now = at("23T00:30"); a.tick()
        assertEquals(0, out.size)
    }

    @Test
    fun firedExpiryIsRemembered() {
        val a = alarms()
        a.replaceExpiry(listOf(ExpiryAlarm("token-30", "題", "文", at("23T09:00"), "2027-01-22")))
        now = at("23T13:00"); a.tick()   // 遅れても出す
        assertEquals(1, out.size)
        assertEquals(mapOf("token-30" to "2027-01-22"), alarms().expiryFired())
    }

    @Test
    fun pickedFileKeepsNameAndRefusesFolders() {
        val f = File(dir, "メモ.txt").apply { writeText("abc") }
        val p = readFile(f)
        assertEquals("メモ.txt" to 3, p.name to p.size)
        assertTrue(runCatching { readFile(dir) }.isFailure)
    }

    @Test
    fun secondInstanceCallsTheFirst() {
        val shown = CountDownLatch(1)
        assertTrue(SingleInstance(dir).acquire { shown.countDown() })
        // GC のあとも、ロックを持ち続ける（同じ JVM の中では、持っている間の tryLock は例外になる）
        repeat(3) { System.gc(); Thread.sleep(50) }
        assertFailsWith<OverlappingFileLockException> {
            FileChannel.open(File(dir, "app.lock").toPath(), StandardOpenOption.WRITE).use { it.tryLock() }
        }
        java.nio.channels.SocketChannel.open(java.net.UnixDomainSocketAddress.of(File(dir, "app.sock").toPath())).close()
        assertTrue(shown.await(3, TimeUnit.SECONDS))
    }
}
