package org.quietly.client.engine

import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.Session
import org.quietly.client.crypto.SessionInfo
import org.quietly.client.db.Row
import org.quietly.client.db.SqlDatabase
import org.quietly.client.db.blobOrNull
import org.quietly.client.db.bool
import org.quietly.client.db.int
import org.quietly.client.db.longOrNull

internal const val MINUTE = 60_000L
internal const val HOUR = 60 * MINUTE
internal const val DAY = 24 * HOUR

/** Parameters of PROTOCOL.md §17 that the client applies. */
internal object Rules {
    const val TTL = 30 * DAY

    /** A repeat can be sent after a month and then wait for another one. */
    const val ID_MEMORY = 61 * DAY
    const val UNANSWERED = 24 * HOUR
    const val HELD_MAX = 200

    /** From the second start in a row that nobody answered: how many old messages a start repeats. */
    const val REPEAT_MAX = 20

    /** When the starts towards a device that never answered are due, counted from the first. */
    val STARTS = longArrayOf(0, DAY, 3 * DAY, 9 * DAY)
    const val ASKED_START = 7 * DAY

    /** How often a message that seems lost goes out again in a session that works. */
    const val LOST_TRIES = 3

    /** When an answer that did not lead to a confirmation goes out again. */
    val ANSWER_AGAIN = longArrayOf(HOUR, 6 * HOUR, 24 * HOUR)
    const val ACKS_PER_DAY = 20
    const val REQUESTS_MAX = 100
    const val LOOKUPS_PER_HOUR = 20
    const val EARLY_MAX = 100
    const val EARLY_DEL_MAX = 1000
    const val START_OVER_PER_DAY = 10
    const val EDIT_WINDOW = 24 * HOUR
    const val RECEIPT_DELAY = 3_000L
    const val QUIET_RECEIPT_DELAY = 24 * HOUR
    const val RECEIPT_SPREAD = 120_000L
    const val TOKEN_SPREAD = 24 * HOUR
    const val PARKED_FOR = 7 * DAY
    const val ROTATION = 3 * DAY
    const val GRACE = 3 * DAY
    const val ONE_TIME_KEEP = 48 * HOUR
    const val ONE_TIME_BATCH = 32
    const val LINK_WAIT = 15 * MINUTE
    const val LIST_REFRESH = 30 * DAY
}

internal class Device(
    val userId: String,
    val id: Int,
    val ident: ByteArray,
    val peer: ByteArray?,
    val addedAt: Long,
    val lastManifest: Long,
    val generation: Long,
    val confirmedOnce: Boolean,
    val restored: Boolean,
    val starts: Int,
    val startedAt: Long,
    val firstStart: Long,
    val badRow: Int,
    val startOver: Boolean,
    val startOverAt: Long?,
    val startedOver: Long,
    val helloVersion: Long,
    val helloAt: Long,
    val helloDue: Long?,

    /** Since when we send in sessions that this device has not confirmed. 0: we do not. */
    val waitingSince: Long,
)

internal class StoredSession(
    val id: Long,
    val blob: ByteArray,
    val info: SessionInfo,
    val createdSeq: Long,
    val firstSeq: Long?,
    val recovery: Boolean,
    val rs: Int,
    val heldToken: ByteArray?,
    val ackedAt: Long,

    /** When an empty answer is due in this session, and how many went out for the same reason. */
    val answerAt: Long?,
    val answers: Int,
    val heard: Long,
)

internal class Due(
    val id: Long,
    val user: String,
    val session: Long?,
    val msgId: String,
    val kind: String,
    val body: String,
    val ts: Long,
    val message: Long?,
    val createdAt: Long,
    val sentBefore: Boolean,
)

internal class Letter(
    val id: Long,
    val content: Long,
    val user: String,
    val device: Int,
    val session: Long,
    val sealed: ByteArray,
    val quiet: Boolean,
    val until: Long?,
    val rejected: Boolean,
    val tries: Int,
)

