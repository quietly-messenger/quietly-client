package org.quietly.client.engine

import org.quietly.client.api.IdentityJson
import org.quietly.client.crypto.ClaimedIdentity
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.CryptoException
import org.quietly.client.crypto.Encoding
import org.quietly.client.crypto.Pin
import org.quietly.client.crypto.ResetStep
import org.quietly.client.crypto.SignedList
import org.quietly.client.crypto.VerifiedIdentity
import org.quietly.client.db.ContactState
import org.quietly.client.db.MessageKind
import org.quietly.client.db.MessageRef
import org.quietly.client.db.MessageStore
import org.quietly.client.db.blobOrNull
import org.quietly.client.db.bool
import org.quietly.client.db.int
import org.quietly.client.db.textOrNull

/** An answer about an account that was checked against what this device knew. */
internal class Checked(val answer: IdentityJson, val verified: VerifiedIdentity)

/** What the protocol needs to know about a contact, next to what the screens show. */
internal class Person(
    val userId: String,
    val state: ContactState,
    val verified: Boolean,
    val aik: ByteArray?,
    val list: ByteArray?,
    val listRef: String?,
    val stopped: Boolean,
    val gone: Boolean,
    val token: ByteArray?,
    val tokenVersion: Long,
    val intro: ByteArray?,
    val lookedUp: Long,
)

internal fun claimed(a: IdentityJson) = ClaimedIdentity(
    Encoding.uuidToBytes(a.userId), a.aik, a.resets.map { ResetStep(it.statement, it.sig) }, SignedList(a.list, a.listSignature), a.records,
)

/** Contacts as the protocol sees them: pinned keys, device lists and tokens (PROTOCOL.md §3). */
internal class People(private val ledger: Ledger, private val account: Account, private val store: MessageStore, private val crypto: Crypto, private val host: String, private val now: () -> Long) {
    private val db get() = ledger.db
    val me: String get() = account.userId!!

    /** Also for this account itself, whose other devices get messages like anybody else. */
    fun find(userId: String): Person? = if (userId == account.userId) myself() else db.query(
        "SELECT state, verified_at IS NOT NULL, aik, list, list_ref, stopped, gone, token, token_ver, intro, looked_up FROM contacts WHERE user_id = ?",
        userId,
    ) {
        Person(
            userId, ContactState.entries[it.int(0)], it.bool(1), it.blobOrNull(2), it.blobOrNull(3), it.textOrNull(4), it.bool(5), it.bool(6),
            it.blobOrNull(7), it.long(8), it.blobOrNull(9), it.long(10),
        )
    }.firstOrNull()

    private fun myself() = Person(
        account.userId!!, ContactState.ACCEPTED, verified = true, account.aik, account.list, account.list?.let { crypto.listInfo(it).ref }, stopped = false, gone = false,
        account.contactToken, account.contactVersion, account.introToken, now(),
    )

    /** Checks an answer. For a contact it has to follow from the pinned key and list. */
    fun check(answer: IdentityJson, username: String?): Checked {
        val known = find(answer.userId)
        // A contact without a readable pin would be trusted anew, so that is an error and not "never seen".
        val pin = known?.let { Pin(it.aik ?: throw CryptoException(CryptoException.STORED_DAMAGED, "pin"), it.list ?: throw CryptoException(CryptoException.STORED_DAMAGED, "pin"), ledger.removedDevices(answer.userId)) }
        return Checked(answer, crypto.verifyIdentity(claimed(answer), host, username, pin))
    }

    /** Stores a new person with the keys that were just checked. */
    fun add(c: Checked, state: ContactState) {
        store.addContact(c.answer.userId, c.verified.list.username, state, now())
        pin(c)
        for (d in c.verified.devices) ledger.putDevice(c.answer.userId, d.id, d.ident, d.peer, d.primary, d.createdAtMs, now())
    }

    /** Takes over what changed for a known contact (§3.3, §3.8). */
    fun update(c: Checked) {
        val user = c.answer.userId
        val old = find(user) ?: return
        val v = c.verified
        val before = ledger.devicesOf(user).map { it.id }.toSet()
        if (v.keyChanged) {
            ledger.forgetDevices(user)
            db.execute("UPDATE contacts SET token = NULL, token_ver = 0, verified_at = NULL, stopped = ? WHERE user_id = ?", old.verified || old.stopped, user)
            // Sealed for the old key and never sent again under it.
            db.execute("DELETE FROM outbox WHERE user_id = ?", user)
            note(user, MessageKind.KEYS_CHANGED, if (old.verified) "verified" else null)
        }
        for (id in v.removed) ledger.removeDevice(user, id)
        for (d in v.devices) {
            ledger.putDevice(user, d.id, d.ident, d.peer, d.primary, d.createdAtMs, now())
            if (d.id !in before && !v.keyChanged && before.isNotEmpty()) note(user, MessageKind.DEVICE_ADDED, null)
        }
        pin(c)
        ledger.check(user, null, now())
        store.changed(user)
    }

    private fun pin(c: Checked) {
        db.execute(
            "UPDATE contacts SET aik = ?, list = ?, list_ref = ?, fingerprint = ?, intro = ?, looked_up = ?, gone = 0 WHERE user_id = ?",
            c.answer.aik, c.answer.list, c.verified.list.ref, c.verified.fingerprint, c.answer.introToken, now(), c.answer.userId,
        )
    }

    fun note(user: String, kind: MessageKind, body: String?) {
        store.add(user, MessageRef(user, "note-" + newId(crypto)), kind, body, now(), now())
    }

    fun set(user: String, column: String, value: Any?) {
        db.execute("UPDATE contacts SET $column = ? WHERE user_id = ?", value, user)
    }

    fun fingerprint(user: String): ByteArray? = db.query("SELECT fingerprint FROM contacts WHERE user_id = ?", user) { it.blobOrNull(0) }.firstOrNull()

    /** A newer contact token from a "hello". */
    fun token(user: String, device: Int, token: ByteArray, version: Long) {
        val first = db.query(
            """
            SELECT 1 FROM contacts c WHERE c.user_id = ? AND c.token_ver = 0 AND c.state = ${ContactState.ACCEPTED.ordinal}
              AND EXISTS (SELECT 1 FROM messages m WHERE m.chat = c.user_id)
              AND NOT EXISTS (SELECT 1 FROM messages m WHERE m.chat = c.user_id AND (m.sender = m.chat OR m.kind = ${MessageKind.ACCEPTED.ordinal}))
            """,
            user,
        ) { true }.isNotEmpty()
        if (first) note(user, MessageKind.ACCEPTED, null)
        // A number from a device that is not listed any more says nothing: it may have left a useless token behind.
        db.execute(
            """
            UPDATE contacts SET token = ?, token_ver = ?, token_dev = ? WHERE user_id = ? AND (token_ver < ? OR (token IS NULL AND token_ver = ?)
              OR NOT EXISTS (SELECT 1 FROM devices d WHERE d.user_id = contacts.user_id AND d.device_id = contacts.token_dev AND d.peer IS NOT NULL))
            """,
            token, version, device, user, version, version,
        )
        store.changed(user)
    }
}
