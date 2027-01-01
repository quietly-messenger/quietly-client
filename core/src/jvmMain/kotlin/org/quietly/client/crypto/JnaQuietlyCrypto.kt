package org.quietly.client.crypto

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.ptr.ByteByReference
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.ShortByReference
import java.io.File

/**
 * Binds the C ABI of quietly-crypto (built by `native/build-crypto.sh`) through JNA.
 *
 * JNA copies every `ByteArray` argument into native memory for the duration of the
 * call and copies it back afterwards; the library in turn copies inputs into Go
 * memory. Secrets therefore briefly exist in three places. That matches the
 * library's own best-effort memory contract (see quietly-crypto README, "Security
 * notes"): treat the client process as trusted.
 */
@Suppress("FunctionName", "LocalVariableName")
private interface Lib : Library {
    fun quietly_version(): String
    fun quietly_random_bytes(out: ByteArray, n: Int): Int
    fun quietly_auth_body_hash(body: ByteArray?, bodyLen: Int, out: ByteArray): Int
    fun quietly_auth_nonce(out: ByteArray, outCap: Int, outLen: IntByReference): Int
    fun quietly_auth_sign_request(
        sigPriv64: ByteArray,
        method: ByteArray, methodLen: Int,
        path: ByteArray, pathLen: Int,
        timestampMS: Long,
        nonce: ByteArray, nonceLen: Int,
        body: ByteArray?, bodyLen: Int,
        out64: ByteArray,
    ): Int
    fun quietly_pow_solve(username: ByteArray, usernameLen: Int, timestampMS: Long, difficulty: Int, outNonce: LongByReference): Int
    fun quietly_identity_keypair_generate(pub32: ByteArray, priv64: ByteArray): Int
    fun quietly_prekey_generate(pub32: ByteArray, priv32: ByteArray): Int
    fun quietly_argon2id(
        out: ByteArray, outLen: Int,
        password: ByteArray, passwordLen: Int,
        salt: ByteArray, saltLen: Int,
        time: Int, memory: Int, threads: Byte,
    ): Int
    fun quietly_aead_seal_random(
        key32: ByteArray, plaintext: ByteArray?, plaintextLen: Int, aad: ByteArray?, aadLen: Int,
        out: ByteArray, outCap: Int, outLen: IntByReference,
    ): Int
    fun quietly_aead_open_random(
        key32: ByteArray, sealed: ByteArray, sealedLen: Int, aad: ByteArray?, aadLen: Int,
        out: ByteArray, outCap: Int, outLen: IntByReference,
    ): Int
    fun quietly_pad_payload(plaintext: ByteArray?, plaintextLen: Int, kind: Int, out: ByteArray, outCap: Int, outLen: IntByReference): Int
    fun quietly_unpad_payload(padded: ByteArray, paddedLen: Int, out: ByteArray, outCap: Int, outLen: IntByReference): Int
    fun quietly_session_initiate(
        ikDHPriv: ByteArray, ikDHPub: ByteArray, ikSigPub: ByteArray, ikSigPriv: ByteArray,
        bIKDH: ByteArray, bIKSig: ByteArray, bBinding: ByteArray,
        bSPKID: Int, bSPK: ByteArray, bSPKSig: ByteArray,
        bOTPKID: Int, bOTPK: ByteArray?,
        plaintext: ByteArray?, plaintextLen: Int,
        out: ByteArray, outCap: Int, outLen: IntByReference,
    ): Long
    fun quietly_session_respond(
        ikDHPriv: ByteArray, ikDHPub: ByteArray, ikSigPub: ByteArray, ikSigPriv: ByteArray,
        spkPriv: ByteArray, spkPub: ByteArray, otpkPriv: ByteArray?, otpkPub: ByteArray?,
        expectedIKDH: ByteArray, expectedIKSig: ByteArray,
        initial: ByteArray, initialLen: Int,
        out: ByteArray, outCap: Int, outLen: IntByReference,
    ): Long
    fun quietly_initial_message_identity(
        initial: ByteArray, initialLen: Int,
        outIKDH32: ByteArray, outIKSig32: ByteArray,
        outSPKID: IntByReference, outOTPKID: IntByReference,
    ): Int
    fun quietly_session_encrypt(handle: Long, plaintext: ByteArray?, plaintextLen: Int, out: ByteArray, outCap: Int, outLen: IntByReference): Int
    fun quietly_session_decrypt(handle: Long, msg: ByteArray, msgLen: Int, out: ByteArray, outCap: Int, outLen: IntByReference): Int
    fun quietly_session_free(handle: Long)
    fun quietly_bundle_verify(ikSig: ByteArray, ikDH: ByteArray, binding: ByteArray, spkID: Int, spk: ByteArray, spkSig: ByteArray): Int
    fun quietly_identity_binding_sign(sigPriv: ByteArray, dhPub: ByteArray, out: ByteArray): Int
    fun quietly_signed_prekey_sign(sigPriv: ByteArray, spkID: Int, spkPub: ByteArray, out: ByteArray): Int
    fun quietly_seal_sender(
        senderIKDHPriv: ByteArray,
        recipientUserID: ByteArray, recipientDeviceID: Short, recipientIKDH: ByteArray,
        senderUserID: ByteArray, senderDeviceID: Short, sessionType: Byte, msgType: Byte,
        inner: ByteArray, innerLen: Int,
        out: ByteArray, outCap: Int, outLen: IntByReference,
    ): Int
    fun quietly_open_sender(
        recipientIKDHPriv: ByteArray,
        recipientUserID: ByteArray, recipientDeviceID: Short,
        blob: ByteArray, blobLen: Int,
        outSenderUserID: ByteArray, outSenderDeviceID: ShortByReference,
        outSessionType: ByteByReference, outMsgType: ByteByReference,
        outInner: ByteArray, outCap: Int, outLen: IntByReference,
    ): Int
    fun quietly_safety_number(
        userIDa: ByteArray, ikDHa: ByteArray, ikSiga: ByteArray,
        userIDb: ByteArray, ikDHb: ByteArray, ikSigb: ByteArray,
        out: ByteArray, outCap: Int, outLen: IntByReference,
    ): Int
}

