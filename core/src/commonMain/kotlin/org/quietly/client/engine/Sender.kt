package org.quietly.client.engine

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.quietly.client.api.ApiException
import org.quietly.client.api.RecipientJson
import org.quietly.client.api.Server
import org.quietly.client.api.SubmitJson
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.CryptoException
import org.quietly.client.crypto.Encoding
import org.quietly.client.db.ContactState
import org.quietly.client.db.MessageStatus
import org.quietly.client.db.MessageStore
import org.quietly.client.db.int
import kotlin.random.Random

/**
 * Brings contents to the devices of contacts. Two steps that may stop anywhere: content is sealed into the outbox in
 * the same transaction as the new session state, and the outbox is emptied with exactly those bytes.
 */
internal class Sender(
    private val ledger: Ledger,
    private val store: MessageStore,
    private val account: Account,
    private val people: People,
    private val contents: Contents,
    private val crypto: Crypto,
    private val server: Server,
    private val now: () -> Long,
    private val random: Random,
    private val introBits: () -> Int,
) {
    private val db get() = ledger.db

    /** Does everything that is due and returns when there is something to do again. Throws if the network is gone. */
    suspend fun work(): Long? {
        while (true) {
            val receipts = contents.sendReceipts()
            for (u in ledger.unknownDevices(now() - 10 * MINUTE)) lookUp(u)
            for (d in ledger.devicesToCheck(now())) look(d)
            val letter = ledger.nextLetter(now())
            if (letter != null) {
                deliver(letter)
                continue
            }
            return listOfNotNull(receipts, ledger.nextCheck(), ledger.nextTry()).minOrNull() ?: return null
        }
    }

    // ---- sealing ----

    private sealed interface Plan {
        data object Nothing : Plan
        class NewSession(val startOver: Boolean) : Plan
    }

    private suspend fun look(d: Device) {
        val plan = db.transaction { sealOrPlan(d.userId, d.id, null, startOver = false) }
        if (plan !is Plan.NewSession) return
        // Asked for before the session exists: its 24 hours count from here.
        val at = now()
        val bundle = try {
            server.bundle(d.userId, d.id)
        } catch (x: ApiException) {
            return noBundle(d, x)
        }
        db.transaction {
            val device = ledger.device(d.userId, d.id)?.takeIf { it.peer != null } ?: return@transaction
            if (plan.startOver) for (s in ledger.sessions(d.userId, d.id)) if (!s.info.receiveOnly) ledger.saveSession(s.id, crypto.markSetAside(s.blob))
            val before = ledger.sessions(d.userId, d.id)
            val recovery = plan.startOver || before.any { it.recovery && !it.info.proven }
            val generation = crypto.nextGeneration(device.generation, device.restored)
            val started = try {
                crypto.initiate(
                    account.self!!, device.peer!!, bundle.manifest, bundle.manifestSignature, bundle.oneTime?.let { it.id to it.key },
                    device.lastManifest, at, generation,
                )
            } catch (x: CryptoException) {
                // Keys that do not belong to this device, or old ones. Somebody may be at work there, so nothing is sent.
                ledger.set(device, "check_at", now() + HOUR)
                markUnsent(device.userId)
                return@transaction
            }
            ledger.set(device, "last_manifest", started.manifestId)
            ledger.set(device, "generation", generation)
            ledger.set(device, "restored", false)
            ledger.set(device, "starts", device.starts + 1)
            if (device.starts == 0) ledger.set(device, "first_start", now())
            ledger.set(device, "started_at", now())
            val id = ledger.addSession(d.userId, d.id, started.session, account.sequence, null, recovery)
            if (plan.startOver) {
                ledger.set(device, "start_over", false)
                ledger.set(device, "start_over_at", null)
                ledger.set(device, "started_over", now())
                ledger.set(device, "bad_row", 0)
                // The mark travels on every message of this session. This one is for when there is no other.
                ledger.addContent(d.userId, Kind.RESET, newId(crypto), "{}", now(), now(), device = d.id)
            }
            sealOrPlan(d.userId, d.id, id, startOver = plan.startOver)
        }
    }

    private suspend fun noBundle(d: Device, x: ApiException) = when (x.code) {
        "device_unknown", "user_not_found", "not_found" -> {
            lookUp(d.userId)
            db.transaction { ledger.device(d.userId, d.id)?.let { ledger.set(it, "check_at", now() + HOUR) } }
            markUnsent(d.userId)
        }
        else -> db.transaction { ledger.device(d.userId, d.id)?.let { ledger.set(it, "check_at", now() + (x.retryAfterSeconds ?: 600) * 1000) } } ?: Unit
    }

    /** Seals what [device] still has to get. [fresh] is a session that was just started for it. */
    private fun sealOrPlan(user: String, device: Int, fresh: Long?, startOver: Boolean): Plan {
        val d = ledger.device(user, device)?.takeIf { it.peer != null } ?: return Plan.Nothing
        ledger.set(d, "check_at", null)
        val person = people.find(user) ?: return Plan.Nothing
        if (person.state != ContactState.ACCEPTED || person.stopped || person.gone) return Plan.Nothing

        answerAll(d)
        answers(d, person)
        val (all, chosen) = ledger.choose(user, device, fresh, now())
        val session = if (fresh != null) all.firstOrNull { it.id == fresh } else chosen
        var open = ledger.contentsFor(d, session?.id ?: -1, now()).filter { it.session == null }

        // Our token goes along with the next thing that is sent, and after a day without one by itself.
        val version = account.contactVersion
        if (user != account.userId && d.helloVersion < version && (open.any { Kind.wakes(it.kind) } || (d.helloDue ?: Long.MAX_VALUE) <= now())) {
            hello(d, version)
            open = ledger.contentsFor(d, session?.id ?: -1, now()).filter { it.session == null }
        }

        if (fresh == null && d.startOver) {
            val asked = open.any { Kind.wakes(it.kind) && !it.sentBefore }
            if (asked || (d.startOverAt ?: 0) <= now() && startsToday() < Rules.START_OVER_PER_DAY) return Plan.NewSession(startOver = true)
        }
        if (session == null) {
            if (open.isEmpty()) return plannedLater(d)
            val wait = mayStart(d, open)
            if (wait == null) return Plan.NewSession(startOver = false)
            ledger.check(user, device, wait)
            return plannedLater(d)
        }

        val movesOver = session.info.confirmed || fresh != null || all.all { it.id == session.id || it.info.setAside || it.info.receiveOnly }
        var room = room(session)
        val tooOld = if (session.info.confirmed || ledger.device(user, device)!!.starts < 2) emptySet() else {
            // Nobody answers there. One old tablet must not get the same messages day after day.
            val before = open.filter { it.sentBefore && Kind.repeats(it.kind) }
            before.dropLast((Rules.REPEAT_MAX - ledger.repeatsIn(session.id)).coerceAtLeast(0)).map { it.id }.toSet()
        }
        for (c in open) {
            if (room == 0) break // the rest goes out after the confirmation, which looks here again
            if (c.sentBefore && !(Kind.repeats(c.kind) && movesOver) || c.id in tooOld) continue
            if (!seal(d, person, session.id, c, startOver || session.recovery)) return Plan.Nothing
            room--
        }
        if (session.info.confirmed) {
            for ((at, c) in ledger.lost(d, session.id)) if (at <= now() && !seal(d, person, session.id, c, recovery = false)) return Plan.Nothing
        }
        return plannedLater(d, session)
    }

    /** The other side keeps only so many messages of a session that it has not confirmed (§5.5). */
    private fun room(s: StoredSession): Int = if (s.info.confirmed || !s.info.initiator) Int.MAX_VALUE else
        (Rules.HELD_MAX - db.query("SELECT count(*) FROM deliveries WHERE session = ?", s.id) { it.int(0) }.single()).coerceAtLeast(0)

    /** Writes the empty answers that are due (§5.5). One that is over a limit waits and is not dropped. */
    private fun answerAll(d: Device) {
        val all = ledger.sessions(d.userId, d.id)
        for (s in all.sortedByDescending { it.heard }) {
            if ((s.answerAt ?: continue) > now()) continue
            if (s.info.receiveOnly || s.answers > 0 && (s.info.confirmed || !ledger.answerDue(s, d, all, 1))) {
                ledger.setSession(s.id, "answer_at", null)
                continue
            }
            val today = db.query("SELECT count(*) FROM contents WHERE user_id = ? AND device_id = ? AND kind = ? AND created_at > ?", d.userId, d.id, Kind.ACK, now() - DAY) { it.int(0) }.single()
            if (today >= Rules.ACKS_PER_DAY) {
                ledger.setSession(s.id, "answer_at", now() + HOUR)
                continue
            }
            ledger.setSession(s.id, "acked_at", now())
            val again = if (s.info.initiator || s.info.confirmed) null else Rules.ANSWER_AGAIN.getOrNull(s.answers)
            ledger.setSession(s.id, "answer_at", again?.let { now() + it })
            ledger.setSession(s.id, "answers", s.answers + 1)
            ledger.addContent(d.userId, Kind.ACK, newId(crypto), "{}", now(), now(), device = d.id, session = s.id, due = now() + random.nextLong(Rules.RECEIPT_DELAY))
        }
    }

    private fun plannedLater(d: Device, session: StoredSession? = null): Plan {
        val later = listOfNotNull(
            // Nobody may have answered by then, and the first message needs a new session.
            session?.info?.takeIf { it.initiator && !it.proven }?.let { it.fetchedAtMs + Rules.UNANSWERED + 1 },
            ledger.nextDue(d.userId, now()),
            d.helloDue?.takeIf { d.helloVersion < account.contactVersion && d.userId != account.userId },
            d.startOverAt?.takeIf { d.startOver },
            ledger.nextAnswer(d),
            session?.takeIf { it.info.confirmed }?.let { s -> ledger.lost(d, s.id).minOfOrNull { it.first } },
        ).minOrNull()
        if (later != null) ledger.check(d.userId, d.id, maxOf(later, now() + 1))
        return Plan.Nothing
    }

    /**
     * When a new session may start, or null for now. To a device that never answered there are four starts, whoever
     * wants them (§5.2). Later ones need a new message of the user or "try again", and a week.
     */
    private fun mayStart(d: Device, open: List<Due>): Long? {
        if (d.starts == 0 || d.confirmedOnce) return null
        val at = if (d.starts < Rules.STARTS.size) d.firstStart + Rules.STARTS[d.starts] else {
            if (open.none { Kind.wakes(it.kind) && it.createdAt > d.startedAt }) return now() + DAY // looked at again then, and nothing is sent
            d.startedAt + Rules.ASKED_START
        }
        return at.takeIf { it > now() }
    }

    private fun startsToday() = db.query("SELECT count(*) FROM devices WHERE started_over > ?", now() - DAY) { it.int(0) }.single()

    /** An answer that belongs into one session, whichever is chosen for everything else. */
    private fun answers(d: Device, person: Person) {
        for (c in ledger.contentsFor(d, -1, now())) {
            val id = c.session ?: continue
            if (c.sentBefore) continue
            val s = ledger.session(id)
            if (s == null || s.info.receiveOnly) db.execute("DELETE FROM contents WHERE id = ?", c.id) else seal(d, person, id, c, s.recovery)
        }
    }

    private fun hello(d: Device, version: Long) {
        db.execute("DELETE FROM contents WHERE user_id = ? AND device_id = ? AND kind = ?", d.userId, d.id, Kind.HELLO)
        val body = buildJsonObject {
            put("tok", Encoding.b64url(account.contactToken!!))
            put("ver", version)
        }
        ledger.addContent(d.userId, Kind.HELLO, newId(crypto), body.toString(), now(), now(), device = d.id)
        ledger.set(d, "hello_ver", version)
        ledger.set(d, "hello_at", now())
        ledger.set(d, "hello_due", null)
    }

    /** False if the session turned out to be damaged. It is gone then, and the next look starts a new one. */
    private fun seal(d: Device, person: Person, sessionId: Long, c: Due, recovery: Boolean): Boolean {
        val s = ledger.session(sessionId) ?: return false
        val first = s.info.initiator && !s.info.proven
        val content = assemble(c.kind, c.msgId, c.ts, c.body, account.listInfo().ref, person.listRef.orEmpty(), recovery && first)
        val sealed = try {
            // The copy for the own devices is a little longer, and both should have the same size (§8).
            val size = if (d.userId != account.userId && Kind.copied(c.kind) && ledger.devicesOf(account.userId!!).isNotEmpty()) crypto.bucket(s.blob, content.size + COPY) else 0
            crypto.seal(account.self!!, s.blob, content, size, now())
        } catch (x: CryptoException) {
            if (x.ownFault && (x.code != CryptoException.STORED_DAMAGED || crypto.isSession(s.blob))) throw x
            if (x.code == CryptoException.STORED_DAMAGED) {
                ledger.deleteSession(s.id)
                ledger.set(d, "start_over", true)
                ledger.set(d, "start_over_at", now() + random.nextLong(HOUR, 12 * HOUR))
            }
            ledger.check(d.userId, d.id, now() + MINUTE)
            return false
        }
        ledger.saveSession(s.id, sealed.session)
        if (d.waitingSince == 0L && sealed.session.info.waitingSinceMs != 0L) ledger.set(d, "waiting_since", sealed.session.info.waitingSinceMs)
        ledger.post(c.id, d.userId, d.id, s.id, sealed.blob, !Kind.wakes(c.kind), if (first) s.info.fetchedAtMs + Rules.UNANSWERED else null)
        ledger.sent(c.id, d.id, s.id, now())
        return true
    }

    // ---- posting ----

    private suspend fun deliver(l: Letter) {
        if (l.until != null && now() > l.until) {
            // Nobody can open it any more. It goes out again in the next session.
            db.transaction {
                db.execute("DELETE FROM outbox WHERE id = ?", l.id)
                ledger.check(l.user, l.device, now())
            }
            return
        }
        val person = people.find(l.user)
        if (person == null || person.stopped || person.state == ContactState.BLOCKED) {
            db.execute("DELETE FROM outbox WHERE id = ?", l.id)
            return
        }
        val token = (person.token ?: ledger.session(l.session)?.heldToken)?.takeIf { !l.rejected }
        val body = SubmitJson(
            RecipientJson(l.user, l.device), l.sealed, l.quiet,
            if (token == null) server.time().let { at -> SubmitJson.Pow(at, crypto.introWork(at, Encoding.uuidToBytes(l.user), l.device, l.sealed, introBits())) } else null,
        )
        try {
            val answer = server.submit(token ?: person.intro ?: return rejected(l, intro = true), body)
            db.transaction {
                db.execute("DELETE FROM outbox WHERE id = ?", l.id)
                db.execute("UPDATE deliveries SET accepted = 1 WHERE content = ? AND device_id = ? AND session = ?", l.content, l.device, l.session)
                messageOf(l.content)?.let { store.advance(it, MessageStatus.SENT, answer.serverTs) }
            }
        } catch (x: ApiException) {
            when (x.code) {
                "delivery_rejected" -> rejected(l, intro = token == null)
                "queue_full" -> again(l, FULL[minOf(l.tries, FULL.size - 1)], unsent = true)
                "rate_limited" -> again(l, (x.retryAfterSeconds ?: 30) * 1000, unsent = false)
                "pow_stale", "pow_invalid" -> again(l, 5_000, unsent = false)
                else -> again(l, BACK_OFF[minOf(l.tries, BACK_OFF.size - 1)], unsent = l.tries > 2)
            }
        }
    }

    private suspend fun rejected(l: Letter, intro: Boolean) {
        if (!intro) {
            // Their token changed. The intro token gets this one through, and their next "hello" brings the new one.
            db.transaction {
                people.set(l.user, "token", null)
                db.execute("UPDATE outbox SET rejected = 1 WHERE user_id = ?", l.user)
            }
            return
        }
        again(l, BACK_OFF[minOf(l.tries, BACK_OFF.size - 1)], unsent = true)
        if (now() - (people.find(l.user)?.lookedUp ?: 0) > 10 * MINUTE) lookUp(l.user)
    }

    private fun again(l: Letter, wait: Long, unsent: Boolean) = db.transaction {
        db.execute("UPDATE outbox SET tries = tries + 1, next_try = ? WHERE id = ?", now() + wait, l.id)
        // Rejections are for the whole account, so the letters behind this one would meet the same.
        db.execute("UPDATE outbox SET next_try = max(next_try, ?) WHERE user_id = ? AND device_id = ?", now() + wait, l.user, l.device)
        if (unsent) messageOf(l.content)?.let(::unsent)
    }

    /** "Not sent", unless another device of the contact took it. The tries go on. */
    private fun unsent(message: Long) {
        if (store.message(message)?.status == MessageStatus.SENDING) store.setStatus(message, MessageStatus.FAILED)
    }

    private fun markUnsent(user: String) {
        val waiting = db.query(
            "SELECT DISTINCT c.message FROM contents c WHERE c.user_id = ? AND c.message IS NOT NULL AND NOT EXISTS (SELECT 1 FROM deliveries d WHERE d.content = c.id)",
            user,
        ) { it.long(0) }
        waiting.forEach(::unsent)
    }

    private fun messageOf(content: Long) = db.query("SELECT message FROM contents WHERE id = ? AND message IS NOT NULL", content) { it.long(0) }.firstOrNull()

    /** Asks the directory for a contact's current keys and devices. */
    suspend fun lookUp(user: String) {
        if (user == account.userId) return // [Upkeep] does that
        try {
            val answer = server.identity(user)
            db.transaction { people.update(people.check(answer, null)) }
        } catch (x: ApiException) {
            if (x.code == "user_not_found") {
                db.transaction {
                    people.set(user, "gone", true)
                    people.set(user, "looked_up", now())
                    db.execute("DELETE FROM outbox WHERE user_id = ?", user)
                }
                markUnsent(user)
                store.changed(user)
            }
        } catch (x: CryptoException) {
            people.set(user, "looked_up", now())
        }
    }

    private companion object {
        /** What `sync.sent` adds to a message. */
        const val COPY = 100
        val BACK_OFF = longArrayOf(10_000, MINUTE, 5 * MINUTE, 30 * MINUTE, 2 * HOUR, 12 * HOUR, DAY)
        val FULL = longArrayOf(10 * MINUTE, HOUR, 6 * HOUR, DAY)
    }
}
