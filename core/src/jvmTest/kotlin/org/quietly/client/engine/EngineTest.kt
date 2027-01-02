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
            val early = b.engine.send(a.engine.me, "ще до нових ключів")
            b.waitFor("a receipt") { b.engine.store.message(early)!!.status == MessageStatus.DELIVERED }
            val code = a.engine.recoveryCode!!
            a.offline()
            val c = TestUser(a.name).also(users::add).open()
            kotlinx.coroutines.runBlocking {
                c.entrance().reset(c.db, c.server, c.entrance().checkRecovery(c.server, a.name, code))
            }
            if (verified) c.engineLine.loseAnswersOf = "/v2/account/reset"
            c.load().online()
            if (verified) {
                c.waitFor("a lost answer") { c.engineLine.lost.get() > 0 }
                c.engineLine.loseAnswersOf = null
            }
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
            // The new device may have the number of the old one, but nothing that the old one got counts as its own.
            b.waitFor("a receipt of the new device") { b.engine.store.message(id)!!.status == MessageStatus.DELIVERED }
            assertEquals(MessageStatus.DELIVERED, b.engine.store.message(early)!!.status)
            val got = b.db.query("SELECT r.device_id FROM receipts_in r JOIN contents c ON c.id = r.content WHERE c.message = ?", early) { it.int(0) }
            assertTrue(got.isNotEmpty() && got.all { it < 0 }, "$got")
            // The old code is worth nothing now.
            val refused = kotlin.runCatching { kotlinx.coroutines.runBlocking { c.entrance().checkRecovery(c.server, a.name, code) } }.exceptionOrNull()
            assertEquals(org.quietly.client.crypto.RecoveryStatus.REPLACED, (refused as RecoveryRefused).status)
        }
    }

    @Test
    fun brokenSessionsAreReplacedAndNothingIsLost() {
        val (a, b) = friends()
        // B forgets how to read A, as after a fault in the storage.
        b.db.execute("DELETE FROM sessions")
        for (i in 1..4) a.engine.send(b.engine.me, "lost $i")
        a.waitFor("sent") { a.messages(b.engine.me).filter { it.outgoing }.all { it.status >= MessageStatus.SENT } }
        b.waitFor("a plan") { b.db.query("SELECT start_over FROM devices WHERE user_id = ?", a.engine.me) { it.int(0) }.single() == 1 }
        Thread.sleep(1000)
        assertFalse(b.texts(a.engine.me).any { it.startsWith("lost") })
        // Nothing happens at once. The next message of the user starts a new session, and A sends again what had no receipt.
        b.engine.send(a.engine.me, "ти писав?")
        a.waitFor("text") { "ти писав?" in a.texts(b.engine.me) }
        b.waitFor("the lost ones") { b.texts(a.engine.me).count { it.startsWith("lost") } == 4 }
        a.waitFor("receipts") { a.messages(b.engine.me).filter { it.outgoing }.all { it.status == MessageStatus.DELIVERED } }
        b.waitFor("receipts") { b.messages(a.engine.me).filter { it.outgoing }.all { it.status == MessageStatus.DELIVERED } }
        for (i in 1..3) {
            a.engine.send(b.engine.me, "a$i")
            b.engine.send(a.engine.me, "b$i")
        }
        a.waitFor("b3") { "b3" in a.texts(b.engine.me) }
        b.waitFor("a3") { "a3" in b.texts(a.engine.me) }
    }

    @Test
    fun anOldCopyOfTheStoreNeverUsesItsSessionsToSend() {
        var (a, b) = friends()
        a.offline()
        a.db.close()
        val copy = java.nio.file.Files.readAllBytes(a.folder.resolve("q.db"))
        a.open().load().online()
        a.engine.send(b.engine.me, "after the copy")
        b.waitFor("text") { "after the copy" in b.texts(a.engine.me) }
        b.engine.send(a.engine.me, "seen")
        a.waitFor("text") { "seen" in a.texts(b.engine.me) }
        a.offline()
        a.db.close()
        java.nio.file.Files.write(a.folder.resolve("q.db"), copy)
        a.open().load()
        val old = a.db.query("SELECT id FROM sessions") { it.long(0) }.toSet()
        a.engine.send(b.engine.me, "from the old copy")
        a.online()
        b.waitFor("text", 40) { "from the old copy" in b.texts(a.engine.me) }
        assertTrue(a.db.query("SELECT d.session FROM deliveries d JOIN contents c ON c.id = d.content WHERE c.body LIKE '%from the old copy%'") { it.long(0) }.none { it in old })
        b.engine.send(a.engine.me, "welcome back")
        a.waitFor("text", 40) { "welcome back" in a.texts(b.engine.me) }
        assertEquals(1, b.texts(a.engine.me).count { it == "after the copy" })
    }

    @Test
    fun aFirstMessageThatNobodyAnswersStartsAgainAfterADay() {
        val a = user("alice").online()
        val b = user("bob")
        val chat = a.startChat(b.name)
        a.engine.send(chat, "є хто?")
        a.waitFor("sent") { a.messages(chat).single().status == MessageStatus.SENT }
        a.offline()
        a.later = 25 * HOUR
        a.restart().online()
        a.waitFor("a second session") { a.db.query("SELECT count(*) FROM sessions") { it.int(0) }.single() == 2 }
        a.waitFor("sent") { a.db.query("SELECT count(*) FROM outbox") { it.int(0) }.single() == 0 }
        b.online()
        b.waitFor("the request") { b.engine.store.requests().firstOrNull() }
        Thread.sleep(1500)
        assertEquals(listOf("є хто?"), b.texts(a.engine.me))
        b.engine.accept(a.engine.me)
        b.engine.send(a.engine.me, "я тут")
        a.waitFor("answer") { "я тут" in a.texts(chat) }
        a.waitFor("delivered") { a.messages(chat).first().status == MessageStatus.DELIVERED }
    }

    @Test
    fun theContactTokenChangesAfterBlockingAndContactsGoOn() {
        val (a, b) = friends()
        val c = user("carol").online()
        c.startChat(b.name)
        c.engine.send(b.engine.me, "hi")
        b.waitFor("request") { b.engine.store.requests().firstOrNull() }
        b.engine.setBlocked(c.engine.me, true)
        b.waitFor("the server knows") { b.db.query("SELECT count(*) FROM account WHERE key = 'contact_pending' AND value <> CAST('0' AS BLOB)") { it.int(0) }.single() == 0 }
        b.engine.send(a.engine.me, "новий ключ доставки")
        a.waitFor("new token") { a.db.query("SELECT token_ver FROM contacts WHERE user_id = ?", b.engine.me) { it.int(0) }.single() == 2 }
        a.engine.send(b.engine.me, "працює")
        b.waitFor("text") { "працює" in b.texts(a.engine.me) }
    }

    @Test
    fun nobodyIsToldThatTheyExist() {
        val a = user("alice").online()
        val e = kotlin.runCatching { a.startChat("nobody_at_all") }.exceptionOrNull()
        assertEquals("user_not_found", (e as org.quietly.client.api.ApiException).code)
    }

    @Test
    fun usedAndOldPrekeysAreReplaced() {
        val (a, b) = friends()
        a.offline()
        a.later = 3 * DAY + HOUR
        a.restart().online()
        a.waitFor("new keys") { a.db.query("SELECT count(*) FROM manifests WHERE upload IS NULL") { it.int(0) }.single() == 2 }
        a.offline()
        a.later = 7 * DAY + 2 * HOUR
        a.restart().online()
        a.waitFor("the first ones are gone") { a.db.query("SELECT min(id) FROM manifests") { it.int(0) }.single() > 1 }
        val c = user("carol").online()
        c.startChat(a.name)
        c.engine.send(a.engine.me, "hello")
        a.waitFor("request") { a.engine.store.requests().firstOrNull() }
        b.engine.send(a.engine.me, "still here")
        a.waitFor("text") { "still here" in a.texts(b.engine.me) }
    }

    /** 300 texts in a row after the sessions broke: the other side keeps 200 until the new session is confirmed. */
    @Test
    fun moreThanTheOtherSideKeepsWaitsForTheConfirmation() {
        val (a, b) = friends()
        b.offline()
        a.offline()
        a.db.execute("DELETE FROM sessions")
        for (i in 1..230) a.engine.send(b.engine.me, "m$i")
        a.online()
        a.waitFor("two hundred", 60) {
            a.db.query("SELECT count(*) FROM outbox") { it.int(0) }.single() == 0 && a.messages(b.engine.me).count { it.outgoing && it.status >= MessageStatus.SENT } > 1
        }
        assertEquals(Rules.HELD_MAX, a.db.query("SELECT count(*) FROM deliveries WHERE session = (SELECT max(id) FROM sessions)") { it.int(0) }.single())
        b.online()
        b.waitFor("all", 90) { b.engine.store.between(a.engine.me, 0, Long.MAX_VALUE).count { it.body?.startsWith("m") == true } == 230 }
    }

    @Test
    fun anAnswerThatGotLostIsRepeated() {
        val (a, b) = friends()
        // A starts anew, and B's empty answer does not arrive.
        a.offline()
        a.db.execute("DELETE FROM sessions")
        b.engineLine.block = { it.url.encodedPath.endsWith("/v2/messages") && it.method.value == "POST" }
        a.engine.send(b.engine.me, "first")
        a.online()
        b.waitFor("an answer") { b.db.query("SELECT count(*) FROM sessions WHERE id > 1 AND acked_at > 0") { it.int(0) }.single() == 1 }
        b.waitFor("a held text") { b.db.query("SELECT count(*) FROM held") { it.int(0) }.single() > 0 }
        b.offline()
        b.db.execute("DELETE FROM outbox")
        b.db.execute("UPDATE contents SET due = 0 WHERE kind = 'ack'")
        b.engineLine.block = { false }
        // Pretends that the answer went out before and was lost.
        b.db.execute("INSERT OR IGNORE INTO deliveries (content, device_id, session, at) SELECT id, device_id, session, 0 FROM contents WHERE kind = 'ack'")
        b.later = HOUR + MINUTE
        b.restart().online()
        b.waitFor("the text") { "first" in b.texts(a.engine.me) }
    }

    @Test
    fun receiptsForReactionsGoAlongWithOthers() {
        val (a, b) = friends()
        val id = a.engine.send(b.engine.me, "one")
        val got = b.waitFor("text") { b.messages(a.engine.me).firstOrNull { it.body == "one" } }
        a.waitFor("a receipt") { a.engine.store.message(id)!!.status == MessageStatus.DELIVERED }
        a.engine.react(id, "👍")
        b.waitFor("reaction") { b.engine.store.message(got.id)!!.reactions.isNotEmpty() }
        fun receipted() = a.db.query("SELECT count(*) FROM contents c JOIN receipts_in r ON r.content = c.id WHERE c.kind = 'react'") { it.int(0) }.single()
        Thread.sleep(4000)
        assertEquals(0, receipted()) // it would show that B is there
        a.engine.send(b.engine.me, "two")
        a.waitFor("both") { receipted() == 1 }
    }

    private fun TestUser.count(sql: String) = db.query("SELECT count(*) FROM $sql") { it.int(0) }.single()

    private fun TestUser.at(time: Long): TestUser {
        offline()
        later = time
        return restart().online()
    }

    /** Somebody who is away for weeks gets four starts, and the later ones repeat only the newest messages (§5.2, §5.7). */
    @Test
    fun aSilentContactGetsFourStartsAndThenOnlyWhatTheUserAsksFor() {
        val a = user("alice").online()
        val b = user("bob")
        val chat = a.startChat(b.name)
        val ids = (1..25).map { a.engine.send(chat, "m$it") }
        a.waitFor("sent") { a.engine.store.message(ids.last())!!.status == MessageStatus.SENT }
        fun starts() = a.db.query("SELECT starts FROM devices WHERE user_id = ?", chat) { it.int(0) }.single()
        assertEquals(1, starts())
        for ((day, n) in listOf(1 to 2, 2 to 2, 3 to 3, 8 to 3, 9 to 4, 20 to 4)) {
            a.at(day * DAY + HOUR)
            a.waitFor("start $n on day $day") { starts() == n && a.count("outbox") == 0 }
            Thread.sleep(700)
            assertEquals(n, starts(), "day $day")
            if (n > 1) assertEquals(Rules.REPEAT_MAX, a.count("deliveries WHERE session = (SELECT max(id) FROM sessions)"))
        }
// The newest ones. Among them may be the "hello" that went along with the first messages.
        fun contents(where: String) = a.db.query("SELECT c.id FROM contents c WHERE c.user_id = ? $where ORDER BY c.id", chat) { it.long(0) }
        assertEquals(contents("").takeLast(Rules.REPEAT_MAX), contents("AND c.id IN (SELECT content FROM deliveries WHERE session = (SELECT max(id) FROM sessions))"))
        a.engine.retry(ids.last())
        a.waitFor("the start that the user asked for") { starts() == 5 && a.count("outbox") == 0 }
        b.online()
        b.waitFor("the request") { b.engine.store.requests().firstOrNull() }
        b.engine.accept(a.engine.me)
        b.waitFor("everything, once") { b.texts(a.engine.me).filter { it.startsWith("m") }.sorted() == (1..25).map { "m$it" }.sorted() }
    }

    /** A receipt for a later message says that an earlier one got lost (§5.7). */
    @Test
    fun aMessageThatGotLostInAWorkingSessionIsSentAgain() {
        val (a, b) = friends()
        val one = a.engine.send(b.engine.me, "one")
        val two = a.engine.send(b.engine.me, "two")
        a.waitFor("receipts") { a.engine.store.message(one)!!.status == MessageStatus.DELIVERED && a.engine.store.message(two)!!.status == MessageStatus.DELIVERED }
        a.offline()
        a.db.execute("DELETE FROM receipts_in WHERE content = (SELECT id FROM contents WHERE message = ?)", one)
        b.db.execute("DELETE FROM messages WHERE body = 'one'")
        b.db.execute("DELETE FROM ids WHERE msg_id NOT IN (SELECT msg_id FROM messages)")
        val sessions = a.count("sessions")
        a.at(23 * HOUR)
        Thread.sleep(1_500)
        assertFalse("one" in b.texts(a.engine.me))
        a.at(DAY + HOUR)
        b.waitFor("the lost message") { "one" in b.texts(a.engine.me) }
        assertEquals(sessions, a.count("sessions"))
        a.waitFor("its receipt") { a.count("receipts_in r JOIN contents c ON c.id = r.content WHERE c.message = $one") == 1 }
    }

    /** What was deleted stays deleted when it comes again, and its sender does not learn at once that somebody is there. */
    @Test
    fun aRepeatBringsNothingBack() {
        val (a, b) = friends()
        val one = a.engine.send(b.engine.me, "one")
        val two = a.engine.send(b.engine.me, "two")
        a.waitFor("receipts") { a.engine.store.message(one)!!.status == MessageStatus.DELIVERED && a.engine.store.message(two)!!.status == MessageStatus.DELIVERED }
        b.engine.clear(a.engine.me)
        a.offline()
        a.db.execute("DELETE FROM receipts_in WHERE content = (SELECT id FROM contents WHERE message = ?)", one)
        a.at(DAY + HOUR)
        b.waitFor("the repeat") { b.count("receipts_out WHERE quiet = 1") == 1 }
        assertEquals(emptyList(), b.texts(a.engine.me))
        assertEquals(0, a.count("receipts_in r JOIN contents c ON c.id = r.content WHERE c.message = $one"))
        a.engine.send(b.engine.me, "three")
        a.waitFor("the receipt together with another") { a.count("receipts_in r JOIN contents c ON c.id = r.content WHERE c.message = $one") == 1 }
        assertEquals(listOf("three"), b.texts(a.engine.me))
    }

    /** A removed device may have left a useless token with a high number (§11.1). */
    @Test
    fun aTokenFromADeviceThatIsGoneDoesNotCount() {
        val (a, b) = friends()
        a.db.execute("UPDATE contacts SET token = zeroblob(32), token_ver = 999, token_dev = 7 WHERE user_id = ?", b.engine.me)
        b.db.execute("UPDATE devices SET hello_ver = 0 WHERE user_id = ?", a.engine.me)
        b.engine.send(a.engine.me, "hi")
        a.waitFor("the right token") { a.db.query("SELECT token_ver FROM contacts WHERE user_id = ?", b.engine.me) { it.int(0) }.single() == 1 }
        // From a device that is listed, only a higher number counts.
        a.db.execute("UPDATE contacts SET token_ver = 5 WHERE user_id = ?", b.engine.me)
        b.db.execute("UPDATE devices SET hello_ver = 0 WHERE user_id = ?", a.engine.me)
        b.engine.send(a.engine.me, "hi again")
        a.waitFor("the text") { "hi again" in a.texts(b.engine.me) }
        assertEquals(5, a.db.query("SELECT token_ver FROM contacts WHERE user_id = ?", b.engine.me) { it.int(0) }.single())
    }

    /** With a wrong date everything looks old, and nothing may be deleted for that. */
    @Test
    fun aWrongClockDeletesNothing() {
        val (a, b) = friends()
        val seen = a.count("seen")
        assertTrue(seen > 0)
        a.at(300 * DAY)
        a.waitFor("the warning") { a.engine.clockWrong.value }
        Thread.sleep(500)
        // A receipt can still arrive and add one; a clean-up 300 days ahead would leave none.
        assertTrue(a.count("seen") >= seen)
        a.at(0)
        a.waitFor("no warning") { !a.engine.clockWrong.value && a.engine.connection.value == Connection.ONLINE }
        a.engine.send(b.engine.me, "ще тут")
        b.waitFor("the text") { "ще тут" in b.texts(a.engine.me) }
    }

    /** Both times of the edit window are the sender's (§9.2). */
    @Test
    fun aLateEditCountsByTheTimesOfItsAuthor() {
        val (a, b) = friends()
        val one = a.engine.send(b.engine.me, "one")
        val two = a.engine.send(b.engine.me, "two")
        b.waitFor("texts") { "two" in b.texts(a.engine.me) }
        b.db.execute("UPDATE messages SET server_at = server_at - ${3 * DAY}, sent_at = sent_at - ${3 * DAY} WHERE body = 'one'")
        b.db.execute("UPDATE messages SET claimed_at = claimed_at - ${3 * DAY} WHERE body = 'two'")
        a.engine.edit(two, "two!")
        a.engine.edit(one, "one!")
        b.waitFor("the edit") { "one!" in b.texts(a.engine.me) }
        assertTrue("two" in b.texts(a.engine.me))
    }
}
