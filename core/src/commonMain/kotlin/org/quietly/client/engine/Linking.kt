package org.quietly.client.engine

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.quietly.client.api.ApiException
import org.quietly.client.api.Server
import org.quietly.client.crypto.Change
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.CryptoException
import org.quietly.client.crypto.Encoding
import org.quietly.client.db.SqlDatabase
import kotlin.random.Random

/** Why two devices did not come together. Nothing is left of it on either side. */
class LinkRefused(val why: Why) : Exception("linking ended: $why") {
    enum class Why {
        /** No link code of Quietly. */
        NOT_A_CODE,
        OTHER_SERVER,

        /** Five devices are the limit. */
        TOO_MANY,

        /** Five minutes are over, or the other side gave up. */
        EXPIRED,

        /** Something in the mailbox is not from the other device. */
        DISTURBED,
    }
}

private const val LOOK_EVERY = 2_000L
private const val LINK_TTL = 5 * MINUTE

/** Asks for a field until it is there. The mailbox is gone after five minutes, and then so is this. */
private suspend fun Server.waitForLink(id: ByteArray, field: String, until: Long, now: () -> Long): ByteArray {
    while (now() < until) {
        try {
            getLink(id, field)?.let { return it }
        } catch (e: Exception) {
            if (!offline(e) && !(e is ApiException && (e.status >= 500 || e.code == "rate_limited"))) throw e
        }
        delay(LOOK_EVERY)
    }
    throw LinkRefused(LinkRefused.Why.EXPIRED)
}

private suspend fun Server.put(id: ByteArray, field: String, data: ByteArray) = try {
    putLink(id, field, data)
} catch (e: ApiException) {
    // "conflict": somebody else has written it. Otherwise the mailbox is gone.
    throw if (e.code == "conflict") LinkRefused(LinkRefused.Why.DISTURBED) else if (e.code == "not_found") LinkRefused(LinkRefused.Why.EXPIRED) else e
}

private suspend fun Server.closeLink(id: ByteArray) = withContext(NonCancellable) {
    try {
        deleteLink(id)
    } catch (e: Exception) {
        // It ends by itself in a few minutes.
    }
}

/**
 * The main device's side of linking (PROTOCOL.md §12.1). What is known before the digits were compared lives only in
 * memory: an app that was closed in between has to begin with a new code anyway.
 */
