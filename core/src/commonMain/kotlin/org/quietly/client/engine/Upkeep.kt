package org.quietly.client.engine

import kotlinx.serialization.json.Json
import org.quietly.client.api.AccountState
import org.quietly.client.api.ApiException
import org.quietly.client.api.ContactTokenJson
import org.quietly.client.api.DeviceListJson
import org.quietly.client.api.IntroTokenJson
import org.quietly.client.api.OneTimePrekeyJson
import org.quietly.client.api.PrekeysJson
import org.quietly.client.api.ResetJson
import org.quietly.client.api.RestoredContact
import org.quietly.client.api.RestoredIntro
import org.quietly.client.api.RestoreJson
import org.quietly.client.api.Server
import org.quietly.client.crypto.Change
import org.quietly.client.crypto.ClaimedIdentity
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.CryptoException
import org.quietly.client.crypto.NewPrekeys
import org.quietly.client.crypto.ResetStep
import org.quietly.client.crypto.SignedList
import org.quietly.client.crypto.Standing
import org.quietly.client.db.ContactState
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
    private val own: Own,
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
            // The last one had arrived, so a lower one comes from a backup, and what this device told since then is gone.
            if (state.startCounter < account.countersTold) account.forgotten += 1
            account.countersTold = mine
            if (state.startCounter >= mine) {
                account.startCounter = state.startCounter + 1
                account.countersTold = 0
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
            checkTokens(state)
        }
        val mineManifest = db.query("SELECT max(id) FROM manifests WHERE upload IS NULL") { it.longOrNull(0) }.single() ?: 0
        if (state.manifestId != null && state.manifestId < mineManifest && now() - account.healedAt > DAY) {
            // The server was set back, and the prekeys that it gives out were used already.
            db.transaction {
                account.healedAt = now()
                addPrekeys(now())
            }
        }
    }

    /** What this device set last counts, also after the server lost it or kept something else (§14.2). */
    private fun checkTokens(state: AccountState) {
        if (account.recovery != null && state.introTokenHash?.contentEquals(crypto.sha256(account.introToken!!)) == false) {
            account.introVersion = maxOf(account.introVersion, state.introTokenVersion + 1)
            account.introPending = 1
        }
        if (account.contactPending != 0L) return
        val version = state.contactTokenVersion
        val same = state.contactTokenHash?.contentEquals(crypto.sha256(account.contactToken!!)) ?: (version >= account.contactVersion)
        if (version < account.contactVersion) account.contactPending = 1
        else if (!same) {
            account.contactVersion = version + 1
            account.contactPending = 1
            helloToAll()
        } else if (version > account.contactVersion) account.contactVersion = version
    }

    suspend fun run() {
        sendPending()
        rotatePrekeys()
        refreshList()
        checkLinked()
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
    suspend fun sendPending() {
        val list = account.nextList
        if (list != null) {
            val signed = SignedList(list, account.nextListSignature!!)
            val before = account.listInfo().devices.map { it.id }.toSet()
            try {
                if (account.nextRestores == 1L) {
                    server.restore(signer, RestoreJson(list, signed.signature))
                } else {
                    val joins = crypto.listInfo(list).devices.map { it.id }.distinct().filter { it !in before }
                    server.putDeviceList(signer, DeviceListJson(list, signed.signature, joins.map { account.record(it)!! }))
                }
            } catch (x: ApiException) {
                if (x.code !in REFUSALS) throw x
                if (!settle(account.state(signed))) {
                    forgetNext()
                    throw x
                }
            }
            db.transaction {
                own.take(own.check(signed), signed, null)
                account.nextRecovery?.let { account.recovery = it }
                forgetNext()
                val after = account.listInfo().devices.map { it.id }.toSet()
                if (after != before) {
                    tellContacts()
                    // A device that has to go knows the contact token (§11.1).
                    if (!after.containsAll(before)) rotateContactToken(stopOld = false)
                }
            }
        }
        if (account.introPending > 0) {
            server.putIntroToken(signer, IntroTokenJson(account.introToken!!, account.introVersion))
            account.introPending = 0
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

    private fun forgetNext() = db.transaction {
        account.nextRecovery = null
        account.nextRestores = 0
        account.nextList = null
        account.nextListSignature = null
    }

    /** "My devices changed", one by one over a day, because all at once would show who the contacts are (§11.1). */
    fun tellContacts() {
        for (user in db.query("SELECT user_id FROM contacts WHERE state = ${ContactState.ACCEPTED.ordinal}") { it.text(0) }) {
            ledger.addContent(user, Kind.IDENT, newId(crypto), "{}", now(), now(), due = now() + random.nextLong(Rules.TOKEN_SPREAD))
        }
    }

    /** This linked device takes the place of the lost main one (§3.5). [keep] are the others that stay. */
    suspend fun becomeMain(r: Recovered, keep: Set<Int>) {
        val me = account.deviceId
        val info = r.verified.list
        check(info.devices.any { it.id == me }) { "this device is not in the account" }
        val gone = info.devices.map { it.id }.distinct().filter { it != me && it !in keep }
        val list = crypto.nextList(r.code, r.claim.aik, r.claim.list, server.signingTime(), emptyList(), gone, me, Change.RESTORE)
        db.transaction {
            if (r.verified.listChanged) own.take(r.verified, r.claim.list, r.claim)
            account.alarm = 0
            account.repairRefused = 0
            account.nextRestores = 1
            account.nextRecovery = r.code
            account.recoveryAt = 0
            account.nextList = list.list
            account.nextListSignature = list.signature
            account.recoverySaved = 1
        }
        sendPending()
    }

    /** Takes a device out of the account. Only the main device can. */
    suspend fun removeDevice(id: Int) {
        val recovery = checkNotNull(account.recovery) { "only the main device can remove another one" }
        sendPending()
        val info = account.listInfo()
        if (info.devices.none { it.id == id }) return
        publish(crypto.nextList(recovery, account.aik!!, account.signed, server.signingTime(), emptyList(), listOf(id), info.devices.first { it.primary }.id))
        db.transaction {
            db.execute("DELETE FROM device_names WHERE device_id = ?", id)
            if (account.linking == id.toLong()) account.linking = 0
        }
    }

    /** A linked device that never arrived would keep one of five places (§12.1). */
    private suspend fun checkLinked() {
        val id = account.linking.toInt()
        if (id == 0 || now() - account.linkingSince < Rules.LINK_WAIT || !server.clockRight) return
        try {
            server.bundle(account.userId!!, id)
            account.linking = 0
        } catch (x: ApiException) {
            if (x.code == "device_not_ready") removeDevice(id) else if (x.code == "device_unknown") account.linking = 0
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
        if (now() - info.issuedAtMs < listRefresh || account.nextList != null || !server.clockRight) return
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

    /**
     * Compares what the server says about this account with what this device knows (§14.2), and sets the alarm if somebody
     * else has changed it. True if the server was behind and has been told again what it had forgotten.
     */
    suspend fun checkOwnIdentity(): Boolean {
        val claim = claimed(server.identity(account.userId!!))
        val mine = account.state()
        val (standing, missing) = try {
            crypto.compareAccount(mine, claim)
        } catch (x: CryptoException) {
            // Otherwise the answer is simply false, and nothing here changes because of it.
            if (x.code != CryptoException.LIST_FORKED) return false
            // Two lists of one version. One may be a list of our own whose answer is still on its way.
            if (account.nextList != null) return false
            return repair(mine, claim, null)
        }
        when (standing) {
            Standing.SERVER_OLDER -> return repair(mine, claim, missing)
            Standing.PARTED -> account.alarm = KEY_CHANGED
            Standing.SAME, Standing.SERVER_NEWER -> {
                if (account.alarm == NOT_REPAIRED) account.alarm = 0
                adopt(claim)
            }
        }
        return false
    }

    /** What is the same as here, or newer. */
    private fun adopt(claim: ClaimedIdentity) {
        val checked = try {
            crypto.verifyIdentity(claim, server.host, account.username, own.pin())
        } catch (x: CryptoException) {
            return
        }
        db.transaction {
            if (checked.keyChanged) account.alarm = KEY_CHANGED
            else if (checked.list.devices.none { it.id == account.deviceId }) account.alarm = REMOVED
            else if (account.nextList == null && (checked.listChanged || ledger.devicesOf(account.userId!!).size + 1 != checked.devices.distinctBy { it.id }.size)) {
                own.take(checked, claim.list, claim)
            }
        }
    }

    /**
     * The server was set back to an old backup. The main device tells it everything again in one request, as it was
     * signed then. Any other device waits until that has happened. [missing] is null if the server has another list of
     * the same version, which only a new one settles.
     */
    private suspend fun repair(mine: ClaimedIdentity, theirs: ClaimedIdentity, missing: List<ResetStep>?): Boolean {
        val info = account.listInfo()
        if (info.devices.none { it.primary && it.id == account.deviceId }) return false
        if (account.repairRefused != info.version) {
            if (missing != null && accepted { tellAgain(mine, theirs, missing) }) return true
            account.repairRefused = info.version
            if (server.clockRight && accepted { sendNewList(mine, theirs) }) return true
        }
        // The same would be refused the next time. The code can still bring the account back.
        account.alarm = NOT_REPAIRED
        return false
    }

    private suspend fun accepted(f: suspend () -> Unit): Boolean = try {
        f()
        true
    } catch (x: ApiException) {
        if (x.code !in REFUSALS) throw x
        false
    }

    /**
     * The server has a list that our devices never saw. An old phone may also have linked another device under an id that
     * one of ours has: then ours has to go, and be linked again (§3.5).
     */
    private suspend fun sendNewList(mine: ClaimedIdentity, theirs: ClaimedIdentity) {
        val there = records(theirs)
        val changed = records(mine).filter { (id, record) -> id != account.deviceId && there[id]?.contentEquals(record) == false }.keys.toList()
        val list = crypto.nextList(account.recovery!!, account.aik!!, account.signed, server.signingTime(), emptyList(), changed, account.deviceId, Change.ORDINARY)
        db.transaction {
            account.nextRestores = 1
            account.nextList = list.list
            account.nextListSignature = list.signature
        }
        sendPending()
    }

    private fun records(c: ClaimedIdentity): Map<Int, ByteArray> = crypto.listInfo(c.list.list).devices.map { it.id }.distinct().zip(c.records).toMap()

    /** [state] is what the server should have, and [missing] the resets between its key and ours. */
    private suspend fun tellAgain(state: ClaimedIdentity, theirs: ClaimedIdentity, missing: List<ResetStep>) {
        val there = crypto.listInfo(theirs.list.list).devices
        val devices = crypto.listInfo(state.list.list).devices.map { it.id }.distinct()
        // In the order of the list, as [Account.state] gives them.
        val records = devices.zip(state.records).filter { (id, _) -> missing.isNotEmpty() || there.none { it.id == id } }.map { it.second }
        if (missing.isEmpty() && there.any { it.primary && it.id == account.deviceId }) {
            if (accepted { server.putDeviceList(signer, DeviceListJson(state.list.list, state.list.signature, records)) }) return
        }
        run {
            val whole = missing.isNotEmpty()
            server.restore(
                signer,
                RestoreJson(
                    state.list.list, state.list.signature, records = records.takeIf { it.isNotEmpty() },
                    resets = if (whole) missing.map { ResetJson(it.statement, it.signature) } else null,
                    introToken = if (whole) RestoredIntro(account.introToken!!, account.introVersion) else null,
                    contactToken = if (whole) RestoredContact(crypto.sha256(account.contactToken!!), account.contactVersion) else null,
                ),
            )
        }
    }

    /**
     * A change that was refused: the server may have been set back since it was signed. Then it gets what it lacks, with
     * the change. False if that is not the reason, and the change can never arrive.
     */
    suspend fun settle(state: ClaimedIdentity): Boolean {
        val theirs = claimed(server.identity(account.userId!!))
        val (standing, missing) = try {
            crypto.compareAccount(state, theirs)
        } catch (x: CryptoException) {
            return false
        }
        if (standing == Standing.SAME) return true
        if (standing != Standing.SERVER_OLDER) return false
        return accepted { tellAgain(state, theirs, missing) }
    }

    /** A new contact token, known to the server with the next [run]. Contacts get it little by little. */
    fun rotateContactToken(stopOld: Boolean) {
        account.contactToken = crypto.random(32)
        account.contactVersion += 1
        account.contactPending = if (stopOld) 2 else 1
        own.token()
        helloToAll()
    }

    /** One after the other: all at once would show the server who the contacts are. */
    private fun helloToAll() {
        val me = account.userId!!
        for ((user, id) in db.query("SELECT user_id, device_id FROM devices WHERE peer IS NOT NULL AND user_id <> ?", me) { it.text(0) to it.int(1) }) {
            val at = now() + random.nextLong(Rules.TOKEN_SPREAD)
            ledger.device(user, id)?.let { ledger.set(it, "hello_due", at) }
            ledger.check(user, id, at)
        }
    }

    companion object {
        /** `list_refresh_days`. Tests have no time for that. */
        internal var listRefresh = Rules.LIST_REFRESH

        /** [Account.alarm]: what only the user can settle. */
        const val KEY_CHANGED = 1L
        const val REMOVED = 2L
        const val NOT_REPAIRED = 3L

        /** Answers after which the same request would never succeed. */
        private val REFUSALS = setOf("list_conflict", "signature_invalid", "device_unknown", "device_revoked", "forbidden", "invalid_payload", "conflict")

        private val AGES = listOf(
            Triple("seen", "at", Rules.ID_MEMORY), Triple("ids", "at", Rules.ID_MEMORY), Triple("contents", "created_at", Rules.TTL),
            Triple("early", "at", Rules.TTL), Triple("held", "at", Rules.TTL), Triple("parked", "at", Rules.PARKED_FOR),
        )
    }
}