/** The tables of the protocol. Every method belongs into a transaction of the caller. */
internal class Ledger(val db: SqlDatabase, private val crypto: Crypto) {
    // ---- devices ----

    fun device(user: String, id: Int): Device? = devices("WHERE user_id = ? AND device_id = ?", user, id).firstOrNull()
    fun devicesOf(user: String): List<Device> = devices("WHERE user_id = ? AND peer IS NOT NULL ORDER BY device_id", user)
    fun devicesToCheck(now: Long): List<Device> = devices("WHERE peer IS NOT NULL AND check_at <= ? ORDER BY check_at", now)

    private fun devices(where: String, vararg args: Any?) = db.query(
        """
        SELECT user_id, device_id, ident, peer, added_at, last_manifest, generation, confirmed_once, restored, starts, started_at,
          bad_row, start_over, start_over_at, started_over, hello_ver, hello_at, hello_due, waiting_since, first_start FROM devices $where
        """,
        *args,
    ) {
        Device(
            it.text(0), it.int(1), it.blob(2), it.blobOrNull(3), it.long(4), it.long(5), it.long(6), it.bool(7), it.bool(8), it.int(9), it.long(10), it.long(19),
            it.int(11), it.bool(12), it.longOrNull(13), it.long(14), it.long(15), it.long(16), it.longOrNull(17), it.long(18),
        )
    }

    /** Contacts that wait for something and of whom only another own device has told. */
    fun unknownDevices(before: Long): List<String> = db.query(
        "SELECT DISTINCT c.user_id FROM contents c JOIN contacts p ON p.user_id = c.user_id WHERE p.list_ref IS NULL AND p.looked_up < ?", before,
    ) { it.text(0) }

    fun set(d: Device, column: String, value: Any?) {
        db.execute("UPDATE devices SET $column = ? WHERE user_id = ? AND device_id = ?", value, d.userId, d.id)
    }

    /** Looks at this device again at [at], or earlier if that was planned already. */
    fun check(user: String, device: Int?, at: Long) {
        val where = if (device == null) "" else " AND device_id = $device"
        db.execute("UPDATE devices SET check_at = min(coalesce(check_at, ?), ?) WHERE user_id = ? AND peer IS NOT NULL$where", at, at, user)
    }

    fun nextCheck(): Long? = db.query("SELECT min(check_at) FROM devices WHERE peer IS NOT NULL") { it.longOrNull(0) }.single()

    fun putDevice(user: String, id: Int, ident: ByteArray, peer: ByteArray, primary: Boolean, createdAt: Long, now: Long) {
        db.execute(
            """
            INSERT INTO devices (user_id, device_id, ident, peer, is_primary, created_at, added_at) VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (user_id, device_id) DO UPDATE SET ident = excluded.ident, peer = excluded.peer, is_primary = excluded.is_primary
            """,
            user, id, ident, peer, primary, createdAt, now,
        )
    }

    /** The devices that were taken out since the key of this user is pinned. With an old list they would come back. */
    fun removedDevices(user: String): List<Int> = db.query("SELECT device_id FROM devices WHERE user_id = ? AND peer IS NULL", user) { it.int(0) }

    /** The row stays, so that a removed device never counts as new and is never believed again. */
    fun removeDevice(user: String, id: Int) {
        db.execute("INSERT OR IGNORE INTO devices (user_id, device_id, ident, is_primary, created_at, added_at) VALUES (?, ?, ?, 0, 0, 0)", user, id, ByteArray(0))
        db.execute("DELETE FROM sessions WHERE user_id = ? AND device_id = ?", user, id)
        db.execute("DELETE FROM held WHERE user_id = ? AND device_id = ?", user, id)
        db.execute("UPDATE devices SET peer = NULL, check_at = NULL WHERE user_id = ? AND device_id = ?", user, id)
    }

