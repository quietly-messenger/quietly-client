package org.quietly.client.engine

import org.quietly.client.api.ApiException
import org.quietly.client.api.EnvelopeJson
import org.quietly.client.api.Server
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.CryptoException
import org.quietly.client.crypto.Encoding
import org.quietly.client.crypto.Envelope
import org.quietly.client.crypto.Opened
import org.quietly.client.db.ContactState
import org.quietly.client.db.MessageStore
import org.quietly.client.db.blobOrNull
import org.quietly.client.db.int
import org.quietly.client.db.longOrNull
import kotlin.random.Random

/**
 * Takes envelopes from the server to content (PROTOCOL.md §5.3 to §5.6). Each envelope is one transaction with the new
 * session state and everything that follows from it, and is acknowledged only after that.
 */
internal class Receiver(
    private val ledger: Ledger,
    private val store: MessageStore,
    private val account: Account,
    private val people: People,
    private val contents: Contents,
    private val crypto: Crypto,
    private val server: Server,
    private val now: () -> Long,
    private val random: Random,

    /** Looks at the own account in the directory and takes over its list. */
    private val askOwn: suspend () -> Unit,
) {
    private val db get() = ledger.db
    private val lookups = ArrayDeque<Pair<Long, Boolean>>()

    /** People whose device list changed according to a message. Asked for after the envelopes are done. */
    val refresh = LinkedHashSet<String>()

    private sealed interface Step {
        data object Done : Step

        /** The names on the envelope need a look at the directory first. */
        class Ask(val user: String) : Step
    }

    /** True if the envelope may be acknowledged. Throws only if the network is gone or the database fails. */
    suspend fun take(e: EnvelopeJson): Boolean {
        val sha = crypto.sha256(e.sealed)
        val first = db.transaction { attempt(e, sha, null) }
        if (first is Step.Done) return true
        val user = (first as Step.Ask).user
        if (user == account.userId) {
            try {
                askOwn()
            } catch (x: ApiException) {
                // Without an answer the other device sends it again.
            }
            db.transaction { attempt(e, sha, null, asked = true) }
            return true
        }
        val known = people.find(user) != null
        if (!mayLookUp(known)) {
            park(e, sha)
            return true
        }
        val fresh = try {
            val answer = server.identity(user)
            db.transaction { people.check(answer, null).also { if (known) people.update(it) } }
        } catch (x: ApiException) {
            if (x.code == "user_not_found") {
                db.transaction { ledger.saw(e.id, sha, now()) }
                return true
            }
            park(e, sha)
            return true
        } catch (x: CryptoException) {
            // A false answer about this account. The pinned key stays, and the message is not believed.
            db.transaction { ledger.saw(e.id, sha, now()) }
            return true
        }
        db.transaction { attempt(e, sha, fresh) }
        return true
    }

    /** Envelopes whose sender could not be looked up yet, the oldest first. */
    suspend fun retryParked() {
        val waiting = db.query("SELECT id, sealed, tier, server_ts FROM parked ORDER BY at") { EnvelopeJson(it.text(0), it.text(2), false, it.blob(1), it.long(3)) }
        for (e in waiting) {
            if (lookups.count { it.first > now() - HOUR } >= Rules.LOOKUPS_PER_HOUR / 2) return
            db.execute("DELETE FROM parked WHERE id = ?", e.id)
            take(e)
        }
    }

    private fun park(e: EnvelopeJson, sha: ByteArray) = db.transaction {
        db.execute("INSERT OR REPLACE INTO parked (id, sealed, tier, server_ts, at) VALUES (?, ?, ?, ?, ?)", e.id, e.sealed, e.tier, e.serverTs, now())
        db.execute("DELETE FROM parked WHERE id NOT IN (SELECT id FROM parked ORDER BY at DESC LIMIT ?)", Rules.REQUESTS_MAX)
        // It may be seen again from here, but not from the server.
        db.execute("DELETE FROM seen WHERE id = ? OR sha = ?", e.id, sha)
    }

    /** Anyone can name anyone on an envelope, and the directory would notice who is asked for. */
    private fun mayLookUp(known: Boolean): Boolean {
        val t = now()
        while (lookups.isNotEmpty() && lookups.first().first <= t - HOUR) lookups.removeFirst()
        if (lookups.size >= Rules.LOOKUPS_PER_HOUR) return false
        if (!known && lookups.count { !it.second } >= Rules.LOOKUPS_PER_HOUR / 2) return false
        lookups.addLast(t to known)
        return true
    }

    private fun attempt(e: EnvelopeJson, sha: ByteArray, fresh: Checked?, asked: Boolean = false): Step {
        if (ledger.seenBefore(e.id, sha)) return Step.Done
        val envelope = try {
            crypto.openEnvelope(account.self!!, e.sealed)
        } catch (x: CryptoException) {
            if (x.ownFault) throw x // not acknowledged: the message is good, and this device is not
            return done(e, sha)
        }
        val user = Encoding.bytesToUuid(envelope.userId)
        val own = user == account.userId
        if (own && envelope.deviceId == account.deviceId) return done(e, sha)

        val session = ledger.sessions(user, envelope.deviceId).firstOrNull { it.info.tag.contentEquals(envelope.tag) }
        if (session != null) {
            val opened = try {
                crypto.open(account.self!!, session.blob, envelope.inner, now())
            } catch (x: CryptoException) {
                if (x.ownFault && (x.code != CryptoException.STORED_DAMAGED || crypto.isSession(session.blob))) throw x
                failed(user, envelope.deviceId, session, x.code)
                return done(e, sha)
            }
            val seq = nextSeq()
            ledger.saveSession(session.id, opened.session)
            if (session.firstSeq == null) ledger.setSession(session.id, "first_seq", seq)
            decrypted(e, envelope, session.id, opened)
            return done(e, sha)
        }

        val initial = envelope.initial
        if (envelope.type != FIRST || initial == null) {
            failed(user, envelope.deviceId, null, CryptoException.NOT_DECRYPTED)
            return done(e, sha)
        }
        val spk = db.query("SELECT id, spk FROM manifests WHERE spk_id = ?", initial.signedPrekeyId) { it.long(0) to it.blob(1) }.firstOrNull()
        val oneTime = if (initial.oneTimeId == 0L) null else db.query("SELECT key FROM one_time WHERE id = ?", initial.oneTimeId) { it.blob(0) }.firstOrNull()
        val replayed = db.query("SELECT 1 FROM replays WHERE replay = ?", initial.replayId) { true }.isNotEmpty()
        if (spk == null || (initial.oneTimeId != 0L && oneTime == null) || replayed) {
            failed(user, envelope.deviceId, null, CryptoException.NOT_DECRYPTED)
            return done(e, sha)
        }

        val known = ledger.device(user, envelope.deviceId)
        if (known != null && known.peer == null) return done(e, sha) // a removed device says nothing any more
        val stranger = !own && people.find(user) == null
        val listed = fresh?.verified?.devices?.firstOrNull { it.id == envelope.deviceId }
        val peer = when {
            known != null && known.ident.contentEquals(initial.ident) -> known.peer!!
            listed != null && listed.ident.contentEquals(initial.ident) -> listed.peer
            fresh != null || asked -> return done(e, sha)
            else -> return Step.Ask(user)
        }
        val opened = try {
            crypto.respond(account.self!!, peer, envelope.inner, initial.signedPrekeyId to spk.second, oneTime?.let { initial.oneTimeId to it }, now())
        } catch (x: CryptoException) {
            if (x.ownFault) throw x
            return done(e, sha)
        }
        db.execute("INSERT INTO replays (replay, manifest) VALUES (?, ?)", initial.replayId, spk.first)
        if (oneTime != null) db.execute("UPDATE one_time SET used_at = coalesce(used_at, ?) WHERE id = ?", e.serverTs, initial.oneTimeId)
        if (stranger) {
            people.add(fresh!!, ContactState.REQUEST)
            tooManyRequests()
        }
        val seq = nextSeq()
        val id = ledger.addSession(user, envelope.deviceId, opened.session, seq, seq, recovery = false)
        decrypted(e, envelope, id, opened)
        return done(e, sha)
    }

    private fun done(e: EnvelopeJson, sha: ByteArray): Step {
        ledger.saw(e.id, sha, now())
        return Step.Done
    }

    private fun nextSeq() = (account.sequence + 1).also { account.sequence = it }

    /** The oldest unread ones go first. */
    private fun tooManyRequests() {
        val extra = db.query(
            "SELECT user_id FROM contacts WHERE state = ? ORDER BY read_up_to > 0, added_at DESC LIMIT -1 OFFSET ?",
            ContactState.REQUEST.ordinal, Rules.REQUESTS_MAX,
        ) { it.text(0) }
        for (u in extra) {
            ledger.forgetUser(u)
            store.deleteContact(u)
        }
    }

    // ---- a message that decrypted ----

    private fun decrypted(e: EnvelopeJson, envelope: Envelope, sessionId: Long, opened: Opened) {
        val info = opened.session.info
        val user = Encoding.bytesToUuid(info.userId)
        val device = ledger.device(user, info.deviceId) ?: return
        val own = user == account.userId
        val accepted = own || people.find(user)?.state == ContactState.ACCEPTED
        ledger.setSession(sessionId, "heard", account.sequence)
        val content = Incoming.parse(opened.content)
        val wasConfirmed = device.confirmedOnce

        if (info.confirmed) {
            ledger.set(device, "bad_row", 0)
            ledger.set(device, "confirmed_once", true)
            ledger.set(device, "waiting_since", 0)
            ledger.set(device, "starts", 0)
            ledger.set(device, "first_start", 0)
            if (info.generation > device.generation) ledger.set(device, "generation", info.generation)
            release(user, device.id, info.tag, sessionId)
        }

        if (content != null) {
            val session = ledger.session(sessionId)!!
            if (content.recovery && envelope.type == FIRST && session.rs == 0) ledger.setSession(sessionId, "rs", 1)
            if (info.confirmed) {
                obeyStartOver(user, device.id, sessionId)
                handle(user, device.id, content, e.serverTs)
            } else if (wasConfirmed || content.type in Contents.NEEDS_CONFIRMATION || content.type.startsWith("sync.")) {
                ledger.hold(user, device.id, info.tag, opened.content, Kind.wakes(content.type), e.serverTs, now())
                if (content.type == Kind.HELLO) content.bytes("tok", 32)?.let { ledger.setSession(sessionId, "held_token", it) }
            } else {
                handle(user, device.id, content, e.serverTs)
            }
        }
        val (all, _) = ledger.choose(user, device.id, sessionId, now())
        val session = all.firstOrNull { it.id == sessionId }
        if (session != null && accepted && ledger.answerDue(session, device, all, envelope.type)) {
            // An empty message, so that the other side knows that this session works. The [Sender] writes it.
            ledger.setSession(sessionId, "answer_at", maxOf(now(), session.ackedAt + HOUR))
            ledger.setSession(sessionId, "answers", 0)
        }

        // Written to us with the intro token although we are contacts: our own token did not arrive there.
        if (accepted && !own && e.tier == "intro" && e.serverTs > device.helloAt && now() - device.helloAt > DAY) {
            ledger.set(device, "hello_ver", 0)
            ledger.set(device, "hello_due", now())
        }
        ledger.check(user, device.id, now())
    }

    /** What waited for this session to be confirmed. */
    private fun release(user: String, device: Int, tag: ByteArray, sessionId: Long) {
        val waiting = db.query("SELECT id, content, server_ts, message FROM held WHERE user_id = ? AND device_id = ? AND tag = ? ORDER BY id", user, device, tag) {
            Held(it.long(0), it.blob(1), it.long(2), it.longOrNull(3))
        }
        if (waiting.isEmpty()) return
        obeyStartOver(user, device, sessionId)
        for (h in waiting) {
            db.execute("DELETE FROM held WHERE id = ?", h.id)
            val content = Incoming.parse(h.content) ?: continue
            if (h.message != null) contents.confirm(user, device, h.message, content) else handle(user, device, content, h.serverTs)
        }
    }

    private class Held(val id: Long, val content: ByteArray, val serverTs: Long, val message: Long?)

    /** After a day without confirmation, text and photos are shown with a mark. The rest goes on waiting. */
    fun showHeld() = db.transaction {
        val old = db.query("SELECT user_id, content, server_ts, id FROM held WHERE message IS NULL AND at < ? ORDER BY id", now() - DAY) { Triple(it.text(0), it.blob(1), it.long(2)) to it.long(3) }
        for ((h, id) in old) {
            val content = Incoming.parse(h.second) ?: continue
            if (!Kind.wakes(content.type)) continue
            val message = contents.showUnconfirmed(h.first, content, h.third) ?: -1
            db.execute("UPDATE held SET message = ? WHERE id = ?", message, id)
        }
    }

    /** The peer started over: whatever it had before this session does not work for it any more (§5.6). */
    private fun obeyStartOver(user: String, device: Int, sessionId: Long) {
        val s = ledger.session(sessionId) ?: return
        if (s.rs != 1) return
        ledger.setSession(sessionId, "rs", 2)
        for (other in ledger.sessions(user, device)) {
            if (other.id != sessionId && other.firstSeq != null && other.firstSeq < s.createdSeq) ledger.saveSession(other.id, crypto.markSetAside(other.blob))
        }
        // It may have gone back to an older copy of its data, which knows nothing of what we sent in our own starts.
        ledger.forgetUnconfirmed(user, device)
    }

    private fun handle(user: String, device: Int, content: Incoming, serverTs: Long) {
        val person = people.find(user)
        content.ownList?.let { if (person != null && newer(it, person.listRef)) refresh += user }
        content.ourList?.let {
            val ours = account.listInfo().ref
            if (newer(it, ours)) refresh += account.userId!!
            if (user != account.userId && account.tookOverAt > 0) account.notAccepted = if (it != ours && !newer(it, ours) && knowsBetter(user)) 1 else 0
        }
        contents.receive(user, device, content, serverTs)
    }

    /**
     * Whether this contact should know our list by now: a day has gone by since another device took over, and they had
     * something from us since. If they still name the old one, they refuse the new one, because it has a device that they
     * saw removed (§3.5).
     */
    private fun knowsBetter(user: String): Boolean = now() - account.tookOverAt > DAY && db.query(
        "SELECT 1 FROM receipts_in r JOIN contents c ON c.id = r.content WHERE c.user_id = ? AND c.created_at > ? AND r.at < ? LIMIT 1",
        user, account.tookOverAt, now() - HOUR,
    ) { true }.isNotEmpty()

    private fun newer(theirs: String, known: String?): Boolean {
        val v = theirs.substringBefore(':').toLongOrNull() ?: return false
        return v > (known?.substringBefore(':')?.toLongOrNull() ?: 0)
    }

    // ---- a message that did not ----

    private fun failed(user: String, deviceId: Int, session: StoredSession?, code: Int) {
        if (code == CryptoException.REPEATED) return
        val device = ledger.device(user, deviceId)?.takeIf { it.peer != null } ?: return
        if (user != account.userId && people.find(user)?.state != ContactState.ACCEPTED) return
        when (code) {
            CryptoException.STORED_DAMAGED -> {
                session?.let { ledger.deleteSession(it.id) }
                startOver(device, limited = false)
            }
            CryptoException.OUT_OF_REACH -> if (session?.info?.confirmed == true) startOver(device, limited = true)
            CryptoException.NOT_DECRYPTED, CryptoException.TOO_LATE -> {
                ledger.set(device, "bad_row", device.badRow + 1)
                if (device.badRow + 1 >= BAD_ROW) startOver(device, limited = true)
            }
        }
    }

    /**
     * Plans a new session: with the next message of the user, or after a few hours. Not at once, because anyone can send
     * an envelope that does not decrypt, and a quick reaction would tell them who is a contact.
     */
    private fun startOver(device: Device, limited: Boolean) {
        if (device.startOver || (limited && now() - device.startedOver < DAY)) return
        val at = now() + random.nextLong(HOUR, 12 * HOUR)
        ledger.set(device, "start_over", true)
        ledger.set(device, "start_over_at", at)
        ledger.check(device.userId, device.id, at)
    }

    private companion object {
        const val FIRST = 1
        const val BAD_ROW = 3
    }
}
