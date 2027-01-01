package org.quietly.client.store

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.quietly.client.crypto.QuietlyCrypto
import org.quietly.client.crypto.wipe

/** Raw byte storage for the encrypted profile; implemented per platform. */
interface ProfileFile {
    fun exists(): Boolean
    fun read(): ByteArray
    /** Replaces the file atomically, readable only by the current user. */
    fun writeAtomically(bytes: ByteArray)
}

class WrongPassphraseException : Exception("wrong passphrase or damaged profile")

/**
 * Stores [ProfileState] encrypted at rest under a passphrase.
 *
 * Layout: `"QST1" || time u32 || memoryKiB u32 || threads u8 || salt(16) || sealed`,
 * where `sealed = XChaCha20-Poly1305(key, random nonce, json, aad = header)` and
 * `key = Argon2id(passphrase, salt, time, memory, threads)`. The header is the AAD,
 * so the KDF parameters cannot be swapped without failing authentication, and
 * parameters outside sane bounds are refused before any work (no downgrade to a
 * trivially weak KDF, no memory-exhaustion through a crafted file).
 */
class EncryptedProfileStore(
    private val file: ProfileFile,
    private val crypto: QuietlyCrypto,
    private val params: KdfParams = KdfParams.DEFAULT,
) {
    data class KdfParams(val time: Int, val memoryKiB: Int, val threads: Int) {
        companion object {
            val DEFAULT = KdfParams(time = 3, memoryKiB = 64 * 1024, threads = 1)
            val MIN = KdfParams(time = 1, memoryKiB = 16 * 1024, threads = 1)
            val MAX = KdfParams(time = 10, memoryKiB = 1024 * 1024, threads = 8)
        }
    }

    private class Unlocked(val key: ByteArray, val header: ByteArray)

    private var unlocked: Unlocked? = null

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun exists() = file.exists()

    /** Creates a new profile file under [passphrase]. */
    fun create(passphrase: CharArray, state: ProfileState) {
        require(passphrase.size >= MIN_PASSPHRASE) { "passphrase must be at least $MIN_PASSPHRASE characters" }
        val salt = crypto.randomBytes(SALT_SIZE)
        val header = header(params, salt)
        unlocked?.key?.wipe()
        unlocked = Unlocked(derive(passphrase, salt, params), header)
        save(state)
    }

    /** Decrypts the profile. Throws [WrongPassphraseException] if it does not authenticate. */
    fun unlock(passphrase: CharArray): ProfileState {
        val bytes = file.read()
        if (bytes.size < HEADER_SIZE + 24 + 16 || !bytes.copyOfRange(0, 4).contentEquals(MAGIC)) throw WrongPassphraseException()
        val header = bytes.copyOfRange(0, HEADER_SIZE)
        val p = KdfParams(readU32(bytes, 4), readU32(bytes, 8), bytes[12].toInt() and 0xff)
        if (p.time !in KdfParams.MIN.time..KdfParams.MAX.time ||
            p.memoryKiB !in KdfParams.MIN.memoryKiB..KdfParams.MAX.memoryKiB ||
            p.threads !in KdfParams.MIN.threads..KdfParams.MAX.threads
        ) {
            throw WrongPassphraseException()
        }
        val salt = bytes.copyOfRange(13, 13 + SALT_SIZE)
        val key = derive(passphrase, salt, p)
        val plain = crypto.aeadOpenRandom(key, bytes.copyOfRange(HEADER_SIZE, bytes.size), header)
        if (plain == null) {
            key.wipe()
            throw WrongPassphraseException()
        }
        val state = try {
            json.decodeFromString(ProfileState.serializer(), plain.decodeToString())
        } catch (e: SerializationException) {
            throw WrongPassphraseException()
        } catch (e: IllegalArgumentException) {
            throw WrongPassphraseException()
        } finally {
            plain.wipe()
        }
        unlocked?.key?.wipe()
        unlocked = Unlocked(key, header)
        return state
    }

    /** Re-encrypts and writes [state] with the key from [create] or [unlock] and a fresh nonce. */
    fun save(state: ProfileState) {
        val u = checkNotNull(unlocked) { "profile is locked" }
        val plain = json.encodeToString(ProfileState.serializer(), state).encodeToByteArray()
        val sealed = crypto.aeadSealRandom(u.key, plain, u.header)
        plain.wipe()
        file.writeAtomically(u.header + sealed)
    }

    fun lock() {
        unlocked?.key?.wipe()
        unlocked = null
    }

    private fun derive(passphrase: CharArray, salt: ByteArray, p: KdfParams): ByteArray {
        val pw = passphrase.concatToString().encodeToByteArray()
        try {
            return crypto.argon2id(pw, salt, p.time, p.memoryKiB, p.threads, 32)
        } finally {
            pw.wipe()
        }
    }

    private fun header(p: KdfParams, salt: ByteArray): ByteArray =
        MAGIC + u32(p.time) + u32(p.memoryKiB) + byteArrayOf(p.threads.toByte()) + salt

    companion object {
        const val MIN_PASSPHRASE = 8
        private const val SALT_SIZE = 16
        private const val HEADER_SIZE = 4 + 4 + 4 + 1 + SALT_SIZE
        private val MAGIC = "QST1".encodeToByteArray()

        private fun u32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

        private fun readU32(b: ByteArray, off: Int): Int {
            val v = ((b[off].toLong() and 0xff) shl 24) or ((b[off + 1].toLong() and 0xff) shl 16) or
                ((b[off + 2].toLong() and 0xff) shl 8) or (b[off + 3].toLong() and 0xff)
            return if (v > Int.MAX_VALUE) -1 else v.toInt()
        }
    }
}