class LinkToMain internal constructor(
    private val db: SqlDatabase,
    private val account: Account,
    private val own: Own,
    private val upkeep: Upkeep,
    private val crypto: Crypto,
    private val server: Server,
    private val now: () -> Long,
) {
    private var mailbox = ByteArray(0)
    private var state = ByteArray(0)
    private val until = now() + LINK_TTL

    /** What the new device calls itself. Its owner chose that, so it proves nothing. */
    lateinit var deviceName: String
        private set

    /** Six digits that both devices have to show. */
    lateinit var digits: String
        private set

    internal suspend fun begin(text: String) {
        if (account.listInfo().devices.map { it.id }.distinct().size >= MAX_DEVICES) throw LinkRefused(LinkRefused.Why.TOO_MANY)
        val scanned = try {
            Encoding.fromB64url(text.trim())
        } catch (e: IllegalArgumentException) {
            throw LinkRefused(LinkRefused.Why.NOT_A_CODE)
        }
        mailbox = try {
            crypto.linkMailbox(scanned, server.host)
        } catch (e: CryptoException) {
            throw LinkRefused(if (e.code == CryptoException.OTHER_SERVER) LinkRefused.Why.OTHER_SERVER else LinkRefused.Why.NOT_A_CODE)
        }
        try {
            val offer = server.getLink(mailbox, "offer") ?: throw LinkRefused(LinkRefused.Why.EXPIRED)
            deviceName = crypto.linkDeviceName(scanned, server.host, offer)
            val (first, hello) = crypto.linkHello(scanned, offer, Encoding.uuidToBytes(account.userId!!), account.aik!!, account.username!!, server.host)
            server.put(mailbox, "hello", hello)
            val reveal = server.waitForLink(mailbox, "reveal", until, now)
            val (second, shown) = crypto.openLinkReveal(first, reveal)
            state = second
            digits = shown
        } catch (e: CryptoException) {
            cancel()
            if (e.ownFault) throw e
            throw LinkRefused(LinkRefused.Why.DISTURBED)
        } catch (e: Exception) {
            cancel()
            throw e
        }
    }

    /** The user has seen the same digits on both. Afterwards the device belongs to the account. */
    suspend fun confirm() {
        check(state.isNotEmpty()) { "the digits were not compared" }
        val info = account.listInfo()
        val id = crypto.newDeviceId(account.list!!, emptyList(), Change.ORDINARY)
        try {
            val record = crypto.linkRecord(state, id, server.time())
            val list = crypto.nextList(account.recovery!!, account.aik!!, account.signed, server.signingTime(), listOf(record), emptyList(), info.devices.first { it.primary }.id)
            db.transaction {
                account.keepRecord(id, record)
                db.execute("INSERT OR REPLACE INTO device_names (device_id, name) VALUES (?, ?)", id, deviceName)
                account.linking = id.toLong()
                account.linkingSince = now()
            }
            upkeep.publish(list)
        } catch (e: Exception) {
            cancel()
            throw e
        }
        try {
            val (content, count) = own.grant(id)
            server.put(mailbox, "grant", crypto.linkGrant(state, content))
            db.transaction { own.contacts(id, from = count) }
        } catch (e: Exception) {
            // It can never arrive without the grant.
            withContext(NonCancellable) { upkeep.removeDevice(id) }
            throw e
        } finally {
            state = ByteArray(0)
        }
    }

    /** The digits differ, or the user changed their mind. */
    suspend fun cancel() {
        state = ByteArray(0)
        if (mailbox.isNotEmpty()) server.closeLink(mailbox)
    }

    private companion object {
        const val MAX_DEVICES = 5
    }
}

/** The new device's side: shows a code, compares digits, and becomes part of the account. */
class LinkToNew internal constructor(private val crypto: Crypto, private val server: Server, private val now: () -> Long, private val random: Random, deviceName: String) {
    private val deviceKeys = crypto.newDeviceKeys()
    private val code = crypto.linkOffer(deviceKeys, deviceName, server.host)
    private val until = now() + LINK_TTL
    private var state = code.state
    private var hello = ByteArray(0)
    private lateinit var account: ByteArray
    private lateinit var aik: ByteArray

    /** For the QR code. */
    val text: String = Encoding.b64url(code.qr)
    lateinit var digits: String
        private set
    lateinit var username: String
        private set

    internal suspend fun offer() = server.put(code.id, "offer", code.offer)

    /** Returns when the main device has scanned the code, with [digits] and [username]. */
    suspend fun waitForScan() {
        hello = server.waitForLink(code.id, "hello", until, now)
        val h = try {
            crypto.openLinkHello(state, hello)
        } catch (e: CryptoException) {
            throw LinkRefused(LinkRefused.Why.DISTURBED)
        }
        // One hello and never another one: that is what makes the digits safe.
        state = h.state
        account = h.userId
        aik = h.aik
        digits = h.digits
        username = h.username
        server.put(code.id, "reveal", h.reveal)
    }

    /** The user has seen the same digits on both. Waits for the same answer on the main device and stores the account. */
    suspend fun finish(db: SqlDatabase) {
        val grant = server.waitForLink(code.id, "grant", until + MINUTE, now)
        if (server.getLink(code.id, "hello")?.contentEquals(hello) == false) throw LinkRefused(LinkRefused.Why.DISTURBED)
        val content = try {
            Incoming.parseLarge(crypto.openLinkGrant(state, grant))
        } catch (e: CryptoException) {
            null
        } ?: throw LinkRefused(LinkRefused.Why.DISTURBED)
        Entrance(crypto, now, random).join(db, server, account, aik, username, deviceKeys, state, content)
        server.closeLink(code.id)
        deviceKeys.fill(0)
    }

    suspend fun cancel() {
        state = ByteArray(0)
        deviceKeys.fill(0)
        server.closeLink(code.id)
    }
}
