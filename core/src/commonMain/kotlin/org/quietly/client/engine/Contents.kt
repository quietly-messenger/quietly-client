package org.quietly.client.engine

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.Encoding
import org.quietly.client.db.ContactState
import org.quietly.client.db.MessageKind
import org.quietly.client.db.MessageRef
import org.quietly.client.db.MessageStatus
import org.quietly.client.db.MessageStore
import org.quietly.client.db.Reply
import org.quietly.client.db.bool
import org.quietly.client.db.int
import org.quietly.client.text.sanitizeForDisplay
import kotlin.random.Random

/** What the content of a message does (PROTOCOL.md §9). The sender is authenticated when this is called. */
internal class Contents(
    private val ledger: Ledger,
    private val store: MessageStore,
    private val account: Account,
    private val people: People,
    private val crypto: Crypto,
    private val now: () -> Long,
    private val random: Random,
    private val media: Media,
    private val own: Own,
) {
    private val db get() = ledger.db

    /** Files of deleted messages. The caller removes them after the transaction. */
    val files = mutableListOf<String>()

    /** New text or photos for the notification. */
    val news = mutableListOf<String>()

    /** Contacts whose keys another own device knows differently. */
    val look = LinkedHashSet<String>()

    fun receive(user: String, device: Int, c: Incoming, serverTs: Long) {
        if (user == account.userId) return fromOwn(device, c, serverTs)
        val person = people.find(user) ?: return
        if (person.state == ContactState.BLOCKED) return
        if (person.state == ContactState.REQUEST && c.type !in FROM_STRANGERS) return
        when (c.type) {
            Kind.TEXT, Kind.MEDIA -> message(user, device, c, serverTs, unconfirmed = false)
            Kind.REACT, Kind.EDIT, Kind.DEL -> {
                change(user, c, serverTs)
                if (person.state == ContactState.ACCEPTED && c.id != null) owe(user, device, c.id, quiet = true)
            }
            Kind.RECEIPT -> receipt(user, device, c)
            Kind.HELLO -> {
                val token = c.bytes("tok", 32)
                val version = c.number("ver")
                if (token != null && version != null && version > 0) people.token(user, device, token, version)
            }
            Kind.IDENT, Kind.ACK, Kind.RESET -> {}
            else -> if (c.show && c.id != null) {
                store.add(user, MessageRef(user, c.id), MessageKind.UNSUPPORTED, null, time(c.ts, serverTs), serverTs)
                news += user
            }
        }
    }

    /** What another device of this account did (§12.4). */
    private fun fromOwn(device: Int, c: Incoming, serverTs: Long) {
        when (c.type) {
            Sync.SENT -> {
                val chat = c.text("peer")?.takeIf { it != account.userId && Encoding.isCanonicalUuid(it) }
                // Nothing promises that the contact arrives first.
                if (chat != null && store.contact(chat) == null) keep(account.userId!!, MessageRef(chat, UNKNOWN_CONTACT), c, serverTs, chat)
                else if (chat != null) sentByOwn(chat, device, c, serverTs)
            }
            Sync.READ -> {
                val chat = c.text("peer")
                val m = c.ref("to")?.let(store::message)
                if (m != null && m.chat == chat) store.markRead(chat, m.id)
            }
            Sync.CONTACT -> {
                own.hearToken(c)
                look += own.hearContacts(c, main = account.listInfo().devices.any { it.primary && it.id == device })
                for (user in c.inners("c").mapNotNull { it.text("u") }) contactKnown(user)
            }
            Sync.RECEIPT -> for (id in c.texts("ids").take(Limits.RECEIPT_IDS)) {
                val ref = MessageRef(account.userId!!, id)
                val m = store.message(ref)
                if (m != null) store.advance(m.id, MessageStatus.DELIVERED)
                else if (!store.known(ref)) keep(ref.sender, ref, Incoming.of(Sync.RECEIPT, id), serverTs)
            }
            Sync.DELETED -> for (r in c.inners("ids").take(200)) {
                val ref = r.ref("r") ?: continue
                val m = store.message(ref) ?: continue
                store.hide(m.id)
                files += store.purgeHidden(m.id)
            }
            Kind.RECEIPT -> return receipt(account.userId!!, device, c)
            else -> return
        }
        if (c.id != null) owe(account.userId!!, device, c.id)
    }

    private fun sentByOwn(chat: String, device: Int, c: Incoming, serverTs: Long) {
        val what = c.original("c") ?: return
        when (what.type) {
            Kind.TEXT, Kind.MEDIA -> message(account.userId!!, device, what, serverTs, unconfirmed = false, chat)
            Kind.REACT, Kind.EDIT, Kind.DEL -> change(account.userId!!, what, serverTs, chat)
        }
    }

    /** What another device of this account sent to [chat] before this one knew the contact. */
    fun contactKnown(chat: String) {
        if (store.contact(chat) == null) return
        val waiting = db.query("SELECT id, content, server_ts FROM early WHERE ref_user = ? AND ref_id = ? ORDER BY id", chat, UNKNOWN_CONTACT) { Triple(it.long(0), it.blob(1), it.long(2)) }
        for ((row, content, serverTs) in waiting) {
            db.execute("DELETE FROM early WHERE id = ?", row)
            sentByOwn(chat, 0, Incoming.parse(content) ?: continue, serverTs)
        }
    }

    /** Shown for a message in a session that was never confirmed: no receipt, no download, no links. */
    fun showUnconfirmed(user: String, c: Incoming, serverTs: Long): Long? {
        val person = people.find(user) ?: return null
        if (person.state == ContactState.BLOCKED) return null
        return message(user, 0, c, serverTs, unconfirmed = true)
    }

    fun confirm(user: String, device: Int, message: Long, c: Incoming) {
        db.execute("UPDATE messages SET unconfirmed = 0 WHERE id = ?", message)
        if (people.find(user)?.state == ContactState.ACCEPTED && c.id != null) {
            owe(user, device, c.id)
            media.fetchPhotos(message)
        }
        store.changed(user)
    }

    /** [user] wrote it, and [chat] is where it belongs: another one if an own device sent it. */
    private fun message(user: String, device: Int, c: Incoming, serverTs: Long, unconfirmed: Boolean, chat: String = user): Long? {
        val id = c.id ?: return null
        val mine = user != chat
        val contactNow = mine || people.find(user)?.state == ContactState.ACCEPTED
        if (store.known(MessageRef(user, id))) {
            val old = db.query("SELECT id, unconfirmed FROM messages WHERE sender = ? AND msg_id = ?", user, id) { it.long(0) to it.bool(1) }.firstOrNull()
            // What is shown as "not confirmed" may be a forgery, so the copy that is confirmed replaces it.
            if (!unconfirmed && old != null && old.second) files += store.forget(old.first, MessageRef(user, id))
            else {
                // The first receipt may have been lost, but an immediate one would let a contact ask whether this phone is on.
                if (!unconfirmed && contactNow && !mine) owe(user, device, id, quiet = true)
                return null
            }
        }
        val text = c.text("b")?.let { sanitizeForDisplay(it) }
        if (text != null && !textFits(text)) return null
        val contact = contactNow
        val attachments = if (c.type == Kind.MEDIA) media.received(c.inners("att"), fetch = contact && !unconfirmed) else emptyList()
        if (c.type == Kind.TEXT && text.isNullOrBlank()) return null
        // Kinds of attachments that this version does not know leave a trace, because something was sent.
        val kind = if (c.type == Kind.TEXT) MessageKind.TEXT else if (attachments.isEmpty()) MessageKind.UNSUPPORTED else MessageKind.MEDIA
        val reply = c.ref("re")?.takeIf { it.sender == chat || it.sender == account.userId }
            ?.let { Reply(it, take(sanitizeForDisplay(c.inner("re")?.text("q").orEmpty()), Limits.QUOTE)) }
        val ref = MessageRef(user, id)
        val row = store.add(chat, ref, kind, text, time(c.ts, serverTs), serverTs, if (mine) MessageStatus.SENT else MessageStatus.NONE, reply, attachments, seen = false)
        if (row != null) {
            db.execute("UPDATE messages SET unconfirmed = ?, claimed_at = ? WHERE id = ?", unconfirmed, c.ts, row)
            if (!mine) news += user
            early(ref)
        }
        if (!unconfirmed && contact && !mine) owe(user, device, id)
        return row
    }

    /** The sender's clock, unless it is ahead of the server's. */
    private fun time(ts: Long, serverTs: Long) = if (ts <= 0 || ts > serverTs + 5 * MINUTE) serverTs else ts

    /**
     * [quiet] is for what nobody sees arriving. Its receipt goes with the next one for a text, or after hours: an answer
     * to a silent reaction would tell a contact that this phone is on.
     */
    private fun owe(user: String, device: Int, id: String, quiet: Boolean = false) {
        val wait = random.nextLong(if (quiet) Rules.QUIET_RECEIPT_DELAY else Rules.RECEIPT_DELAY)
        db.execute("INSERT OR IGNORE INTO receipts_out (user_id, msg_id, device_id, due, quiet) VALUES (?, ?, ?, ?, ?)", user, id, device, now() + wait, quiet)
    }

    /** After accepting a request: everything that came so far gets its receipt. */
    fun oweAll(user: String) {
        val ids = db.query("SELECT msg_id FROM messages WHERE chat = ? AND sender = ? AND kind <= ? AND unconfirmed = 0", user, user, MessageKind.MEDIA.ordinal) { it.text(0) }
        for (i in ids) owe(user, 0, i)
    }

    /** The edit, deletion or reaction of a message, which may not have arrived yet. */
    private fun change(user: String, c: Incoming, serverTs: Long, chat: String = user) {
        val ref = c.ref("to") ?: return
        if (ref.sender != chat && ref.sender != account.userId) return
        if (ref.sender != user && c.type != Kind.REACT) return // only one's own messages
        val m = store.message(ref)
        if (m == null) {
            if (store.known(ref)) return // it was deleted here
            keep(user, ref, c, serverTs, chat)
            return
        }
        if (m.chat != chat || m.deleted) return
        when (c.type) {
            Kind.REACT -> {
                val emoji = c.text("e")
                if (emoji == null && !c.isNull("e")) return
                if (emoji != null && (emoji.isEmpty() || emoji.encodeToByteArray().size > Limits.EMOJI_BYTES || sanitizeForDisplay(emoji.replace("\u200d", "")) != emoji.replace("\u200d", ""))) return
                store.react(m.id, user, emoji, minOf(c.ts, serverTs + 5 * MINUTE))
            }
            Kind.EDIT -> {
                val text = c.text("b")?.let { sanitizeForDisplay(it) } ?: return
                val rev = c.number("rev") ?: return
                if (!textFits(text) || m.kind == MessageKind.TEXT && text.isBlank()) return
                // Both times are the sender's. The server's would refuse an honest edit that arrives late.
                val written = db.query("SELECT coalesce(claimed_at, sent_at) FROM messages WHERE id = ?", m.id) { it.long(0) }.single()
                if (c.ts - written > Rules.EDIT_WINDOW || rev !in 1..Limits.EDITS) return
                val current = store.editRevision(m.id)
                if (rev < current || rev.toInt() == current && !larger(text, m.body.orEmpty())) return
                store.edit(m.id, rev.toInt(), text, time(c.ts, serverTs))
            }
            Kind.DEL -> files += store.erase(m.id)
        }
    }

    private fun larger(a: String, b: String): Boolean {
        val x = crypto.sha256(a.encodeToByteArray())
        val y = crypto.sha256(b.encodeToByteArray())
        for (i in x.indices) if (x[i] != y[i]) return (x[i].toInt() and 0xff) > (y[i].toInt() and 0xff)
        return false
    }

    private fun keep(user: String, ref: MessageRef, c: Incoming, serverTs: Long, chat: String = user) {
        val del = c.type == Kind.DEL
        db.execute("INSERT INTO early (user_id, chat, ref_user, ref_id, del, content, server_ts, at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", user, chat, ref.sender, ref.id, del, c.toString().encodeToByteArray(), serverTs, now())
        db.execute(
            "DELETE FROM early WHERE user_id = ? AND del = ? AND id NOT IN (SELECT id FROM early WHERE user_id = ? AND del = ? ORDER BY id DESC LIMIT ?)",
            user, del, user, del, if (del) Rules.EARLY_DEL_MAX else Rules.EARLY_MAX,
        )
    }

    private fun early(ref: MessageRef) {
        val waiting = db.query("SELECT id, user_id, content, server_ts, chat FROM early WHERE ref_user = ? AND ref_id = ? ORDER BY id", ref.sender, ref.id) {
            Triple(it.long(0), it.text(1), it.blob(2)) to (it.long(3) to it.text(4))
        }
        for ((w, at) in waiting) {
            db.execute("DELETE FROM early WHERE id = ?", w.first)
            val c = Incoming.parse(w.third) ?: continue
            if (c.type == Sync.RECEIPT) store.message(ref)?.let { store.advance(it.id, MessageStatus.DELIVERED) } else change(w.second, c, at.first, at.second)
        }
    }

    private fun receipt(user: String, device: Int, c: Incoming) {
        if (c.text("k") != "dlv") return
        val news = ArrayList<String>()
        for (id in c.texts("ids").take(Limits.RECEIPT_IDS)) {
            val rows = db.query("SELECT id, kind FROM contents WHERE user_id = ? AND msg_id = ?", user, id) { it.long(0) to it.text(1) }
            for ((content, kind) in rows) if (kind != Kind.HELLO && Kind.repeats(kind)) db.execute("INSERT OR IGNORE INTO receipts_in (content, device_id, at) VALUES (?, ?, ?)", content, device, now())
            val m = store.message(MessageRef(account.userId!!, id)) ?: continue
            if (m.chat != user) continue
            if (m.status < MessageStatus.DELIVERED) news += id
            store.advance(m.id, MessageStatus.DELIVERED)
        }
        own.delivered(news)
    }

    /** Receipts that are due, in batches, each as content of its own. Returns when the next ones are. */
    fun sendReceipts(): Long? = db.transaction {
        for ((user, device) in db.query("SELECT DISTINCT user_id, device_id FROM receipts_out WHERE due <= ?", now()) { it.text(0) to it.int(1) }) {
            val ids = db.query("SELECT msg_id FROM receipts_out WHERE user_id = ? AND device_id = ? AND (due <= ? OR quiet = 1) ORDER BY quiet, due", user, device, now()) { it.text(0) }
            val person = people.find(user)
            if (person?.state == ContactState.ACCEPTED && !person.stopped) {
                for (part in ids.chunked(Limits.RECEIPT_IDS)) {
                    val body = buildJsonObject {
                        put("k", "dlv")
                        put("ids", kotlinx.serialization.json.JsonArray(part.map { kotlinx.serialization.json.JsonPrimitive(it) }))
                    }
                    ledger.addContent(user, Kind.RECEIPT, newId(crypto), body.toString(), now(), now(), device = device.takeIf { it > 0 })
                }
            }
            db.execute("DELETE FROM receipts_out WHERE user_id = ? AND device_id = ? AND (due <= ? OR quiet = 1)", user, device, now())
        }
        db.query("SELECT min(due) FROM receipts_out") { if (it.isNull(0)) null else it.long(0) }.single()
    }

    /** Many receipts at once would show when the phone was unlocked, so they are spread. */
    fun spreadReceipts() {
        // Those that became due while the app was locked would say the same.
        for ((user, id) in db.query("SELECT user_id, msg_id FROM receipts_out WHERE quiet = 1 AND due <= ?", now()) { it.text(0) to it.text(1) }) {
            db.execute("UPDATE receipts_out SET due = ? WHERE user_id = ? AND msg_id = ?", now() + random.nextLong(HOUR), user, id)
        }
        val many = db.query("SELECT user_id, msg_id FROM receipts_out WHERE quiet = 0") { it.text(0) to it.text(1) }
        if (many.size <= FEW) return
        for ((user, ids) in many.groupBy { it.first }) {
            val at = now() + random.nextLong(Rules.RECEIPT_SPREAD)
            for ((_, id) in ids) db.execute("UPDATE receipts_out SET due = ? WHERE user_id = ? AND msg_id = ?", at, user, id)
        }
    }

    companion object {
        val NEEDS_CONFIRMATION = setOf(Kind.HELLO, Kind.IDENT, Kind.RECEIPT)
        private val FROM_STRANGERS = setOf(Kind.TEXT, Kind.HELLO, Kind.DEL)
        private const val FEW = 5

        /** In place of a message id in `early`: what waits for the contact itself. */
        private const val UNKNOWN_CONTACT = "contact"
    }
}
