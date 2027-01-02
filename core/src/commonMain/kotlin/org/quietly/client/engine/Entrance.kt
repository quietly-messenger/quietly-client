package org.quietly.client.engine

import org.quietly.client.api.ApiException
import org.quietly.client.api.NewAccount
import org.quietly.client.api.ResetAccountJson
import org.quietly.client.api.ResetJson
import org.quietly.client.api.RestoreJson
import org.quietly.client.api.Server
import org.quietly.client.api.ServerInfo
import org.quietly.client.api.TokenHash
import org.quietly.client.crypto.Change
import org.quietly.client.crypto.ClaimedIdentity
import org.quietly.client.crypto.CodeKind
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.CryptoException
import org.quietly.client.crypto.Encoding
import org.quietly.client.crypto.Pin
import org.quietly.client.crypto.RecoveryStatus
import org.quietly.client.crypto.SignedList
import org.quietly.client.crypto.Standing
import org.quietly.client.crypto.VerifiedIdentity
import org.quietly.client.db.MessageStore
import org.quietly.client.db.SqlDatabase
import kotlinx.serialization.json.Json
import org.quietly.client.api.PrekeysJson
import kotlin.random.Random

/** A recovery code that belongs to an account. Nothing was sent to the server yet. */
class Recovered internal constructor(internal val code: ByteArray, internal val claim: ClaimedIdentity, internal val introToken: ByteArray?, internal val verified: VerifiedIdentity) {
    class Linked(val id: Int, val sinceMs: Long)

    /** The devices that may stay, without the lost main one. */
    val linked: List<Linked> = verified.devices.filter { !it.primary }.map { Linked(it.id, it.createdAtMs) }
    val oldMain: Int = verified.list.devices.single { it.primary }.id
    val username: String get() = verified.list.username
}

class RecoveryRefused(val status: RecoveryStatus) : Exception("this recovery code is $status")

/** New accounts and coming back (PROTOCOL.md §3.5, §3.6 and §13). Each leaves a complete [Account] in the database. */
class Entrance(private val crypto: Crypto, private val now: () -> Long, private val random: Random) {
    suspend fun info(server: Server): ServerInfo = server.info()

    fun codeOk(kind: CodeKind, text: String): Boolean = try {
        crypto.parseCode(kind, text)
        true
    } catch (e: CryptoException) {
        false
    }

    /** The keys and the first list of a device that is about to be the main one. */
    private class Fresh(val self: ByteArray, val record: ByteArray)

    private fun fresh(userId: ByteArray, aik: ByteArray, deviceId: Int, at: Long): Fresh {
        val keys = crypto.newDeviceKeys()
        val record = crypto.newRecord(keys, userId, deviceId, at)
        return Fresh(crypto.newSelf(keys, aik, record), record).also { keys.fill(0) }
    }

    private fun Account.fill(server: Server, userId: ByteArray, username: String, deviceId: Int, recovery: ByteArray, aik: ByteArray, self: ByteArray) {
        this.server = server.url.origin
        this.userId = Encoding.bytesToUuid(userId)
        this.username = username
        this.deviceId = deviceId
        this.recovery = recovery
        this.aik = aik
        this.self = self
    }

    private fun upkeep(db: SqlDatabase, account: Account, server: Server): Upkeep {
        val ledger = Ledger(db, crypto)
        return Upkeep(ledger, account, crypto, server, now, random, Own(ledger, account, MessageStore(db) { it }, crypto, server.host, now, random))
    }

    /** Everything is stored before the server hears of it, so a lost answer loses nothing. */
    suspend fun register(db: SqlDatabase, server: Server, username: String, invite: String?) {
        MessageStore(db) { it }
        val account = Account(db, crypto)
        val info = server.info()
        val at = server.signingTime()
        val (recovery, _) = crypto.newCode(CodeKind.RECOVERY)
        val (aik, userId) = crypto.accountKey(recovery)
        val device = fresh(userId, aik, 1, at)
        val list = crypto.firstList(recovery, device.record, username, server.host, at)
        val keys = db.transaction {
            account.fill(server, userId, username, 1, recovery, aik, device.self)
            account.keepRecord(1, device.record)
            account.list = list.list
            account.listSignature = list.signature
            account.introToken = crypto.random(32)
            account.introVersion = 1
            account.contactToken = crypto.random(32)
            account.contactVersion = 1
            account.unanswered = 1
            account.recoveryAt = now()
            account.arrived = "NEW"
            upkeep(db, account, server).addPrekeys(now())
        }
        // The challenge is good for a few minutes and the username is known by now.
        val work = crypto.registrationWork(info.pow.challenge, username, info.pow.bits)
        try {
            server.createAccount(
                account.signer(server.host),
                NewAccount(
                    username, NewAccount.Pow(info.pow.challenge, work), invite?.let { crypto.parseCode(CodeKind.INVITE, it) },
                    aik, device.record, list.list, list.signature, keys.manifest, keys.manifestSignature, keys.oneTime,
                    account.introToken!!, TokenHash(crypto.sha256(account.contactToken!!), 1),
                ),
            )
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            // The request may have arrived all the same. A second try would only say that the name is taken.
            if (!registered(server, account)) throw e
        }
        finish(db, account)
    }

