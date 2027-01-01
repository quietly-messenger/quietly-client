package org.quietly.client.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.quietly.client.Quietly
import org.quietly.client.api.AccountRequest
import org.quietly.client.api.AddressRule
import org.quietly.client.api.ApiException
import org.quietly.client.api.BundleResponse
import org.quietly.client.api.DeliveryTokens
import org.quietly.client.api.DeviceCredentials
import org.quietly.client.api.DeviceRegistrationJson
import org.quietly.client.api.Envelope
import org.quietly.client.api.HttpsOnly
import org.quietly.client.api.MessageIds
import org.quietly.client.api.Pow
import org.quietly.client.api.PreKeyJson
import org.quietly.client.api.QuietlyApi
import org.quietly.client.api.Recipient
import org.quietly.client.api.ServerUrl
import org.quietly.client.api.SignedPreKeyJson
import org.quietly.client.api.Usernames
import org.quietly.client.api.WsFrame
import org.quietly.client.crypto.CryptoException
import org.quietly.client.crypto.Encoding
import org.quietly.client.crypto.Encoding.b64url
import org.quietly.client.crypto.Encoding.fromB64url
import org.quietly.client.crypto.IdentityKeys
import org.quietly.client.crypto.KeyPair
import org.quietly.client.crypto.MessageType
import org.quietly.client.crypto.PadKind
import org.quietly.client.crypto.PeerBundle
import org.quietly.client.crypto.QuietlyCrypto
import org.quietly.client.crypto.SessionHandle
import org.quietly.client.crypto.constantTimeEquals
import org.quietly.client.store.ContactState
import org.quietly.client.store.EncryptedProfileStore
import org.quietly.client.store.IdentityState
import org.quietly.client.store.OneTimePreKeyState
import org.quietly.client.store.ParkedEnvelope
import org.quietly.client.store.PeerDeviceState
import org.quietly.client.store.ProfileState
import org.quietly.client.store.SeenInitial
import org.quietly.client.store.SignedPreKeyState
import org.quietly.client.store.StoredMessage
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/**
 * A signed-in Quietly device: registration, contacts, sending, receiving and key
 * maintenance, on top of quietly-crypto (which owns every protocol algorithm) and
 * [QuietlyApi] (which owns the wire format).
 *
 * Trust rules this class enforces:
 * - A contact's identity keys are pinned per device on first contact (TOFU, §2.0.1).
 *   Pins are never forgotten: a device the server stops listing becomes a tombstone.
 *   If the server later offers different keys, or a device the user has not seen
 *   before, nothing is sent to that device until the user approves it.
 * - The sender named inside a sealed envelope is untrusted until the inner ratchet
 *   message authenticates (§10.4). An initial message is only accepted when its
 *   identity keys equal the keys pinned for (or, for a stranger, registered by) the
 *   claimed sender, and the library re-checks that (audit H1).
 * - Envelopes are deduplicated by id, and accepted initial messages by hash for a
 *   week, so neither a lost ack nor a replaying server can fork a session (§8.3, L1).
 * - Each peer device keeps its current session plus a few earlier ones, and incoming
 *   messages are tried against all of them, so two sides that start sessions at the
 *   same moment still converge (the same idea as Signal's session records).
 *
 * All state changes happen under one mutex and are persisted before the
 * corresponding message is acknowledged to the server.
 */