class JnaQuietlyCrypto private constructor(private val lib: Lib) : QuietlyCrypto {

    companion object {
        /** Largest buffer the client ever hands the library (the §15 sealed-blob ceiling plus slack). */
        private const val MAX_MESSAGE = 64 * 1024 + 4096
        private const val AEAD_OVERHEAD = 24 + 16

        /**
         * Loads the library from, in order: the `quietly.crypto.library` system property
         * (absolute path), the `QUIETLY_CRYPTO_LIBRARY` environment variable, then the JNA
         * search path (`jna.library.path`, system locations) by the name `quietly_crypto`.
         */
        fun load(): JnaQuietlyCrypto {
            val explicit = System.getProperty("quietly.crypto.library") ?: System.getenv("QUIETLY_CRYPTO_LIBRARY")
            val lib = if (explicit != null) {
                val f = File(explicit)
                if (!f.isFile) throw CryptoException("quietly-crypto library not found at $explicit")
                Native.load(f.absolutePath, Lib::class.java)
            } else {
                Native.load("quietly_crypto", Lib::class.java)
            }
            return JnaQuietlyCrypto(lib)
        }
    }

    private fun check(rc: Int, what: String) {
        if (rc != 0) throw CryptoException("$what failed")
    }

    private fun req(b: ByteArray, size: Int, what: String) {
        if (b.size != size) throw CryptoException("$what must be $size bytes")
    }

    private fun inLen(b: ByteArray, what: String): Int {
        if (b.size > MAX_MESSAGE) throw CryptoException("$what too large")
        return b.size
    }

    // JNA passes a zero-length array as a valid pointer; pass null instead so the
    // library's "nil pointer allowed when n == 0" rule applies uniformly.
    private fun orNull(b: ByteArray): ByteArray? = if (b.isEmpty()) null else b

    override fun version(): String = lib.quietly_version()

    override fun randomBytes(n: Int): ByteArray {
        require(n in 0..1_048_576)
        val out = ByteArray(n)
        check(lib.quietly_random_bytes(out, n), "random_bytes")
        return out
    }

    override fun sha256Hex(data: ByteArray): String {
        val out = ByteArray(64)
        check(lib.quietly_auth_body_hash(orNull(data), data.size, out), "sha256")
        return out.decodeToString()
    }

    override fun generateSigningKeyPair(): KeyPair {
        val pub = ByteArray(32)
        val priv = ByteArray(64)
        check(lib.quietly_identity_keypair_generate(pub, priv), "identity_keypair_generate")
        return KeyPair(pub, priv)
    }

    override fun generateDhKeyPair(): KeyPair {
        val pub = ByteArray(32)
        val priv = ByteArray(32)
        check(lib.quietly_prekey_generate(pub, priv), "prekey_generate")
        return KeyPair(pub, priv)
    }

    override fun signIdentityBinding(sigPriv: ByteArray, dhPub: ByteArray): ByteArray {
        req(sigPriv, 64, "signing key"); req(dhPub, 32, "dh key")
        val out = ByteArray(64)
        check(lib.quietly_identity_binding_sign(sigPriv, dhPub, out), "identity_binding_sign")
        return out
    }

    override fun signSignedPreKey(sigPriv: ByteArray, id: UInt, spkPub: ByteArray): ByteArray {
        req(sigPriv, 64, "signing key"); req(spkPub, 32, "signed prekey")
        val out = ByteArray(64)
        check(lib.quietly_signed_prekey_sign(sigPriv, id.toInt(), spkPub, out), "signed_prekey_sign")
        return out
    }

