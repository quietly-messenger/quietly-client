package org.quietly.client.crypto

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Encoding helpers for the wire formats of PROTOCOL.md §1. */
@OptIn(ExperimentalEncodingApi::class)
object Encoding {
    // base64url without padding (RFC 4648 §5). Decoding rejects '=' padding.
    private val b64url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    fun b64url(bytes: ByteArray): String = b64url.encode(bytes)

    /** Decodes base64url without padding, or throws [IllegalArgumentException]. */
    fun fromB64url(text: String): ByteArray = try {
        b64url.decode(text)
    } catch (e: IllegalArgumentException) {
        throw IllegalArgumentException("invalid base64url value", e)
    }

    private val uuidRegex = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /** True for the canonical, lowercase, hyphenated UUID form the server uses. */
    fun isCanonicalUuid(text: String): Boolean = uuidRegex.matches(text)

    /** Canonical UUID string to its raw 16 bytes, as used in binary layouts (§1). */
    fun uuidToBytes(uuid: String): ByteArray {
        require(isCanonicalUuid(uuid)) { "not a canonical UUID" }
        val hex = uuid.replace("-", "")
        return ByteArray(16) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
    }

    fun bytesToUuid(bytes: ByteArray): String {
        require(bytes.size == 16) { "a UUID is 16 bytes" }
        val hex = bytes.toHex()
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20, 32)}"
    }

    fun ByteArray.toHex(): String {
        val digits = "0123456789abcdef"
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xff
            sb.append(digits[v ushr 4]).append(digits[v and 0x0f])
        }
        return sb.toString()
    }
}

/** Constant-time comparison of two byte arrays of possibly different length. */
fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
    return diff == 0
}

/** Best-effort wipe of secret material held in a JVM/Kotlin array. */
fun ByteArray.wipe() = fill(0)
