package org.quietly.client.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.quietly.client.api.ApiException
import org.quietly.client.api.DeleteAccountJson
import org.quietly.client.api.EnvelopeJson
import org.quietly.client.api.Gap
import org.quietly.client.api.PushJson
import org.quietly.client.api.Server
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.Encoding
import org.quietly.client.crypto.SafetyDigits
import org.quietly.client.db.ContactState
import org.quietly.client.db.Attachment
import org.quietly.client.db.Message
import org.quietly.client.db.MessageKind
import org.quietly.client.db.MessageRef
import org.quietly.client.db.MessageStatus
import org.quietly.client.db.MessageStore
import org.quietly.client.db.Reply
import org.quietly.client.db.SqlDatabase
import org.quietly.client.db.int
import kotlin.random.Random

enum class Connection { ONLINE, CONNECTING, OFFLINE }

/** Something that only the user can sort out. Nothing is deleted because a server says so (§3.7). */
enum class Trouble {
    KEY_CHANGED,
    REMOVED,

    /** The server was set back, or shows a list that nobody here has signed. The recovery code puts that right. */
    NEEDS_CODE,
}

/** A person that the directory found, with checked keys and not yet stored. */
class Found internal constructor(internal val checked: Checked) {
    val userId: String get() = checked.answer.userId
    val username: String get() = checked.verified.list.username

    /** Of the account key, as a contact code carries it. */
    val fingerprint: ByteArray get() = checked.verified.fingerprint
}

/** What the server answers to a device that it does not know, no longer knows or knows with other keys. */
private val REFUSED = setOf("device_revoked", "device_unknown", "signature_invalid")

/**
 * The account at work: receives, sends and keeps keys fresh while [run] runs, and offers what the screens do.
 * Everything a method here changes is in the database when it returns; sending happens whenever there is a connection.
 */
