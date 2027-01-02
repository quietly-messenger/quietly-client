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
import org.quietly.client.crypto.RecoveryStatus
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

    private fun upkeep(db: SqlDatabase, account: Account, server: Server) = Upkeep(Ledger(db, crypto), account, crypto, server, now, random)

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
