package org.quietly.client.lock

import javax.crypto.Cipher

/** Keys in the phone's Keystore that wrap the database key. They cannot be read back, not even by this app. */
interface PhoneKeys {
    /** Brings an HMAC key into the Keystore. With [once] it works for one call and is gone afterwards. */
    fun create(alias: ByteArray, key: ByteArray, once: Boolean)

    /** Null if the key does not exist or was used up. */
    fun hmac(alias: ByteArray, data: ByteArray): ByteArray?
    fun delete(alias: ByteArray)
    fun aliases(): List<ByteArray>

    /** Whether the secure hardware itself stops a key after one use, so that root cannot give it back. */
    val countedInHardware: Boolean
}

/** The fingerprint's way to the database key. Each use needs a finger, and a newly enrolled finger ends it. */
interface BiometricKeys {
    val possible: Boolean

    /** Wraps [dek] under a new key. Needs no finger. */
    fun wrap(alias: ByteArray, dek: ByteArray): ByteArray

    /** To be shown to the system's prompt. Null if the key is gone, for instance after a new finger was enrolled. */
    fun cipher(alias: ByteArray): Cipher?

    /** [cipher] as the prompt gave it back. */
    fun unwrap(alias: ByteArray, cipher: Cipher, wrapped: ByteArray): ByteArray?
    fun delete(alias: ByteArray)
    fun aliases(): List<ByteArray>
}

interface LockClock {
    /** Goes up by one with every start of the phone. */
    fun boot(): Int

    /** Milliseconds since that start, including sleep. */
    fun elapsed(): Long
}

fun interface Argon2id {
    fun hash(password: ByteArray, salt: ByteArray, time: Int, memoryKiB: Int, threads: Int, length: Int): ByteArray
}
