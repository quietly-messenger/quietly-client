package org.quietly.client.crypto

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JnaQuietlyCryptoTest {
    private val c = JnaQuietlyCrypto.load()

    private fun device(): Triple<IdentityKeys, KeyPair, KeyPair> {
        val dh = c.generateDhKeyPair()
        val sig = c.generateSigningKeyPair()
        return Triple(IdentityKeys(dh.publicKey, dh.privateKey, sig.publicKey, sig.privateKey), c.generateDhKeyPair(), c.generateDhKeyPair())
    }

    private fun bundleOf(ik: IdentityKeys, spk: KeyPair, otpk: KeyPair?): PeerBundle = PeerBundle(
        ikDh = ik.dhPub,
        ikSig = ik.sigPub,
        binding = c.signIdentityBinding(ik.sigPriv, ik.dhPub),
        spkId = 7u,
        spk = spk.publicKey,
        spkSig = c.signSignedPreKey(ik.sigPriv, 7u, spk.publicKey),
        otpkId = if (otpk == null) 0u else 9u,
        otpk = otpk?.publicKey,
    )

    @Test
    fun loadsLibrary() {
        assertTrue(c.version().isNotEmpty())
        assertEquals(64, c.sha256Hex(ByteArray(0)).length)
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", c.sha256Hex(ByteArray(0)))
    }

    @Test
    fun bundleVerificationRejectsTampering() {
        val (ik, spk, otpk) = device()
        val b = bundleOf(ik, spk, otpk)
        assertTrue(c.verifyBundle(b.ikSig, b.ikDh, b.binding, b.spkId, b.spk, b.spkSig))
        val otherDh = c.generateDhKeyPair().publicKey
        assertFalse(c.verifyBundle(b.ikSig, otherDh, b.binding, b.spkId, b.spk, b.spkSig))
        assertFalse(c.verifyBundle(b.ikSig, b.ikDh, b.binding, 8u, b.spk, b.spkSig))
        assertFalse(c.verifyBundle(b.ikSig, b.ikDh, b.binding, b.spkId, b.spk, ByteArray(63)))
    }

    @Test
    fun fullSessionRoundTripThroughSealedSender() {
        val (alice, _, _) = device()
        val (bob, bobSpk, bobOtpk) = device()
        val aliceUid = c.randomBytes(16)
        val bobUid = c.randomBytes(16)

        val firstPlain = c.padPayload("hello bob".encodeToByteArray(), PadKind.INITIAL)
        val (aSession, initial) = c.sessionInitiate(alice, bundleOf(bob, bobSpk, bobOtpk), firstPlain)
        val blob = c.sealSender(alice.dhPriv, bobUid, 1, bob.dhPub, aliceUid, 3, MessageType.INITIAL, initial)

        val opened = assertNotNull(c.openSender(bob.dhPriv, bobUid, 1, blob))
        assertContentEquals(aliceUid, opened.senderUserId)
        assertEquals(3, opened.senderDeviceId)
        assertEquals(MessageType.INITIAL.code, opened.msgType)

        val id = assertNotNull(c.initialMessageIdentity(opened.inner))
        assertContentEquals(alice.dhPub, id.ikDh)
        assertEquals(7u, id.spkId)
        assertEquals(9u, id.otpkId)

        // Wrong expected identity is refused by the library (audit H1).
        val mallory = c.generateDhKeyPair().publicKey
        assertNull(c.sessionRespond(bob, bobSpk, bobOtpk, mallory, alice.sigPub, opened.inner))

        val (bSession, plain) = assertNotNull(c.sessionRespond(bob, bobSpk, bobOtpk, alice.dhPub, alice.sigPub, opened.inner))
        assertEquals("hello bob", c.unpadPayload(plain)!!.decodeToString())

        val reply = c.sessionEncrypt(bSession, c.padPayload("hi alice".encodeToByteArray(), PadKind.NORMAL))
        assertEquals("hi alice", c.unpadPayload(c.sessionDecrypt(aSession, reply)!!)!!.decodeToString())
        // A replayed ratchet message fails (message key consumed) instead of decrypting twice.
        assertNull(c.sessionDecrypt(aSession, reply))

        // Sealed blob for someone else does not open.
        assertNull(c.openSender(bob.dhPriv, bobUid, 2, blob))

        val sn1 = c.safetyNumber(aliceUid, alice.dhPub, alice.sigPub, bobUid, bob.dhPub, bob.sigPub)
        val sn2 = c.safetyNumber(bobUid, bob.dhPub, bob.sigPub, aliceUid, alice.dhPub, alice.sigPub)
        assertEquals(sn1, sn2)

        c.sessionFree(aSession); c.sessionFree(bSession)
        assertNull(c.sessionDecrypt(aSession, reply))
    }

    @Test
    fun aeadAndPadding() {
        val key = c.randomBytes(32)
        val sealed = c.aeadSealRandom(key, "state".encodeToByteArray(), "aad".encodeToByteArray())
        assertEquals("state", c.aeadOpenRandom(key, sealed, "aad".encodeToByteArray())!!.decodeToString())
        assertNull(c.aeadOpenRandom(key, sealed, "other".encodeToByteArray()))
        sealed[sealed.size - 1] = (sealed.last().toInt() xor 1).toByte()
        assertNull(c.aeadOpenRandom(key, sealed, "aad".encodeToByteArray()))
        assertNull(c.unpadPayload(byteArrayOf(0, 0, 0, 9, 1)))
    }

    @Test
    fun powAndRequestSigning() {
        val nonce = c.authNonce()
        assertEquals(22, nonce.length)
        val sig = c.signRequest(c.generateSigningKeyPair().privateKey, "GET", "/v1/messages?limit=5", 1L, nonce, ByteArray(0))
        assertEquals(64, sig.size)
        c.solvePow("alice", 1_785_340_800_000, 8)
    }
}