class Engine(
    private val db: SqlDatabase,
    val store: MessageStore,
    private val crypto: Crypto,
    private val server: Server,
    private val now: () -> Long,
    private val random: Random,
    private val vault: Vault,
) {
    private val account = Account(db, crypto)
    private val ledger = Ledger(db, crypto)
    private val people = People(ledger, account, store, crypto, server.host, now)
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val up = Channel<Unit>(Channel.CONFLATED)
    private val down = Channel<Unit>(Channel.CONFLATED)
    private val copies = Channel<Unit>(Channel.CONFLATED)
    private val media = Media(ledger, store, people, crypto, server, vault, now) {
        wake.trySend(Unit)
        copies.trySend(Unit)
    }
    private val own = Own(ledger, account, store, crypto, server.host, now, random)
    private val contents = Contents(ledger, store, account, people, crypto, now, random, media, own)
    private val upkeep = Upkeep(ledger, account, crypto, server, now, random, own)
    private val entrance = Entrance(crypto, now, random)
    private val receiver = Receiver(ledger, store, account, people, contents, crypto, server, now, random) { checkMyself() }

    @kotlin.concurrent.Volatile
    private var introBits = 18
    private val sender = Sender(ledger, store, account, people, contents, crypto, server, now, random) { introBits }

    private val again = Channel<Unit>(Channel.CONFLATED)

    /** Somebody's new device list could not be fetched at once, because the last one is less than a minute old. */
    private val lookAgain = Channel<Unit>(Channel.CONFLATED)

    /** Envelopes are worked on one after the other, wherever they come from. */
    private val receiving = Mutex()

    /** Something for [Upkeep] that should not wait for the next hour. */
    private val soon = Channel<Unit>(Channel.CONFLATED)
    private val _connection = MutableStateFlow(Connection.CONNECTING)
    private val _trouble = MutableStateFlow(trouble())
    private val _news = MutableSharedFlow<String>(extraBufferCapacity = 64)
    private val _gap = MutableStateFlow<Gap?>(null)

    val connection: StateFlow<Connection> = _connection
    val trouble: StateFlow<Trouble?> = _trouble

    /** The chat of each message that just arrived. */
    val news: SharedFlow<String> = _news

    /** Messages that the server refused because the queue was full. */
    val gap: StateFlow<Gap?> = _gap

    /** Friends do not accept the device that took over the account, because of one that stayed with it. */
    val notAccepted = MutableStateFlow(account.notAccepted == 1L)

    /** The clock of this device is more than a day wrong. Nothing is deleted by age then (§5.5). */
    val clockWrong: StateFlow<Boolean> = upkeep.clockWrong

    val me: String get() = account.userId!!
    val username: String get() = account.username!!
    val host: String get() = server.host

    private fun trouble() = when (account.alarm) {
        Upkeep.KEY_CHANGED -> Trouble.KEY_CHANGED
        Upkeep.REMOVED -> Trouble.REMOVED
        Upkeep.NOT_REPAIRED -> Trouble.NEEDS_CODE
        else -> null
    }

    init {
        purge()
        media.tidy()
    }

    // ---- the connection ----

    /** Tries again at once, for instance because the phone has a network again. */
    fun reconnect() {
        again.trySend(Unit)
    }

    /** Runs until it is cancelled. */
    suspend fun run() {
        var failures = 0
        while (true) {
            if (_trouble.value != null) {
                _connection.value = Connection.OFFLINE
                // What the server gets wrong it may get right again. What somebody did to the account stays.
                if (_trouble.value == Trouble.NEEDS_CODE) {
                    withTimeoutOrNull(HOUR) { again.receive() }
                    account.alarm = 0
                } else {
                    again.receive()
                }
                _trouble.value = trouble()
                continue
            }
            if (failures == 0) _connection.value = Connection.CONNECTING
            try {
                connect { failures = 0 }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (e.code in REFUSED) refused()
            } catch (e: Exception) {
                if (!offline(e)) throw e
            }
            if (_trouble.value != null) continue
            _connection.value = Connection.OFFLINE
            val wait = minOf(1000L shl minOf(failures, 6), 60_000L)
            failures++
            withTimeoutOrNull(wait / 2 + random.nextLong(wait / 2 + 1)) { again.receive() }
        }
    }

    /** One connection: what has to come before sending, then everything side by side until something breaks. */
    private suspend fun connect(opened: () -> Unit) {
        introBits = server.info().limits.introPowBits
        if (account.unanswered == Account.RESET) {
            try {
                entrance.finishReset(db, server)
            } catch (e: ApiException) {
                // Somebody else was faster with the old code, and these keys are worth nothing.
                if (e.status in 400..499 && e.code != "rate_limited") {
                    account.alarm = Upkeep.KEY_CHANGED
                    _trouble.value = trouble()
                }
                throw e
            }
        }
        upkeep.checkCounter()
        coroutineScope {
            val inbox = Channel<EnvelopeJson?>(Channel.UNLIMITED)
            val drained = CompletableDeferred<Unit>()
            server.listen(account.signer(server.host), { acks ->
                opened()
                _connection.value = Connection.ONLINE
                inbox.send(null)
                launch { receive(inbox, acks, drained) }
                launch { send() }
                media.tryAgain(null)
                launch { repeat(up, media::upload) }
                launch { repeat(down, media::download) }
                launch { repeat(copies, media::copies) }
                launch {
                    for (x in lookAgain) {
                        delay(MINUTE)
                        receiving.withLock { afterReceiving() }
                    }
                }
                launch {
                    // Old keys may still be needed by what waits on the server.
                    drained.await()
                    hourly()
                }
            }) { frame ->
                when (frame.type) {
                    "message" -> frame.envelope?.let { inbox.send(it) }
                    "account" -> if ((frame.listVersion ?: 0) > account.listInfo().version) receiver.refresh += me
                    "error" -> throw ApiException(0, frame.code.orEmpty(), "the server closed the connection")
                }
            }
            // The socket is closed. The jobs next to it have nothing to work with any more.
            throw ApiException(0, "closed", "connection closed")
        }
    }

    private suspend fun receive(inbox: Channel<EnvelopeJson?>, acks: Server.Acks, drained: CompletableDeferred<Unit>) {
        for (e in inbox) {
            receiving.withLock {
                if (e == null) {
                    fetch()
                    drained.complete(Unit)
                } else {
                    receiver.take(e)
                    acks.ack(listOf(e.id))
                }
                afterReceiving()
            }
        }
    }

    private suspend fun fetch() {
        while (true) {
            val page = server.messages(account.signer(server.host))
            for (e in page.messages) receiver.take(e)
            page.gap?.let { _gap.value = it }
            if (page.messages.isNotEmpty() || page.gap != null) server.ack(account.signer(server.host), page.messages.map { it.id }, page.gap?.id)
            if (page.remaining == 0L || page.messages.isEmpty()) break
        }
        account.drainedAt = now()
        db.transaction { contents.spreadReceipts() }
    }

    private suspend fun afterReceiving() {
        val ask = receiver.refresh.toList()
        receiver.refresh.clear()
        for (u in contents.look.toList().also { contents.look.clear() }) sender.lookUp(u)
        for (u in ask) {
            if (u == me) checkMyself()
            else if (now() - (people.find(u)?.lookedUp ?: 0) > MINUTE) sender.lookUp(u)
            else {
                receiver.refresh += u
                lookAgain.trySend(Unit)
            }
        }
        notAccepted.value = account.notAccepted == 1L
        contents.files.toList().also { contents.files.clear() }.forEach(vault::delete)
        contents.news.toList().also { contents.news.clear() }.forEach { _news.tryEmit(it) }
        ring()
    }

    private fun ring() {
        wake.trySend(Unit)
        up.trySend(Unit)
        down.trySend(Unit)
        copies.trySend(Unit)
    }

    private suspend fun checkMyself() {
        val repaired = upkeep.checkOwnIdentity()
        _trouble.value = trouble()
        if (repaired) throw ApiException(0, "closed", "the server was behind")
        if (_trouble.value != null) throw ApiException(0, "closed", "the account needs the user")
    }

    /**
     * The server does not know this device or knows other keys for it. Either the device was removed, or the server was
     * set back to an old backup (§14.2).
     */
    private suspend fun refused() {
        try {
            upkeep.checkOwnIdentity()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiException && e.code == "user_not_found") {
                // Not stored: a server that has lost its data may get it back, and nothing here is deleted for it.
                _trouble.value = Trouble.REMOVED
                return
            }
            if (!offline(e) && e !is ApiException) throw e
        }
        _trouble.value = trouble()
    }

    private suspend fun send(): Nothing = repeat(wake, sender::work)

    /** Works until nothing is due, then waits for the next time or for [bell]. */
    private suspend fun repeat(bell: Channel<Unit>, work: suspend () -> Long?): Nothing {
        while (true) {
            val next = work()
            withTimeoutOrNull(((next ?: Long.MAX_VALUE) - now()).coerceIn(1, HOUR)) { bell.receive() }
        }
    }

    private suspend fun hourly() {
        var first = true
        while (true) {
            if (!first) upkeep.checkCounter()
            first = false
            upkeep.run()
            receiving.withLock {
                checkMyself()
                receiver.retryParked()
                receiver.showHeld()
                media.expire()
                afterReceiving()
            }
            withTimeoutOrNull(HOUR) { soon.receive() }
        }
    }

    // ---- people ----

    /** Throws [ApiException] with `user_not_found` if there is nobody of that name. */
    suspend fun find(username: String): Found {
        val answer = server.user(username)
        return Found(people.check(answer, username))
    }

    /** Opens a chat with somebody who was found. Writing to them makes them a contact here. */
    fun start(f: Found): String = db.transaction {
        val known = people.find(f.userId)
        if (known == null) people.add(f.checked, ContactState.ACCEPTED) else people.update(f.checked)
        if (known?.state == ContactState.REQUEST) accept(f.userId) else if (known == null) own.contact(f.userId)
        contents.contactKnown(f.userId)
        f.userId
    }

    fun accept(chat: String) {
        db.transaction {
            store.setContactState(chat, ContactState.ACCEPTED)
            for (d in ledger.devicesOf(chat)) ledger.set(d, "hello_due", now())
            contents.oweAll(chat)
            own.contact(chat)
            ledger.check(chat, null, now())
        }
        ring()
    }

    fun setBlocked(chat: String, blocked: Boolean) {
        db.transaction {
            store.setContactState(chat, if (blocked) ContactState.BLOCKED else ContactState.ACCEPTED)
            if (blocked) {
                db.execute("DELETE FROM outbox WHERE user_id = ?", chat)
                db.execute("DELETE FROM receipts_out WHERE user_id = ?", chat)
                // They know the old token. It ends in a week, and everybody else gets the new one before.
                upkeep.rotateContactToken(stopOld = false)
            } else {
                for (d in ledger.devicesOf(chat)) ledger.set(d, "hello_ver", 0)
                ledger.check(chat, null, now())
            }
            own.contact(chat)
        }
        ring()
        if (blocked) soon.trySend(Unit)
    }

    /** Removes the person with every message. What they write later is a request. */
    fun forget(chat: String) {
        val files = db.transaction {
            val names = store.filesOfChat(chat)
            ledger.forgetUser(chat)
            store.deleteContact(chat)
            names
        }
        files.forEach(vault::delete)
    }

    /** Removes all messages of a chat from this device. What was still on its way is not sent any more. */
    fun clear(chat: String) {
        val files = db.transaction {
            db.execute("DELETE FROM contents WHERE user_id = ? AND message IS NOT NULL AND NOT EXISTS (SELECT 1 FROM deliveries d WHERE d.content = contents.id AND d.accepted = 1)", chat)
            store.clearChat(chat)
        }
        files.forEach(vault::delete)
    }

    /** Removes for good what was deleted only here, and on the other devices of this account. */
    fun purge() {
        val files = db.transaction {
            own.deleted(store.hidden())
            store.purgeHidden()
        }
        files.forEach(vault::delete)
        ring()
    }

    fun markRead(chat: String, upTo: Long) {
        if (store.readUpTo(chat) >= upTo) return
        db.transaction {
            store.markRead(chat, upTo)
            own.read(chat, upTo)
        }
        ring()
    }

    fun setMuted(chat: String, muted: Boolean) {
        db.transaction {
            store.setMuted(chat, muted)
            own.contact(chat)
        }
        ring()
    }

    fun rename(chat: String, name: String?) {
        db.transaction {
            store.rename(chat, name)
            own.contact(chat)
        }
        ring()
    }

    /** After a contact's account key changed: writing goes on with the new one. */
    fun acceptKeys(chat: String) {
        db.transaction {
            people.set(chat, "stopped", false)
            people.note(chat, MessageKind.KEYS_ACCEPTED, null)
            for (d in ledger.devicesOf(chat)) ledger.set(d, "hello_ver", 0)
            ledger.check(chat, null, now())
        }
        store.changed(chat)
        ring()
    }

    fun setVerified(chat: String, verified: Boolean) {
        db.transaction {
            store.setVerified(chat, if (verified) now() else null)
            if (verified) {
                people.set(chat, "stopped", false)
                people.note(chat, MessageKind.VERIFIED, null)
                ledger.check(chat, null, now())
            }
            own.contact(chat)
        }
        ring()
    }

    /** For what somebody compared: the keys can change between the look at the screen and the answer. */
    private fun verifyIf(chat: String, same: () -> Boolean): Boolean = db.transaction {
        same().also { if (it) setVerified(chat, true) }
    }

    /** The numbers that were on the screen match. False if they are no longer the ones of this chat. */
    fun verifyNumbers(chat: String, digits: String): Boolean = verifyIf(chat) { safetyNumber(chat)?.digits?.filter(Char::isDigit) == digits }

    /** A friend's safety code. Null if it is no such code at all. */
    fun verifyScan(chat: String, scanned: ByteArray): Boolean? {
        var any = true
        val same = verifyIf(chat) { safetyMatches(chat, scanned).also { any = it != null } == true }
        return if (any) same else null
    }

    /** A friend's contact code counts only for the keys that the server gives out now (§3.4). Otherwise nothing is stored. */
    fun verifyFound(f: Found, fingerprint: ByteArray): Boolean = db.transaction {
        if (!f.fingerprint.contentEquals(fingerprint)) return@transaction false
        val chat = start(f)
        verifyIf(chat) { people.fingerprint(chat)?.contentEquals(fingerprint) == true }
    }

    /** For the code that friends scan to add and verify this account in one step. */
    fun fingerprint(): ByteArray = myFingerprint()

    private fun myFingerprint() = crypto.fingerprint(Encoding.uuidToBytes(me), account.aik!!)

    fun safetyNumber(chat: String): SafetyDigits? = people.fingerprint(chat)?.let { crypto.safetyNumber(myFingerprint(), it) }

    /** Null if this is no safety code at all: our own shows what one looks like. */
    fun safetyMatches(chat: String, scanned: ByteArray): Boolean? {
        val own = safetyNumber(chat)?.qr ?: return null
        if (scanned.size != own.size || scanned[0] != own[0]) return null
        return crypto.safetyMatches(scanned, myFingerprint(), people.fingerprint(chat)!!)
    }

    // ---- writing ----

    private fun replyTo(chat: String, id: Long?): Reply? = id?.let { store.message(it) }?.takeIf { it.chat == chat && !it.deleted }?.let {
        Reply(it.ref, take(it.body ?: it.attachments.firstOrNull()?.name.orEmpty(), Limits.QUOTE))
    }

    fun send(chat: String, text: String, replyTo: Long? = null): Long {
        require(text.isNotBlank() && textFits(text)) { "the text is empty or too long" }
        val id = newId(crypto)
        val reply = replyTo(chat, replyTo)
        val body = buildJsonObject {
            put("b", text)
            reply?.let { ref("re", it.ref, it.quote) }
        }
        val row = db.transaction {
            val t = now()
            val row = store.add(chat, MessageRef(me, id), MessageKind.TEXT, text, t, 0, MessageStatus.SENDING, reply)!!
            ledger.addContent(chat, Kind.TEXT, id, body.toString(), t, t, message = row)
            own.sent(chat, Kind.TEXT, id, t, body, row)
            row
        }
        ring()
        return row
    }

    /** Photos are ready to be seen by others: this encrypts what it gets. Blocks until everything is on the disk. */
    fun send(chat: String, parcels: List<Parcel>, caption: String?, replyTo: Long? = null): Long {
        require(parcels.size in 1..Media.MAX && parcels.all { it.size > 0 && crypto.objectSize(it.size) <= Media.MAX_SIZE }) { "too many files, or one is too large" }
        require(caption == null || textFits(caption)) { "the text is too long" }
        val id = newId(crypto)
        val made = ArrayList<Attachment>()
        try {
            for ((i, p) in parcels.withIndex()) made += media.lockAway(p, i)
            val reply = replyTo(chat, replyTo)
            val text = caption?.takeIf { it.isNotBlank() }
            val body = buildJsonObject {
                text?.let { put("b", it) }
                reply?.let { ref("re", it.ref, it.quote) }
            }
            val row = db.transaction {
                val t = now()
                val row = store.add(chat, MessageRef(me, id), MessageKind.MEDIA, text, t, 0, MessageStatus.SENDING, reply, made)!!
                ledger.addContent(chat, Kind.MEDIA, id, body.toString(), t, t, message = row, ready = false)
                own.sent(chat, Kind.MEDIA, id, t, body, row)
                row
            }
            ring()
            return row
        } catch (e: Throwable) {
            made.forEach { vault.delete(it.file!!) }
            throw e
        }
    }

    /** Gets photos and files that did not come by themselves. */
    fun download(message: Long) {
        val m = store.message(message) ?: return
        if (m.attachments.any { it.writeKey != null } || m.unconfirmed || store.contact(m.chat)?.state != ContactState.ACCEPTED) return
        media.fetch(message)
        store.changed(m.chat)
        ring()
    }

    /** The content of a photo or file, piece by piece. What was taken is complete only if this returns true. */
    fun open(a: Attachment, take: (ByteArray) -> Unit): Boolean = media.unlock(a, take)

    /** To the contact and, a little later, to the other devices of this account. */
    private fun post(chat: String, kind: String, body: JsonObject) {
        val id = newId(crypto)
        val t = now()
        ledger.addContent(chat, kind, id, body.toString(), t, t)
        own.sent(chat, kind, id, t, body)
    }

    fun react(message: Long, emoji: String?) {
        val m = store.message(message)?.takeIf { !it.deleted } ?: return
        val body = buildJsonObject {
            ref("to", m.ref)
            put("e", emoji)
        }
        db.transaction {
            if (store.react(m.id, me, emoji, now())) post(m.chat, Kind.REACT, body)
        }
        ring()
    }

    /** Within a day and ten times at most, which is what the other side accepts. */
    fun mayEdit(m: Message) = m.outgoing && !m.deleted && m.kind <= MessageKind.MEDIA && now() - m.sentAtMs < Rules.EDIT_WINDOW - HOUR / 2 && store.editRevision(m.id) < Limits.EDITS

    fun edit(message: Long, text: String): Boolean {
        val m = store.message(message) ?: return false
        if (!mayEdit(m) || !textFits(text) || m.kind == MessageKind.TEXT && text.isBlank()) return false
        db.transaction {
            val rev = store.editRevision(m.id) + 1
            store.edit(m.id, rev, text, now())
            val body = buildJsonObject {
                ref("to", m.ref)
                put("b", text)
                put("rev", rev)
            }
            post(m.chat, Kind.EDIT, body)
        }
        ring()
        return true
    }

    /** Empties the message here and asks the other side to do the same. */
    fun deleteForBoth(message: Long) {
        val m = store.message(message)?.takeIf { it.outgoing } ?: return
        val files = db.transaction {
            val known = db.query("SELECT 1 FROM deliveries d JOIN contents c ON c.id = d.content WHERE c.message = ?", m.id) { true }.isNotEmpty()
            media.trash(m.id)
            db.execute("DELETE FROM contents WHERE message = ? OR copy_of = ?", m.id, m.id)
            val files = store.erase(m.id)
            if (known || m.status >= MessageStatus.SENT) {
                post(m.chat, Kind.DEL, buildJsonObject { ref("to", m.ref) })
            }
            files
        }
        files.forEach(vault::delete)
        ring()
    }

    /** Takes back a message that did not leave yet. */
    fun cancel(message: Long) {
        val files = db.transaction {
            media.trash(message)
            db.execute("DELETE FROM contents WHERE message = ? OR copy_of = ?", message, message)
            store.remove(message)
        }
        files.forEach(vault::delete)
    }

    fun retry(message: Long) {
        db.transaction {
            store.setStatus(message, MessageStatus.SENDING)
            val m = store.message(message) ?: return@transaction
            db.execute("UPDATE outbox SET next_try = 0, rejected = 0 WHERE content IN (SELECT id FROM contents WHERE message = ?)", message)
            // If everything on its way was given up, it starts from the beginning.
            db.execute(
                "DELETE FROM deliveries WHERE accepted = 0 AND content IN (SELECT id FROM contents WHERE message = ?) AND NOT EXISTS (SELECT 1 FROM outbox o WHERE o.content = deliveries.content)",
                message,
            )
            // Somebody who never answered gets another start only when the user asks for it.
            db.execute("UPDATE contents SET created_at = ? WHERE message = ?", now(), message)
            people.set(m.chat, "gone", false)
            media.tryAgain(message)
            ledger.check(m.chat, null, now())
        }
        ring()
    }

    /** The contact's account key changed after it was verified, and nothing is sent until the user accepts it. */
    fun isStopped(chat: String) = people.find(chat)?.stopped == true
    fun isGone(chat: String) = people.find(chat)?.gone == true

    // ---- the account ----

    val recoveryCode: String? get() = account.recovery?.let(crypto::formatCode)
    var recoverySaved: Boolean
        get() = account.recoverySaved == 1L
        set(v) {
            account.recoverySaved = if (v) 1 else 0
        }

    /** When the code was made, or null if the user has typed it here and only the paper knows. */
    val recoveryAt: Long? get() = account.recoveryAt.takeIf { it > 0 && account.recovery != null }
    var arrived: String?
        get() = account.arrived
        set(v) {
            account.arrived = v
        }

    val deviceId: Int get() = account.deviceId

    class MyDevice(val id: Int, val name: String?, val primary: Boolean, val current: Boolean, val sinceMs: Long)

    fun myDevices(): List<MyDevice> {
        val since = db.query("SELECT device_id, created_at FROM devices WHERE user_id = ?", me) { it.long(0).toInt() to it.long(1) }.toMap()
        val names = db.query("SELECT device_id, name FROM device_names") { it.int(0) to it.text(1) }.toMap()
        return account.listInfo().devices.map { MyDevice(it.id, names[it.id], it.primary, it.id == account.deviceId, since[it.id] ?: account.listInfo().issuedAtMs) }
    }

    /** A device that joined the account, until the user has seen it. */
    val linkedNotice: MyDevice? get() = account.linkedNotice.toInt().takeIf { it != 0 }?.let { id -> myDevices().firstOrNull { it.id == id } }
    fun closeLinkedNotice() {
        account.linkedNotice = 0
    }

    /** Scans the code of a new device. Throws [LinkRefused]. */
    suspend fun link(code: String): LinkToMain {
        checkNotNull(account.recovery) { "only the main device can link another one" }
        return LinkToMain(db, account, own, upkeep, crypto, server, now).also { it.begin(code) }
    }

    /** For a linked computer whose main device is lost: compares the code with the account. Throws [RecoveryRefused]. */
    suspend fun checkRecovery(code: String): Recovered = entrance.checkRecoveryHere(db, server, code)

    suspend fun becomeMain(r: Recovered, keep: Set<Int>) {
        upkeep.becomeMain(r, keep)
        ring()
        soon.trySend(Unit)
    }

    /**
     * New keys and a new code for the account (§3.6). Only while [run] does not run; the server hears of it with the next
     * connection, when the new code is on the disk. On a linked computer with what [checkRecovery] returned.
     */
    suspend fun resetKeys(r: Recovered? = null) {
        // A server that was set back has to hear of the earlier resets first. Nothing may hang on it if it cannot be reached.
        if (r == null) try {
            upkeep.checkOwnIdentity()
        } catch (e: ApiException) {
            // It refuses this device, which is no reason against new keys.
        } catch (e: Exception) {
            if (!offline(e)) throw e
        }
        entrance.resetHere(db, server, r)
        _trouble.value = trouble()
    }

    /** What the device had is its own matter: nothing there is deleted from here (§3.6, §3.7). */
    suspend fun removeDevice(id: Int) {
        upkeep.removeDevice(id)
        ring()
        soon.trySend(Unit)
    }

    /** Deletes the account on the server. Only the main device can. The caller erases this device afterwards. */
    suspend fun deleteAccount() {
        val at = server.time()
        val recovery = checkNotNull(account.recovery) { "only the main device can delete the account" }
        server.deleteAccount(account.signer(server.host), DeleteAccountJson(at, crypto.signDelete(recovery, Encoding.uuidToBytes(me), at)))
    }

    /** Grows when the server was set back to a backup: what was registered there has to be registered again. */
    val serverForgot: Long get() = account.forgotten

    suspend fun registerWake(hash: ByteArray?) = server.putWake(account.signer(server.host), hash)

    /** Tells the server where this device can be woken, or with no endpoint, that it cannot. True once it is in use (§14.4). */
    suspend fun registerPush(endpoint: String?, p256dh: String?, auth: String?, activation: String?): Boolean =
        server.putPush(account.signer(server.host), PushJson(endpoint, p256dh, auth, activation))

    /** The key of the server for the user's distributor. Null if the server does not use UnifiedPush. */
    suspend fun pushKey(): String? = server.info().vapidKey

    /** False if the server has forgotten the endpoint, because the provider does not know it any more. */
    suspend fun pushActive(): Boolean = server.accountState(account.signer(server.host), null).pushActive
}
