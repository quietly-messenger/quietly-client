package org.quietly.client.lock

import org.quietly.client.crypto.JnaQuietlyCrypto
import org.quietly.client.db.DatabaseException
import org.quietly.client.db.JdbcDatabase
import org.quietly.client.db.Schema
import org.quietly.client.db.SqlDatabase
import org.quietly.client.db.SqlDatabases
import org.quietly.client.lock.AppLock.Answer
import org.quietly.client.lock.AppLock.State
import java.nio.file.Files
import java.nio.file.Path
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppLockTest {
    private class Keys(val map: MutableMap<String, Pair<ByteArray, Boolean>> = mutableMapOf()) : PhoneKeys {
        var failCreateAfter = Int.MAX_VALUE
        override val countedInHardware = true
        private fun n(a: ByteArray) = a.joinToString("") { "%02x".format(it) }
        override fun create(alias: ByteArray, key: ByteArray, once: Boolean) {
            if (failCreateAfter-- <= 0) throw java.security.KeyStoreException("stopped")
            map[n(alias)] = key.copyOf() to once
        }
        override fun hmac(alias: ByteArray, data: ByteArray): ByteArray? {
            val (key, once) = map[n(alias)] ?: return null
            if (once) map.remove(n(alias))
            return Sealing.hmac(key, data)
        }
        override fun delete(alias: ByteArray) {
            map.remove(n(alias))
        }
        override fun aliases() = map.keys.map { h -> h.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }
    }

    private class Finger : BiometricKeys {
        val map = mutableMapOf<String, ByteArray>()
        private fun n(a: ByteArray) = a.joinToString(",")
        override val possible = true
        override fun wrap(alias: ByteArray, dek: ByteArray): ByteArray {
            val key = Sealing.bytes(32).also { map[n(alias)] = it }
            return Sealing.seal(key, dek, alias)
        }
        override fun cipher(alias: ByteArray): Cipher? = map[n(alias)]?.let { Cipher.getInstance("AES").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(it, "AES")) } }
        override fun unwrap(alias: ByteArray, cipher: Cipher, wrapped: ByteArray) = map[n(alias)]?.let { Sealing.open(it, wrapped, alias) }
        override fun delete(alias: ByteArray) {
            map.remove(n(alias))
        }
        override fun aliases() = map.keys.map { k -> k.split(",").map { it.toByte() }.toByteArray() }
    }

    private class Time(var boot: Int = 1, var ms: Long = 1000) : LockClock {
        override fun boot() = boot
        override fun elapsed() = ms
    }

    private class Databases : SqlDatabases {
        var fail = false
        override fun open(path: String, key: ByteArray): SqlDatabase {
            if (fail) throw DatabaseException("the disk is full")
            return JdbcDatabase.open(path, key).also(Schema::migrate)
        }
    }

    private val crypto = JnaQuietlyCrypto.load()
    private val root: Path = Files.createTempDirectory("quietly-lock")
    private val folder = root.resolve("data")
    private val keys = Keys()
    private val finger = Finger()
    private val time = Time()
    private val databases = Databases()
    private val weak = Stretch(16 * 1024, 1, 1)
    private val open = mutableListOf<AppLock>()
    private var closings = 0

    private fun lock(phone: Boolean) = AppLock(
        folder, databases, crypto::argon2id, time, keys.takeIf { phone }, finger.takeIf { phone },
        object : AppLock.Events {
            override fun closing() {
                closings++
            }
        },
        weak, weak,
    ).also(open::add)

    @AfterTest
    fun cleanUp() {
        open.forEach { it.database?.close() }
        Thread.sleep(50)
        DurableFiles.deleteTree(root)
    }

    private fun phone(pin: String = "274913"): AppLock = lock(true).apply {
        assertEquals(State.EMPTY, start())
        begin().execute("INSERT INTO settings (key, value) VALUES ('hello', 'world')")
        assertTrue(setPin(pin, text = false))
        finishSetup()
    }

    private fun computer(): AppLock = lock(false).apply {
        assertEquals(State.EMPTY, start())
        begin().execute("INSERT INTO settings (key, value) VALUES ('hello', 'world')")
        assertTrue(setPassphrase("correct horse battery"))
        assertTrue(setPin("274913", text = false))
        finishSetup()
    }

    private fun AppLock.content() = database!!.query("SELECT value FROM settings WHERE key = 'hello'") { it.text(0) }.single()

    /** The same files and keys in a new process. */
    private fun restart(old: AppLock, phone: Boolean = true): AppLock {
        old.database?.close()
        return lock(phone)
    }

    private fun remains() = if (!root.exists()) emptyList() else root.listDirectoryEntries().map { it.name }

    private fun assertErased(a: AppLock) {
        assertEquals(State.EMPTY, a.state)
        assertNull(a.database)
        assertTrue(keys.map.isEmpty() && finger.map.isEmpty())
        assertFalse(folder.exists())
        assertEquals(State.EMPTY, restart(a).start())
        for (i in 1..100) if (remains().isNotEmpty()) Thread.sleep(20)
        assertEquals(emptyList(), remains())
    }

    // ---- phone ----

    @Test
    fun theRightPinOpensAndEveryUsedKeyIsReplaced() {
        var a = phone()
        a.lock()
        assertEquals(1, closings)
        assertEquals(Answer.WRONG, a.unlock("111111"))
        assertEquals(Answer.WRONG, a.unlock("111112"))
        assertEquals(8, keys.map.size)
        assertEquals(Answer.OK, a.unlock("274913"))
        assertEquals("world", a.content())
        assertEquals(10, keys.map.size)
        assertEquals(0, a.wrongTries)
        a = restart(a)
        assertEquals(State.LOCKED, a.start())
        assertEquals(Answer.OK, a.unlock("274913"))
        assertEquals("world", a.content())
    }

    @Test
    fun waitsGrowAndTheTenthWrongTryErases() {
        val a = phone()
        a.lock()
        val waits = listOf(0, 0, 0, 30, 60, 300, 900, 3600, 10800)
        for ((i, w) in waits.withIndex()) {
            assertEquals(Answer.WRONG, a.unlock("00000$i"))
            if (w > 0) {
                assertEquals(Answer.WAIT, a.unlock("274913"))
                time.ms += w * 1000L - 1
                assertEquals(Answer.WAIT, a.unlock("274913"))
                time.ms += 1
            }
        }
        assertEquals(Answer.ERASED, a.unlock("999999"))
        assertErased(a)
    }

    @Test
    fun aRestartBeginsTheWaitAgainAndKeepsTheCount() {
        var a = phone()
        a.lock()
        repeat(5) {
            time.ms += 100_000
            a.unlock("000000")
        }
        time.boot++
        time.ms = 5
        a = restart(a)
        a.start()
        assertEquals(5, a.wrongTries)
        assertEquals(Answer.WAIT, a.unlock("274913"))
        time.ms += 60_000
        assertEquals(Answer.OK, a.unlock("274913"))
    }

    @Test
    fun puttingBackTheCounterGivesNoMoreTriesThanKeys() {
        var a = phone()
        a.lock()
        var tries = 0
        while (true) {
            folder.resolve("tries").let { if (it.exists()) Files.delete(it) }
            a = restart(a)
            if (a.start() == State.EMPTY) break
            tries++
            if (a.unlock("000000") == Answer.ERASED) break
        }
        assertEquals(10, tries)
        assertErased(a)
    }

    @Test
    fun theErasePinErasesEverywhere() {
        for (inside in listOf(false, true)) {
            val a = phone()
            assertEquals(Answer.OK, a.confirm("274913"))
            a.setErase("508162", null)
            Files.createDirectories(a.attachments)
            a.attachments.resolve("photo").writeBytes(ByteArray(10))
            if (!inside) a.lock()
            assertEquals(Answer.ERASED, if (inside) a.confirm("508162") else a.unlock("508162"))
            assertErased(a)
        }
    }

    @Test
    fun theErasePinSurvivesAWrongTryAndAChangeOfThePin() {
        val a = phone()
        a.setErase("508162", null)
        assertFalse(a.setPin("508162", false))
        assertTrue(a.setPin("600613", false))
        a.lock()
        assertEquals(Answer.WRONG, a.unlock("274913"))
        assertEquals(Answer.OK, a.unlock("600613"))
        assertTrue(a.hasErasePin)
        a.clearErase()
        a.lock()
        assertEquals(Answer.WRONG, a.unlock("508162"))
        assertEquals(Answer.OK, a.unlock("600613"))
        a.setErase("508162", null)
        a.lock()
        a.unlock("1")
        assertEquals(Answer.ERASED, a.unlock("508162"))
    }

    @Test
    fun theFileDoesNotShowWhetherThereIsAnErasePin() {
        val a = phone()
        val before = folder.resolve("lock").readBytes()
        a.setErase("508162", null)
        val after = folder.resolve("lock").readBytes()
        assertEquals(before.size, after.size)
        // Opening with a used pair replaces alias and both slots of that pair and nothing else.
        a.lock()
        assertEquals(Answer.OK, a.unlock("274913"))
        val opened = LockFile.decode(folder.resolve("lock").readBytes())!!
        val earlier = LockFile.decode(after)!!
        for (i in 0..9) {
            val same = opened.pairs[i].slots.zip(earlier.pairs[i].slots).count { (x, y) -> x.contentEquals(y) }
            assertEquals(if (i == 0) 0 else 2, same)
        }
    }

    @Test
    fun threeWrongAnswersInsideLockTheAppAndCount() {
        val a = phone()
        assertTrue(a.setFinger(true))
        assertEquals(Answer.WRONG, a.confirm("1"))
        assertEquals(Answer.WRONG, a.confirm("2"))
        assertEquals(Answer.LOCKED, a.confirm("3"))
        assertEquals(State.LOCKED, a.state)
        assertEquals(3, a.wrongTries)
        assertFalse(a.fingerNow)
        assertEquals(10, keys.map.size)
        assertEquals(Answer.WRONG, a.unlock("4"))
        assertEquals(Answer.WAIT, a.unlock("274913"))
        time.ms += 30_000
        assertEquals(Answer.OK, a.unlock("274913"))
        assertEquals(0, a.wrongTries)
    }

    @Test
    fun withoutErasingTheWaitStaysAtThreeHours() {
        val a = phone()
        a.setEraseAfterTen(false)
        assertFalse(a.countedInHardware)
        a.lock()
        repeat(25) {
            assertEquals(Answer.WRONG, a.unlock("0"))
            time.ms += 10_800_000
        }
        assertEquals(Answer.OK, a.unlock("274913"))
        a.setEraseAfterTen(true)
        a.lock()
        assertEquals(Answer.OK, a.unlock("274913"))
        assertEquals(10, keys.map.values.count { it.second })
    }

    @Test
    fun aFullDiskDoesNotUseUpTheKeys() {
        val a = phone()
        a.lock()
        databases.fail = true
        repeat(25) { assertFailsWith<DatabaseException> { a.unlock("274913") } }
        databases.fail = false
        assertEquals(State.LOCKED, a.state)
        assertEquals(0, a.wrongTries)
        assertEquals(Answer.OK, a.unlock("274913"))
        assertEquals("world", a.content())
    }

    @Test
    fun aChangeThatWasCutOffLeavesTheOldPin() {
        var a = phone()
        // Stopped after the database was written and before the lock file was.
        a.database!!.execute("UPDATE account SET value = ? WHERE key IN ('lock.file', 'lock.main')", ByteArray(32))
        a = restart(a)
        a.start()
        assertEquals(Answer.OK, a.unlock("274913"))
        assertEquals(Answer.OK, a.confirm("274913"))
        for (i in 0..9) {
            a.lock()
            if (i % 3 == 0) a.unlock("0")
            assertEquals(Answer.OK, a.unlock("274913"))
        }
        // Stopped while the keys were made.
        keys.failCreateAfter = 4
        assertFailsWith<java.security.KeyStoreException> { a.setPin("600613", false) }
        keys.failCreateAfter = Int.MAX_VALUE
        a = restart(a)
        a.start()
        assertEquals(10, keys.map.size)
        assertEquals(Answer.OK, a.unlock("274913"))
    }

    @Test
    fun anEraseThatWasCutOffIsFinishedAtTheNextStart() {
        val a = phone()
        a.database!!.close()
        keys.map.clear()
        val b = lock(true)
        assertEquals(State.EMPTY, b.start())
        assertErased(b)
    }

    @Test
    fun aLostLockFileDeletesNothing() {
        var a = phone()
        a.database!!.close()
        val path = folder.resolve("lock")
        val bytes = path.readBytes()
        for (broken in listOf(null, bytes.copyOf(100), ByteArray(0))) {
            if (broken == null) Files.delete(path) else path.writeBytes(broken)
            a = lock(true)
            assertEquals(State.DAMAGED, a.start())
            assertEquals(10, keys.map.size)
            assertTrue(folder.resolve("quietly.db").exists())
        }
        path.writeBytes(bytes)
        a = lock(true)
        a.start()
        assertEquals(Answer.OK, a.unlock("274913"))
        a.database!!.close()
        path.writeBytes(ByteArray(1))
        a = lock(true)
        a.start()
        a.erase()
        assertErased(a)
    }

    @Test
    fun anUnfinishedAccountLeavesNothing() {
        var a = lock(true)
        a.start()
        a.begin()
        a = restart(a)
        assertEquals(State.EMPTY, a.start())
        assertFalse(folder.exists())
        a.begin()
        a.abandon()
        assertFalse(folder.exists())
        // Once the PIN is set, the account is there, finished or not.
        a.begin()
        a.setPin("274913", false)
        a = restart(a)
        assertEquals(State.LOCKED, a.start())
    }

    @Test
    fun foreignKeysOfTheAppAreTidiedUp() {
        val a = phone()
        keys.create(ByteArray(16) { 7 }, ByteArray(32), true)
        val b = restart(a)
        b.start()
        assertEquals(10, keys.map.size)
    }

    @Test
    fun theFingerprintWorksOnlyWhileThePinIsFresh() {
        var a = phone()
        assertFalse(a.fingerNow)
        assertTrue(a.setFinger(true))
        a.lock()
        assertEquals(Answer.OK, a.unlockWithFinger(a.fingerCipher()!!))
        assertEquals("world", a.content())

        a.lock(now = true)
        assertNull(a.fingerCipher())
        assertTrue(finger.map.isEmpty())
        assertEquals(Answer.OK, a.unlock("274913"))
        a.lock()
        assertTrue(a.fingerNow)

        time.ms += 24 * 3600 * 1000L
        assertFalse(a.fingerNow)
        assertEquals(Answer.OK, a.unlock("274913"))
        a.lock()
        repeat(6) {
            a.unlock("0")
            time.ms += 400_000
            assertEquals(it < 5, a.fingerNow, "after ${it + 1} wrong tries")
        }
        assertEquals(Answer.OK, a.unlock("274913"))

        time.boot++
        a = restart(a)
        a.start()
        assertFalse(a.fingerNow)
        assertTrue(finger.map.isEmpty())
        a.unlock("274913")
        assertTrue(a.fingerOn)
        a.setFinger(false)
        a.lock()
        assertFalse(a.fingerNow)
    }

    @Test
    fun theSameLettersFromAnotherKeyboardAreTheSamePin() {
        val a = phone("\u0457\u0436\u0430\u043a\u0438")
        a.lock()
        assertEquals(Answer.OK, a.unlock("\u0456\u0308\u0436\u0430\u043a\u0438"))
    }

    // ---- computer ----

    @Test
    fun aComputerAsksForThePassphraseAtTheStartAndForThePinWhileItRuns() {
        var a = computer()
        a.lock()
        assertEquals(State.LOCKED, a.state)
        assertEquals(Answer.WRONG, a.unlock("111111"))
        assertEquals(Answer.OK, a.unlock("274913"))
        assertEquals("world", a.content())
        a = restart(a, phone = false)
        assertEquals(State.NEEDS_PASSPHRASE, a.start())
        assertEquals(Answer.WRONG, a.openWithPassphrase("274913"))
        assertEquals(Answer.OK, a.openWithPassphrase("correct horse battery"))
        assertEquals("world", a.content())
    }

    @Test
    fun fiveWrongPinsNeedThePassphrase() {
        val a = computer()
        a.lock()
        repeat(4) { assertEquals(Answer.WRONG, a.unlock("000000")) }
        assertEquals(Answer.LOCKED, a.unlock("000000"))
        assertEquals(State.NEEDS_PASSPHRASE, a.state)
        assertTrue(a.afterWrongPins)
        assertEquals(Answer.OK, a.openWithPassphrase("correct horse battery"))

        repeat(2) { assertEquals(Answer.WRONG, a.confirm("000000")) }
        assertEquals(Answer.LOCKED, a.confirm("000000"))
        assertEquals(State.LOCKED, a.state)
        assertEquals(Answer.WRONG, a.unlock("000000"))
        assertEquals(Answer.LOCKED, a.unlock("000000"))
        assertEquals(State.NEEDS_PASSPHRASE, a.state)
    }

    @Test
    fun onAComputerThePinAndThePassphraseForErasingBothErase() {
        for (way in 0..3) {
            var a = computer()
            a.setErase("508162", "wipe it all please")
            assertFalse(a.setPassphrase("wipe it all please"))
            assertFalse(a.setPin("508162", false))
            assertEquals(Answer.WRONG, a.confirmPassphrase("something else here"))
            when (way) {
                0 -> assertEquals(Answer.ERASED, a.confirm("508162"))
                1 -> assertEquals(Answer.ERASED, a.confirmPassphrase("wipe it all please"))
                2 -> {
                    a.lock()
                    assertEquals(Answer.ERASED, a.unlock("508162"))
                }
                else -> {
                    a = restart(a, phone = false)
                    a.start()
                    assertEquals(Answer.ERASED, a.openWithPassphrase("wipe it all please"))
                }
            }
            assertEquals(State.EMPTY, a.state)
            assertFalse(folder.exists())
        }
    }

    @Test
    fun aNewPassphraseReplacesTheOldOne() {
        var a = computer()
        a.setErase("508162", "wipe it all please")
        assertTrue(a.isPassphrase("correct horse battery"))
        assertTrue(a.setPassphrase("staple battery horse"))
        assertFalse(a.isPassphrase("correct horse battery"))
        a = restart(a, phone = false)
        a.start()
        assertEquals(Answer.WRONG, a.openWithPassphrase("correct horse battery"))
        assertEquals(Answer.OK, a.openWithPassphrase("staple battery horse"))
        assertTrue(a.hasErasePin)
        a.clearErase()
        a.lock()
        assertEquals(Answer.WRONG, a.unlock("508162"))
    }

    // ---- the file ----

    @Test
    fun theFileSurvivesItsOwnFormatAndNothingElse() {
        phone().database!!.close()
        val bytes = folder.resolve("lock").readBytes()
        val f = assertNotNull(LockFile.decode(bytes))
        assertContentEquals(bytes, f.encode())
        assertNull(LockFile.decode(bytes.copyOf(bytes.size - 1)))
        assertNull(LockFile.decode(bytes + 0))
        assertNull(LockFile.decode(bytes.copyOf().also { it[0] = 0 }))
        // A header that asks for hours of work or no work at all is refused before any is done.
        for (i in 22..30) assertNull(LockFile.decode(bytes.copyOf().also { b -> b[i] = 0x7f }).takeIf { i < 24 || i in 26..30 })
    }
}