    /** After [register] ended without an answer: whether the account exists now. If so, it is complete. */
    suspend fun arrived(db: SqlDatabase, server: Server): Boolean {
        val account = Account(db, crypto)
        if (!account.exists || account.unanswered != 1L || !registered(server, account)) return false
        finish(db, account)
        return true
    }

    private suspend fun registered(server: Server, account: Account): Boolean = try {
        server.identity(account.userId!!).list.contentEquals(account.list)
    } catch (e: ApiException) {
        false
    }

    private fun finish(db: SqlDatabase, account: Account) = db.transaction {
        account.unanswered = 0
        account.drainedAt = now()
        db.execute("UPDATE manifests SET upload = NULL")
    }

    /** The same on a linked computer, which knows its account and does not believe just any answer about it. */
    internal suspend fun checkRecoveryHere(db: SqlDatabase, server: Server, code: String): Recovered {
        val account = Account(db, crypto)
        val recovery = crypto.parseCode(CodeKind.RECOVERY, code)
        val answer = claimed(server.identity(account.userId!!))
        val mine = account.state()
        val standing = try {
            crypto.compareAccount(mine, answer).first
        } catch (e: CryptoException) {
            if (e.code != CryptoException.LIST_FORKED) throw e
            null // two lists of one version, and the one that is signed next settles it
        }
        // Somebody has used an older account key for a reset. No list of ours can follow from that.
        if (standing == Standing.PARTED) throw RecoveryRefused(RecoveryStatus.REPLACED)
        // A server that was set back knows less than this computer.
        val behind = standing == null || standing == Standing.SERVER_OLDER
        val claim = if (behind) mine else answer
        val pin = if (behind) null else Pin(account.aik!!, account.list!!, Ledger(db, crypto).removedDevices(account.userId!!))
        val (status, verified) = crypto.checkRecovery(recovery, claim, server.host, account.username!!, pin)
        if (status != RecoveryStatus.CURRENT) throw RecoveryRefused(status)
        return Recovered(recovery, claim, account.introToken, verified)
    }

    /** Steps 1 and 2 of §3.5: finds the account and compares the code with it, without telling the server. */
    suspend fun checkRecovery(server: Server, username: String, code: String): Recovered {
        val recovery = crypto.parseCode(CodeKind.RECOVERY, code)
        server.info()
        val answer = server.user(username)
        val (status, verified) = crypto.checkRecovery(recovery, claimed(answer), server.host, username, null)
        if (status != RecoveryStatus.CURRENT) throw RecoveryRefused(status)
        return Recovered(recovery, claimed(answer), answer.introToken, verified)
    }

    /** This installation takes the place of the lost main device. [keep] are the linked devices that stay. */
    suspend fun restore(db: SqlDatabase, server: Server, r: Recovered, keep: Set<Int>) {
        MessageStore(db) { it }
        val account = Account(db, crypto)
        val at = server.signingTime()
        val userId = r.claim.userId
        val id = crypto.newDeviceId(r.claim.list.list, emptyList(), Change.RESTORE)
        val device = fresh(userId, r.claim.aik, id, at)
        val gone = r.verified.list.devices.map { it.id }.filter { it !in keep }.distinct()
        val list = crypto.nextList(r.code, r.claim.aik, r.claim.list, at, listOf(device.record), gone, id, Change.RESTORE)
        val keys = db.transaction {
            account.fill(server, userId, r.username, id, r.code, r.claim.aik, device.self)
            account.keep(r)
            account.keepRecord(id, device.record)
            account.list = list.list
            account.listSignature = list.signature
            account.introToken = r.introToken
            // The old contact token is not known here, so there is a new one, and the first thing to do is to tell the server.
            account.contactToken = crypto.random(32)
            account.recoverySaved = 1
            account.arrived = if (keep.isEmpty()) "RESTORED" else "RESTORED_WITH_DEVICES"
            upkeep(db, account, server).addPrekeys(now())
        }
        send(server, account) {
            server.restore(account.signer(server.host), RestoreJson(list.list, list.signature, device.record, keys.manifest, keys.manifestSignature, keys.oneTime))
        }
        val state = server.accountState(account.signer(server.host), null)
        db.transaction {
            account.introVersion = state.introTokenVersion
            account.contactVersion = state.contactTokenVersion + 1
            account.contactPending = 1
        }
        finish(db, account)
    }

