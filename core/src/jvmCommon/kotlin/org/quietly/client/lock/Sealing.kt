package org.quietly.client.lock

import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** The few primitives of the lock file. All of them come from the platform. */
internal object Sealing {
    const val NONCE = 12
    const val TAG = 16
    val random = SecureRandom()

    fun bytes(n: Int) = ByteArray(n).also(random::nextBytes)

    fun hmac(key: ByteArray, vararg data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        data.forEach(::update)
        doFinal()
    }

    /** HKDF-SHA256 without a salt, for one block of output. */
    fun hkdf(secret: ByteArray, info: ByteArray): ByteArray {
        val prk = hmac(ByteArray(32), secret)
        return hmac(prk, info, byteArrayOf(1)).also { prk.fill(0) }
    }

    /** AES-256-GCM: nonce || ciphertext || tag. Every key here seals one thing, so nonces cannot meet. */
    fun seal(key: ByteArray, plain: ByteArray, aad: ByteArray): ByteArray {
        val nonce = bytes(NONCE)
        return nonce + cipher(Cipher.ENCRYPT_MODE, key, nonce, aad).doFinal(plain)
    }

    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray? = try {
        cipher(Cipher.DECRYPT_MODE, key, sealed.copyOf(NONCE), aad).doFinal(sealed, NONCE, sealed.size - NONCE)
    } catch (e: AEADBadTagException) {
        null
    }

    private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray, aad: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(8 * TAG, nonce))
        updateAAD(aad)
    }
}
