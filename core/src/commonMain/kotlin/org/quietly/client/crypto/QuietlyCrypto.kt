package org.quietly.client.crypto

/**
 * The client's view of quietly-crypto.
 *
 * quietly-crypto is the single implementation of the Quietly protocol
 * (X3DH, Double Ratchet, sealed sender, padding, request signing, proof of
 * work). The client only calls it; it never re-implements any of it
 * (PROTOCOL.md §3, §16.1). Each platform provides an implementation that
 * binds the library's C ABI: JNA on the JVM, JNI on Android, cinterop on iOS.
 *
 * Every function either returns a valid result or throws [CryptoException];
 * the `open*`, `decrypt*`, `respond*` and `unpad*` functions return `null` on
 * authentication failure, because that is an expected, attacker-triggerable
 * outcome rather than a programming error.
 */
interface QuietlyCrypto {
    fun version(): String

    fun randomBytes(n: Int): ByteArray

    /** SHA-256 of [data] as 64 lowercase hex characters. */
    fun sha256Hex(data: ByteArray): String

    /** A fresh Ed25519 identity keypair (public 32 bytes, private 64 bytes). */
    fun generateSigningKeyPair(): KeyPair

    /** A fresh X25519 keypair (public 32 bytes, private 32 bytes). */
    fun generateDhKeyPair(): KeyPair

    /** §2 identity binding: Ed25519 over the domain-separated `identity_key_dh`. */
    fun signIdentityBinding(sigPriv: ByteArray, dhPub: ByteArray): ByteArray

    /** §7.1 signed-prekey signature over `id_be32 || public_key`. */
    fun signSignedPreKey(sigPriv: ByteArray, id: UInt, spkPub: ByteArray): ByteArray

    /** §7.2: true only if both the identity binding and the signed-prekey signature verify. */
    fun verifyBundle(
        ikSig: ByteArray,
        ikDh: ByteArray,
        binding: ByteArray,
        spkId: UInt,
        spk: ByteArray,
        spkSig: ByteArray,
    ): Boolean

    /** §5.2 nonce: base64url of 16 random bytes. */
    fun authNonce(): String

    /** §5.1 request signature (raw 64 bytes). */
    fun signRequest(
        sigPriv: ByteArray,
        method: String,
        path: String,
        timestampMs: Long,
        nonce: String,
        body: ByteArray,
    ): ByteArray

    /** §4 proof of work. Blocks the calling thread for O(2^difficulty) hashes. */
    fun solvePow(username: String, timestampMs: Long, difficulty: Int): ULong

    fun argon2id(password: ByteArray, salt: ByteArray, time: Int, memoryKiB: Int, threads: Int, outLen: Int): ByteArray

    /** XChaCha20-Poly1305 with a random nonce, output `nonce || ciphertext`. */
    fun aeadSealRandom(key: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray

    fun aeadOpenRandom(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray?

    /** §16.1 size padding of app content. */
    fun padPayload(plaintext: ByteArray, kind: PadKind): ByteArray

    fun unpadPayload(padded: ByteArray): ByteArray?

    /** X3DH as initiator plus the first encrypt; returns the session and the initial message (§9.2). */
    fun sessionInitiate(own: IdentityKeys, bundle: PeerBundle, plaintext: ByteArray): Pair<SessionHandle, ByteArray>

    /**
     * X3DH as responder plus the first decrypt. [expectedIkDh]/[expectedIkSig] are the keys
     * registered for the claimed sender; the library refuses an initial message that carries
     * other keys (PROTOCOL.md §10.4, audit H1). Returns null if anything fails to authenticate.
     */
    fun sessionRespond(
        own: IdentityKeys,
        signedPreKey: KeyPair,
        oneTimePreKey: KeyPair?,
        expectedIkDh: ByteArray,
        expectedIkSig: ByteArray,
        initial: ByteArray,
    ): Pair<SessionHandle, ByteArray>?

    /** Reads the (untrusted) initiator keys and prekey ids from an initial message. */
    fun initialMessageIdentity(initial: ByteArray): InitialIdentity?

    fun sessionEncrypt(session: SessionHandle, plaintext: ByteArray): ByteArray

    fun sessionDecrypt(session: SessionHandle, message: ByteArray): ByteArray?

    fun sessionFree(session: SessionHandle)

    /** §10.1 sealed sender. */
    fun sealSender(
        senderIkDhPriv: ByteArray,
        recipientUserId: ByteArray,
        recipientDeviceId: Int,
        recipientIkDh: ByteArray,
        senderUserId: ByteArray,
        senderDeviceId: Int,
        msgType: MessageType,
        inner: ByteArray,
    ): ByteArray

    /** §10.3 opening; the returned sender is UNTRUSTED until the inner message authenticates. */
    fun openSender(ownIkDhPriv: ByteArray, ownUserId: ByteArray, ownDeviceId: Int, blob: ByteArray): OpenedSealed?

    /** §9.5 safety number, 12 groups of 5 digits per party. */
    fun safetyNumber(
        userIdA: ByteArray,
        ikDhA: ByteArray,
        ikSigA: ByteArray,
        userIdB: ByteArray,
        ikDhB: ByteArray,
        ikSigB: ByteArray,
    ): String
}

class CryptoException(message: String) : Exception(message)

class KeyPair(val publicKey: ByteArray, val privateKey: ByteArray)

/** The device's long-term identity (§2). */
class IdentityKeys(
    val dhPub: ByteArray,
    val dhPriv: ByteArray,
    val sigPub: ByteArray,
    val sigPriv: ByteArray,
)

/** A peer device's prekey bundle whose signatures have already been verified. */
class PeerBundle(
    val ikDh: ByteArray,
    val ikSig: ByteArray,
    val binding: ByteArray,
    val spkId: UInt,
    val spk: ByteArray,
    val spkSig: ByteArray,
    val otpkId: UInt,
    val otpk: ByteArray?,
)

class InitialIdentity(val ikDh: ByteArray, val ikSig: ByteArray, val spkId: UInt, val otpkId: UInt)

class OpenedSealed(
    val senderUserId: ByteArray,
    val senderDeviceId: Int,
    val sessionType: Int,
    val msgType: Int,
    val inner: ByteArray,
)

/** Opaque handle to a session held by the crypto library. */
data class SessionHandle(val raw: Long)

enum class PadKind(val code: Int) { NORMAL(0), INITIAL(1) }

enum class MessageType(val code: Int) { INITIAL(0x01), NORMAL(0x02) }
