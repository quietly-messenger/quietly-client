package org.quietly.client.client

import io.ktor.client.engine.cio.CIO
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
        server = ServerUrl.parse(url!!, allowInsecureLoopback = true)
    }

    private fun api() = QuietlyApi(server, crypto, CIO.create())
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
        val raw = api().let { a ->
            val creds = org.quietly.client.api.DeviceCredentials(
                bob.userId, bob.deviceId,
                fromB64url(store("bob").unlock(pass).identity.sigPriv),
            )
            a.fetchMessages(creds).messages.single().also { a.close() }
        }
        bob.processEnvelope(raw)
        bob.processEnvelope(raw) // lost ack: same id again
        assertEquals(1, bob.conversation(alice.userId).size)

        // The same sealed blob re-queued under a new id (a replaying server) is dropped too.
        val token = DeliveryTokens.headerValue(fromB64url(store("bob").unlock(pass).deliveryToken))
        api().use { it.submitMessage(Recipient(bob.userId, bob.deviceId), fromB64url(raw.sealed), token.encodeToByteArray()) }
        bob.syncBacklog()
        assertEquals(1, bob.conversation(alice.userId).size)
        alice.close()
        bob.close()
    }
}