    /** After a reset a new device may have the number of an old one, and nothing of the old one is true for it (§3.6). */
    fun forgetDevices(user: String) {
        for (t in listOf("sessions", "held", "devices")) db.execute("DELETE FROM $t WHERE user_id = ?", user)
        db.execute("DELETE FROM contents WHERE user_id = ? AND device_id IS NOT NULL", user)
        // What they got stays known, under a number that no device has.
        for (t in listOf("deliveries", "receipts_in")) db.execute("UPDATE OR REPLACE $t SET device_id = -device_id WHERE device_id > 0 AND content IN (SELECT id FROM contents WHERE user_id = ?)", user)
        db.execute("DELETE FROM receipts_out WHERE user_id = ? AND device_id > 0", user)
    }

    fun forgetUser(user: String) {
        for (t in listOf("sessions", "held", "devices", "early", "receipts_out", "contents")) db.execute("DELETE FROM $t WHERE user_id = ?", user)
    }

    // ---- sessions ----

    fun sessions(user: String, device: Int): List<StoredSession> = db.query(
        "SELECT id, blob, info, created_seq, first_seq, recovery, rs, held_token, acked_at, answer_at, answers, heard FROM sessions WHERE user_id = ? AND device_id = ? ORDER BY id",
        user, device, map = ::session,
    )

    fun session(id: Long): StoredSession? =
        db.query("SELECT id, blob, info, created_seq, first_seq, recovery, rs, held_token, acked_at, answer_at, answers, heard FROM sessions WHERE id = ?", id, map = ::session).firstOrNull()

    private fun session(r: Row) = StoredSession(
        r.long(0), r.blob(1), crypto.info(r.blob(2)), r.long(3), r.longOrNull(4), r.bool(5), r.int(6), r.blobOrNull(7), r.long(8), r.longOrNull(9), r.int(10), r.long(11),
    )

    fun addSession(user: String, device: Int, s: Session, seq: Long, firstSeq: Long?, recovery: Boolean): Long = db.insert(
        "INSERT INTO sessions (user_id, device_id, tag, blob, info, created_seq, first_seq, recovery) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
        user, device, s.info.tag, s.blob, s.info.raw, seq, firstSeq, recovery,
    )

    fun saveSession(id: Long, s: Session) {
        db.execute("UPDATE sessions SET blob = ?, info = ? WHERE id = ?", s.blob, s.info.raw, id)
    }

    fun nextAnswer(d: Device): Long? = db.query("SELECT min(answer_at) FROM sessions WHERE user_id = ? AND device_id = ?", d.userId, d.id) { it.longOrNull(0) }.single()

    fun holds(user: String, device: Int, tag: ByteArray): Boolean =
        db.query("SELECT 1 FROM held WHERE user_id = ? AND device_id = ? AND tag = ? LIMIT 1", user, device, tag) { true }.isNotEmpty()

    /** Whether the other side needs an empty message in this session to go on (§5.5). */
    fun answerDue(s: StoredSession, device: Device, all: List<StoredSession>, type: Int): Boolean {
        val at = all.indexOfFirst { it.id == s.id }
        return at >= 0 && crypto.answerDue(all.map { it.info.raw }, at, type, holds(device.userId, device.id, s.info.tag))
    }

    /** As [Contents.receipt] tells: what this device has not confirmed goes out again when its turn comes. */
    fun forgetUnconfirmed(user: String, device: Int) {
        for (s in sessions(user, device)) {
            if (!s.info.initiator || s.info.confirmed) continue
            db.execute("DELETE FROM deliveries WHERE device_id = ? AND session = ? AND NOT EXISTS (SELECT 1 FROM receipts_in r WHERE r.content = deliveries.content AND r.device_id = ?)", device, s.id, device)
        }
    }

    fun setSession(id: Long, column: String, value: Any?) {
        db.execute("UPDATE sessions SET $column = ? WHERE id = ?", value, id)
    }

