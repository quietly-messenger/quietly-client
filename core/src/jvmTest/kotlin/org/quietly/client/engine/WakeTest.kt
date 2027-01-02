package org.quietly.client.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.quietly.client.api.HttpEngines
import org.quietly.client.api.Server
import org.quietly.client.db.MessageStatus
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A phone whose account is locked hears that something has arrived, and nothing else. */
class WakeTest {
    private val users = mutableListOf<TestUser>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @BeforeTest
    fun needsServer() = assumeTrue("QUIETLY_TEST_SERVER is not set", testServer != null)

    @AfterTest
    fun close() {
        scope.cancel()
        users.forEach { it.close() }
    }

    private fun user(prefix: String) = TestUser(TestUser.name(prefix)).register().also(users::add).online()

    @Test
    fun aLockedPhoneIsWokenOnceForMessagesAndNotForReactions() {
        val a = user("alice")
        val b = user("bob")
        val chat = a.startChat(b.name)
        val hello = a.engine.send(chat, "привіт")
        b.waitFor("the request") { b.engine.store.requests().firstOrNull() }
        b.engine.accept(a.engine.me)
        a.waitFor("delivery") { a.engine.store.message(hello)!!.status == MessageStatus.DELIVERED }

        val token = ByteArray(32).also(Random::nextBytes)
        b.waitFor("the token") { runBlocking { b.engine.registerWake(testCrypto.sha256(token)) }.let { true } }
        b.offline()
        val line = LossyEngine(HttpEngines.create())
        val wakes = AtomicInteger()
        val socket = WakeSocket(Server(b.server.url, line, b.now), token, Random) { wakes.incrementAndGet() }
        scope.launch { socket.run() }
        b.waitFor("the socket") { socket.connected.value }

        a.engine.react(hello, "👍")
        a.waitFor("nothing left to send") { a.db.query("SELECT id FROM outbox") { it.long(0) }.isEmpty() }
        Thread.sleep(1_000)
        assertEquals(0, wakes.get())
        for (i in 1..3) a.engine.send(chat, "ще $i")
        b.waitFor("a wake") { wakes.get() > 0 }
        Thread.sleep(1_000)
        assertEquals(1, wakes.get())

        // No network for a while, and a message meanwhile.
        b.online()
        b.waitFor("the messages") { "ще 3" in b.texts(a.engine.me) }
        Thread.sleep(1_000) // the server wakes again only after everything was acknowledged
        b.offline()
        line.dead = true
        socket.reconnect()
        b.waitFor("no connection") { !socket.connected.value }
        a.engine.send(chat, "поки тебе не було")
        Thread.sleep(2_500)
        assertEquals(1, wakes.get())
        line.dead = false
        socket.reconnect()
        b.waitFor("the missed wake") { wakes.get() == 2 }
    }

    @Test
    fun anUnknownTokenOpensNothing() {
        val b = user("bob")
        val socket = WakeSocket(Server(b.server.url, HttpEngines.create(), b.now), ByteArray(32), Random) { }
        scope.launch { socket.run() }
        Thread.sleep(2_000)
        assertEquals(false, socket.connected.value)
    }
}
