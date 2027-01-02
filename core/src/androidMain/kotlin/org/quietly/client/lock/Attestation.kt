package org.quietly.client.lock

import java.security.cert.X509Certificate

/**
 * Finds out who enforces a key's usage limit: reads the key attestation extension and looks for
 * USAGE_COUNT_LIMIT (tag 405) in the hardware-enforced and in the software-enforced list.
 */
internal object Attestation {
    enum class Enforcer { HARDWARE, SOFTWARE, NOBODY }

    private const val OID = "1.3.6.1.4.1.11129.2.1.17"
    private const val USAGE_COUNT_LIMIT = 405

    fun usageLimitEnforcer(cert: X509Certificate): Enforcer? {
        val ext = cert.getExtensionValue(OID) ?: return null
        val octets = Der(ext).next() // OCTET STRING around the value
        val seq = Der(octets.body).next()
        val items = Der(seq.body).all()
        // version, level, keymaster version, level, challenge, unique id, softwareEnforced, hardwareEnforced
        if (items.size < 8) return null
        return when {
            Der(items[7].body).all().any { it.tag == USAGE_COUNT_LIMIT } -> Enforcer.HARDWARE
            Der(items[6].body).all().any { it.tag == USAGE_COUNT_LIMIT } -> Enforcer.SOFTWARE
            else -> Enforcer.NOBODY
        }
    }

    class Item(val tag: Int, val body: ByteArray)

    /** Just enough DER to walk the attestation record. */
    class Der(private val b: ByteArray) {
        private var i = 0

        fun all(): List<Item> = buildList { while (i < b.size) add(next()) }

        fun next(): Item {
            var tag = b[i++].toInt() and 0x1f
            if (tag == 0x1f) {
                tag = 0
                do {
                    val c = b[i++].toInt() and 0xff
                    tag = (tag shl 7) or (c and 0x7f)
                } while (c and 0x80 != 0)
            }
            var len = b[i++].toInt() and 0xff
            if (len and 0x80 != 0) {
                var n = len and 0x7f
                require(n in 1..4)
                len = 0
                while (n-- > 0) len = (len shl 8) or (b[i++].toInt() and 0xff)
            }
            require(len >= 0 && i + len <= b.size)
            return Item(tag, b.copyOfRange(i, i + len)).also { i += len }
        }
    }
}
