package org.quietly.client.lock

import java.nio.ByteBuffer
import java.security.MessageDigest

/** Argon2id settings. They are part of the file, so that they can be raised later. */
data class Stretch(val memoryKiB: Int, val time: Int, val threads: Int) {
    val sane get() = memoryKiB in 16 * 1024..1024 * 1024 && time in 1..10 && threads in 1..8

    companion object {
        val PHONE = Stretch(64 * 1024, 3, 1)
        val COMPUTER = Stretch(256 * 1024, 3, 4)
    }
}

/**
 * The lock file (CLIENT_SECURITY.md §4.1): the database key, wrapped once for each attempt that is left.
 *
 * ```
 * header = "QLK2" || mode (1) || flags (1) || id (16) || memory (4) || time (4) || threads (1) || salt (16) || biometric alias (16)
 * body   = pairs: alias (16) || two slots in random order
 * slot   = nonce (12) || AES-256-GCM(slot key, kind (1) || DEK or random (32)) (33 + 16)
 * ```
 *
 * A phone has ten pairs, each under a key of its own in the phone's Keystore. A computer has one and
 * no such key: there the passphrase is all there is.
 */
internal class LockFile(
    val mode: Mode,
    /** The PIN has letters. Needed before unlocking, to show the right keyboard. */
    val text: Boolean,
    /** The pairs are used up one by one, and everything is erased with the last one. */
    val limited: Boolean,
    val store: ByteArray,
    val stretch: Stretch,
    val salt: ByteArray,
    val biometric: ByteArray?,
    val pairs: List<Pair>,
) {
    enum class Mode(val code: Int, val pairs: Int) { PHONE(1, 10), COMPUTER(2, 1) }

    class Pair(val alias: ByteArray, val slots: List<ByteArray>)

    fun with(pairs: List<Pair> = this.pairs, biometric: ByteArray? = this.biometric, text: Boolean = this.text, limited: Boolean = this.limited) =
        LockFile(mode, text, limited, store, stretch, salt, biometric, pairs)

    /** For a complete rewrite. The id tells whether this file and the database belong to the same change. */
    fun renamed() = LockFile(mode, text, limited, Sealing.bytes(16), stretch, salt, biometric, pairs)

    private fun flags() = (if (text) 1 else 0) or (if (limited) 2 else 0)

    private fun header(): ByteBuffer = ByteBuffer.allocate(HEADER).put(MAGIC).put(mode.code.toByte()).put(flags().toByte()).put(store)
        .putInt(stretch.memoryKiB).putInt(stretch.time).put(stretch.threads.toByte()).put(salt)

    /** What a slot is bound to: everything in the header that stays the same when a pair or the biometric key is replaced. */
    private fun bound(alias: ByteArray) = header().array().copyOf(HEADER - ALIAS) + alias

    fun encode(): ByteArray = ByteBuffer.allocate(HEADER + mode.pairs * PAIR).put(header().put(biometric ?: ByteArray(ALIAS)).array()).apply {
        for (p in pairs) {
            put(p.alias)
            p.slots.forEach(::put)
        }
    }.array()

    fun open(pair: Pair, key: ByteArray): Payload? {
        val aad = bound(pair.alias)
        // Both slots are always tried, so that a duress unlock takes the same steps as an ordinary one.
        val found = pair.slots.map { Sealing.open(key, it, aad) }
        val plain = found.firstOrNull { it != null } ?: return null
        return Payload(erase = plain[0].toInt() == ERASE, dek = plain.copyOfRange(1, PLAIN)).also { plain.fill(0) }
    }

    /** [open] and [erase] are the slot keys of the two secrets; without a second one its slot is noise. */
    fun pair(alias: ByteArray, open: ByteArray, erase: ByteArray?, dek: ByteArray): Pair {
        val aad = bound(alias)
        val plain = byteArrayOf(OPEN.toByte()) + dek
        val a = Sealing.seal(open, plain, aad).also { plain.fill(0) }
        val b = if (erase == null) Sealing.bytes(SLOT) else Sealing.seal(erase, byteArrayOf(ERASE.toByte()) + Sealing.bytes(KEY), aad)
        return Pair(alias, if (Sealing.random.nextBoolean()) listOf(a, b) else listOf(b, a))
    }

    class Payload(val erase: Boolean, val dek: ByteArray)

    companion object {
        private val MAGIC = "QLK2".toByteArray()
        const val ALIAS = 16
        const val KEY = 32
        private const val PLAIN = 1 + KEY
        private const val SLOT = Sealing.NONCE + PLAIN + Sealing.TAG
        private const val PAIR = ALIAS + 2 * SLOT
        private const val HEADER = 4 + 1 + 1 + 16 + 4 + 4 + 1 + 16 + ALIAS
        private const val OPEN = 1
        private const val ERASE = 2

        fun new(mode: Mode, text: Boolean, limited: Boolean, stretch: Stretch) =
            LockFile(mode, text, limited, Sealing.bytes(16), stretch, Sealing.bytes(16), null, emptyList())

        /** Null if this is not a lock file. */
        fun decode(bytes: ByteArray): LockFile? {
            if (bytes.size < HEADER || !MessageDigest.isEqual(bytes.copyOf(4), MAGIC)) return null
            val b = ByteBuffer.wrap(bytes, 4, bytes.size - 4)
            fun take(n: Int) = ByteArray(n).also(b::get)
            val mode = Mode.entries.firstOrNull { it.code == b.get(4).toInt() } ?: return null
            b.get()
            val flags = b.get().toInt()
            if (flags !in 0..3 || bytes.size != HEADER + mode.pairs * PAIR) return null
            val store = take(16)
            val stretch = Stretch(b.getInt(), b.getInt(), b.get().toInt())
            if (!stretch.sane) return null
            val salt = take(16)
            val bio = take(ALIAS).takeIf { a -> a.any { it != 0.toByte() } }
            val pairs = List(mode.pairs) { Pair(take(ALIAS), List(2) { take(SLOT) }) }
            return LockFile(mode, flags and 1 != 0, flags and 2 != 0, store, stretch, salt, bio, pairs)
        }
    }
}
