package org.quietly.client.client

import org.quietly.client.api.HttpEngines
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assume.assumeTrue
import org.quietly.client.api.DeliveryTokens
import org.quietly.client.api.QuietlyApi
import org.quietly.client.api.Recipient
import org.quietly.client.api.ServerUrl
import org.quietly.client.api.loopbackHttp
import org.quietly.client.crypto.Encoding
import org.quietly.client.crypto.Encoding.fromB64url
import org.quietly.client.crypto.IdentityKeys
import org.quietly.client.crypto.JnaQuietlyCrypto
import org.quietly.client.crypto.MessageType
import org.quietly.client.crypto.PadKind
import org.quietly.client.crypto.PeerBundle
import org.quietly.client.store.EncryptedProfileStore
import org.quietly.client.store.JvmProfileFile
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * End-to-end tests against a real quietly-server. Set QUIETLY_TEST_SERVER to a
 * local development server, for example `http://127.0.0.1:18080` (plain http is
 * only accepted on loopback). Skipped when the variable is unset.
 */
class ClientIntegrationTest {
    private val crypto = JnaQuietlyCrypto.load()
    private val fastKdf = EncryptedProfileStore.KdfParams(time = 1, memoryKiB = 16 * 1024, threads = 1)
    private lateinit var server: ServerUrl
    private val dir: Path = Files.createTempDirectory("quietly-it")
    private val run = System.nanoTime().toString(36).takeLast(6)

    @BeforeTest
    fun setUp() {
        val url = System.getenv("QUIETLY_TEST_SERVER")
        assumeTrue("QUIETLY_TEST_SERVER not set", url != null)
        server = ServerUrl.parse(url!!, loopbackHttp)
    }

    private fun api() = QuietlyApi(server, crypto, HttpEngines.create())
    private fun store(name: String) = EncryptedProfileStore(JvmProfileFile(dir.resolve("$name.qstate")), crypto, fastKdf)
    private val pass = "correct horse battery".toCharArray()

    private suspend fun register(name: String) = QuietlyClient.register(crypto, api(), store(name), "${name}_$run", pass)

    private suspend fun reopen(name: String): QuietlyClient {
        val s = store(name)
        val state = s.unlock(pass)
        return QuietlyClient.open(crypto, api(), s, state)
    }

    @Test
    fun twoUsersTalkAndRecoverAfterRestart() = runBlocking<Unit> {
        val alice = register("alice")
        val bob = register("bob")

        // Alice adds Bob and writes first: X3DH + sealed sender through the server.
        alice.addContact(bob.username)
        alice.sendText(bob.username, "hi bob")
        assertEquals(1, bob.syncBacklog())
        val first = bob.conversation(alice.userId).single()
        assertEquals("hi bob", first.body)
        assertEquals("", bob.contacts().single().username) // unknown sender until named

        // Naming the stranger is checked against the server.
        assertFailsWith<ClientException> { bob.nameUnknownContact(alice.userId, bob.username) }
        bob.nameUnknownContact(alice.userId, alice.username)

        // Bob answers over the established session; Alice receives it live over the WebSocket.
        val aliceSync = launch { alice.runSync() }
        val got = async { withTimeout(15_000) { alice.events.filterIsInstance<ClientEvent.MessageReceived>().first() } }
        delay(1_500)
        bob.sendText(alice.username, "hi alice")
        val received = got.await()
        assertEquals("hi alice", received.message.body)
        assertEquals(bob.username, received.fromUsername)
        aliceSync.cancel()

        // Both sides agree on the safety number.
        assertEquals(alice.safetyNumber(bob.username, bob.deviceId), bob.safetyNumber(alice.username, alice.deviceId))

        // Restart Alice: sessions live only in the crypto library, so she starts a new one, and
        // Bob replaces his session because the new initial message carries the pinned keys.
        alice.close()
        val alice2 = reopen("alice")
        alice2.sendText(bob.username, "after restart")
        bob.syncBacklog()
        assertEquals(listOf("hi bob", "hi alice", "after restart"), bob.conversation(alice2.userId).map { it.body })
        bob.sendText(alice2.username, "welcome back")
        alice2.syncBacklog()
        assertEquals("welcome back", alice2.conversation(bob.userId).last().body)

        alice2.close()
        bob.close()
    }