    /** Of what it held, text and photos stay until they have been shown, for all deleted sessions of a device together (§5.5). */
    fun deleteSession(id: Long) {
        val (user, device) = db.query("SELECT user_id, device_id FROM sessions WHERE id = ?", id) { it.text(0) to it.int(1) }.firstOrNull() ?: return
        db.execute("DELETE FROM sessions WHERE id = ?", id)
        val orphans = "user_id = ? AND device_id = ? AND NOT EXISTS (SELECT 1 FROM sessions s WHERE s.user_id = held.user_id AND s.device_id = held.device_id AND s.tag = held.tag)"
        db.execute("DELETE FROM held WHERE visible = 0 AND $orphans", user, device)
        db.execute("DELETE FROM held WHERE $orphans AND id NOT IN (SELECT id FROM held WHERE $orphans ORDER BY id DESC LIMIT ?)", user, device, user, device, Rules.HELD_MAX)
    }

    /** The session to send in, or null if a new one is needed. Deletes what the library says is too much. */
    fun choose(user: String, device: Int, processing: Long?, now: Long): Pair<List<StoredSession>, StoredSession?> {
        val all = sessions(user, device)
        val (ever, since) = db.query("SELECT confirmed_once, waiting_since FROM devices WHERE user_id = ? AND device_id = ?", user, device) { it.bool(0) to it.long(1) }.firstOrNull() ?: (false to 0L)
        val c = crypto.choose(all.map { it.info.raw }, ever, since, processing?.let { p -> all.indexOfFirst { it.id == p } }, now)
        val chosen = c.index?.let(all::get)
        for (i in c.delete) deleteSession(all[i].id)
        return all.filterIndexed { i, _ -> i !in c.delete } to chosen
    }

    // ---- contents ----

    fun addContent(
        user: String, kind: String, msgId: String, body: String, ts: Long, now: Long,
        device: Int? = null, session: Long? = null, message: Long? = null, ready: Boolean = true, due: Long = now,
    ): Long {
        val id = db.insert(
            "INSERT INTO contents (user_id, device_id, session, msg_id, kind, body, ts, message, ready, due, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            user, device, session, msgId, kind, body, ts, message, ready, due, now,
        )
        if (ready) check(user, device, due)
        return id
    }

    /** Everything that [d] may still have to get, in order. What was sent in [session] already is left out. */
    fun contentsFor(d: Device, session: Long, now: Long): List<Due> = db.query(
        """
        SELECT c.id, c.user_id, c.session, c.msg_id, c.kind, c.body, c.ts, c.message, c.created_at,
          EXISTS (SELECT 1 FROM deliveries x WHERE x.content = c.id AND x.device_id = ?)
        FROM contents c WHERE c.user_id = ? AND (c.device_id IS NULL OR c.device_id = ?) AND c.ready = 1 AND c.due <= ? AND c.created_at > ?
          AND (c.created_at >= ? OR NOT EXISTS (SELECT 1 FROM deliveries x WHERE x.content = c.id AND x.device_id <> ?))
          AND NOT EXISTS (SELECT 1 FROM deliveries x WHERE x.content = c.id AND x.device_id = ? AND x.session = ?)
          AND NOT EXISTS (SELECT 1 FROM receipts_in r WHERE r.content = c.id AND r.device_id = ?)
        ORDER BY c.id
        """,
        d.id, d.userId, d.id, now, now - Rules.TTL, d.addedAt, d.id, d.id, session, d.id,
    ) { Due(it.long(0), it.text(1), it.longOrNull(2), it.text(3), it.text(4), it.text(5), it.long(6), it.longOrNull(7), it.long(8), it.bool(9)) }

    /** When the next content for this user that waits for its time is due. */
    fun nextDue(user: String, now: Long): Long? =
        db.query("SELECT min(due) FROM contents WHERE user_id = ? AND ready = 1 AND due > ?", user, now) { it.longOrNull(0) }.single()

    fun sent(content: Long, device: Int, session: Long, now: Long) {
        db.execute(
            "INSERT INTO deliveries (content, device_id, session, at) VALUES (?, ?, ?, ?) ON CONFLICT (content, device_id, session) DO UPDATE SET at = excluded.at, again = again + 1",
            content, device, session, now,
        )
    }

