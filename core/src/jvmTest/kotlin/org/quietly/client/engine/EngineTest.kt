package org.quietly.client.engine

import org.junit.Assume.assumeTrue
import org.quietly.client.db.ContactState
import org.quietly.client.db.MessageKind
import org.quietly.client.db.MessageStatus
import org.quietly.client.db.int
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Two and more people against a real server. Set QUIETLY_TEST_SERVER, for example to http://localhost:8080. */
class EngineTest {
    private val users = mutableListOf<TestUser>()

    @BeforeTest
    fun needsServer() = assumeTrue("QUIETLY_TEST_SERVER is not set", testServer != null)

    @AfterTest
    fun close() = users.forEach { it.close() }

    private fun user(prefix: String) = TestUser(TestUser.name(prefix)).register().also(users::add)

    /** Two people who are contacts on both sides and have confirmed sessions. */
    private fun friends(): Pair<TestUser, TestUser> {
        val a = user("alice").online()
        val b = user("bob").online()
        val chat = a.startChat(b.name)
        a.engine.send(chat, "привіт")
        b.waitFor("the request") { b.engine.store.requests().firstOrNull() }
        b.engine.accept(a.engine.me)
        b.engine.send(a.engine.me, "о, привіт")
        a.waitFor("the answer") { "о, привіт" in a.texts(chat) }
        a.waitFor("delivery") { a.messages(chat).first().status == MessageStatus.DELIVERED }
        b.waitFor("delivery") { b.messages(a.engine.me).last().status == MessageStatus.DELIVERED }
        return a to b
    }

    @Test
    fun aFirstMessageIsARequestUntilItIsAccepted() {
        val a = user("alice").online()
        val b = user("bob").online()
        val chat = a.startChat(b.name)
        assertEquals(b.engine.me, chat)
        val id = a.engine.send(chat, "Привіт! Це я 🙂")
        a.waitFor("sent") { a.engine.store.message(id)!!.status == MessageStatus.SENT }
        val request = b.waitFor("the request") { b.engine.store.requests().firstOrNull() }
        assertEquals(a.name, request.contact.username)
        assertEquals("Привіт! Це я 🙂", request.last!!.body)
        assertTrue(b.engine.store.chats().isEmpty())
        // No receipt before accepting: the sender must not learn that the phone was used.
        Thread.sleep(4000)
        assertEquals(MessageStatus.SENT, a.engine.store.message(id)!!.status)
        b.engine.accept(a.engine.me)
        a.waitFor("delivered") { a.engine.store.message(id)!!.status == MessageStatus.DELIVERED }
        assertEquals(ContactState.ACCEPTED, b.engine.store.contact(a.engine.me)!!.state)
    }

    @Test
    fun aConversationInBothDirections() {
        val (a, b) = friends()
        for (i in 1..30) {
            a.engine.send(b.engine.me, "a$i")
            b.engine.send(a.engine.me, "b$i")
        }
        a.waitFor("all") { a.texts(b.engine.me).count { it.startsWith("b") } == 30 }
        b.waitFor("all") { b.texts(a.engine.me).count { it.startsWith("a") } == 30 }
        assertEquals((1..30).map { "a$it" }, b.messages(a.engine.me).filter { !it.outgoing }.mapNotNull { it.body }.filter { it.startsWith("a") })
        a.waitFor("receipts") { a.messages(b.engine.me).filter { it.outgoing }.all { it.status == MessageStatus.DELIVERED } }
        // The contact token arrived with "hello", so nobody needs a proof of work any more.
        for ((x, y) in listOf(a to b, b to a)) assertEquals(1, x.db.query("SELECT count(*) FROM contacts WHERE user_id = ? AND token IS NOT NULL", y.engine.me) { it.int(0) }.single())
    }

    @Test
    fun bothWriteFirstAtTheSameMoment() {
        val a = user("alice").online()
        val b = user("bob").online()
        a.startChat(b.name)
        b.startChat(a.name)
        a.engine.send(b.engine.me, "a first")
        b.engine.send(a.engine.me, "b first")
        a.waitFor("text") { "b first" in a.texts(b.engine.me) }
        b.waitFor("text") { "a first" in b.texts(a.engine.me) }
        for (i in 1..5) {
            a.engine.send(b.engine.me, "a$i")
            b.engine.send(a.engine.me, "b$i")
            a.waitFor("b$i") { "b$i" in a.texts(b.engine.me) }
            b.waitFor("a$i") { "a$i" in b.texts(a.engine.me) }
        }
        a.waitFor("receipts") { a.messages(b.engine.me).filter { it.outgoing }.all { it.status == MessageStatus.DELIVERED } }
        assertTrue(a.engine.store.requests().isEmpty() && b.engine.store.requests().isEmpty())
    }

