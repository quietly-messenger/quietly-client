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
import org.quietly.client.api.ApiException
import org.quietly.client.api.BundleResponse
import org.quietly.client.api.DeliveryTokens
import org.quietly.client.api.DeviceCredentials
import org.quietly.client.api.DeviceRegistrationJson
import org.quietly.client.api.Envelope
import org.quietly.client.api.MessageIds
import org.quietly.client.api.Pow
import org.quietly.client.api.PreKeyJson
import org.quietly.client.api.QuietlyApi
import org.quietly.client.api.Recipient
import org.quietly.client.api.ServerUrl
import org.quietly.client.api.SignedPreKeyJson
import org.quietly.client.api.Usernames
import org.quietly.client.api.WsFrame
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
import org.quietly.client.store.PeerDeviceState
import org.quietly.client.store.ProfileState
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
 * - A contact's identity keys are pinned on first contact (TOFU, §2.0.1). If the
 *   server later offers different keys, sending to that device stops until the
 *   user approves the change; inbound initial messages with other keys are refused.
 * - The sender named inside a sealed envelope is untrusted until the inner
 *   ratchet message authenticates (§10.4). An initial message is only accepted
 *   when its identity keys equal the keys pinned for (or, for a stranger,
 *   registered by) the claimed sender, and the library re-checks that (audit H1).
 * - Envelopes are deduplicated by id, and accepted initial messages by hash, so
 *   neither a lost ack nor a replaying server can fork a session (§8.3, audit L1).
 *
 * All state changes happen under one mutex and are persisted before the
 * corresponding message is acknowledged to the server.
 */
