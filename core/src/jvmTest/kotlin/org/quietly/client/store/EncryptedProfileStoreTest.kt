package org.quietly.client.store

import org.quietly.client.crypto.JnaQuietlyCrypto
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class EncryptedProfileStoreTest {
    private val crypto = JnaQuietlyCrypto.load()
    private val fast = EncryptedProfileStore.KdfParams(time = 1, memoryKiB = 16 * 1024, threads = 1)

    private fun state() = ProfileState(
        server = "https://chat.example", username = "alice",
        userId = "7c9e6679-7425-40de-944b-e07fc1f90ae7", deviceId = 1,
        identity = IdentityState("a", "b", "c", "d"), deliveryToken = "t",
        signedPreKeys = emptyList(), oneTimePreKeys = emptyList(), nextPreKeyId = 1, nextSignedPreKeyId = 2,
    )

    @Test
    fun roundTripAndWrongPassphrase() {
        val dir = Files.createTempDirectory("qstate")
        val path = dir.resolve("sub/p.qstate")
        val store = EncryptedProfileStore(JvmProfileFile(path), crypto, fast)
        store.create("correct horse".toCharArray(), state())
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(path)))
        assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(path.parent)))
        val raw = path.readBytes().decodeToString()
        check(!raw.contains("alice")) { "profile must not be stored in the clear" }
        // Only one open instance per profile.
        assertFailsWith<ProfileInUseException> { EncryptedProfileStore(JvmProfileFile(path), crypto, fast).unlock("correct horse".toCharArray()) }
        store.lock()

        val reopened = EncryptedProfileStore(JvmProfileFile(path), crypto, fast)
        assertEquals("alice", reopened.unlock("correct horse".toCharArray()).username)
        reopened.save(state().copy(username = "alice2"))
        reopened.lock()
        val third = EncryptedProfileStore(JvmProfileFile(path), crypto)
        assertEquals("alice2", third.unlock("correct horse".toCharArray()).username)
        third.lock()

        assertFailsWith<WrongPassphraseException> { EncryptedProfileStore(JvmProfileFile(path), crypto).unlock("wrong horse".toCharArray()) }
        // A failed unlock must not keep the lock.
        EncryptedProfileStore(JvmProfileFile(path), crypto).apply { unlock("correct horse".toCharArray()); lock() }
    }

    @Test
    fun tamperedHeaderAndWeakParamsAreRefused() {
        val path = Files.createTempDirectory("qstate").resolve("p.qstate")
        EncryptedProfileStore(JvmProfileFile(path), crypto, fast).apply { create("correct horse".toCharArray(), state()); lock() }
        val good = path.readBytes()

        val bumped = good.copyOf().also { it[7] = (it[7] + 1).toByte() } // time parameter changed
        path.writeBytes(bumped)
        assertFailsWith<WrongPassphraseException> { EncryptedProfileStore(JvmProfileFile(path), crypto).unlock("correct horse".toCharArray()) }

        val weak = good.copyOf().also { for (i in 8..11) it[i] = 0 } // memory 0 KiB
        path.writeBytes(weak)
        assertFailsWith<WrongPassphraseException> { EncryptedProfileStore(JvmProfileFile(path), crypto).unlock("correct horse".toCharArray()) }

        val huge = good.copyOf().also { it[8] = 0x7f } // ~2 TiB of memory
        path.writeBytes(huge)
        assertFailsWith<WrongPassphraseException> { EncryptedProfileStore(JvmProfileFile(path), crypto).unlock("correct horse".toCharArray()) }

        path.writeBytes(good.copyOf(20))
        assertFailsWith<WrongPassphraseException> { EncryptedProfileStore(JvmProfileFile(path), crypto).unlock("correct horse".toCharArray()) }
    }

    /** Audit C1: a lock that lands in the middle of a save must not produce a zero-key profile. */
    @Test
    fun lockDuringSaveCannotZeroTheKey() {
        val path = Files.createTempDirectory("qstate").resolve("p.qstate")
        val slow = object : org.quietly.client.crypto.QuietlyCrypto by crypto {
            override fun aeadSealRandom(key: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
                Thread.sleep(300)
                return crypto.aeadSealRandom(key, plaintext, aad)
            }
        }
        val store = EncryptedProfileStore(JvmProfileFile(path), slow, fast)
        store.create("correct horse".toCharArray(), state())
        val saver = Thread { store.save(state().copy(username = "during")) }
        saver.start()
        Thread.sleep(100) // the save is now inside aeadSealRandom
        store.lock()
        saver.join()
        assertEquals("during", EncryptedProfileStore(JvmProfileFile(path), crypto).unlock("correct horse".toCharArray()).username)
        val sealed = path.readBytes().copyOfRange(29, path.readBytes().size)
        assertEquals(null, crypto.aeadOpenRandom(ByteArray(32), sealed, path.readBytes().copyOf(29)))
    }

    @Test
    fun shortPassphraseAndSymlinksAreRefused() {
        val dir = Files.createTempDirectory("qstate")
        assertFailsWith<IllegalArgumentException> {
            EncryptedProfileStore(JvmProfileFile(dir.resolve("p.qstate")), crypto, fast).create("short".toCharArray(), state())
        }
        val target = dir.resolve("elsewhere")
        Files.writeString(target, "x")
        val link = dir.resolve("link.qstate")
        Files.createSymbolicLink(link, target)
        assertFailsWith<java.io.IOException> {
            EncryptedProfileStore(JvmProfileFile(link), crypto, fast).create("correct horse".toCharArray(), state())
        }
        assertEquals("x", Files.readString(target))
    }
}