    @Test
    fun repliesReactionsEditsAndDeletions() {
        val (a, b) = friends()
        val id = a.engine.send(b.engine.me, "Беремо ліхтарик?")
        val got = b.waitFor("text") { b.messages(a.engine.me).firstOrNull { it.body == "Беремо ліхтарик?" } }
        b.engine.send(a.engine.me, "Так", replyTo = got.id)
        b.engine.react(got.id, "👍🏽")
        val reply = a.waitFor("reply") { a.messages(b.engine.me).firstOrNull { it.body == "Так" } }
        assertEquals("Беремо ліхтарик?", reply.reply!!.quote)
        assertEquals(a.engine.store.message(id)!!.ref, reply.reply!!.ref)
        a.waitFor("reaction") { a.engine.store.message(id)!!.reactions.singleOrNull()?.emoji == "👍🏽" }
        b.engine.react(got.id, null)
        a.waitFor("no reaction") { a.engine.store.message(id)!!.reactions.isEmpty() }

        assertTrue(a.engine.edit(id, "Беремо два ліхтарики?"))
        b.waitFor("edit") { b.engine.store.message(got.id)!!.body == "Беремо два ліхтарики?" }
        assertEquals(listOf("Беремо ліхтарик?"), b.engine.store.edits(got.id).map { it.body })
        assertFalse(b.engine.edit(got.id, "чуже"))
        b.engine.deleteForBoth(got.id)
        assertFalse(b.engine.store.message(got.id)!!.deleted)

        a.engine.deleteForBoth(id)
        b.waitFor("deletion") { b.engine.store.message(got.id)!!.deleted }
        assertTrue(b.engine.store.search("ліхтарик").isEmpty())
        // The quote of a deleted message goes too.
        assertEquals("", b.messages(a.engine.me).first { it.body == "Так" }.reply!!.quote)
    }

    @Test
    fun whatIsWrittenOfflineArrivesAfterRestarts() {
        var (a, b) = friends()
        a.offline()
        b.offline()
        for (i in 1..5) a.engine.send(b.engine.me, "offline $i")
        a = a.restart()
        assertEquals(5, a.messages(b.engine.me).count { it.status == MessageStatus.SENDING })
        a.online()
        a.waitFor("sent") { a.messages(b.engine.me).filter { it.outgoing }.all { it.status >= MessageStatus.SENT } }
        b = b.restart().online()
        b.waitFor("all") { b.texts(a.engine.me).count { it.startsWith("offline") } == 5 }
        a.waitFor("delivered") { a.messages(b.engine.me).filter { it.outgoing }.all { it.status == MessageStatus.DELIVERED } }
    }

    @Test
    fun aLostAnswerDoesNotSendTwice() {
        val (a, b) = friends()
        a.engineLine.loseAnswersOf = "/v2/messages"
        val id = a.engine.send(b.engine.me, "один раз")
        b.waitFor("text") { "один раз" in b.texts(a.engine.me) }
        a.waitFor("several tries", 40) { a.engineLine.lost.get() >= 2 }
        a.engineLine.loseAnswersOf = null
        a.engine.reconnect()
        a.waitFor("delivered", 40) { a.engine.store.message(id)!!.status == MessageStatus.DELIVERED }
        assertEquals(1, b.texts(a.engine.me).count { it == "один раз" })
        b.engine.send(a.engine.me, "бачу")
        a.waitFor("answer") { "бачу" in a.texts(b.engine.me) }
    }

    @Test
    fun aLostRegistrationAnswerIsNoProblem() {
        val u = TestUser(TestUser.name("carol")).also(users::add)
        u.engineLine.loseAnswersOf = "/v2/accounts"
        u.register()
        assertEquals(1, u.engineLine.lost.get())
        u.engineLine.loseAnswersOf = null
        u.online()
        u.waitFor("connection") { u.engine.connection.value == Connection.ONLINE }
    }