    private fun Account.keep(r: Recovered) {
        resets = r.claim.resets
        keepIds(r.verified.list.devices.map { it.id })
    }

    /** With versions that go along only if the server turns out to be set back. Otherwise it gives them others. */
    private fun Account.newTokens() {
        introToken = crypto.random(32)
        introVersion += TOKEN_STEP
        contactToken = crypto.random(32)
        contactVersion += TOKEN_STEP
    }

    /**
     * New keys for the whole account: nobody who holds the old code or the old phone can use them (§3.6). Here they are
     * only made and stored. [finishReset] tells the server, and that must not happen before the new code is safe on the
     * disk: from then on the old one is worth nothing.
     */
    suspend fun reset(db: SqlDatabase, server: Server, r: Recovered) {
        MessageStore(db) { it }
        val account = Account(db, crypto)
        val at = server.signingTime()
        val userId = r.claim.userId
        val id = crypto.newDeviceId(r.claim.list.list, emptyList(), Change.RESET)
        val (recovery, _) = crypto.newCode(CodeKind.RECOVERY)
        val (aik, _) = crypto.accountKey(recovery)
        val device = fresh(userId, aik, id, at)
        val list = crypto.nextList(recovery, r.claim.aik, r.claim.list, at, listOf(device.record), r.verified.list.devices.map { it.id }.distinct(), id, Change.RESET)
        val step = crypto.signReset(r.code, userId, aik, list.list)
        db.transaction {
            account.fill(server, userId, r.username, id, recovery, aik, device.self)
            account.keep(r)
            account.resets += step
            account.keepRecord(id, device.record)
            account.list = list.list
            account.listSignature = list.signature
            account.newTokens()
            account.recoveryAt = now()
            account.arrived = "RESTORED"
            account.unanswered = Account.RESET
            upkeep(db, account, server).addPrekeys(now())
        }
    }

    /**
     * The same on a device that has the account already: the main one, or a linked computer whose owner has typed the
     * old code ([r]). Chats and contacts stay. Every session ends, because to the others this is a new device.
     */
    internal fun resetHere(db: SqlDatabase, server: Server, r: Recovered?) {
        val account = Account(db, crypto)
        val ledger = Ledger(db, crypto)
        val at = server.signingTime()
        val userId = Encoding.uuidToBytes(account.userId!!)
        val oldCode = r?.code ?: checkNotNull(account.recovery) { "only the main device has the code" }
        val current = r?.claim ?: account.state()
        val info = crypto.listInfo(current.list.list)
        val id = crypto.newDeviceId(current.list.list, account.seenIds, Change.RESET)
        val (recovery, _) = crypto.newCode(CodeKind.RECOVERY)
        val (aik, _) = crypto.accountKey(recovery)
        val device = fresh(userId, aik, id, at)
        val list = crypto.nextList(recovery, current.aik, current.list, at, listOf(device.record), info.devices.map { it.id }.distinct(), id, Change.RESET)
        val step = crypto.signReset(oldCode, userId, aik, list.list)
        db.transaction {
            for (d in ledger.devicesOf(account.userId!!)) ledger.removeDevice(account.userId!!, d.id)
            db.execute("DELETE FROM devices WHERE user_id = ?", account.userId)
            for (t in listOf("own_records", "device_names", "sessions", "held", "outbox", "deliveries", "one_time", "replays", "manifests", "parked")) db.execute("DELETE FROM $t")
            db.execute("DELETE FROM contents WHERE user_id = ? OR device_id IS NOT NULL", account.userId)
            db.execute(
                """
                UPDATE devices SET generation = 0, confirmed_once = 0, restored = 0, starts = 0, started_at = 0, first_start = 0, bad_row = 0,
                  start_over = 0, start_over_at = NULL, started_over = 0, hello_ver = 0, hello_at = 0, hello_due = NULL, waiting_since = 0, check_at = ? WHERE peer IS NOT NULL
                """,
                now(),
            )
            if (r != null) account.keep(r)
            account.resets += step
            account.deviceId = id
            account.self = device.self
            account.recovery = recovery
            account.recoverySaved = 0
            account.recoveryAt = now()
            account.aik = aik
            account.keepRecord(id, device.record)
            account.list = list.list
            account.listSignature = list.signature
            account.nextList = null
            account.nextListSignature = null
            account.nextRestores = 0
            account.nextRecovery = null
            account.newTokens()
            account.introPending = 0
            account.contactPending = 0
            account.repairRefused = 0
            account.linkedNotice = 0
            account.linking = 0
            account.alarm = 0
            account.drainedAt = now()
            account.unanswered = Account.RESET
            upkeep(db, account, server).apply {
                addPrekeys(now())
                tellContacts()
            }
        }
    }

