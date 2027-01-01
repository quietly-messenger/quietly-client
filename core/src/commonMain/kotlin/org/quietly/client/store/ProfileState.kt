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
    /** SHA-256 of initial messages already accepted, kept by age (replay guard, audit L1). */
    val seenInitialMessages: List<SeenInitial> = emptyList(),
    /** Envelopes whose sender could not be checked yet (directory unreachable or rate limited). */
    val parkedEnvelopes: List<ParkedEnvelope> = emptyList(),
)

@Serializable
data class SeenInitial(val hash: String, val atMs: Long)

@Serializable
data class ParkedEnvelope(
    val id: String,
    val sealed: String,
    val parkedAtMs: Long,
    val attempts: Int = 0,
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
    /** When it was uploaded; keys nobody ever used are dropped after a while. */
    val uploadedAtMs: Long? = null,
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
    /**
     * False for a device that appeared after the contact was added. A new device is a new identity,
     * and the server alone decides which devices exist, so it needs the user's approval before
     * anything is sent to it (audit C3).
     */
    val approved: Boolean = true,
    /** The server no longer lists it. Kept as a tombstone so its pinned keys are never forgotten. */
    val revoked: Boolean = false,
) {
    val sendable: Boolean get() = approved && !revoked && pendingIkDh == null
}

@Serializable
data class StoredMessage(
    val localId: String,
    val peerUserId: String,
    val peerDeviceId: Int,
    val outgoing: Boolean,
    val body: String,
    val sentAtMs: Long,
    val receivedAtMs: Long,
    /** Arrived from a contact's device that the user has not approved yet. */
    val fromUnapprovedDevice: Boolean = false,
)