    @Test
    fun blockedPeopleAreNotHeard() {
        val (a, b) = friends()
        b.engine.setBlocked(a.engine.me, true)
        val id = a.engine.send(b.engine.me, "чуєш?")
        a.waitFor("sent") { a.engine.store.message(id)!!.status == MessageStatus.SENT }
        Thread.sleep(4000)
        assertFalse("чуєш?" in b.texts(a.engine.me))
        assertEquals(MessageStatus.SENT, a.engine.store.message(id)!!.status)
        b.engine.setBlocked(a.engine.me, false)
        a.engine.send(b.engine.me, "а тепер?")
        b.waitFor("text") { "а тепер?" in b.texts(a.engine.me) }
    }

    @Test
    fun theSafetyNumberIsTheSameOnBothSides() {
        val (a, b) = friends()
        val x = assertNotNull(a.engine.safetyNumber(b.engine.me))
        val y = assertNotNull(b.engine.safetyNumber(a.engine.me))
        assertEquals(x.digits, y.digits)
        assertEquals(true, a.engine.safetyMatches(b.engine.me, y.qr))
        val c = user("carol").online()
        val chat = a.startChat(c.name)
        assertEquals(false, a.engine.safetyMatches(chat, y.qr))
        assertEquals(null, a.engine.safetyMatches(chat, ByteArray(3)))
    }

    @Test
    fun aRestoredAccountGoesOnWithTheSameSafetyNumber() {
        val (a, b) = friends()
        val before = b.engine.safetyNumber(a.engine.me)!!.digits
        val code = a.engine.recoveryCode!!
        a.offline()
        val c = TestUser(a.name).also(users::add).open()
        kotlinx.coroutines.runBlocking {
            val r = c.entrance().checkRecovery(c.server, a.name, code)
            assertEquals(1, r.oldMain)
            c.entrance().restore(c.db, c.server, r, emptySet())
        }
        c.load().online()
        c.startChat(b.name)
        c.engine.send(b.engine.me, "з нового телефона")
        b.waitFor("text", 40) { "з нового телефона" in b.texts(a.engine.me) }
        assertEquals(before, b.engine.safetyNumber(a.engine.me)!!.digits)
        b.waitFor("a line about the new device") { b.messages(a.engine.me).any { it.kind == MessageKind.DEVICE_ADDED } }
        b.engine.send(a.engine.me, "вітаю")
        c.waitFor("answer", 40) { "вітаю" in c.texts(b.engine.me) }
        // The old phone finds out, and keeps its data.
        a.restart().online()
        a.waitFor("trouble", 40) { a.engine.trouble.value == Trouble.REMOVED }
        assertTrue(a.texts(b.engine.me).isNotEmpty())
    }

    @Test
    fun newKeysStopAVerifiedContactUntilTheyAreAccepted() {
        for (verified in listOf(false, true)) {
            val (a, b) = friends()
            val before = b.engine.safetyNumber(a.engine.me)!!.digits
            if (verified) b.engine.setVerified(a.engine.me, true)
            val code = a.engine.recoveryCode!!
            a.offline()
            val c = TestUser(a.name).also(users::add).open()
            kotlinx.coroutines.runBlocking {
                c.entrance().reset(c.db, c.server, c.entrance().checkRecovery(c.server, a.name, code))
            }
            c.load().online()
            c.startChat(b.name)
            c.engine.send(b.engine.me, "нові ключі")
            b.waitFor("text", 40) { "нові ключі" in b.texts(a.engine.me) }
            assertTrue(before != b.engine.safetyNumber(a.engine.me)!!.digits)
            assertTrue(b.messages(a.engine.me).any { it.kind == MessageKind.KEYS_CHANGED })
            assertEquals(null, b.engine.store.contact(a.engine.me)!!.verifiedAtMs)
            assertEquals(verified, b.engine.isStopped(a.engine.me))
            val id = b.engine.send(a.engine.me, "це ти?")
            if (verified) {
                Thread.sleep(3000)
                assertEquals(MessageStatus.SENDING, b.engine.store.message(id)!!.status)
                assertFalse("це ти?" in c.texts(b.engine.me))
                b.engine.acceptKeys(a.engine.me)
            }
            c.waitFor("answer", 40) { "це ти?" in c.texts(b.engine.me) }
            // The old code is worth nothing now.
            val refused = kotlin.runCatching { kotlinx.coroutines.runBlocking { c.entrance().checkRecovery(c.server, a.name, code) } }.exceptionOrNull()
            assertEquals(org.quietly.client.crypto.RecoveryStatus.REPLACED, (refused as RecoveryRefused).status)
        }
    }
}
