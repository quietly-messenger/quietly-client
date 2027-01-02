package org.quietly.client.lock

import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import org.quietly.client.db.AndroidDatabase
import org.quietly.client.db.Schema
import org.quietly.client.db.SqlDatabases
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The lock with the Keystore of a real device. What the lock does with it is tested in AppLockTest. */
class KeystoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val keys = AndroidPhoneKeys(context)
    private val folder = context.filesDir.toPath().resolve("lock-test")

    @AfterTest
    fun cleanUp() {
        keys.aliases().forEach(keys::delete)
        DurableFiles.deleteTree(folder)
    }

    @Test
    fun aKeyForOneUseWorksOnce() {
        val alias = Sealing.bytes(16)
        val key = Sealing.bytes(32)
        val data = Sealing.bytes(32)
        keys.create(alias, key, once = true)
        assertTrue(keys.aliases().any { it.contentEquals(alias) })
        assertContentEquals(Sealing.hmac(key, data), keys.hmac(alias, data))
        assertNull(keys.hmac(alias, data))
        assertTrue(keys.aliases().none { it.contentEquals(alias) })
    }

    @Test
    fun aKeyWithoutALimitGoesOnWorking() {
        val alias = Sealing.bytes(16)
        val key = Sealing.bytes(32)
        keys.create(alias, key, once = false)
        repeat(3) { assertNotNull(keys.hmac(alias, key)) }
        keys.delete(alias)
        assertNull(keys.hmac(alias, key))
    }

    @Test
    fun aPinOpensAndErases() {
        val databases = SqlDatabases { path, key -> AndroidDatabase.open(path, key).also(Schema::migrate) }
        val argon = Argon2id { password, salt, _, _, _, _ -> Sealing.hmac(salt, password) }
        fun lock() = AppLock(folder, databases, argon, AndroidLockClock(context), keys, AndroidBiometricKeys(context))
        var a = lock()
        assertEquals(AppLock.State.EMPTY, a.start())
        a.begin()
        a.setPin("274913", false)
        a.finishSetup()
        a.setErase("508162", null)
        a.lock()
        assertEquals(AppLock.Answer.WRONG, a.unlock("000000"))
        assertEquals(AppLock.Answer.OK, a.unlock("274913"))
        a.database!!.close()
        a = lock()
        assertEquals(AppLock.State.LOCKED, a.start())
        assertEquals(AppLock.Answer.ERASED, a.unlock("508162"))
        assertTrue(keys.aliases().isEmpty())
        assertEquals(AppLock.State.EMPTY, lock().start())
    }

    @Test
    fun sayingWhoCountsDoesNotFail() {
        // True only on a phone whose secure hardware counts; an emulator has none.
        val counted = keys.countedInHardware
        if (Build.FINGERPRINT.contains("sdk_gphone") || Build.HARDWARE.contains("ranchu")) assertEquals(false, counted)
    }
}
