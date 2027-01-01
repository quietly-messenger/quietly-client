package org.quietly.client.client

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What goes inside a ratchet message, before §16.1 padding.
 *
 * PROTOCOL.md v1 freezes everything up to the padded app content but leaves the
 * content itself to the client. This client sends a small JSON object; unknown
 * fields and unknown types are ignored so later clients can extend it.
 */
@Serializable
data class AppContent(
    val type: String,
    val id: String,
    val body: String? = null,
    @SerialName("sent_at") val sentAtMs: Long = 0,
) {
    companion object {
        const val TYPE_TEXT = "text"

        /** Content-free: "I lost our session and started a new one; resend anything recent". */
        const val TYPE_SESSION_RESET = "session_reset"

        /** Longest text message, in characters; keeps the padded payload in the 16 KiB bucket or below. */
        const val MAX_TEXT_CHARS = 4000

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

        fun encode(c: AppContent): ByteArray = json.encodeToString(serializer(), c).encodeToByteArray()

        /** Parses untrusted content; returns null for anything malformed or oversized. */
        fun decode(bytes: ByteArray): AppContent? {
            if (bytes.size > 32 * 1024) return null
            val c = try {
                json.decodeFromString(serializer(), bytes.decodeToString(throwOnInvalidSequence = true))
            } catch (e: Exception) {
                return null
            }
            if (c.id.length > 64 || c.type.length > 32) return null
            if (c.body != null && c.body.length > MAX_TEXT_CHARS) return null
            return c
        }

        /** Removes control, bidi-override and invisible characters that could disguise text in a UI or terminal. */
        fun sanitizeForDisplay(text: String): String = org.quietly.client.text.sanitizeForDisplay(text)
    }
}
