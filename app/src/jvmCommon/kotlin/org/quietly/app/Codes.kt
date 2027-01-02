package org.quietly.app

import org.quietly.app.core.Invite
import org.quietly.client.crypto.Encoding

/** Codes that people type, scan or open. */
object Codes {
    private const val LETTERS = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    /** Crockford's alphabet: what looks alike is the same character. */
    fun tidy(text: String) = text.uppercase().replace('O', '0').replace('I', '1').replace('L', '1').filter { it in LETTERS }

    private val INVITE = Regex("^quietly-invite:([^#/?@\\s]{1,255})#([0-9A-Za-z -]{1,80})$")

    fun invite(text: String): Invite? = INVITE.find(text.trim())?.let { Invite(it.groupValues[1].lowercase(), tidy(it.groupValues[2])) }

    /** Someone's username and the fingerprint of their account key, so that scanning it in person verifies them. */
    class Contact(val server: String, val username: String, val fingerprint: ByteArray)

    private val CONTACT = Regex("^quietly-contact:([^#/?@\\s]{1,255})/([a-z0-9_]{3,32})#([A-Za-z0-9_-]{43})$")

    fun contact(text: String): Contact? = CONTACT.find(text)?.let {
        val fingerprint = try {
            Encoding.fromB64url(it.groupValues[3])
        } catch (e: IllegalArgumentException) {
            return null
        }
        Contact(it.groupValues[1], it.groupValues[2], fingerprint)
    }

    fun contact(c: Contact) = "quietly-contact:${c.server}/${c.username}#${Encoding.b64url(c.fingerprint)}"
}
