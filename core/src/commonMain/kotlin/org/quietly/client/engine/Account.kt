package org.quietly.client.engine

import org.quietly.client.api.Signer
import org.quietly.client.crypto.ClaimedIdentity
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.Encoding
import org.quietly.client.crypto.ListInfo
import org.quietly.client.crypto.ResetStep
import org.quietly.client.crypto.SignedList
import org.quietly.client.db.SqlDatabase
import org.quietly.client.db.int

/** The account on this device, kept in the `account` table. */
class Account(private val db: SqlDatabase, private val crypto: Crypto) {
    private fun get(key: String): ByteArray? = db.query("SELECT value FROM account WHERE key = ?", key) { it.blob(0) }.firstOrNull()
    private fun put(key: String, value: ByteArray?) {
        if (value == null) {
            db.execute("DELETE FROM account WHERE key = ?", key)
        } else {
            db.execute("INSERT INTO account (key, value) VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value", key, value)
        }
    }

    private inner class Blob(private val key: String) {
        operator fun getValue(a: Any, p: Any?): ByteArray? = get(key)
        operator fun setValue(a: Any, p: Any?, v: ByteArray?) = put(key, v)
    }

    private inner class Text(private val key: String) {
        operator fun getValue(a: Any, p: Any?): String? = get(key)?.decodeToString()
        operator fun setValue(a: Any, p: Any?, v: String?) = put(key, v?.encodeToByteArray())
    }

    private inner class Number(private val key: String) {
        operator fun getValue(a: Any, p: Any?): Long = get(key)?.decodeToString()?.toLong() ?: 0
        operator fun setValue(a: Any, p: Any?, v: Long) = put(key, v.toString().encodeToByteArray())
    }

    /** `https://host`, as the user typed it. */
    var server by Text("server")
    var userId by Text("user_id")
    var username by Text("username")
    private var device by Number("device")
    var deviceId: Int
        get() = device.toInt()
        set(v) {
            device = v.toLong()
        }

    /** This device with its private keys, for the library. */
    var self by Blob("self")

    /** The 20 bytes of the recovery code. Only on the main device. */
    var recovery by Blob("recovery")
    var recoverySaved by Number("recovery_saved")

    /** When [recovery] was made. 0 if the user has typed it. */
    var recoveryAt by Number("recovery_at")

    /** The pinned account key and device list of this account. */
    var aik by Blob("aik")
    var list by Blob("list")
    var listSignature by Blob("list_sig")

    /** A list that was signed and may or may not have reached the server. Always sent again as it is. */
    var nextList by Blob("next_list")
    var nextListSignature by Blob("next_list_sig")

    var introToken by Blob("intro_token")
    var introVersion by Number("intro_ver")
    var contactToken by Blob("contact_token")
    var contactVersion by Number("contact_ver")

    /** Our contact token changed and the server does not know it yet: 1, or 2 if the old ones have to end at once. */
    var contactPending by Number("contact_pending")
    var startCounter by Number("start_counter")
    var sequence by Number("sequence")
    var nextOneTime by Number("next_one_time")
    var drainedAt by Number("drained_at")

    /** Somebody else changed this account's key. Nothing is sent or received until the user decides. */
    var alarm by Number("alarm")

    /** Registration was sent, and its answer is missing: 1. New keys for the account are not with the server yet: [RESET]. */
    var unanswered by Number("unanswered")

    var arrived by Text("arrived")
    /** A device that joined the account and that the user has not seen yet. */
    var linkedNotice by Number("linked_notice")

    /** The device that was linked from here last, until it has shown that it arrived. */
    var linking by Number("linking")
    var linkingSince by Number("linking_since")

    /** The list in [nextList] makes this device the main one: 1. */
    var nextRestores by Number("next_restores")
    var nextRecovery by Blob("next_recovery")

    /** The last [startCounter] that the server has for certain. */
    var countersTold by Number("counters_told")

    /** How often the server has turned out to be set back. What was told to it for this device alone has to be told again. */
    var forgotten by Number("forgotten")

    /** The version of a list with which the server refused to be repaired. */
    var repairRefused by Number("repair_refused")
    var introPending by Number("intro_pending")

    /** When another device took over the account with the code, and whether contacts do not accept that. */
    var tookOverAt by Number("took_over_at")
    var notAccepted by Number("not_accepted")

    /** When prekeys were uploaded again because the server had older ones. */
    var healedAt by Number("healed_at")

    val exists: Boolean get() = userId != null && self != null

    companion object {
        const val RESET = 3L
    }

    val signed: SignedList get() = SignedList(list!!, listSignature!!)
    fun listInfo(): ListInfo = crypto.listInfo(list!!)

    /** The records of this account's devices, for a server that has lost them. */
    fun keepRecord(device: Int, record: ByteArray) {
        db.execute("INSERT OR REPLACE INTO own_records (device_id, record) VALUES (?, ?)", device, record)
        keepIds(listOf(device))
    }

    fun record(device: Int): ByteArray? = db.query("SELECT record FROM own_records WHERE device_id = ?", device) { it.blob(0) }.firstOrNull()

    /** Every device id that a list of this account ever had. A reset must not use one of them again. */
    val seenIds: List<Int> get() = db.query("SELECT device_id FROM own_ids") { it.int(0) }
    fun keepIds(ids: List<Int>) {
        for (id in ids) db.execute("INSERT OR IGNORE INTO own_ids (device_id) VALUES (?)", id)
    }

    /** All resets of this account from the first one on. They lead from the first account key to the one of today (§3.6). */
    var resets: List<ResetStep>
        get() = db.query("SELECT statement, sig FROM own_resets ORDER BY id") { ResetStep(it.blob(0), it.blob(1)) }
        set(v) {
            db.execute("DELETE FROM own_resets")
            for (r in v) db.execute("INSERT INTO own_resets (statement, sig) VALUES (?, ?)", r.statement, r.signature)
        }

    /** What everybody may know of this account, as it is here. With [next] as if that list were with the server already. */
    fun state(next: SignedList? = null): ClaimedIdentity {
        val list = next ?: signed
        return ClaimedIdentity(Encoding.uuidToBytes(userId!!), aik!!, resets, list, crypto.listInfo(list.list).devices.map { it.id }.distinct().mapNotNull(::record))
    }

    fun signer(host: String): Signer {
        val self = self!!
        return Signer(userId!!, deviceId) { method, path, at, body -> crypto.signRequest(self, host, method, path, at, body) }
    }
}