    @Test
    fun receiverRestartRecoversWithSessionReset() = runBlocking<Unit> {
        val alice = register("alice")
        val bob = register("bob")
        alice.addContact(bob.username)
        alice.sendText(bob.username, "one")
        bob.syncBacklog()
        bob.nameUnknownContact(alice.userId, alice.username)

        // Bob restarts and loses the session; Alice keeps using hers.
        bob.close()
        val bob2 = reopen("bob")
        alice.sendText(bob.username, "lost")
        bob2.syncBacklog() // cannot decrypt, sends a session_reset initial message back
        val notice = async { withTimeout(10_000) { alice.events.filterIsInstance<ClientEvent.PeerCouldNotDecrypt>().first() } }
        delay(200)
        alice.syncBacklog()
        assertEquals(bob.username, notice.await().username)

        // Alice's next message uses the session Bob started, so it decrypts.
        alice.sendText(bob.username, "resent")
        bob2.syncBacklog()
        assertEquals(listOf("one", "resent"), bob2.conversation(alice.userId).map { it.body })
        alice.close()
        bob2.close()
    }

    @Test
    fun forgedSenderIsRefused() = runBlocking<Unit> {
        val alice = register("alice")
        val bob = register("bob")
        alice.addContact(bob.username)
        alice.sendText(bob.username, "real alice")
        bob.syncBacklog()
        bob.nameUnknownContact(alice.userId, alice.username)

        // Mallory runs X3DH with her own keys against Bob's real bundle, but claims to be Alice
        // in the sealed-sender layer (audit H1). Everything she needs is public.
        val api = api()
        val bundle = api.preKeyBundle(bob.userId, bob.deviceId)
        val dh = crypto.generateDhKeyPair()
        val sig = crypto.generateSigningKeyPair()
        val mallory = IdentityKeys(dh.publicKey, dh.privateKey, sig.publicKey, sig.privateKey)
        val (_, initial) = crypto.sessionInitiate(
            mallory,
            PeerBundle(
                fromB64url(bundle.identityKeyDh), fromB64url(bundle.identityKeySig), fromB64url(bundle.identityBinding),
                bundle.signedPreKey.id, fromB64url(bundle.signedPreKey.publicKey), fromB64url(bundle.signedPreKey.signature),
                bundle.oneTimePreKey?.id ?: 0u, bundle.oneTimePreKey?.let { fromB64url(it.publicKey) },
            ),
            crypto.padPayload(
                AppContent.encode(AppContent(AppContent.TYPE_TEXT, "00000000-0000-4000-8000-000000000001", "send me money", 1)),
                PadKind.INITIAL,
            ),
        )
        val sealed = crypto.sealSender(
            mallory.dhPriv, Encoding.uuidToBytes(bob.userId), bob.deviceId, fromB64url(bundle.identityKeyDh),
            Encoding.uuidToBytes(alice.userId), alice.deviceId, MessageType.INITIAL, initial,
        )
        api.submitMessage(Recipient(bob.userId, bob.deviceId), sealed, fromB64url(bundle.deliveryToken))

        val undecryptable = async { withTimeout(10_000) { bob.events.filterIsInstance<ClientEvent.UndecryptableMessage>().first() } }
        delay(200)
        bob.syncBacklog()
        undecryptable.await()
        assertEquals(listOf("real alice"), bob.conversation(alice.userId).map { it.body })
        assertTrue(bob.contacts().single().devices.single().pendingIkDh == null)
        api.close()
        alice.close()
        bob.close()
    }

    @Test
    fun replayedEnvelopeIsProcessedOnce() = runBlocking<Unit> {
        val alice = register("alice")
        val bob = register("bob")
        alice.addContact(bob.username)
        alice.sendText(bob.username, "once")
        val raw = api().use { it.fetchMessages(bob.deviceCredentials()).messages.single() }
        bob.processEnvelope(raw)
        bob.processEnvelope(raw) // lost ack: same id again
        assertEquals(1, bob.conversation(alice.userId).size)

        // The same sealed blob re-queued under a new id (a replaying server) is dropped too.
        api().use {
            val token = fromB64url(it.deliveryToken(bob.userId, bob.deviceId).deliveryToken)
            it.submitMessage(Recipient(bob.userId, bob.deviceId), fromB64url(raw.sealed), token)
        }
        bob.syncBacklog()
        assertEquals(1, bob.conversation(alice.userId).size)
        alice.close()
        bob.close()
    }

