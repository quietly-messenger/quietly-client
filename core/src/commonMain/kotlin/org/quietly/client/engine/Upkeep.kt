package org.quietly.client.engine

import kotlinx.serialization.json.Json
import org.quietly.client.api.ApiException
import org.quietly.client.api.ContactTokenJson
import org.quietly.client.api.DeviceListJson
import org.quietly.client.api.OneTimePrekeyJson
import org.quietly.client.api.PrekeysJson
import org.quietly.client.api.Server
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.CryptoException
import org.quietly.client.crypto.NewPrekeys
import org.quietly.client.crypto.Pin
import org.quietly.client.crypto.SignedList
import org.quietly.client.db.int
import org.quietly.client.db.longOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs
import kotlin.random.Random

/** What the account needs from time to time: fresh prekeys, a signed list that is not old, the start counter. */
internal class Upkeep(
    private val ledger: Ledger,
    private val account: Account,
    private val crypto: Crypto,
    private val server: Server,
    private val now: () -> Long,
    private val random: Random,
) {
    private val db get() = ledger.db
    private val signer get() = account.signer(server.host)

    /**
     * Before anything is sent after a start, on every connection and once an hour (§14.2). Finds out whether this
     * database is an older copy, whose sessions would use their keys a second time.
     */
    suspend fun checkCounter() {
        val mine = db.transaction { (account.startCounter + 1).also { account.startCounter = it } }
        val state = server.accountState(signer, mine)
        db.transaction {
            if (state.startCounter >= mine) {
                account.startCounter = state.startCounter + 1
                val devices = db.query("SELECT DISTINCT user_id, device_id FROM sessions") { it.text(0) to it.int(1) }
                for ((user, device) in devices) {
                    for (s in ledger.sessions(user, device)) ledger.saveSession(s.id, crypto.markReceiveOnly(s.blob))
                    val d = ledger.device(user, device) ?: continue
                    ledger.set(d, "restored", true)
                    ledger.set(d, "start_over", true)
                    ledger.set(d, "start_over_at", now() + random.nextLong(HOUR, 12 * HOUR))
                    ledger.check(user, device, now())
                }
                db.execute("DELETE FROM outbox")
            }
            // The server lost a token change that it had confirmed, or never got it.
            if (state.contactTokenVersion < account.contactVersion && account.contactPending == 0L) account.contactPending = 1
        }
    }

    suspend fun run() {
        sendPending()
        rotatePrekeys()
        refreshList()
        deleteOldKeys()
        clockWrong.value = abs(server.clockDifference) > DAY
        if (!clockWrong.value) deleteByAge()
    }

    /** True while nothing may be deleted because of its age: with a wrong clock everything looks old. */
    val clockWrong = MutableStateFlow(false)

    private fun deleteByAge() = db.transaction {
        for ((table, column, age) in AGES) {
            // A time in the future was written with a wrong clock.
            db.execute("UPDATE $table SET $column = ? WHERE $column > ?", now(), now() + 5 * MINUTE)
            db.execute("DELETE FROM $table WHERE $column < ?", now() - age)
        }
    }

    /** What was signed or decided here and may not have reached the server. Sent again byte for byte. */
    private suspend fun sendPending() {
        val list = account.nextList
        if (list != null) {
            server.putDeviceList(signer, DeviceListJson(list, account.nextListSignature!!))
            db.transaction {
                account.list = list
                account.listSignature = account.nextListSignature
                account.nextList = null
                account.nextListSignature = null
            }
        }
        if (account.contactPending > 0) {
            val version = account.contactVersion
            val stop = account.contactPending == 2L
            server.putContactToken(signer, ContactTokenJson(crypto.sha256(account.contactToken!!), version, stop))
            db.transaction { if (account.contactVersion == version) account.contactPending = 0 }
        }
        for ((id, upload) in db.query("SELECT id, upload FROM manifests WHERE upload IS NOT NULL ORDER BY id") { it.long(0) to it.blob(1) }) {
            try {
                server.putPrekeys(signer, Json.decodeFromString(PrekeysJson.serializer(), upload.decodeToString()))
            } catch (x: ApiException) {
                if (x.code != "conflict") throw x
            }
            db.transaction {
                db.execute("UPDATE manifests SET upload = NULL WHERE id = ?", id)
                db.execute("UPDATE manifests SET replaced_at = ? WHERE id < ? AND replaced_at IS NULL", now(), id)
            }
        }
    }

    private suspend fun rotatePrekeys() {
        val newest = db.query("SELECT max(created_at) FROM manifests") { it.longOrNull(0) }.single() ?: 0
        // After a long absence the queue comes first: what waits there needs the old keys.
        if (now() - newest < Rules.ROTATION || now() - account.drainedAt > HOUR) return
        db.transaction { addPrekeys(now()) }
        sendPending()
    }

    fun addPrekeys(at: Long): PrekeysJson {
        val manifest = (db.query("SELECT max(id) FROM manifests") { it.longOrNull(0) }.single() ?: 0) + 1
        val spk = (db.query("SELECT max(spk_id) FROM manifests") { it.longOrNull(0) }.single() ?: 0) + 1
        val first = account.nextOneTime.coerceAtLeast(1)
        val keys = crypto.newPrekeys(account.self!!, manifest, server.time(), spk, first, Rules.ONE_TIME_BATCH)
        account.nextOneTime = first + Rules.ONE_TIME_BATCH
        val json = upload(keys)
        db.execute(
            "INSERT INTO manifests (id, spk_id, spk, created_at, upload) VALUES (?, ?, ?, ?, ?)",
            manifest, spk, keys.signedPrekey, at, Json.encodeToString(PrekeysJson.serializer(), json).encodeToByteArray(),
        )
        for (k in keys.oneTime) db.execute("INSERT INTO one_time (id, manifest, key) VALUES (?, ?, ?)", k.id, manifest, k.private)
        return json
    }

    private fun upload(k: NewPrekeys) = PrekeysJson(k.manifest, k.signature, k.oneTime.map { OneTimePrekeyJson(it.id, it.public) })

    /** §4.4: not before the queue was emptied after the key's time, and never later than a month. */
    private fun deleteOldKeys() = db.transaction {
        val t = now()
        val drained = account.drainedAt
        // A day of the server's calendar ends, and then the key stays two days more.
        val used = db.query("SELECT id, used_at FROM one_time WHERE used_at IS NOT NULL") { it.long(0) to it.long(1) }
        for ((id, at) in used) {
            val end = (at / DAY + 1) * DAY + Rules.ONE_TIME_KEEP
            if (t > end && drained > end) db.execute("DELETE FROM one_time WHERE id = ?", id)
        }
        db.execute(
            "DELETE FROM manifests WHERE replaced_at IS NOT NULL AND ((replaced_at < ? AND replaced_at < ?) OR replaced_at < ?)",
            t - Rules.GRACE, drained - Rules.GRACE, t - Rules.TTL - DAY,
        )
    }

    private suspend fun refreshList() {
        val recovery = account.recovery ?: return
        val info = account.listInfo()
        if (now() - info.issuedAtMs < Rules.LIST_REFRESH || account.nextList != null) return
        publish(crypto.nextList(recovery, account.aik!!, account.signed, server.time(), emptyList(), emptyList(), info.devices.single { it.primary }.id))
    }

    /** Stored before it is sent: two different lists with one version would look like a fork to everybody. */
    suspend fun publish(list: SignedList) {
        db.transaction {
            account.nextList = list.list
            account.nextListSignature = list.signature
        }
        sendPending()
    }

    /** Compares what the server says about this account with what this device knows. */
    suspend fun checkOwnIdentity(): Boolean {
        val answer = server.identity(account.userId!!)
        val checked = try {
            crypto.verifyIdentity(claimed(answer), server.host, account.username, Pin(account.aik!!, account.list!!))
        } catch (x: CryptoException) {
            // An older list or another one: the server does not say the truth or is behind. Nothing here changes.
            return false
        }
        return db.transaction {
            if (checked.keyChanged) {
                account.alarm = 1
                return@transaction false
            }
            if (checked.listChanged && account.nextList == null) {
                account.list = answer.list
                account.listSignature = answer.listSignature
            }
            if (checked.list.devices.none { it.id == account.deviceId }) account.alarm = 2
            true
        }
    }

    /** A new contact token, known to the server with the next [run]. Contacts get it little by little. */
    fun rotateContactToken(stopOld: Boolean) {
        account.contactToken = crypto.random(32)
        account.contactVersion += 1
        account.contactPending = if (stopOld) 2 else 1
        val me = account.userId!!
        for ((user, id) in db.query("SELECT user_id, device_id FROM devices WHERE peer IS NOT NULL AND user_id <> ?", me) { it.text(0) to it.int(1) }) {
            val at = now() + random.nextLong(Rules.TOKEN_SPREAD)
            ledger.device(user, id)?.let { ledger.set(it, "hello_due", at) }
            ledger.check(user, id, at)
        }
    }

    private companion object {
        val AGES = listOf(
            Triple("seen", "at", Rules.ID_MEMORY), Triple("ids", "at", Rules.ID_MEMORY), Triple("contents", "created_at", Rules.TTL),
            Triple("early", "at", Rules.TTL), Triple("held", "at", Rules.TTL), Triple("parked", "at", Rules.PARKED_FOR),
        )
    }
}
