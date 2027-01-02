package org.quietly.client.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.quietly.client.api.Server
import org.quietly.client.api.Usernames
import org.quietly.client.crypto.ClaimedIdentity
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.Encoding
import org.quietly.client.crypto.Pin
import org.quietly.client.crypto.SignedList
import org.quietly.client.crypto.VerifiedIdentity
import org.quietly.client.db.ContactState
import org.quietly.client.db.MessageRef
import org.quietly.client.db.MessageStore
import org.quietly.client.db.bool
import org.quietly.client.db.int
import org.quietly.client.db.longOrNull
import org.quietly.client.text.sanitizeForDisplay
import kotlin.random.Random

internal object Sync {
    const val SENT = "sync.sent"
    const val READ = "sync.read"
    const val CONTACT = "sync.contact"
    const val RECEIPT = "sync.rcpt"
    const val DELETED = "sync.del"
}

/** The other devices of this account (PROTOCOL.md §12): their keys, and what this one tells them. */
internal class Own(
    private val ledger: Ledger,
    private val account: Account,
    private val store: MessageStore,
    private val crypto: Crypto,
    private val host: String,
    private val now: () -> Long,
    private val random: Random,
) {
    private val db get() = ledger.db
    private val me get() = account.userId!!

    val others: Boolean get() = ledger.devicesOf(me).isNotEmpty()

    // ---- the list ----

    /** Checks a list that was signed here, as if the server had answered with it. */
    fun check(list: SignedList): VerifiedIdentity {
        return crypto.verifyIdentity(account.state(list), host, account.username, pin())
    }

    fun pin() = Pin(account.aik!!, account.list!!, ledger.removedDevices(me))

    /**
     * Takes over a list of this account that was checked. [answer] is null for a list that was made here, and otherwise an
     * answer that is not behind what this device knows.
     */
    fun take(v: VerifiedIdentity, list: SignedList, answer: ClaimedIdentity?) {
        val records = answer?.records
        if (answer != null) account.resets = answer.resets
        val known = account.list?.let { crypto.listInfo(it).devices.map { d -> d.id }.toSet() }
        val main = account.list?.let { crypto.listInfo(it).devices.single { d -> d.primary }.id }
        if (main != null && v.list.devices.none { it.id == main }) {
            account.tookOverAt = now()
            account.notAccepted = 0
        }
        account.list = list.list
        account.listSignature = list.signature
        val ids = v.list.devices.map { it.id }.distinct()
        if (records != null && records.size == ids.size) ids.forEachIndexed { i, id -> account.keepRecord(id, records[i]) }
        for (id in db.query("SELECT device_id FROM own_records") { it.int(0) } - ids.toSet()) db.execute("DELETE FROM own_records WHERE device_id = ?", id)
        for (id in ledger.devicesOf(me).map { it.id } + known.orEmpty() - ids.toSet()) ledger.removeDevice(me, id)
        account.keepIds(ids)
        for (d in v.devices) {
            if (d.id == account.deviceId) continue
            ledger.putDevice(me, d.id, d.ident, d.peer, d.primary, d.createdAtMs, now())
            if (known != null && d.id !in known) {
                account.linkedNotice = d.id.toLong()
                // A new main device after the old one was lost: it has the account, and nobody to write to (§12.2).
                if (d.primary) contacts(d.id)
            }
        }
        if (account.linkedNotice != 0L && account.linkedNotice.toInt() !in ids) account.linkedNotice = 0
        ledger.check(me, null, now())
        store.changed(null)
    }

    // ---- what the others get ----

    private fun tell(kind: String, body: JsonObject, id: String = newId(crypto), ts: Long = now(), device: Int? = null, copyOf: Long? = null, ready: Boolean = true) {
        // Not together with what went to a contact, because the server would see who belongs together (§12.4). But never
        // before what was told earlier: a message before its contact, or an edit before its message, would be lost.
        val before = db.query("SELECT max(due) FROM contents WHERE user_id = ? AND ready = 1", me) { it.longOrNull(0) }.single() ?: 0
        val due = maxOf(now() + random.nextLong(wait.first, wait.last + 1), before.coerceAtMost(now() + wait.last))
        val row = ledger.addContent(me, kind, id, body.toString(), ts, now(), device = device, ready = ready, due = due)
        if (copyOf != null) db.execute("UPDATE contents SET copy_of = ? WHERE id = ?", copyOf, row)
    }

    /** What this device sends to a contact. [message] is its row here; photos and files are uploaded once more for the copy. */
    fun sent(chat: String, kind: String, id: String, ts: Long, body: JsonObject, message: Long? = null) {
        if (!others) return
        tell(
            Sync.SENT,
            buildJsonObject {
                put("peer", chat)
                put("c", JsonObject(mapOf("t" to JsonPrimitive(kind)) + body))
            },
            id, ts, copyOf = message, ready = kind != Kind.MEDIA,
        )
    }

    fun read(chat: String, upTo: Long) {
        if (!others) return
        val last = db.query("SELECT sender, msg_id FROM messages WHERE chat = ? AND sender = chat AND id <= ? AND kind <= 3 ORDER BY id DESC LIMIT 1", chat, upTo) { MessageRef(it.text(0), it.text(1)) }.firstOrNull() ?: return
        // Only the last place counts.
        db.execute("DELETE FROM contents WHERE user_id = ? AND kind = ? AND body LIKE ? AND NOT EXISTS (SELECT 1 FROM deliveries d WHERE d.content = contents.id)", me, Sync.READ, "%$chat%")
        tell(
            Sync.READ,
            buildJsonObject {
                put("peer", chat)
                ref("to", last)
            },
        )
    }

    fun delivered(ids: List<String>) {
        if (others && ids.isNotEmpty()) tell(Sync.RECEIPT, buildJsonObject { put("ids", JsonArray(ids.map(::JsonPrimitive))) })
    }

    fun deleted(refs: List<MessageRef>) {
        if (!others) return
        for (part in refs.chunked(DELETED_IN_ONE)) {
            tell(Sync.DELETED, buildJsonObject { put("ids", JsonArray(part.map { r -> buildJsonObject { ref("r", r) } })) })
        }
    }

    fun contact(user: String) {
        if (others) entries(user).singleOrNull()?.let { tell(Sync.CONTACT, buildJsonObject { put("c", JsonArray(listOf(it))) }) }
    }

    /** The own contact token after a change. */
    fun token() {
        if (others) tell(Sync.CONTACT, buildJsonObject { put("own", ownToken()) })
    }

    /** Everybody this device knows, for a device that has just joined. [from] skips those that the grant held. */
    fun contacts(device: Int, from: Int = 0) {
        for (part in entries(null).drop(from).chunked(CONTACTS_IN_ONE)) tell(Sync.CONTACT, buildJsonObject { put("c", JsonArray(part)) }, device = device)
        tell(Sync.CONTACT, buildJsonObject { put("own", ownToken()) }, device = device)
    }

    private fun ownToken() = buildJsonObject {
        put("tok", Encoding.b64url(account.contactToken!!))
        put("ver", account.contactVersion)
    }

    private fun entries(user: String?): List<JsonObject> = db.query(
        """
        SELECT user_id, username, fingerprint, list_ref, state, token, token_ver, token_dev, name, verified_at, muted FROM contacts
        WHERE state <> ${ContactState.REQUEST.ordinal} AND fingerprint IS NOT NULL AND (? IS NULL OR user_id = ?) ORDER BY added_at, user_id
        """,
        user, user,
    ) {
        buildJsonObject {
            put("u", it.text(0))
            put("n", it.text(1))
            put("fp", Encoding.b64url(it.blob(2)))
            put("lv", if (it.isNull(3)) 1 else it.text(3).substringBefore(':').toLong())
            put("s", if (it.int(4) == ContactState.BLOCKED.ordinal) "blocked" else "ok")
            if (!it.isNull(5)) {
                put("tok", Encoding.b64url(it.blob(5)))
                put("ver", it.long(6))
                put("dev", it.int(7))
            }
            if (!it.isNull(8)) put("name", it.text(8))
            it.longOrNull(9)?.let { at -> put("vf", at) }
            if (it.bool(10)) put("mute", true)
        }
    }

    // ---- the grant ----

    /** What a new device gets from the main one: as many contacts as fit, and how many that were (§12.2). */
    fun grant(device: Int): Pair<ByteArray, Int> {
        val head = buildJsonObject {
            put("device", device)
            put("own", ownToken())
            put("intro", Encoding.b64url(account.introToken!!))
            put("iver", account.introVersion)
        }
        var room = GRANT_MAX - head.toString().length - 20
        val some = entries(null).takeWhile { e ->
            room -= e.toString().encodeToByteArray().size + 1
            room >= 0
        }
        return JsonObject(head + ("c" to JsonArray(some))).toString().encodeToByteArray() to some.size
    }

    // ---- what the others say ----

    fun hearToken(c: Incoming) {
        val own = c.inner("own") ?: return
        val token = own.bytes("tok", 32) ?: return
        val version = own.number("ver") ?: return
        if (version <= account.contactVersion) return
        account.contactToken = token
        account.contactVersion = version
        account.contactPending = 0
    }

    /**
     * Contacts that another own device knows. A pin from there counts only for somebody who is new here (§12.2). Returns
     * who has to be looked up because of another one. [main] says whether the main device wrote this: only its word
     * counts for a verified safety number, since a linked computer is easier to get at.
     */
    fun hearContacts(c: Incoming, main: Boolean): List<String> {
        val look = ArrayList<String>()
        for (e in c.inners("c")) {
            val user = e.text("u")?.takeIf { Encoding.isCanonicalUuid(it) && it != me } ?: continue
            val name = e.text("n")?.takeIf(Usernames::isValid) ?: continue
            val fingerprint = e.bytes("fp", 32) ?: continue
            val version = e.number("lv")?.takeIf { it in 1..0x7fffffff } ?: continue
            val state = if (e.text("s") == "blocked") ContactState.BLOCKED else ContactState.ACCEPTED
            val old = store.contact(user)
            if (old == null) {
                store.addContact(user, name, state, now())
                db.execute("UPDATE contacts SET aik = ?, list = ?, fingerprint = ? WHERE user_id = ?", fingerprint, crypto.pinnedVersion(version), fingerprint, user)
            } else {
                if (old.state != state) {
                    store.setContactState(user, state)
                    if (state == ContactState.BLOCKED) {
                        db.execute("DELETE FROM outbox WHERE user_id = ?", user)
                        db.execute("DELETE FROM receipts_out WHERE user_id = ?", user)
                    }
                }
                val mine = db.query("SELECT fingerprint FROM contacts WHERE user_id = ?", user) { it.blob(0) }.single()
                if (!mine.contentEquals(fingerprint)) look += user
            }
            val token = e.bytes("tok", 32)
            val tokenVersion = e.number("ver")?.takeIf { it > 0 }
            if (token != null && tokenVersion != null) {
                db.execute("UPDATE contacts SET token = ?, token_ver = ?, token_dev = ? WHERE user_id = ? AND token_ver < ?", token, tokenVersion, e.number("dev") ?: 0L, user, tokenVersion)
            }
            store.rename(user, e.text("name")?.let { take(sanitizeForDisplay(it, keepNewlines = false), 60) })
            store.setMuted(user, e.flag("mute"))
            if (main && user !in look) store.setVerified(user, e.number("vf"))
            ledger.check(user, null, now())
            store.changed(user)
        }
        return look
    }

    companion object {
        /** `self_copy_delay_s`. Tests have no time for that. */
        internal var wait = 2_000L..20_000L
        const val GRANT_MAX = 262_100
        private const val CONTACTS_IN_ONE = 40
        private const val DELETED_IN_ONE = 100
    }
}