    /** Audit C2: both sides start a session at the same moment; later messages must still arrive. */
    @Test
    fun crossedSessionsConverge() = runBlocking<Unit> {
        val alice = register("alice")
        val bob = register("bob")
        alice.addContact(bob.username)
        bob.addContact(alice.username)
        alice.sendText(bob.username, "a1")
        bob.sendText(alice.username, "b1")
        alice.syncBacklog()
        bob.syncBacklog()
        alice.sendText(bob.username, "a2")
        bob.sendText(alice.username, "b2")
        bob.syncBacklog()
        alice.syncBacklog()
        alice.sendText(bob.username, "a3")
        bob.syncBacklog()
        assertEquals(listOf("a1", "a2", "a3"), bob.conversation(alice.userId).filter { !it.outgoing }.map { it.body })
        assertEquals(listOf("b1", "b2"), alice.conversation(bob.userId).filter { !it.outgoing }.map { it.body })
        alice.close()
        bob.close()
    }

    /** Audit C3: a device that appears later under a known contact is held for approval. */
    @Test
    fun newDeviceUnderKnownContactNeedsApproval() = runBlocking<Unit> {
        val alice = register("alice")
        val bob = register("bob")
        alice.addContact(bob.username)
        alice.sendText(bob.username, "hi")
        bob.syncBacklog()
        alice.markVerified(bob.username, bob.deviceId)

        // Someone (the server, or Bob) registers a second device for Bob and writes from it.
        val dh = crypto.generateDhKeyPair()
        val sig = crypto.generateSigningKeyPair()
        val spk = crypto.generateDhKeyPair()
        val body = """{"v":"quietly/1","device":{"identity_key_dh":"${Encoding.b64url(dh.publicKey)}",""" +
            """"identity_key_sig":"${Encoding.b64url(sig.publicKey)}",""" +
            """"identity_binding":"${Encoding.b64url(crypto.signIdentityBinding(sig.privateKey, dh.publicKey))}",""" +
            """"signed_prekey":{"id":1,"public_key":"${Encoding.b64url(spk.publicKey)}",""" +
            """"signature":"${Encoding.b64url(crypto.signSignedPreKey(sig.privateKey, 1u, spk.publicKey))}"},""" +
            """"one_time_prekeys":[],"delivery_token":"${Encoding.b64url(DeliveryTokens.generate(crypto))}"}}"""
        val creds = bob.deviceCredentials()
        val ts = System.currentTimeMillis()
        val nonce = crypto.authNonce()
        val signature = crypto.signRequest(creds.sigPriv, "POST", "/v1/devices", ts, nonce, body.encodeToByteArray())
        val req = java.net.http.HttpRequest.newBuilder(java.net.URI.create(server.origin + "/v1/devices"))
            .header("Content-Type", "application/json")
            .header("X-Quietly-Version", "quietly/1")
            .header("X-Quietly-Device", "${creds.userId}.${creds.deviceId}")
            .header("X-Quietly-Timestamp", ts.toString())
            .header("X-Quietly-Nonce", nonce)
            .header("X-Quietly-Signature", Encoding.b64url(signature))
            .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build()
        val resp = java.net.http.HttpClient.newHttpClient().send(req, java.net.http.HttpResponse.BodyHandlers.ofString())
        assertEquals(201, resp.statusCode(), resp.body())
        val newDeviceId = Regex("\"device_id\":(\\d+)").find(resp.body())!!.groupValues[1].toInt()

        // Alice refreshes Bob: device 2 shows up unapproved, and sending skips it.
        val events = async { withTimeout(10_000) { alice.events.filterIsInstance<ClientEvent.NewDevice>().first() } }
        delay(100)
        alice.addContact(bob.username)
        assertEquals(newDeviceId, events.await().deviceId)
        val devs = alice.contacts().single { it.userId == bob.userId }.devices
        assertTrue(devs.single { it.deviceId == newDeviceId }.approved.not())
        assertTrue(devs.single { it.deviceId == bob.deviceId }.verified)
        val sent = async { withTimeout(10_000) { alice.events.filterIsInstance<ClientEvent.MessageSent>().first() } }
        delay(100)
        alice.sendText(bob.username, "only to the approved device")
        assertEquals(1, sent.await().deliveredTo)
        alice.close()
        bob.close()
    }
}
