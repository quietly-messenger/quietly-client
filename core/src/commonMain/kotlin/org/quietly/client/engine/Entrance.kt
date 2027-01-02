package org.quietly.client.engine

import org.quietly.client.api.ApiException
import org.quietly.client.api.IdentityJson
import org.quietly.client.api.NewAccount
import org.quietly.client.api.ResetAccountJson
import org.quietly.client.api.ResetJson
import org.quietly.client.api.RestoreJson
import org.quietly.client.api.Server
import org.quietly.client.api.ServerInfo
import org.quietly.client.api.TokenHash
import org.quietly.client.crypto.CodeKind
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.Encoding
import org.quietly.client.crypto.Pin
import org.quietly.client.crypto.RecoveryStatus
import org.quietly.client.crypto.SignedList
import org.quietly.client.crypto.VerifiedIdentity
import org.quietly.client.db.MessageStore
import org.quietly.client.db.SqlDatabase
import kotlinx.serialization.json.Json
import org.quietly.client.api.PrekeysJson
import kotlin.random.Random

/** A recovery code that belongs to an account. Nothing was sent to the server yet. */
class Recovered internal constructor(internal val code: ByteArray, internal val answer: IdentityJson, internal val verified: VerifiedIdentity) {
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
    } catch (e: org.quietly.client.crypto.CryptoException) {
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
        val at = server.time()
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
        val answer = server.identity(account.userId!!)
        val (status, verified) = crypto.checkRecovery(recovery, claimed(answer), server.host, account.username!!, Pin(account.aik!!, account.list!!))
        if (status != RecoveryStatus.CURRENT) throw RecoveryRefused(status)
        return Recovered(recovery, answer, verified)
    }

    /** Steps 1 and 2 of §3.5: finds the account and compares the code with it, without telling the server. */
    suspend fun checkRecovery(server: Server, username: String, code: String): Recovered {
        val recovery = crypto.parseCode(CodeKind.RECOVERY, code)
        server.info()
        val answer = server.user(username)
        val (status, verified) = crypto.checkRecovery(recovery, claimed(answer), server.host, username, null)
        if (status != RecoveryStatus.CURRENT) throw RecoveryRefused(status)
        return Recovered(recovery, answer, verified)
    }

    /** This installation takes the place of the lost main device. [keep] are the linked devices that stay. */
    suspend fun restore(db: SqlDatabase, server: Server, r: Recovered, keep: Set<Int>) {
        MessageStore(db) { it }
        val account = Account(db, crypto)
        val at = server.time()
        val userId = Encoding.uuidToBytes(r.answer.userId)
        val id = r.verified.list.nextDeviceId + SKIPPED
        val device = fresh(userId, r.answer.aik, id, at)
        val gone = r.verified.list.devices.map { it.id }.filter { it !in keep }.distinct()
        val list = crypto.nextList(r.code, crypto.accountKey(r.code).first, claimed(r.answer).list, at, listOf(device.record), gone, id, skip = true)
        val keys = db.transaction {
            account.fill(server, userId, r.username, id, r.code, r.answer.aik, device.self)
            account.keepRecord(id, device.record)
            account.list = list.list
            account.listSignature = list.signature
            account.introToken = r.answer.introToken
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

    /**
     * New keys for the whole account: nobody who holds the old code or the old phone can use them (§3.6). Here they are
     * only made and stored. [finishReset] tells the server, and that must not happen before the new code is safe on the
     * disk: from then on the old one is worth nothing.
     */
    suspend fun reset(db: SqlDatabase, server: Server, r: Recovered) {
        MessageStore(db) { it }
        val account = Account(db, crypto)
        val at = server.time()
        val userId = Encoding.uuidToBytes(r.answer.userId)
        val id = r.verified.list.nextDeviceId + SKIPPED
        val (recovery, _) = crypto.newCode(CodeKind.RECOVERY)
        val (aik, _) = crypto.accountKey(recovery)
        val device = fresh(userId, aik, id, at)
        val old = crypto.accountKey(r.code).first
        val list = crypto.nextList(recovery, old, claimed(r.answer).list, at, listOf(device.record), r.verified.list.devices.map { it.id }.distinct(), id, skip = true)
        val step = crypto.signReset(r.code, userId, aik, list.list)
        db.transaction {
            account.fill(server, userId, r.username, id, recovery, aik, device.self)
            account.keepRecord(id, device.record)
            account.resetOldKey = old
            account.list = list.list
            account.listSignature = list.signature
            account.introToken = crypto.random(32)
            account.contactToken = crypto.random(32)
            account.arrived = "RESTORED"
            account.record = device.record
            account.resetStatement = step.statement
            account.resetSignature = step.signature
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
        val at = server.time()
        val userId = Encoding.uuidToBytes(account.userId!!)
        val oldCode = r?.code ?: checkNotNull(account.recovery) { "only the main device has the code" }
        val old = account.aik!!
        // Whoever did not hold the account key before may not know the newest list (§3.5).
        val skip = account.recovery == null
        val current = if (r != null) claimed(r.answer).list else account.signed
        val info = crypto.listInfo(current.list)
        val id = info.nextDeviceId + if (skip) SKIPPED else 0
        val (recovery, _) = crypto.newCode(CodeKind.RECOVERY)
        val (aik, _) = crypto.accountKey(recovery)
        val device = fresh(userId, aik, id, at)
        val list = crypto.nextList(recovery, old, current, at, listOf(device.record), info.devices.map { it.id }.distinct(), id, skip)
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
            account.resetOldKey = old
            account.deviceId = id
            account.self = device.self
            account.recovery = recovery
            account.recoverySaved = 0
            account.aik = aik
            account.keepRecord(id, device.record)
            account.list = list.list
            account.listSignature = list.signature
            account.nextList = null
            account.nextListSignature = null
            account.nextRestores = 0
            account.nextRecovery = null
            account.introToken = crypto.random(32)
            account.contactToken = crypto.random(32)
            account.contactPending = 0
            account.linkedNotice = 0
            account.linking = 0
            account.alarm = 0
            account.drainedAt = now()
            account.record = device.record
            account.resetStatement = step.statement
            account.resetSignature = step.signature
            account.unanswered = Account.RESET
            upkeep(db, account, server).apply {
                addPrekeys(now())
                tellContacts()
            }
        }
    }

    /** Sends the same bytes until an answer comes. Does nothing if there is no reset to finish. */
    suspend fun finishReset(db: SqlDatabase, server: Server) {
        val account = Account(db, crypto)
        if (account.unanswered != Account.RESET) return
        server.info()
        val body = db.transaction {
            val keys = db.query("SELECT upload FROM manifests ORDER BY id DESC LIMIT 1") { Json.decodeFromString(PrekeysJson.serializer(), it.blob(0).decodeToString()) }.single()
            ResetAccountJson(
                ResetJson(account.resetStatement!!, account.resetSignature!!), account.list!!, account.listSignature!!, account.record!!,
                keys.manifest, keys.manifestSignature, keys.oneTime, account.introToken!!, TokenHash(crypto.sha256(account.contactToken!!)),
            )
        }
        if (!registered(server, account)) server.reset(account.signer(server.host), body)
        val state = server.accountState(account.signer(server.host), null)
        db.transaction {
            account.introVersion = state.introTokenVersion
            account.contactVersion = state.contactTokenVersion
            db.execute(
                "INSERT INTO resets (old_aik, body, self, device_id) VALUES (?, ?, ?, ?)",
                account.resetOldKey, Json.encodeToString(ResetAccountJson.serializer(), body).encodeToByteArray(), account.self, account.deviceId,
            )
            account.resetStatement = null
            account.resetSignature = null
            finish(db, account)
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
            others.take(me.verified, SignedList(answer.list, answer.listSignature), answer.records)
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
        /** A device that did not hold the account key may not know the newest list, so its id leaves a gap (§3.5). */
        const val SKIPPED = 99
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