    override fun verifyBundle(
        ikSig: ByteArray, ikDh: ByteArray, binding: ByteArray, spkId: UInt, spk: ByteArray, spkSig: ByteArray,
    ): Boolean {
        if (ikSig.size != 32 || ikDh.size != 32 || binding.size != 64 || spk.size != 32 || spkSig.size != 64) return false
        return lib.quietly_bundle_verify(ikSig, ikDh, binding, spkId.toInt(), spk, spkSig) == 1
    }

    override fun authNonce(): String {
        val out = ByteArray(64)
        val len = IntByReference()
        check(lib.quietly_auth_nonce(out, out.size, len), "auth_nonce")
        return out.copyOf(len.value).decodeToString()
    }

    override fun signRequest(
        sigPriv: ByteArray, method: String, path: String, timestampMs: Long, nonce: String, body: ByteArray,
    ): ByteArray {
        req(sigPriv, 64, "signing key")
        val m = method.encodeToByteArray()
        val p = path.encodeToByteArray()
        val n = nonce.encodeToByteArray()
        val out = ByteArray(64)
        check(
            lib.quietly_auth_sign_request(sigPriv, m, m.size, p, p.size, timestampMs, n, n.size, orNull(body), body.size, out),
            "auth_sign_request",
        )
        return out
    }

    override fun solvePow(username: String, timestampMs: Long, difficulty: Int): ULong {
        val u = username.encodeToByteArray()
        val out = LongByReference()
        check(lib.quietly_pow_solve(u, u.size, timestampMs, difficulty, out), "pow_solve")
        return out.value.toULong()
    }

    override fun argon2id(password: ByteArray, salt: ByteArray, time: Int, memoryKiB: Int, threads: Int, outLen: Int): ByteArray {
        require(password.isNotEmpty() && salt.isNotEmpty() && threads in 1..255 && outLen in 16..64)
        val out = ByteArray(outLen)
        check(
            lib.quietly_argon2id(out, outLen, password, password.size, salt, salt.size, time, memoryKiB, threads.toByte()),
            "argon2id",
        )
        return out
    }

    override fun aeadSealRandom(key: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        req(key, 32, "AEAD key")
        val out = ByteArray(plaintext.size + AEAD_OVERHEAD)
        val len = IntByReference()
        check(
            lib.quietly_aead_seal_random(key, orNull(plaintext), plaintext.size, orNull(aad), aad.size, out, out.size, len),
            "aead_seal",
        )
        return out.copyOf(len.value)
    }

    override fun aeadOpenRandom(key: ByteArray, sealed: ByteArray, aad: ByteArray): ByteArray? {
        req(key, 32, "AEAD key")
        if (sealed.size < AEAD_OVERHEAD) return null
        val out = ByteArray(sealed.size)
        val len = IntByReference()
        if (lib.quietly_aead_open_random(key, sealed, sealed.size, orNull(aad), aad.size, out, out.size, len) != 0) return null
        return out.copyOf(len.value).also { out.wipe() }
    }

    override fun padPayload(plaintext: ByteArray, kind: PadKind): ByteArray {
        val out = ByteArray(MAX_MESSAGE)
        val len = IntByReference()
        check(lib.quietly_pad_payload(orNull(plaintext), inLen(plaintext, "plaintext"), kind.code, out, out.size, len), "pad_payload")
        return out.copyOf(len.value).also { out.wipe() }
    }

    override fun unpadPayload(padded: ByteArray): ByteArray? {
        if (padded.isEmpty() || padded.size > MAX_MESSAGE) return null
        val out = ByteArray(padded.size)
        val len = IntByReference()
        if (lib.quietly_unpad_payload(padded, padded.size, out, out.size, len) != 0) return null
        return out.copyOf(len.value).also { out.wipe() }
    }

    override fun sessionInitiate(own: IdentityKeys, bundle: PeerBundle, plaintext: ByteArray): Pair<SessionHandle, ByteArray> {
        val out = ByteArray(plaintext.size + 1024)
        val len = IntByReference()
        val h = lib.quietly_session_initiate(
            own.dhPriv, own.dhPub, own.sigPub, own.sigPriv,
            bundle.ikDh, bundle.ikSig, bundle.binding,
            bundle.spkId.toInt(), bundle.spk, bundle.spkSig,
            bundle.otpkId.toInt(), bundle.otpk,
            orNull(plaintext), inLen(plaintext, "plaintext"),
            out, out.size, len,
        )
        if (h == 0L) throw CryptoException("session_initiate failed")
        return SessionHandle(h) to out.copyOf(len.value)
    }

