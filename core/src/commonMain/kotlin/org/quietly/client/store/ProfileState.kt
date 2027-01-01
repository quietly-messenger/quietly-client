package org.quietly.client.store

import kotlinx.serialization.Serializable

// Everything the client knows, persisted as one encrypted document. Binary
// values are base64url strings. Private keys live only here and in memory.

@Serializable
data class ProfileState(
    val formatVersion: Int = 1,
    val server: String,
    val allowInsecureLoopback: Boolean = false,
    val username: String,
    val userId: String,
    val deviceId: Int,
    val identity: IdentityState,
    val deliveryToken: String,
    val signedPreKeys: List<SignedPreKeyState>,
    val oneTimePreKeys: List<OneTimePreKeyState>,
    val nextPreKeyId: Long,
    val nextSignedPreKeyId: Long,
    val contacts: List<ContactState> = emptyList(),
    val messages: List<StoredMessage> = emptyList(),
    /** Envelope ids already processed, newest last (§11.2 dedup). Bounded. */
    val processedEnvelopes: List<String> = emptyList(),
    /** SHA-256 of initial messages already accepted, newest last (replay guard, audit L1). Bounded. */
    val seenInitialMessages: List<String> = emptyList(),
)

@Serializable
data class IdentityState(val dhPub: String, val dhPriv: String, val sigPub: String, val sigPriv: String)

@Serializable
data class SignedPreKeyState(
    val id: Long,
    val publicKey: String,
    val privateKey: String,
    val signature: String,
    val createdAtMs: Long,
    /** Set when replaced; the private half is kept for `spk_grace_days` afterwards (§7.3). */
    val retiredAtMs: Long? = null,
)

@Serializable
data class OneTimePreKeyState(
    val id: Long,
    val publicKey: String,
    val privateKey: String,
    /** First successful use. Kept for the server's idempotency window afterwards (§7.2.1, audit M7). */
    val firstUsedAtMs: Long? = null,
)

@Serializable
data class ContactState(
    val username: String,
    val userId: String,
    val devices: List<PeerDeviceState> = emptyList(),
    val addedAtMs: Long,
)

/** A peer device's identity keys, pinned on first contact (TOFU, §2.0.1). */
@Serializable
data class PeerDeviceState(
    val deviceId: Int,
    val ikDh: String,
    val ikSig: String,
    val pinnedAtMs: Long,
    /** The server offered different keys than the pinned ones; messaging is blocked until re-approved. */
    val pendingIkDh: String? = null,
    val pendingIkSig: String? = null,
    val verified: Boolean = false,
)

@Serializable
data class StoredMessage(
    val localId: String,
    val peerUserId: String,
    val peerDeviceId: Int,
    val outgoing: Boolean,
    val body: String,
    val sentAtMs: Long,
    val receivedAtMs: Long,
)