@OptIn(ExperimentalTime::class)
class QuietlyClient private constructor(
    private val crypto: QuietlyCrypto,
    private val api: QuietlyApi,
    private val store: EncryptedProfileStore,
    initialState: ProfileState,
    private val nowMs: () -> Long,
) : AutoCloseable {

    private data class Peer(val userId: String, val deviceId: Int)
    private class CachedBundle(val bundle: BundleResponse, val fetchedAtMs: Long)
    private class DirectoryEntry(val keys: Pair<ByteArray, ByteArray>?, val atMs: Long)

    /** The sender of an envelope could not be checked right now; keep it and try later. */
    private class DeferEnvelope : Exception("sender check deferred")

    private var state: ProfileState = initialState
    private val mutex = Mutex()

    /** Per peer device: current session first, then earlier ones still worth trying. */
    private val sessions = HashMap<Peer, MutableList<SessionHandle>>()
    private val sessionUsedAt = HashMap<Peer, Long>()
    private val pendingBundles = HashMap<Peer, CachedBundle>()
    private val deliveryTokens = HashMap<Peer, ByteArray>()
    private val lastResetSent = HashMap<Peer, Long>()
    private val directory = HashMap<Peer, DirectoryEntry>()
    private val lookupTimes = ArrayDeque<Long>()
    private var lastSpkRotationMs = 0L
    private val _events = MutableSharedFlow<ClientEvent>(extraBufferCapacity = 65_536)

    val events: SharedFlow<ClientEvent> = _events.asSharedFlow()
    val username: String get() = state.username
    val userId: String get() = state.userId
    val deviceId: Int get() = state.deviceId
    val server: String get() = state.server

    private val identity: IdentityKeys
        get() = IdentityKeys(
            dhPub = fromB64url(state.identity.dhPub),
            dhPriv = fromB64url(state.identity.dhPriv),
            sigPub = fromB64url(state.identity.sigPub),
            sigPriv = fromB64url(state.identity.sigPriv),
        )

    private val creds: DeviceCredentials
        get() = DeviceCredentials(state.userId, state.deviceId, fromB64url(state.identity.sigPriv))

    internal fun deviceCredentials(): DeviceCredentials = creds

    companion object {
        const val OTP_BATCH_SIZE = 100
        const val OTP_REPLENISH_THRESHOLD = 20
        const val OTP_MAX_STORED = 200
        const val SPK_ROTATION_MS = 3L * 24 * 3600 * 1000
        const val SPK_GRACE_MS = 3L * 24 * 3600 * 1000
        private const val SPK_MIN_INTERVAL_MS = 3600L * 1000

        /** The server hands out the same OTPK for 24 h (§7.2.1), so a used key is kept 48 h (audit M7). */
        const val OTPK_KEEP_AFTER_USE_MS = 48L * 3600 * 1000

        /** One-time prekeys nobody used are dropped after this long, so they cannot pile up forever. */
        const val OTPK_UNUSED_TTL_MS = 30L * 24 * 3600 * 1000

        /** Refuse proof-of-work difficulties a hostile server could use to pin the CPU forever (audit L7). */
        const val MAX_POW_DIFFICULTY = 28
        const val MAX_DEVICES_PER_CONTACT = 16
        const val MAX_UNKNOWN_CONTACTS = 50
        const val MAX_HISTORY = 5_000

        /** Total message text kept, in characters; the profile is one encrypted document (audit M1). */
        private const val MAX_HISTORY_CHARS = 4_000_000

        /** Messages kept from a sender you have not named, so strangers cannot fill the profile. */
        private const val MAX_UNKNOWN_SENDER_MESSAGES = 50
        const val DEDUP_WINDOW = 5_000

        /** How long an accepted initial message's hash is remembered: longer than any prekey lives. */
        const val SEEN_INITIAL_TTL_MS = 7L * 24 * 3600 * 1000
        private const val SEEN_INITIAL_MAX = 50_000

        /** Earlier sessions kept per peer device, besides the current one. */
        private const val OLD_SESSIONS_PER_PEER = 3

        /** Stay well under the crypto library's 1024-session registry, which evicts silently. */
        private const val MAX_LIVE_SESSIONS = 800

        /** At most one automatic session reset per peer device in this interval. */
        const val RESET_INTERVAL_MS = 10L * 60 * 1000

        /** A cached bundle is only used for a first message this soon after it was fetched. */
        private const val BUNDLE_CACHE_MS = 10L * 60 * 1000
        private const val DIRECTORY_CACHE_MS = 10L * 60 * 1000

        /** Directory lookups on behalf of unsolicited messages, per hour (audit H2). */
        private const val LOOKUPS_PER_HOUR = 20
        private const val MAX_PARKED = 100
        private const val PARKED_MAX_ATTEMPTS = 20
        private const val PARKED_TTL_MS = 7L * 24 * 3600 * 1000
        private const val MAX_SEALED = 64 * 1024

        private fun systemNow(): Long = Clock.System.now().toEpochMilliseconds()

        /**
         * Creates an account and device 1 (§12.2) and the encrypted profile holding its keys.
         * The keys are written to disk before the account exists. If the server definitely
         * refused the account, that provisional profile is deleted again; if the outcome is
         * unknown (a lost response), it is kept so [resumeRegistration] can finish it.
         */
        suspend fun register(
            crypto: QuietlyCrypto,
            api: QuietlyApi,
            store: EncryptedProfileStore,
            username: String,
            passphrase: CharArray,
            nowMs: () -> Long = ::systemNow,
        ): QuietlyClient {
            val name = Usernames.normalize(username)
            if (!Usernames.isValid(name)) throw ClientException("usernames are 3-32 characters of a-z, 0-9 and _")
            if (store.exists()) throw ClientException("a profile already exists here")

            val dh = crypto.generateDhKeyPair()
            val sig = crypto.generateSigningKeyPair()
            val spk = crypto.generateDhKeyPair()
            val spkSig = crypto.signSignedPreKey(sig.privateKey, 1u, spk.publicKey)
            val otpks = (1..OTP_BATCH_SIZE).map { id -> id.toLong() to crypto.generateDhKeyPair() }
            val token = DeliveryTokens.generate(crypto)
            val now = nowMs()

            val provisional = ProfileState(
                server = api.server.origin,
                username = name,
                userId = "",
                deviceId = 0,
                identity = IdentityState(b64url(dh.publicKey), b64url(dh.privateKey), b64url(sig.publicKey), b64url(sig.privateKey)),
                deliveryToken = b64url(token),
                signedPreKeys = listOf(SignedPreKeyState(1, b64url(spk.publicKey), b64url(spk.privateKey), b64url(spkSig), now)),
                oneTimePreKeys = otpks.map { (id, kp) -> OneTimePreKeyState(id, b64url(kp.publicKey), b64url(kp.privateKey), uploadedAtMs = now) },
                nextPreKeyId = OTP_BATCH_SIZE.toLong() + 1,
                nextSignedPreKeyId = 2,
            )
            store.create(passphrase, provisional)

            var maybeCreated = false
            try {
                val params = api.powParams()
                if (params.algorithm != "sha256-leading-zero-bits") throw ClientException("unsupported proof of work: ${params.algorithm}")
                if (params.difficulty !in 0..MAX_POW_DIFFICULTY) {
                    throw ClientException("the server asks for a proof of work of ${params.difficulty} bits; this client stops at $MAX_POW_DIFFICULTY")
                }
                val device = DeviceRegistrationJson(
                    identityKeyDh = b64url(dh.publicKey),
                    identityKeySig = b64url(sig.publicKey),
                    identityBinding = b64url(crypto.signIdentityBinding(sig.privateKey, dh.publicKey)),
                    signedPreKey = SignedPreKeyJson(1u, b64url(spk.publicKey), b64url(spkSig)),
                    oneTimePreKeys = otpks.map { (id, kp) -> PreKeyJson(id.toUInt(), b64url(kp.publicKey)) },
                    deliveryToken = b64url(token),
                )
                var attempt = 0
                while (true) {
                    val ts = nowMs()
                    val nonce = withContext(Dispatchers.Default) { crypto.solvePow(name, ts, params.difficulty) }
                    try {
                        maybeCreated = true
                        val response = api.createAccount(AccountRequest(username = name, pow = Pow(ts, nonce), device = device))
                        if (response.username != name) throw ClientException("server registered a different username")
                        val registered = provisional.copy(userId = response.userId, deviceId = response.deviceId)
                        store.save(registered)
                        return QuietlyClient(crypto, api, store, registered, nowMs)
                    } catch (e: ApiException) {
                        // An error response means the account was not created.
                        if (e.status in 400..499) maybeCreated = false
                        if (e.code == "pow_stale" && attempt++ == 0) continue
                        throw e
                    }
                }
            } catch (e: CancellationException) {
                store.lock()
                throw e
            } catch (e: Exception) {
                if (maybeCreated) {
                    store.lock()
                } else {
                    store.deleteProfile()
                }
                throw e
            }
        }

        /**
         * Finishes a registration whose response was lost: looks the username up and, if one of
         * the server's devices for it carries exactly this profile's keys, adopts that account.
         */
        suspend fun resumeRegistration(
            crypto: QuietlyCrypto,
            api: QuietlyApi,
            store: EncryptedProfileStore,
            state: ProfileState,
            nowMs: () -> Long = ::systemNow,
        ): QuietlyClient {
            val user = try {
                api.lookupUser(state.username)
            } catch (e: ApiException) {
                if (e.code == "user_not_found") throw ClientException("this profile's registration never completed; delete it and register again")
                throw e
            }
            for (deviceId in user.devices) {
                val b = api.preKeyBundle(user.userId, deviceId)
                if (b.identityKeyDh == state.identity.dhPub && b.identityKeySig == state.identity.sigPub) {
                    val done = state.copy(userId = user.userId, deviceId = deviceId)
                    store.save(done)
                    return QuietlyClient(crypto, api, store, done, nowMs)
                }
            }
            throw ClientException("${state.username} belongs to another device; delete this profile and register again")
        }

        /** Opens an existing profile. The [api] must point at the profile's server. */
        fun open(
            crypto: QuietlyCrypto,
            api: QuietlyApi,
            store: EncryptedProfileStore,
            state: ProfileState,
            nowMs: () -> Long = ::systemNow,
        ): QuietlyClient {
            if (!isRegistered(state)) throw ClientException("this profile's registration never completed")
            if (api.server.origin != state.server) throw ClientException("profile belongs to ${state.server}")
            val now = nowMs()
            // Profiles written before uploadedAtMs existed: start the clock now.
            val migrated = state.copy(oneTimePreKeys = state.oneTimePreKeys.map { if (it.uploadedAtMs == null) it.copy(uploadedAtMs = now) else it })
            return QuietlyClient(crypto, api, store, migrated, nowMs)
        }

        fun isRegistered(state: ProfileState) = Encoding.isCanonicalUuid(state.userId) && state.deviceId in 1..65535

        /** Reads the server origin stored in a profile, to build the matching [QuietlyApi]. */
        fun serverOf(state: ProfileState, rule: AddressRule = HttpsOnly): ServerUrl = ServerUrl.parse(state.server, rule)
    }

    // ------------------------------------------------------------------ contacts

    fun contacts(): List<ContactState> = state.contacts

    fun conversation(userId: String): List<StoredMessage> = state.messages.filter { it.peerUserId == userId }

    fun allMessages(): List<StoredMessage> = state.messages

    fun displayName(userId: String): String =
        state.contacts.firstOrNull { it.userId == userId }?.username?.takeIf { it.isNotEmpty() } ?: "unknown ${userId.take(8)}"

    /**
     * Looks up [username], fetches and verifies a bundle for each of its devices and pins
     * their identity keys. Bundles are kept in memory briefly for the first message, so
     * adding a contact and writing to them straight away costs one one-time prekey.
     */
    suspend fun addContact(username: String): ContactState = mutex.withLock {
        val name = Usernames.normalize(username)
        if (!Usernames.isValid(name)) throw ClientException("invalid username")
        if (name == state.username) throw ClientException("that is you")
        val user = api.lookupUser(name)
        if (user.username != name) throw ClientException("server answered for a different username")
        if (user.userId == state.userId) throw ClientException("that is you")
        val existing = state.contacts.firstOrNull { it.username == name }
        if (existing != null && existing.userId != user.userId) {
            throw ClientException("$name now belongs to a different account than the one you added; not changing it")
        }
        val known = state.contacts.firstOrNull { it.userId == user.userId }
        val contact = refreshDevicesLocked(known ?: ContactState(name, user.userId, addedAtMs = nowMs()), user.devices, firstContact = known == null)
            .copy(username = name)
        commit { upsertContact(contact) }
        contact
    }

    /** Names an unknown sender after checking with the server that [username] really is that account. */
    suspend fun nameUnknownContact(userId: String, username: String): ContactState = mutex.withLock {
        val name = Usernames.normalize(username)
        if (!Usernames.isValid(name)) throw ClientException("invalid username")
        val c = state.contacts.firstOrNull { it.userId == userId } ?: throw ClientException("no such contact")
        if (c.username.isNotEmpty()) throw ClientException("contact already has a name")
        if (state.contacts.any { it.username == name }) throw ClientException("$name is already a contact")
        val user = api.lookupUser(name)
        if (user.userId != userId) throw ClientException("$name is a different account")
        val named = c.copy(username = name)
        commit { upsertContact(named) }
        named
    }

    /**
     * Accepts what a contact's device now presents, after the user checked it out of band:
     * either new identity keys for a known device, or a device that appeared later.
     */
    suspend fun approveKeyChange(username: String, deviceId: Int) = mutex.withLock {
        val c = contactByName(username)
        val d = c.devices.firstOrNull { it.deviceId == deviceId && !it.revoked } ?: throw ClientException("no such device")
        val peer = Peer(c.userId, deviceId)
        val newDh = d.pendingIkDh
        val newSig = d.pendingIkSig
        val updated = when {
            newDh != null && newSig != null -> {
                dropSessions(peer)
                pendingBundles.remove(peer)
                d.copy(ikDh = newDh, ikSig = newSig, pendingIkDh = null, pendingIkSig = null, pinnedAtMs = nowMs(), verified = false, approved = true)
            }
            !d.approved -> d.copy(approved = true)
            else -> throw ClientException("nothing to approve for that device")
        }
        commit { upsertContact(c.copy(devices = c.devices.map { if (it.deviceId == deviceId) updated else it })) }
    }

    suspend fun markVerified(username: String, deviceId: Int) = mutex.withLock {
        val c = contactByName(username)
        if (c.devices.none { it.deviceId == deviceId && it.sendable }) throw ClientException("no such device, or it still needs approval")
        commit { upsertContact(c.copy(devices = c.devices.map { if (it.deviceId == deviceId) it.copy(verified = true) else it })) }
    }

    /** §9.5 safety number for one of the contact's devices, to compare out of band. */
    fun safetyNumber(username: String, deviceId: Int): String {
        val c = contactByName(username)
        val d = c.devices.firstOrNull { it.deviceId == deviceId } ?: throw ClientException("no such device")
        val me = identity
        val raw = crypto.safetyNumber(
            Encoding.uuidToBytes(state.userId), me.dhPub, me.sigPub,
            Encoding.uuidToBytes(c.userId), fromB64url(d.ikDh), fromB64url(d.ikSig),
        )
        return raw.chunked(5).joinToString(" ")
    }

    // ------------------------------------------------------------------ sending

    /** Encrypts [text] for every approved device of [username] and submits it (§11.1 fan-out). */
    suspend fun sendText(username: String, text: String): StoredMessage = mutex.withLock {
        val body = text.trim()
        if (body.isEmpty()) throw ClientException("empty message")
        if (body.length > AppContent.MAX_TEXT_CHARS) throw ClientException("message is longer than ${AppContent.MAX_TEXT_CHARS} characters")
        val contact = contactByName(username)
        val sendable = contact.devices.filter { it.sendable }
        if (sendable.isEmpty()) {
            throw ClientException(
                when {
                    contact.devices.none { !it.revoked } -> "$username has no active devices"
                    else -> "$username's devices need your approval first (new device or changed keys)"
                },
            )
        }
        val now = nowMs()
        val localId = Encoding.bytesToUuid(uuidV4Bytes())
        val content = AppContent.encode(AppContent(AppContent.TYPE_TEXT, localId, body, now))
        var delivered = 0
        var failed = 0
        var lastError: Exception? = null
        for (d in sendable) {
            try {
                sendToDevice(contact, d, content)
                delivered++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed++
                lastError = e
            }
        }
        if (delivered == 0) throw ClientException("not delivered: ${lastError?.message ?: "unknown error"}")
        val stored = StoredMessage(localId, contact.userId, 0, outgoing = true, body = body, sentAtMs = now, receivedAtMs = now)
        commit { addMessage(stored) }
        _events.tryEmit(ClientEvent.MessageSent(stored, delivered, failed))
        stored
    }

    private suspend fun sendToDevice(contact: ContactState, device: PeerDeviceState, content: ByteArray) {
        val peer = Peer(contact.userId, device.deviceId)
        val pinnedDh = fromB64url(device.ikDh)
        var msgType = MessageType.NORMAL
        var inner: ByteArray? = null
        var newSession: SessionHandle? = null
        val current = sessions[peer]?.firstOrNull()
        if (current != null) {
            try {
                inner = crypto.sessionEncrypt(current, crypto.padPayload(content, PadKind.NORMAL))
                touch(peer)
            } catch (e: CryptoException) {
                // The library no longer knows this handle (evicted from its registry): start over.
                dropSessions(peer)
            }
        }
        if (inner == null) {
            val cached = pendingBundles.remove(peer)?.takeIf { nowMs() - it.fetchedAtMs < BUNDLE_CACHE_MS }
            val bundle = cached?.bundle ?: api.preKeyBundle(peer.userId, peer.deviceId)
            val verified = verifyBundle(bundle)
            if (!constantTimeEquals(verified.ikDh, pinnedDh) || !constantTimeEquals(verified.ikSig, fromB64url(device.ikSig))) {
                flagKeyChange(contact, device.deviceId, verified.ikDh, verified.ikSig)
                throw ClientException("${contact.username} device ${device.deviceId} presents new identity keys")
            }
            deliveryTokens[peer] = fromB64url(bundle.deliveryToken)
            val (h, initial) = crypto.sessionInitiate(identity, verified, crypto.padPayload(content, PadKind.INITIAL))
            newSession = h
            inner = initial
            msgType = MessageType.INITIAL
        }
        val sealed = crypto.sealSender(
            senderIkDhPriv = fromB64url(state.identity.dhPriv),
            recipientUserId = Encoding.uuidToBytes(peer.userId),
            recipientDeviceId = peer.deviceId,
            recipientIkDh = pinnedDh,
            senderUserId = Encoding.uuidToBytes(state.userId),
            senderDeviceId = state.deviceId,
            msgType = msgType,
            inner = inner,
        )
        try {
            submitWithTokenRetry(peer, sealed)
        } catch (e: Exception) {
            // An initial message the peer never received must not leave a session behind,
            // or every later message would be a normal message the peer cannot decrypt.
            newSession?.let { crypto.sessionFree(it) }
            throw e
        }
        if (newSession != null) addSession(peer, newSession)
    }

    private suspend fun submitWithTokenRetry(peer: Peer, sealed: ByteArray) {
        val recipient = Recipient(peer.userId, peer.deviceId)
        val token = deliveryTokens[peer] ?: fromB64url(api.deliveryToken(peer.userId, peer.deviceId).deliveryToken).also {
            deliveryTokens[peer] = it
        }
        try {
            api.submitMessage(recipient, sealed, token)
        } catch (e: ApiException) {
            if (e.code != "delivery_rejected") throw e
            // §12.13: refetch only the token, retry once.
            val fresh = fromB64url(api.deliveryToken(peer.userId, peer.deviceId).deliveryToken)
            deliveryTokens[peer] = fresh
            api.submitMessage(recipient, sealed, fresh)
        }
    }

    // ------------------------------------------------------------------ receiving

    /** Fetches and processes the queued backlog (§12.14). Returns the number of envelopes handled. */
    suspend fun syncBacklog(): Int {
        var handled = 0
        while (true) {
            val batch = api.fetchMessages(creds)
            var progress = 0
            for (env in batch.messages) {
                if (processEnvelope(env)) progress++
                handled++
            }
            // Stop when the queue is drained, or when nothing in the batch could be acked
            // (a malformed id from the server would otherwise make this spin forever).
            if (batch.messages.isEmpty() || batch.remaining <= 0 || progress == 0) break
            if (handled > 100_000) break
        }
        retryParked()
        return handled
    }

    /**
     * Keeps the device online: drains the backlog, holds the WebSocket open and
     * reconnects with backoff. Runs until cancelled.
     */
    suspend fun runSync() {
        var backoff = 1_000L
        while (true) {
            try {
                maintain()
                syncBacklog()
                _events.tryEmit(ClientEvent.Connection(online = true))
                backoff = 1_000L
                api.runWebSocket(creds) { frame -> handleFrame(frame) }
                _events.tryEmit(ClientEvent.Connection(online = false, error = "connection closed"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                _events.tryEmit(ClientEvent.Connection(online = false, error = "${e.code}: ${e.message}"))
                if (e.code == "device_revoked" || e.code == "device_unknown") throw ClientException("this device is no longer registered")
                e.retryAfterSeconds?.let { backoff = maxOf(backoff, minOf(it, 3600) * 1000) }
            } catch (e: Exception) {
                _events.tryEmit(ClientEvent.Connection(online = false, error = e.message ?: e::class.simpleName))
            }
            delay(backoff)
            backoff = minOf(backoff * 2, 60_000L)
        }
    }

    private suspend fun handleFrame(frame: WsFrame) {
        when (frame.type) {
            "message" -> frame.envelope?.let { processEnvelope(it) }
            "prekeys_low" -> replenishPreKeys(frame.oneTimePreKeysRemaining)
            "spk_rotate" -> rotateSignedPreKey()
            else -> {} // pong, error: nothing to do
        }
    }

    /**
     * Handles one envelope from the queue or the socket, then acknowledges it. Returns false
     * if it could not be acknowledged (an id that is not a ULID).
     */
    suspend fun processEnvelope(env: Envelope): Boolean {
        if (!MessageIds.isValid(env.id)) return false
        mutex.withLock {
            if (env.id !in state.processedEnvelopes) {
                val before = state
                try {
                    try {
                        handleEnvelopeLocked(env.id, env.sealed, env)
                    } catch (e: DeferEnvelope) {
                        park(env.id, env.sealed)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        _events.tryEmit(ClientEvent.UndecryptableMessage)
                    }
                    state = state.copy(processedEnvelopes = (state.processedEnvelopes + env.id).takeLast(DEDUP_WINDOW))
                    persist()
                } catch (e: CancellationException) {
                    state = before
                    throw e
                } catch (e: Exception) {
                    // Could not save: keep the envelope on the server and the state as it was.
                    state = before
                    throw e
                }
            }
        }
        // Acked only after the result is on disk: a crash before this point means redelivery, which the dedup absorbs.
        api.ack(creds, env.id)
        return true
    }

    private fun park(id: String, sealed: String, attempts: Int = 0, parkedAt: Long = nowMs()) {
        val entry = ParkedEnvelope(id, sealed, parkedAt, attempts)
        state = state.copy(parkedEnvelopes = (state.parkedEnvelopes.filter { it.id != id } + entry).takeLast(MAX_PARKED))
    }

    /** Retries envelopes whose sender could not be checked earlier. */
    suspend fun retryParked() = mutex.withLock {
        if (state.parkedEnvelopes.isEmpty()) return@withLock
        val now = nowMs()
        val batch = state.parkedEnvelopes.take(10)
        for (p in batch) {
            state = state.copy(parkedEnvelopes = state.parkedEnvelopes.filter { it.id != p.id })
            if (now - p.parkedAtMs > PARKED_TTL_MS || p.attempts >= PARKED_MAX_ATTEMPTS) {
                _events.tryEmit(ClientEvent.UndecryptableMessage)
                continue
            }
            try {
                handleEnvelopeLocked(p.id, p.sealed, null)
            } catch (e: DeferEnvelope) {
                park(p.id, p.sealed, p.attempts + 1, p.parkedAtMs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.tryEmit(ClientEvent.UndecryptableMessage)
            }
        }
        persist()
    }

    private suspend fun handleEnvelopeLocked(id: String, sealed: String, env: Envelope?) {
        if (env != null) {
            if (env.v != Quietly.PROTOCOL_VERSION) return
            if (env.recipient.userId != state.userId || env.recipient.deviceId != state.deviceId) return
        }
        val blob = try { fromB64url(sealed) } catch (e: IllegalArgumentException) { null }
        if (blob == null || blob.isEmpty() || blob.size > MAX_SEALED) {
            _events.tryEmit(ClientEvent.UndecryptableMessage)
            return
        }
        val opened = crypto.openSender(
            fromB64url(state.identity.dhPriv), Encoding.uuidToBytes(state.userId), state.deviceId, blob,
        )
        if (opened == null || opened.sessionType != 0 || opened.senderDeviceId !in 1..65535) {
            _events.tryEmit(ClientEvent.UndecryptableMessage)
            return
        }
        val senderId = Encoding.bytesToUuid(opened.senderUserId)
        if (senderId == state.userId) return // no multi-device sync yet; never trust "from myself"
        val peer = Peer(senderId, opened.senderDeviceId)
        when (opened.msgType) {
            MessageType.INITIAL.code -> handleInitial(peer, opened.inner, id)
            MessageType.NORMAL.code -> handleNormal(peer, opened.inner, id)
            else -> _events.tryEmit(ClientEvent.UndecryptableMessage)
        }
    }

    /**
     * The identity keys the server has registered for [peer], cached briefly. Throws
     * [DeferEnvelope] when the directory cannot answer right now (network trouble, rate
     * limit, or this client's own hourly lookup budget for unsolicited messages), so the
     * envelope is kept and retried instead of blocking the queue or being lost (audit H2, H4).
     * Returns null when the server definitely has no such device or a bundle that does not verify.
     */
    private suspend fun registeredKeys(peer: Peer): Pair<ByteArray, ByteArray>? {
        val now = nowMs()
        directory[peer]?.let { if (now - it.atMs < DIRECTORY_CACHE_MS) return it.keys }
        while (lookupTimes.isNotEmpty() && now - lookupTimes.first() > 3600_000) lookupTimes.removeFirst()
        if (lookupTimes.size >= LOOKUPS_PER_HOUR) throw DeferEnvelope()
        lookupTimes.addLast(now)
        val keys = try {
            val v = verifyBundle(api.preKeyBundle(peer.userId, peer.deviceId))
            v.ikDh to v.ikSig
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            if (e.code in setOf("user_not_found", "device_unknown", "device_revoked", "invalid_payload")) null else throw DeferEnvelope()
        } catch (e: ClientException) {
            null // the bundle's signatures did not verify
        } catch (e: Exception) {
            throw DeferEnvelope() // connection trouble
        }
        directory[peer] = DirectoryEntry(keys, now)
        return keys
    }

    private suspend fun handleInitial(peer: Peer, inner: ByteArray, envelopeId: String) {
        val now = nowMs()
        val hash = crypto.sha256Hex(inner)
        if (state.seenInitialMessages.any { it.hash == hash }) return // a replayed initial message (audit L1)
        val claimed = crypto.initialMessageIdentity(inner) ?: run {
            _events.tryEmit(ClientEvent.UndecryptableMessage)
            return
        }
        var contact = state.contacts.firstOrNull { it.userId == peer.userId }
        val pinned = contact?.devices?.firstOrNull { it.deviceId == peer.deviceId }
        if (pinned?.revoked == true) return // the server said this device is gone; it does not come back silently

        val expectedDh: ByteArray
        val expectedSig: ByteArray
        if (pinned != null) {
            expectedDh = fromB64url(pinned.ikDh)
            expectedSig = fromB64url(pinned.ikSig)
            if (!constantTimeEquals(claimed.ikDh, expectedDh) || !constantTimeEquals(claimed.ikSig, expectedSig)) {
                // Either the contact reinstalled, or someone is impersonating them. Only the keys the
                // server has registered for that device can become a pending change; anything else is dropped.
                val registered = registeredKeys(peer)
                if (registered != null && constantTimeEquals(registered.first, claimed.ikDh) && constantTimeEquals(registered.second, claimed.ikSig)) {
                    flagKeyChange(contact!!, peer.deviceId, registered.first, registered.second)
                } else {
                    _events.tryEmit(ClientEvent.UndecryptableMessage)
                }
                return
            }
        } else {
            // A device we have never seen. Refuse floods before spending a directory lookup.
            if (contact == null && state.contacts.count { it.username.isEmpty() } >= MAX_UNKNOWN_CONTACTS) {
                _events.tryEmit(ClientEvent.UndecryptableMessage)
                return
            }
            if (contact != null && contact.devices.size >= MAX_DEVICES_PER_CONTACT) {
                _events.tryEmit(ClientEvent.UndecryptableMessage)
                return
            }
            // It must be the device the server registered under that user id, with exactly these
            // keys (§10.4, audit H1). Costs at most one of its one-time prekeys per window (§7.2.1).
            val registered = registeredKeys(peer)
            if (registered == null || !constantTimeEquals(registered.first, claimed.ikDh) || !constantTimeEquals(registered.second, claimed.ikSig)) {
                _events.tryEmit(ClientEvent.UndecryptableMessage)
                return
            }
            expectedDh = registered.first
            expectedSig = registered.second
        }

        val spk = state.signedPreKeys.firstOrNull { it.id == claimed.spkId.toLong() && usableSignedPreKey(it) } ?: run {
            _events.tryEmit(ClientEvent.UndecryptableMessage)
            return
        }
        val otpk = if (claimed.otpkId == 0u) null else state.oneTimePreKeys.firstOrNull { it.id == claimed.otpkId.toLong() }
        val result = crypto.sessionRespond(
            own = identity,
            signedPreKey = KeyPair(fromB64url(spk.publicKey), fromB64url(spk.privateKey)),
            oneTimePreKey = otpk?.let { KeyPair(fromB64url(it.publicKey), fromB64url(it.privateKey)) },
            expectedIkDh = expectedDh,
            expectedIkSig = expectedSig,
            initial = inner,
        ) ?: run {
            _events.tryEmit(ClientEvent.UndecryptableMessage)
            return
        }
        val (handle, padded) = result

        // The message authenticated: from here on the sender is real. The new session becomes
        // current; earlier ones stay available, so messages the peer sent on an older session
        // (or on its own session when both sides started at once) still decrypt (audit C2).
        addSession(peer, handle)
        pendingBundles.remove(peer)
        state = state.copy(
            seenInitialMessages = (state.seenInitialMessages.filter { now - it.atMs < SEEN_INITIAL_TTL_MS } + SeenInitial(hash, now))
                .takeLast(SEEN_INITIAL_MAX),
            oneTimePreKeys = state.oneTimePreKeys.map {
                if (otpk != null && it.id == otpk.id && it.firstUsedAtMs == null) it.copy(firstUsedAtMs = now) else it
            },
        )
        var fromUnapproved = pinned != null && !pinned.approved
        if (pinned == null) {
            if (contact == null) {
                val device = PeerDeviceState(peer.deviceId, b64url(expectedDh), b64url(expectedSig), now)
                contact = ContactState(username = "", userId = peer.userId, devices = listOf(device), addedAtMs = now)
                _events.tryEmit(ClientEvent.UnknownSender(peer.userId, peer.deviceId))
            } else {
                // A new device for someone you already know is a new identity: hold it for approval (audit C3).
                val device = PeerDeviceState(peer.deviceId, b64url(expectedDh), b64url(expectedSig), now, approved = false)
                contact = contact.copy(devices = contact.devices + device)
                fromUnapproved = true
                _events.tryEmit(ClientEvent.NewDevice(contact.username, contact.userId, peer.deviceId))
            }
            upsertContact(contact)
        }
        deliverContent(peer, padded, envelopeId, fromUnapproved)
    }

    private suspend fun handleNormal(peer: Peer, inner: ByteArray, envelopeId: String) {
        val list = sessions[peer]
        var padded: ByteArray? = null
        if (list != null) {
            for ((i, h) in list.withIndex()) {
                padded = crypto.sessionDecrypt(h, inner) ?: continue
                if (i > 0) {
                    // The peer is using an earlier session: make it current again.
                    list.removeAt(i)
                    list.add(0, h)
                }
                touch(peer)
                break
            }
        }
        if (padded == null) {
            // No session could decrypt it: a lost session (restart, eviction) or a crossed start.
            // The sender is unauthenticated here (§10.4), so the notice names nobody.
            _events.tryEmit(ClientEvent.UndecryptableMessage)
            requestSessionReset(peer)
            return
        }
        val pinned = state.contacts.firstOrNull { it.userId == peer.userId }?.devices?.firstOrNull { it.deviceId == peer.deviceId }
        deliverContent(peer, padded, envelopeId, pinned != null && !pinned.approved)
    }

    /**
     * The crypto library keeps sessions in memory only, so after this device restarts, a peer's
     * normal messages cannot be decrypted. To recover, start a fresh session to that peer with a
     * content-free `session_reset` message; the peer adds that session on the authenticated
     * initial message and tells its user that recent messages may need resending.
     *
     * The claimed sender of the failed message is unauthenticated, so this only ever goes to a
     * device whose keys are already pinned (a contact, named or not) and approved, and at most
     * once per [RESET_INTERVAL_MS] per device: a forger can cost that device one one-time prekey
     * and one message per interval, nothing more.
     */
    private suspend fun requestSessionReset(peer: Peer) {
        val contact = state.contacts.firstOrNull { it.userId == peer.userId } ?: return
        val device = contact.devices.firstOrNull { it.deviceId == peer.deviceId && it.sendable } ?: return
        val now = nowMs()
        val last = lastResetSent[peer]
        if (last != null && now - last < RESET_INTERVAL_MS) return
        lastResetSent[peer] = now
        val content = AppContent.encode(AppContent(AppContent.TYPE_SESSION_RESET, Encoding.bytesToUuid(uuidV4Bytes()), null, now))
        // Start a fresh session even if one exists: the peer evidently cannot use the current one.
        // Older sessions stay in the list, so messages still in flight on them decrypt.
        val saved = sessions.remove(peer)
        try {
            sendToDevice(contact, device, content)
            saved?.let { old -> sessions[peer]?.addAll(old) }
        } catch (e: CancellationException) {
            saved?.let { sessions[peer] = it }
            throw e
        } catch (e: Exception) {
            saved?.let { sessions[peer] = it }
            // Best effort: the next message the user sends to this contact starts a session anyway.
        }
        sessions[peer]?.let { list -> while (list.size > OLD_SESSIONS_PER_PEER + 1) crypto.sessionFree(list.removeAt(list.size - 1)) }
    }

    private fun deliverContent(peer: Peer, padded: ByteArray, envelopeId: String, fromUnapproved: Boolean) {
        val content = crypto.unpadPayload(padded)?.let { AppContent.decode(it) } ?: return
        if (content.type == AppContent.TYPE_SESSION_RESET) {
            val name = state.contacts.firstOrNull { it.userId == peer.userId }?.username ?: ""
            _events.tryEmit(ClientEvent.PeerCouldNotDecrypt(name, peer.userId))
            return
        }
        if (content.type != AppContent.TYPE_TEXT || content.body.isNullOrBlank()) return
        val localId = if (Encoding.isCanonicalUuid(content.id)) content.id else envelopeId
        val named = state.contacts.firstOrNull { it.userId == peer.userId }?.username?.isNotEmpty() == true
        if (!named && state.messages.count { it.peerUserId == peer.userId } >= MAX_UNKNOWN_SENDER_MESSAGES) return
        // The same message can arrive on two sessions after a reset; show it once.
        if (state.messages.takeLast(500).any { !it.outgoing && it.peerUserId == peer.userId && it.localId == localId }) return
        val msg = StoredMessage(
            localId = localId,
            peerUserId = peer.userId,
            peerDeviceId = peer.deviceId,
            outgoing = false,
            body = AppContent.sanitizeForDisplay(content.body),
            sentAtMs = content.sentAtMs,
            receivedAtMs = nowMs(),
            fromUnapprovedDevice = fromUnapproved,
        )
        addMessage(msg)
        val name = state.contacts.firstOrNull { it.userId == peer.userId }?.username?.takeIf { it.isNotEmpty() }
        _events.tryEmit(ClientEvent.MessageReceived(msg, name))
    }

    // ------------------------------------------------------------------ key maintenance

    /** Tops up one-time prekeys, rotates an old signed prekey and drops expired private keys. */
    suspend fun maintain() {
        val current = state.signedPreKeys.filter { it.retiredAtMs == null }.maxByOrNull { it.id }
        if (current == null || nowMs() - current.createdAtMs >= SPK_ROTATION_MS) {
            try {
                rotateSignedPreKey()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Retried on the next maintenance pass.
            }
        }
        val unused = state.oneTimePreKeys.count { it.firstUsedAtMs == null }
        if (unused < OTP_REPLENISH_THRESHOLD) replenishPreKeys(null)
        mutex.withLock {
            val now = nowMs()
            val before = state
            state = state.copy(
                oneTimePreKeys = state.oneTimePreKeys.filter {
                    val used = it.firstUsedAtMs
                    val uploaded = it.uploadedAtMs
                    if (used != null) now - used < OTPK_KEEP_AFTER_USE_MS else uploaded == null || now - uploaded < OTPK_UNUSED_TTL_MS
                },
                signedPreKeys = state.signedPreKeys.filter { val r = it.retiredAtMs; r == null || now - r < SPK_GRACE_MS },
                seenInitialMessages = state.seenInitialMessages.filter { now - it.atMs < SEEN_INITIAL_TTL_MS },
            )
            if (state != before) {
                try {
                    persist()
                } catch (e: Exception) {
                    state = before
                    throw e
                }
            }
        }
        retryParked()
    }

    /**
     * §12.9: uploads a fresh batch. [serverRemaining] is the server's own count (from a
     * `prekeys_low` frame); it decides the size, because the local count cannot know which
     * keys the server has already handed out.
     */
    suspend fun replenishPreKeys(serverRemaining: Int? = null) = mutex.withLock {
        val now = nowMs()
        val count = if (serverRemaining != null) {
            minOf(OTP_BATCH_SIZE, OTP_MAX_STORED - serverRemaining.coerceIn(0, OTP_MAX_STORED))
        } else {
            minOf(OTP_BATCH_SIZE, OTP_MAX_STORED - state.oneTimePreKeys.count { it.firstUsedAtMs == null })
        }
        if (count <= 0) return@withLock
        val start = state.nextPreKeyId
        if (start + count > UInt.MAX_VALUE.toLong()) throw ClientException("prekey ids exhausted")
        val fresh = (0 until count).map { i -> (start + i) to crypto.generateDhKeyPair() }
        // Persist the private halves first: a key the server hands out must never be one we lost.
        commit {
            state = state.copy(
                oneTimePreKeys = state.oneTimePreKeys +
                    fresh.map { (id, kp) -> OneTimePreKeyState(id, b64url(kp.publicKey), b64url(kp.privateKey), uploadedAtMs = now) },
                nextPreKeyId = start + count,
            )
        }
        val r = api.addPreKeys(creds, fresh.map { (id, kp) -> PreKeyJson(id.toUInt(), b64url(kp.publicKey)) })
        _events.tryEmit(ClientEvent.PreKeysReplenished(count, r.oneTimePreKeysRemaining))
    }

    /** §7.3 / §12.10: new signed prekey; the previous one stays usable for `spk_grace_days`. */
    suspend fun rotateSignedPreKey() = mutex.withLock {
        val now = nowMs()
        // A server can send spk_rotate as often as it likes; rotate at most once an hour.
        if (now - lastSpkRotationMs < SPK_MIN_INTERVAL_MS && state.signedPreKeys.any { it.retiredAtMs == null }) return@withLock
        lastSpkRotationMs = now
        val id = state.nextSignedPreKeyId
        if (id > UInt.MAX_VALUE.toLong()) throw ClientException("signed prekey ids exhausted")
        val kp = crypto.generateDhKeyPair()
        val sig = crypto.signSignedPreKey(fromB64url(state.identity.sigPriv), id.toUInt(), kp.publicKey)
        val fresh = SignedPreKeyState(id, b64url(kp.publicKey), b64url(kp.privateKey), b64url(sig), now)
        // Store the new key before uploading it, marked retired (= usable for the grace period,
        // not current). Even if the upload's outcome is unknown, a key the server might hand
        // out is never one we threw away (audit M4).
        commit {
            state = state.copy(signedPreKeys = state.signedPreKeys + fresh.copy(retiredAtMs = now), nextSignedPreKeyId = id + 1)
        }
        api.updateSignedPreKey(creds, SignedPreKeyJson(id.toUInt(), b64url(kp.publicKey), b64url(sig)))
        commit {
            state = state.copy(
                signedPreKeys = state.signedPreKeys.map {
                    when {
                        it.id == id -> it.copy(retiredAtMs = null)
                        it.retiredAtMs == null -> it.copy(retiredAtMs = now)
                        else -> it
                    }
                },
            )
        }
        _events.tryEmit(ClientEvent.SignedPreKeyRotated)
    }

    private fun usableSignedPreKey(k: SignedPreKeyState): Boolean {
        val retired = k.retiredAtMs
        return retired == null || nowMs() - retired < SPK_GRACE_MS
    }

    // ------------------------------------------------------------------ helpers

    private suspend fun refreshDevicesLocked(contact: ContactState, deviceIds: List<Int>, firstContact: Boolean): ContactState {
        val listed = deviceIds.distinct().filter { it in 1..65535 }
        if (listed.isEmpty()) throw ClientException("${contact.username} has no active devices")
        val devices = ArrayList<PeerDeviceState>()
        for (old in contact.devices) {
            val peer = Peer(contact.userId, old.deviceId)
            if (old.deviceId !in listed) {
                // Revoked (§2.2). Keep the pin as a tombstone and forget the sessions.
                devices += old.copy(revoked = true)
                dropSessions(peer)
                pendingBundles.remove(peer)
                deliveryTokens.remove(peer)
                continue
            }
            if (old.revoked) {
                devices += old // device ids are never reused (§1); a relisted one stays a tombstone
                continue
            }
            val bundle = api.preKeyBundle(contact.userId, old.deviceId)
            val verified = verifyBundle(bundle)
            if (constantTimeEquals(fromB64url(old.ikDh), verified.ikDh) && constantTimeEquals(fromB64url(old.ikSig), verified.ikSig)) {
                devices += old
                if (sessions[peer].isNullOrEmpty()) pendingBundles[peer] = CachedBundle(bundle, nowMs())
            } else {
                devices += old.copy(pendingIkDh = b64url(verified.ikDh), pendingIkSig = b64url(verified.ikSig))
                dropSessions(peer)
                _events.tryEmit(ClientEvent.IdentityChanged(contact.username, contact.userId, old.deviceId))
            }
        }
        for (id in listed) {
            if (devices.any { it.deviceId == id }) continue
            if (devices.size >= MAX_DEVICES_PER_CONTACT) break // refuse extras; never push out a pinned device
            val bundle = api.preKeyBundle(contact.userId, id)
            val verified = verifyBundle(bundle)
            // On first contact every listed device is trusted (TOFU). Later, a new device is a new
            // identity decided by the server alone, so it waits for the user's approval (audit C3).
            devices += PeerDeviceState(id, b64url(verified.ikDh), b64url(verified.ikSig), nowMs(), approved = firstContact)
            pendingBundles[Peer(contact.userId, id)] = CachedBundle(bundle, nowMs())
            if (!firstContact) _events.tryEmit(ClientEvent.NewDevice(contact.username, contact.userId, id))
        }
        return contact.copy(devices = devices)
    }

    private fun verifyBundle(b: BundleResponse): PeerBundle {
        val ikDh = fromB64url(b.identityKeyDh)
        val ikSig = fromB64url(b.identityKeySig)
        val binding = fromB64url(b.identityBinding)
        val spk = fromB64url(b.signedPreKey.publicKey)
        val spkSig = fromB64url(b.signedPreKey.signature)
        // §7.2: verify both signatures before using anything from the bundle.
        if (!crypto.verifyBundle(ikSig, ikDh, binding, b.signedPreKey.id, spk, spkSig)) {
            throw ClientException("the server returned a bundle whose signatures do not verify")
        }
        val otpkJson = b.oneTimePreKey
        val otpk = otpkJson?.let { fromB64url(it.publicKey) }
        if (otpkJson != null && (otpk?.size != 32 || otpkJson.id == 0u)) throw ClientException("malformed one-time prekey")
        val token = fromB64url(b.deliveryToken)
        if (token.size !in 16..64) throw ClientException("malformed delivery token")
        return PeerBundle(ikDh, ikSig, binding, b.signedPreKey.id, spk, spkSig, otpkJson?.id ?: 0u, otpk)
    }

    private fun flagKeyChange(contact: ContactState, deviceId: Int, ikDh: ByteArray, ikSig: ByteArray) {
        val updated = contact.copy(
            devices = contact.devices.map {
                if (it.deviceId == deviceId) it.copy(pendingIkDh = b64url(ikDh), pendingIkSig = b64url(ikSig)) else it
            },
        )
        upsertContact(updated)
        val peer = Peer(contact.userId, deviceId)
        dropSessions(peer)
        pendingBundles.remove(peer)
        persist()
        _events.tryEmit(ClientEvent.IdentityChanged(contact.username, contact.userId, deviceId))
    }

    private fun addSession(peer: Peer, handle: SessionHandle) {
        val list = sessions.getOrPut(peer) { ArrayList() }
        list.add(0, handle)
        while (list.size > OLD_SESSIONS_PER_PEER + 1) crypto.sessionFree(list.removeAt(list.size - 1))
        touch(peer)
        // The library evicts its oldest session silently past 1024; free ours first, least
        // recently used and unnamed senders before contacts (audit H3).
        while (sessions.values.sumOf { it.size } > MAX_LIVE_SESSIONS) {
            val named = state.contacts.filter { it.username.isNotEmpty() }.map { it.userId }.toSet()
            val victim = sessions.keys.filter { it != peer }
                .minWithOrNull(compareBy<Peer>({ it.userId in named }, { sessionUsedAt[it] ?: 0L })) ?: break
            dropSessions(victim)
        }
    }

    private fun touch(peer: Peer) {
        sessionUsedAt[peer] = nowMs()
    }

    private fun dropSessions(peer: Peer) {
        sessions.remove(peer)?.forEach { crypto.sessionFree(it) }
        sessionUsedAt.remove(peer)
    }

    private fun contactByName(username: String): ContactState {
        val name = Usernames.normalize(username)
        return state.contacts.firstOrNull { it.username == name && name.isNotEmpty() }
            ?: throw ClientException("$name is not in your contacts")
    }

    private fun upsertContact(c: ContactState) {
        state = state.copy(contacts = state.contacts.filter { it.userId != c.userId } + c)
    }

    private fun addMessage(m: StoredMessage) {
        val all = ArrayList(state.messages)
        all += m
        var chars = all.sumOf { it.body.length.toLong() }
        while (all.size > MAX_HISTORY || (chars > MAX_HISTORY_CHARS && all.size > 1)) {
            chars -= all.removeAt(0).body.length
        }
        state = state.copy(messages = all)
    }

    private fun persist() = store.save(state)

    /** Applies [change] and saves; if saving fails, the in-memory state is rolled back too. */
    private inline fun commit(change: () -> Unit) {
        val before = state
        try {
            change()
            persist()
        } catch (e: Throwable) {
            state = before
            throw e
        }
    }

    private fun uuidV4Bytes(): ByteArray = crypto.randomBytes(16).also {
        it[6] = ((it[6].toInt() and 0x0f) or 0x40).toByte()
        it[8] = ((it[8].toInt() and 0x3f) or 0x80).toByte()
    }

    /**
     * Waits for any operation in progress (so nothing is mid-save), then frees every session
     * and locks the profile. Prefer this to [close] from coroutine code.
     */
    suspend fun shutdown() = mutex.withLock { closeLocked() }

    /** Frees every session held by the crypto library and locks the profile. See [shutdown]. */
    override fun close() = closeLocked()

    private fun closeLocked() {
        sessions.values.forEach { list -> list.forEach { crypto.sessionFree(it) } }
        sessions.clear()
        sessionUsedAt.clear()
        pendingBundles.clear()
        deliveryTokens.clear()
        lastResetSent.clear()
        directory.clear()
        store.lock()
        api.close()
    }
}