@OptIn(ExperimentalTime::class)
class QuietlyClient private constructor(
    private val crypto: QuietlyCrypto,
    private val api: QuietlyApi,
    private val store: EncryptedProfileStore,
    private var state: ProfileState,
    private val nowMs: () -> Long,
) : AutoCloseable {

    private data class Peer(val userId: String, val deviceId: Int)

    private val mutex = Mutex()
    private val sessions = HashMap<Peer, SessionHandle>()
    private val pendingBundles = HashMap<Peer, BundleResponse>()
    private val deliveryTokens = HashMap<Peer, ByteArray>()
    private val lastResetSent = HashMap<Peer, Long>()
    private val _events = MutableSharedFlow<ClientEvent>(extraBufferCapacity = 256)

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

    companion object {
        const val OTP_BATCH_SIZE = 100
        const val OTP_REPLENISH_THRESHOLD = 20
        const val OTP_MAX_STORED = 200
        const val SPK_ROTATION_MS = 3L * 24 * 3600 * 1000
        const val SPK_GRACE_MS = 3L * 24 * 3600 * 1000

        /** The server hands out the same OTPK for this long (§7.2.1), so a used key is kept that long, plus margin (audit M7). */
        const val OTPK_KEEP_AFTER_USE_MS = 48L * 3600 * 1000

        /** Refuse proof-of-work difficulties a hostile server could use to pin the CPU forever (audit L7). */
        const val MAX_POW_DIFFICULTY = 28
        const val MAX_DEVICES_PER_CONTACT = 16
        const val MAX_HISTORY = 10_000
        const val DEDUP_WINDOW = 5_000

        /** At most one automatic session reset per peer device in this interval. */
        const val RESET_INTERVAL_MS = 10L * 60 * 1000
        private const val MAX_SEALED = 64 * 1024

        private fun systemNow(): Long = Clock.System.now().toEpochMilliseconds()

        /**
         * Creates an account and device 1 (§12.2) and the encrypted profile holding its keys.
         * The keys are written to disk before the account exists, so a failure never leaves
         * a registered account whose private keys were lost.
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
                allowInsecureLoopback = api.server.scheme == "http",
                username = name,
                userId = "",
                deviceId = 0,
                identity = IdentityState(b64url(dh.publicKey), b64url(dh.privateKey), b64url(sig.publicKey), b64url(sig.privateKey)),
                deliveryToken = b64url(token),
                signedPreKeys = listOf(SignedPreKeyState(1, b64url(spk.publicKey), b64url(spk.privateKey), b64url(spkSig), now)),
                oneTimePreKeys = otpks.map { (id, kp) -> OneTimePreKeyState(id, b64url(kp.publicKey), b64url(kp.privateKey)) },
                nextPreKeyId = OTP_BATCH_SIZE.toLong() + 1,
                nextSignedPreKeyId = 2,
            )
            store.create(passphrase, provisional)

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
            val response = run {
                var attempt = 0
                while (true) {
                    val ts = nowMs()
                    val nonce = withContext(Dispatchers.Default) { crypto.solvePow(name, ts, params.difficulty) }
                    try {
                        return@run api.createAccount(AccountRequest(username = name, pow = Pow(ts, nonce), device = device))
                    } catch (e: ApiException) {
                        if (e.code == "pow_stale" && attempt++ == 0) continue
                        throw e
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                error("unreachable")
            }
            if (response.username != name) throw ClientException("server registered a different username")
            val registered = provisional.copy(userId = response.userId, deviceId = response.deviceId)
            store.save(registered)
            return QuietlyClient(crypto, api, store, registered, nowMs)
        }

        /** Opens an existing profile. The [api] must point at the profile's server. */
        fun open(
            crypto: QuietlyCrypto,
            api: QuietlyApi,
            store: EncryptedProfileStore,
            state: ProfileState,
            nowMs: () -> Long = ::systemNow,
        ): QuietlyClient {
            if (!Encoding.isCanonicalUuid(state.userId) || state.deviceId !in 1..65535) {
                throw ClientException("this profile's registration never completed; create a new profile")
            }
            if (api.server.origin != state.server) throw ClientException("profile belongs to ${state.server}")
            return QuietlyClient(crypto, api, store, state, nowMs)
        }

        /** Reads the server origin stored in a profile, to build the matching [QuietlyApi]. */
        fun serverOf(state: ProfileState): ServerUrl = ServerUrl.parse(state.server, state.allowInsecureLoopback)
    }

    // ------------------------------------------------------------------ contacts

    fun contacts(): List<ContactState> = state.contacts

    fun conversation(userId: String): List<StoredMessage> = state.messages.filter { it.peerUserId == userId }

    fun displayName(userId: String): String =
        state.contacts.firstOrNull { it.userId == userId }?.username?.takeIf { it.isNotEmpty() } ?: "unknown ${userId.take(8)}"

    /**
     * Looks up [username], fetches and verifies a bundle for each of its devices and pins
     * their identity keys. Bundles are kept in memory for the first message, so adding a
     * contact does not waste one-time prekeys.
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
        val contact = refreshDevicesLocked(known ?: ContactState(name, user.userId, addedAtMs = nowMs()), user.devices)
            .copy(username = name)
        upsertContact(contact)
        persist()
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
        upsertContact(named)
        persist()
        named
    }

    /** Accepts the keys a contact's device now presents after the user confirmed the change out of band. */
    suspend fun approveKeyChange(username: String, deviceId: Int) = mutex.withLock {
        val c = contactByName(username)
        val d = c.devices.firstOrNull { it.deviceId == deviceId } ?: throw ClientException("no such device")
        val newDh = d.pendingIkDh ?: throw ClientException("no pending key change")
        val newSig = d.pendingIkSig ?: throw ClientException("no pending key change")
        sessions.remove(Peer(c.userId, deviceId))?.let { crypto.sessionFree(it) }
        pendingBundles.remove(Peer(c.userId, deviceId))
        val updated = d.copy(ikDh = newDh, ikSig = newSig, pendingIkDh = null, pendingIkSig = null, pinnedAtMs = nowMs(), verified = false)
        upsertContact(c.copy(devices = c.devices.map { if (it.deviceId == deviceId) updated else it }))
        persist()
    }

    suspend fun markVerified(username: String, deviceId: Int) = mutex.withLock {
        val c = contactByName(username)
        if (c.devices.none { it.deviceId == deviceId && it.pendingIkDh == null }) throw ClientException("no such device")
        upsertContact(c.copy(devices = c.devices.map { if (it.deviceId == deviceId) it.copy(verified = true) else it }))
        persist()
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

    /** Encrypts [text] for every trusted device of [username] and submits it (§11.1 fan-out). */
    suspend fun sendText(username: String, text: String): StoredMessage = mutex.withLock {
        val body = text.trim()
        if (body.isEmpty()) throw ClientException("empty message")
        if (body.length > AppContent.MAX_TEXT_CHARS) throw ClientException("message is longer than ${AppContent.MAX_TEXT_CHARS} characters")
        val contact = contactByName(username)
        val sendable = contact.devices.filter { it.pendingIkDh == null }
        if (sendable.isEmpty()) {
            throw ClientException(
                if (contact.devices.isEmpty()) "$username has no devices" else "$username's keys changed; verify and approve them first",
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
        addMessage(stored)
        persist()
        _events.tryEmit(ClientEvent.MessageSent(stored, delivered, failed))
        stored
    }

    private suspend fun sendToDevice(contact: ContactState, device: PeerDeviceState, content: ByteArray) {
        val peer = Peer(contact.userId, device.deviceId)
        val pinnedDh = fromB64url(device.ikDh)
        val existing = sessions[peer]
        val msgType: MessageType
        val inner: ByteArray
        var newSession: SessionHandle? = null
        if (existing != null) {
            inner = crypto.sessionEncrypt(existing, crypto.padPayload(content, PadKind.NORMAL))
            msgType = MessageType.NORMAL
        } else {
            val bundle = pendingBundles.remove(peer) ?: api.preKeyBundle(peer.userId, peer.deviceId)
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
        if (newSession != null) sessions[peer] = newSession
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
            for (env in batch.messages) {
                processEnvelope(env)
                handled++
            }
            if (batch.messages.isEmpty() || batch.remaining <= 0) return handled
            if (handled > 100_000) return handled
        }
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
                e.retryAfterSeconds?.let { backoff = maxOf(backoff, it * 1000) }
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
            "prekeys_low" -> replenishPreKeys()
            "spk_rotate" -> rotateSignedPreKey()
            else -> {} // pong, error: nothing to do
        }
    }

    /** Handles one envelope from the queue or the socket, then acknowledges it. */
    suspend fun processEnvelope(env: Envelope) {
        if (!MessageIds.isValid(env.id)) return // cannot even ack it safely
        mutex.withLock {
            if (env.id !in state.processedEnvelopes) {
                try {
                    handleEnvelopeLocked(env)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiException) {
                    // Transient server trouble while resolving a sender: leave it queued for a retry.
                    if (e.status == 0 || e.status >= 500 || e.code == "rate_limited") throw e
                    _events.tryEmit(ClientEvent.UndecryptableMessage)
                } catch (e: Exception) {
                    _events.tryEmit(ClientEvent.UndecryptableMessage)
                }
                state = state.copy(processedEnvelopes = (state.processedEnvelopes + env.id).takeLast(DEDUP_WINDOW))
                persist()
            }
        }
        // Acked only after the result is on disk: a crash before this point means redelivery, which the dedup absorbs.
        api.ack(creds, env.id)
    }

    private suspend fun handleEnvelopeLocked(env: Envelope) {
        if (env.v != Quietly.PROTOCOL_VERSION) return
        if (env.recipient.userId != state.userId || env.recipient.deviceId != state.deviceId) return
        val blob = try { fromB64url(env.sealed) } catch (e: IllegalArgumentException) { null }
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
            MessageType.INITIAL.code -> handleInitial(peer, opened.inner, env)
            MessageType.NORMAL.code -> handleNormal(peer, opened.inner, env)
            else -> _events.tryEmit(ClientEvent.UndecryptableMessage)
        }
    }

    private suspend fun handleInitial(peer: Peer, inner: ByteArray, env: Envelope) {
        val hash = crypto.sha256Hex(inner)
        if (hash in state.seenInitialMessages) return // a replayed initial message (audit L1)
        val claimed = crypto.initialMessageIdentity(inner) ?: run {
            _events.tryEmit(ClientEvent.UndecryptableMessage)
            return
        }
        var contact = state.contacts.firstOrNull { it.userId == peer.userId }
        val pinned = contact?.devices?.firstOrNull { it.deviceId == peer.deviceId }

        val expectedDh: ByteArray
        val expectedSig: ByteArray
        if (pinned != null) {
            expectedDh = fromB64url(pinned.ikDh)
            expectedSig = fromB64url(pinned.ikSig)
            if (!constantTimeEquals(claimed.ikDh, expectedDh) || !constantTimeEquals(claimed.ikSig, expectedSig)) {
                // Either the contact reinstalled, or someone is impersonating them. Only the keys the
                // server has registered for that device can become a pending change; anything else is dropped.
                val registered = verifyBundle(api.preKeyBundle(peer.userId, peer.deviceId))
                if (constantTimeEquals(registered.ikDh, claimed.ikDh) && constantTimeEquals(registered.ikSig, claimed.ikSig)) {
                    flagKeyChange(contact!!, peer.deviceId, registered.ikDh, registered.ikSig)
                } else {
                    _events.tryEmit(ClientEvent.UndecryptableMessage)
                }
                return
            }
        } else {
            // A device we have never seen: it must be the device the server registered under that
            // user id, with exactly these keys (§10.4, audit H1). Costs at most one of that device's
            // one-time prekeys per server window (§7.2.1).
            val registered = verifyBundle(api.preKeyBundle(peer.userId, peer.deviceId))
            if (!constantTimeEquals(registered.ikDh, claimed.ikDh) || !constantTimeEquals(registered.ikSig, claimed.ikSig)) {
                _events.tryEmit(ClientEvent.UndecryptableMessage)
                return
            }
            expectedDh = registered.ikDh
            expectedSig = registered.ikSig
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

        // The message authenticated: from here on the sender is real.
        // One live session per peer device (§8.3). A *new* initial message from the same pinned
        // keys replaces the old session: sessions are not persisted by the crypto library, so
        // after a restart on either side this is how the conversation recovers.
        sessions.put(peer, handle)?.let { crypto.sessionFree(it) }
        pendingBundles.remove(peer)
        state = state.copy(
            seenInitialMessages = (state.seenInitialMessages + hash).takeLast(DEDUP_WINDOW),
            oneTimePreKeys = state.oneTimePreKeys.map {
                if (otpk != null && it.id == otpk.id && it.firstUsedAtMs == null) it.copy(firstUsedAtMs = nowMs()) else it
            },
        )
        if (pinned == null) {
            val device = PeerDeviceState(peer.deviceId, b64url(expectedDh), b64url(expectedSig), nowMs())
            if (contact == null) {
                contact = ContactState(username = "", userId = peer.userId, devices = listOf(device), addedAtMs = nowMs())
                _events.tryEmit(ClientEvent.UnknownSender(peer.userId, peer.deviceId))
            } else {
                contact = contact.copy(devices = (contact.devices + device).takeLast(MAX_DEVICES_PER_CONTACT))
            }
            upsertContact(contact)
        }
        deliverContent(peer, padded, env)
    }

    private suspend fun handleNormal(peer: Peer, inner: ByteArray, env: Envelope) {
        val session = sessions[peer]
        val padded = session?.let { crypto.sessionDecrypt(it, inner) }
        if (padded == null) {
            // A duplicate (message key already used) is silent per §11.2; with no session at all the
            // user should know a message was lost, but without a sender name (§10.4).
            if (session == null) {
                _events.tryEmit(ClientEvent.UndecryptableMessage)
                requestSessionReset(peer)
            }
            return
        }
        deliverContent(peer, padded, env)
    }

    /**
     * The crypto library keeps sessions in memory only, so after this device restarts, a peer's
     * normal messages cannot be decrypted. To recover, start a fresh session to that peer with a
     * content-free `session_reset` message; the peer replaces its session on the authenticated
     * initial message and tells its user that recent messages may need resending.
     *
     * The claimed sender of the failed message is unauthenticated, so this only ever goes to a
     * device that is already a contact with pinned, unchanged keys, and at most once per
     * [RESET_INTERVAL_MS] per device: a forger can cost a contact one one-time prekey and one
     * message per interval, nothing more.
     */
    private suspend fun requestSessionReset(peer: Peer) {
        val contact = state.contacts.firstOrNull { it.userId == peer.userId && it.username.isNotEmpty() } ?: return
        val device = contact.devices.firstOrNull { it.deviceId == peer.deviceId && it.pendingIkDh == null } ?: return
        val now = nowMs()
        val last = lastResetSent[peer]
        if (last != null && now - last < RESET_INTERVAL_MS) return
        lastResetSent[peer] = now
        val content = AppContent.encode(AppContent(AppContent.TYPE_SESSION_RESET, Encoding.bytesToUuid(uuidV4Bytes()), null, now))
        try {
            sendToDevice(contact, device, content)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Best effort: the next message the user sends to this contact starts a session anyway.
        }
    }

    private fun deliverContent(peer: Peer, padded: ByteArray, env: Envelope) {
        val content = crypto.unpadPayload(padded)?.let { AppContent.decode(it) } ?: return
        if (content.type == AppContent.TYPE_SESSION_RESET) {
            val name = state.contacts.firstOrNull { it.userId == peer.userId }?.username ?: ""
            _events.tryEmit(ClientEvent.PeerCouldNotDecrypt(name, peer.userId))
            return
        }
        if (content.type != AppContent.TYPE_TEXT || content.body.isNullOrBlank()) return
        val msg = StoredMessage(
            localId = if (Encoding.isCanonicalUuid(content.id)) content.id else env.id,
            peerUserId = peer.userId,
            peerDeviceId = peer.deviceId,
            outgoing = false,
            body = AppContent.sanitizeForDisplay(content.body),
            sentAtMs = content.sentAtMs,
            receivedAtMs = nowMs(),
        )
        addMessage(msg)
        val name = state.contacts.firstOrNull { it.userId == peer.userId }?.username?.takeIf { it.isNotEmpty() }
        _events.tryEmit(ClientEvent.MessageReceived(msg, name))
    }

    // ------------------------------------------------------------------ key maintenance

    /** Tops up one-time prekeys, rotates an old signed prekey and drops expired private keys. */
    suspend fun maintain() {
        val current = state.signedPreKeys.filter { it.retiredAtMs == null }.maxByOrNull { it.id }
        if (current == null || nowMs() - current.createdAtMs >= SPK_ROTATION_MS) rotateSignedPreKey()
        val unused = state.oneTimePreKeys.count { it.firstUsedAtMs == null }
        if (unused < OTP_REPLENISH_THRESHOLD) replenishPreKeys()
        mutex.withLock {
            val now = nowMs()
            val before = state
            state = state.copy(
                oneTimePreKeys = state.oneTimePreKeys.filter { it.firstUsedAtMs == null || now - it.firstUsedAtMs < OTPK_KEEP_AFTER_USE_MS },
                signedPreKeys = state.signedPreKeys.filter { it.retiredAtMs == null || now - it.retiredAtMs < SPK_GRACE_MS },
            )
            if (state != before) persist()
        }
    }

    /** §12.9: uploads a fresh batch, keeping at most `otp_max_stored` unused keys. */
    suspend fun replenishPreKeys() = mutex.withLock {
        val unused = state.oneTimePreKeys.count { it.firstUsedAtMs == null }
        val count = minOf(OTP_BATCH_SIZE, OTP_MAX_STORED - unused)
        if (count <= 0) return@withLock
        val start = state.nextPreKeyId
        if (start + count > UInt.MAX_VALUE.toLong()) throw ClientException("prekey ids exhausted")
        val fresh = (0 until count).map { i -> (start + i) to crypto.generateDhKeyPair() }
        // Persist the private halves first: a key the server hands out must never be one we lost.
        state = state.copy(
            oneTimePreKeys = state.oneTimePreKeys + fresh.map { (id, kp) -> OneTimePreKeyState(id, b64url(kp.publicKey), b64url(kp.privateKey)) },
            nextPreKeyId = start + count,
        )
        persist()
        val r = api.addPreKeys(creds, fresh.map { (id, kp) -> PreKeyJson(id.toUInt(), b64url(kp.publicKey)) })
        _events.tryEmit(ClientEvent.PreKeysReplenished(count, r.oneTimePreKeysRemaining))
    }

    /** §7.3 / §12.10: new signed prekey; the previous one stays usable for `spk_grace_days`. */
    suspend fun rotateSignedPreKey() = mutex.withLock {
        val id = state.nextSignedPreKeyId
        if (id > UInt.MAX_VALUE.toLong()) throw ClientException("signed prekey ids exhausted")
        val kp = crypto.generateDhKeyPair()
        val sig = crypto.signSignedPreKey(fromB64url(state.identity.sigPriv), id.toUInt(), kp.publicKey)
        val now = nowMs()
        val previous = state
        state = state.copy(
            signedPreKeys = state.signedPreKeys.map { if (it.retiredAtMs == null) it.copy(retiredAtMs = now) else it } +
                SignedPreKeyState(id, b64url(kp.publicKey), b64url(kp.privateKey), b64url(sig), now),
            nextSignedPreKeyId = id + 1,
        )
        persist()
        try {
            api.updateSignedPreKey(creds, SignedPreKeyJson(id.toUInt(), b64url(kp.publicKey), b64url(sig)))
        } catch (e: Exception) {
            // The server still hands out the old key, so keep it current; the new one is never used.
            state = previous.copy(nextSignedPreKeyId = id + 1)
            persist()
            throw e
        }
        _events.tryEmit(ClientEvent.SignedPreKeyRotated)
    }

    private fun usableSignedPreKey(k: SignedPreKeyState): Boolean =
        k.retiredAtMs == null || nowMs() - k.retiredAtMs < SPK_GRACE_MS

    // ------------------------------------------------------------------ helpers

    private suspend fun refreshDevicesLocked(contact: ContactState, deviceIds: List<Int>): ContactState {
        if (deviceIds.isEmpty()) throw ClientException("${contact.username} has no active devices")
        val ids = deviceIds.distinct().take(MAX_DEVICES_PER_CONTACT)
        val devices = ArrayList<PeerDeviceState>()
        for (id in ids) {
            val peer = Peer(contact.userId, id)
            val old = contact.devices.firstOrNull { it.deviceId == id }
            val bundle = api.preKeyBundle(contact.userId, id)
            val verified = verifyBundle(bundle)
            if (old == null) {
                devices += PeerDeviceState(id, b64url(verified.ikDh), b64url(verified.ikSig), nowMs())
                pendingBundles[peer] = bundle
            } else if (constantTimeEquals(fromB64url(old.ikDh), verified.ikDh) && constantTimeEquals(fromB64url(old.ikSig), verified.ikSig)) {
                devices += old
                if (sessions[peer] == null) pendingBundles[peer] = bundle
            } else {
                devices += old.copy(pendingIkDh = b64url(verified.ikDh), pendingIkSig = b64url(verified.ikSig))
                _events.tryEmit(ClientEvent.IdentityChanged(contact.username, contact.userId, id))
            }
        }
        // Devices the server no longer lists are revoked (§2.2): forget their sessions.
        for (gone in contact.devices.filter { d -> ids.none { it == d.deviceId } }) {
            val peer = Peer(contact.userId, gone.deviceId)
            sessions.remove(peer)?.let { crypto.sessionFree(it) }
            pendingBundles.remove(peer)
            deliveryTokens.remove(peer)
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
        val otpk = b.oneTimePreKey?.let { fromB64url(it.publicKey) }
        if (otpk != null && (otpk.size != 32 || b.oneTimePreKey.id == 0u)) throw ClientException("malformed one-time prekey")
        val token = fromB64url(b.deliveryToken)
        if (token.size !in 16..64) throw ClientException("malformed delivery token")
        return PeerBundle(ikDh, ikSig, binding, b.signedPreKey.id, spk, spkSig, b.oneTimePreKey?.id ?: 0u, otpk)
    }

    private fun flagKeyChange(contact: ContactState, deviceId: Int, ikDh: ByteArray, ikSig: ByteArray) {
        val updated = contact.copy(
            devices = contact.devices.map {
                if (it.deviceId == deviceId) it.copy(pendingIkDh = b64url(ikDh), pendingIkSig = b64url(ikSig)) else it
            },
        )
        upsertContact(updated)
        val peer = Peer(contact.userId, deviceId)
        sessions.remove(peer)?.let { crypto.sessionFree(it) }
        pendingBundles.remove(peer)
        persist()
        _events.tryEmit(ClientEvent.IdentityChanged(contact.username, contact.userId, deviceId))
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
        state = state.copy(messages = (state.messages + m).takeLast(MAX_HISTORY))
    }

    private fun persist() = store.save(state)

    private fun uuidV4Bytes(): ByteArray = crypto.randomBytes(16).also {
        it[6] = ((it[6].toInt() and 0x0f) or 0x40).toByte()
        it[8] = ((it[8].toInt() and 0x3f) or 0x80).toByte()
    }

    /** Frees every session held by the crypto library and locks the profile. */
    override fun close() {
        sessions.values.forEach { crypto.sessionFree(it) }
        sessions.clear()
        pendingBundles.clear()
        deliveryTokens.clear()
        lastResetSent.clear()
        store.lock()
        api.close()
    }
}