    /** How many of the messages that went out in [session] had been sent in an earlier one. */
    fun repeatsIn(session: Long): Int = db.query(
        "SELECT count(*) FROM deliveries x WHERE x.session = ? AND EXISTS (SELECT 1 FROM deliveries y WHERE y.content = x.content AND y.device_id = x.device_id AND y.session < x.session)",
        session,
    ) { it.int(0) }.single()

    /**
     * Messages that seem to be lost in a session that works: a later one has had its receipt for a day, and they have
     * none (§5.7). With the time at which each is due again.
     */
    fun lost(d: Device, session: Long): List<Pair<Long, Due>> = db.query(
        """
        SELECT c.id, c.user_id, c.session, c.msg_id, c.kind, c.body, c.ts, c.message, c.created_at, max(x.at, min(r.at)) + $DAY
        FROM deliveries x JOIN contents c ON c.id = x.content
          JOIN deliveries y ON y.session = x.session AND y.device_id = x.device_id AND y.content > x.content
          JOIN receipts_in r ON r.content = y.content AND r.device_id = y.device_id
        WHERE x.session = ? AND x.device_id = ? AND x.accepted = 1 AND x.again < ?
          AND NOT EXISTS (SELECT 1 FROM receipts_in z WHERE z.content = x.content AND z.device_id = x.device_id)
        GROUP BY c.id ORDER BY c.id
        """,
        session, d.id, Rules.LOST_TRIES,
    ) { it.long(9) to Due(it.long(0), it.text(1), it.longOrNull(2), it.text(3), it.text(4), it.text(5), it.long(6), it.longOrNull(7), it.long(8), true) }
        .filter { Kind.repeats(it.second.kind) }

    // ---- outbox ----

    fun post(content: Long, user: String, device: Int, session: Long, sealed: ByteArray, quiet: Boolean, until: Long?) {
        db.execute(
            "INSERT INTO outbox (content, user_id, device_id, session, sealed, quiet, until) VALUES (?, ?, ?, ?, ?, ?, ?)",
            content, user, device, session, sealed, quiet, until,
        )
    }

    fun nextLetter(now: Long): Letter? = db.query(
        """
        SELECT id, content, user_id, device_id, session, sealed, quiet, until, rejected, tries FROM outbox
        WHERE next_try <= ? ORDER BY quiet, id LIMIT 1
        """,
        now,
    ) { Letter(it.long(0), it.long(1), it.text(2), it.int(3), it.long(4), it.blob(5), it.bool(6), it.longOrNull(7), it.bool(8), it.int(9)) }.firstOrNull()

    fun nextTry(): Long? = db.query("SELECT min(next_try) FROM outbox") { it.longOrNull(0) }.single()

    // ---- what was received ----

    fun seenBefore(id: String, sha: ByteArray): Boolean = db.query("SELECT 1 FROM seen WHERE id = ? OR sha = ? LIMIT 1", id, sha) { true }.isNotEmpty()

    fun saw(id: String, sha: ByteArray, now: Long) {
        db.execute("INSERT OR IGNORE INTO seen (id, sha, at) VALUES (?, ?, ?)", id, sha, now)
    }

    fun hold(user: String, device: Int, tag: ByteArray, content: ByteArray, visible: Boolean, serverTs: Long, now: Long) {
        db.execute("INSERT INTO held (user_id, device_id, tag, content, visible, server_ts, at) VALUES (?, ?, ?, ?, ?, ?, ?)", user, device, tag, content, visible, serverTs, now)
        // The sender keeps to this number in each session, so nothing of theirs is lost (Sender.room).
        db.execute("DELETE FROM held WHERE user_id = ? AND device_id = ? AND tag = ? AND id NOT IN (SELECT id FROM held WHERE user_id = ? AND device_id = ? AND tag = ? ORDER BY id DESC LIMIT ?)", user, device, tag, user, device, tag, Rules.HELD_MAX)
    }
}