    /**
     * Sends the same bytes until an answer comes. Does nothing if there is no reset to finish. An [ApiException] says that
     * these keys can never count.
     */
    suspend fun finishReset(db: SqlDatabase, server: Server) {
        val account = Account(db, crypto)
        if (account.unanswered != Account.RESET) return
        server.info()
        val step = account.resets.last()
        val body = db.transaction {
            val keys = db.query("SELECT upload FROM manifests ORDER BY id DESC LIMIT 1") { Json.decodeFromString(PrekeysJson.serializer(), it.blob(0).decodeToString()) }.single()
            ResetAccountJson(
                ResetJson(step.statement, step.signature), account.list!!, account.listSignature!!, account.record(account.deviceId)!!,
                keys.manifest, keys.manifestSignature, keys.oneTime, account.introToken!!, TokenHash(crypto.sha256(account.contactToken!!)),
            )
        }
        var withPrekeys = true
        if (!registered(server, account)) {
            try {
                server.reset(account.signer(server.host), body)
            } catch (e: ApiException) {
                if (e.status !in 400..499 || e.code == "rate_limited" || !upkeep(db, account, server).settle(account.state())) throw e
                withPrekeys = false
            }
        }
        val state = server.accountState(account.signer(server.host), null)
        db.transaction {
            account.introVersion = state.introTokenVersion
            account.contactVersion = state.contactTokenVersion
            if (withPrekeys && state.manifestId != 0L) finish(db, account) else account.unanswered = 0
        }
    }

    /** This installation is a new device that wants to become part of an account. */
    suspend fun link(server: Server, deviceName: String): LinkToNew {
        server.info()
        return LinkToNew(crypto, server, now, random, deviceName).also { it.offer() }
    }

    /** The last step of linking: everything the main device said has to fit to what the server says (§12.1, step 7). */
    internal suspend fun join(db: SqlDatabase, server: Server, userId: ByteArray, aik: ByteArray, username: String, deviceKeys: ByteArray, state: ByteArray, grant: Incoming) {
        MessageStore(db) { it }
        val account = Account(db, crypto)
        val joined = persistently {
            val answer = server.identity(Encoding.bytesToUuid(userId))
            crypto.finishLink(deviceKeys, state, claimed(answer)) to answer
        }
        val (me, answer) = joined
        if (!answer.aik.contentEquals(aik) || me.verified.list.username != username) throw LinkRefused(LinkRefused.Why.DISTURBED)
        val own = grant.inner("own")
        val token = own?.bytes("tok", 32)
        val intro = grant.bytes("intro", 32)
        if (token == null || intro == null) throw LinkRefused(LinkRefused.Why.DISTURBED)
        val ledger = Ledger(db, crypto)
        val others = Own(ledger, account, MessageStore(db) { it }, crypto, server.host, now, random)
        val upkeep = Upkeep(ledger, account, crypto, server, now, random, others)
        db.transaction {
            account.server = server.url.origin
            account.userId = answer.userId
            account.username = username
            account.deviceId = me.deviceId
            account.aik = aik
            account.self = me.self
            account.introToken = intro
            account.introVersion = grant.number("iver") ?: 1
            account.contactToken = token
            account.contactVersion = own.number("ver") ?: 1
            account.recoverySaved = 1
            account.arrived = "LINKED"
            account.drainedAt = now()
            others.take(me.verified, SignedList(answer.list, answer.listSignature), claimed(answer))
            others.hearContacts(grant, main = true)
            upkeep.addPrekeys(now())
        }
        persistently { upkeep.sendPending() }
    }

    /** The account already counts this device, so a bad connection must not be the end (§12.1, step 9). */
    private suspend fun <T> persistently(f: suspend () -> T): T {
        var wait = 1_000L
        while (true) {
            try {
                return f()
            } catch (e: Exception) {
                if (!offline(e) || wait > 60_000) throw e
            }
            kotlinx.coroutines.delay(wait)
            wait *= 2
        }
    }

    private companion object {
        const val TOKEN_STEP = 100
    }

    /** Identical bytes may be sent twice, so an answer that got lost is asked for once more. */
    private suspend fun send(server: Server, account: Account, call: suspend () -> Unit) {
        try {
            call()
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            if (!offline(e)) throw e
            if (!registered(server, account)) throw e
            call()
        }
    }
}