    override fun sessionRespond(
        own: IdentityKeys,
        signedPreKey: KeyPair,
        oneTimePreKey: KeyPair?,
        expectedIkDh: ByteArray,
        expectedIkSig: ByteArray,
        initial: ByteArray,
    ): Pair<SessionHandle, ByteArray>? {
        if (expectedIkDh.size != 32 || expectedIkSig.size != 32 || initial.size > MAX_MESSAGE) return null
        val out = ByteArray(initial.size)
        val len = IntByReference()
        val h = lib.quietly_session_respond(
            own.dhPriv, own.dhPub, own.sigPub, own.sigPriv,
            signedPreKey.privateKey, signedPreKey.publicKey,
            oneTimePreKey?.privateKey, oneTimePreKey?.publicKey,
            expectedIkDh, expectedIkSig,
            initial, initial.size,
            out, out.size, len,
        )
        if (h == 0L) return null
        return SessionHandle(h) to out.copyOf(len.value).also { out.wipe() }
    }

    override fun initialMessageIdentity(initial: ByteArray): InitialIdentity? {
        if (initial.size > MAX_MESSAGE) return null
        val dh = ByteArray(32)
        val sig = ByteArray(32)
        val spk = IntByReference()
        val otpk = IntByReference()
        if (lib.quietly_initial_message_identity(initial, initial.size, dh, sig, spk, otpk) != 0) return null
        return InitialIdentity(dh, sig, spk.value.toUInt(), otpk.value.toUInt())
    }

    override fun sessionEncrypt(session: SessionHandle, plaintext: ByteArray): ByteArray {
        val out = ByteArray(plaintext.size + 256)
        val len = IntByReference()
        check(lib.quietly_session_encrypt(session.raw, orNull(plaintext), inLen(plaintext, "plaintext"), out, out.size, len), "session_encrypt")
        return out.copyOf(len.value)
    }

    override fun sessionDecrypt(session: SessionHandle, message: ByteArray): ByteArray? {
        if (message.isEmpty() || message.size > MAX_MESSAGE) return null
        val out = ByteArray(message.size)
        val len = IntByReference()
        if (lib.quietly_session_decrypt(session.raw, message, message.size, out, out.size, len) != 0) return null
        return out.copyOf(len.value).also { out.wipe() }
    }

    override fun sessionFree(session: SessionHandle) = lib.quietly_session_free(session.raw)

    override fun sealSender(
        senderIkDhPriv: ByteArray,
        recipientUserId: ByteArray,
        recipientDeviceId: Int,
        recipientIkDh: ByteArray,
        senderUserId: ByteArray,
        senderDeviceId: Int,
        msgType: MessageType,
        inner: ByteArray,
    ): ByteArray {
        req(senderIkDhPriv, 32, "identity key"); req(recipientUserId, 16, "user id")
        req(recipientIkDh, 32, "identity key"); req(senderUserId, 16, "user id")
        require(recipientDeviceId in 1..65535 && senderDeviceId in 1..65535)
        val out = ByteArray(inner.size + 256)
        val len = IntByReference()
        check(
            lib.quietly_seal_sender(
                senderIkDhPriv, recipientUserId, recipientDeviceId.toShort(), recipientIkDh,
                senderUserId, senderDeviceId.toShort(), 0, msgType.code.toByte(),
                inner, inLen(inner, "inner message"), out, out.size, len,
            ),
            "seal_sender",
        )
        return out.copyOf(len.value)
    }

    override fun openSender(ownIkDhPriv: ByteArray, ownUserId: ByteArray, ownDeviceId: Int, blob: ByteArray): OpenedSealed? {
        if (blob.isEmpty() || blob.size > MAX_MESSAGE) return null
        val uid = ByteArray(16)
        val dev = ShortByReference()
        val st = ByteByReference()
        val mt = ByteByReference()
        val out = ByteArray(blob.size)
        val len = IntByReference()
        val rc = lib.quietly_open_sender(
            ownIkDhPriv, ownUserId, ownDeviceId.toShort(), blob, blob.size, uid, dev, st, mt, out, out.size, len,
        )
        if (rc != 0) return null
        return OpenedSealed(
            senderUserId = uid,
            senderDeviceId = dev.value.toInt() and 0xffff,
            sessionType = st.value.toInt() and 0xff,
            msgType = mt.value.toInt() and 0xff,
            inner = out.copyOf(len.value),
        )
    }

    override fun safetyNumber(
        userIdA: ByteArray, ikDhA: ByteArray, ikSigA: ByteArray, userIdB: ByteArray, ikDhB: ByteArray, ikSigB: ByteArray,
    ): String {
        val out = ByteArray(256)
        val len = IntByReference()
        check(lib.quietly_safety_number(userIdA, ikDhA, ikSigA, userIdB, ikDhB, ikSigB, out, out.size, len), "safety_number")
        return out.copyOf(len.value).decodeToString()
    }
}
