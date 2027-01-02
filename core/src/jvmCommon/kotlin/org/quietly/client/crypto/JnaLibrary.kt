package org.quietly.client.crypto

import com.sun.jna.Function
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.ptr.IntByReference
import java.io.File
import java.security.MessageDigest

/**
 * quietly-crypto as a C shared library (built by `native/build-crypto.sh`), called through JNA.
 *
 * JNA copies every array into native memory for the call and back afterwards, and the library copies inputs into Go
 * memory, so secrets exist in a few places for a moment. Treat the client process as trusted.
 */
class JnaLibrary private constructor(private val name: String) : CryptoLibrary {
    @Suppress("FunctionName")
    private interface Plain : Library {
        fun quietly_random_bytes(out: ByteArray, n: Int): Int
        fun quietly_argon2id(
            out: ByteArray, outLen: Int, password: ByteArray, passwordLen: Int, salt: ByteArray, saltLen: Int,
            time: Int, memory: Int, threads: Byte,
        ): Int
    }

    private val plain = Native.load(name, Plain::class.java)
    private val native = NativeLibrary.getInstance(name)
    private val functions = java.util.concurrent.ConcurrentHashMap<String, Function>()

    override fun call(name: String, input: ByteArray, room: Int): ByteArray {
        val function = functions.getOrPut(name) { native.getFunction("quietly_v2_$name") }
        var capacity = room
        while (true) {
            val out = ByteArray(capacity)
            val n = IntByReference()
            val code = function.invokeInt(arrayOf(input, input.size, out, out.size, n))
            if (code == TOO_SMALL && n.value > capacity) {
                // Nothing has happened yet, so the same call is made again with enough room.
                capacity = n.value
                continue
            }
            if (code != 0) throw CryptoException(code, name)
            return out.copyOf(n.value).also { out.fill(0) }
        }
    }

    override fun random(size: Int): ByteArray = ByteArray(size).also { if (plain.quietly_random_bytes(it, size) != 0) throw CryptoException(-3, "random") }

    override fun argon2id(password: ByteArray, salt: ByteArray, time: Int, memoryKiB: Int, threads: Int, length: Int): ByteArray {
        val out = ByteArray(length)
        // JNA passes an empty array as a null pointer, which the library would refuse for a password.
        require(password.isNotEmpty()) { "empty password" }
        val code = plain.quietly_argon2id(out, length, password, password.size, salt, salt.size, time, memoryKiB, threads.toByte())
        if (code != 0) throw CryptoException(code, "argon2id")
        return out
    }

    override fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    companion object {
        private const val TOO_SMALL = -2

        /**
         * Takes the library from the `quietly.crypto.library` system property or the `QUIETLY_CRYPTO_LIBRARY`
         * environment variable (a path), otherwise from JNA's search path by the name `quietly_crypto`.
         */
        fun load(): Crypto {
            val path = System.getProperty("quietly.crypto.library") ?: System.getenv("QUIETLY_CRYPTO_LIBRARY")
            if (path != null) check(File(path).isFile) { "quietly-crypto library not found at $path" }
            return Crypto(JnaLibrary(path?.let { File(it).absolutePath } ?: "quietly_crypto"))
        }
    }
}
