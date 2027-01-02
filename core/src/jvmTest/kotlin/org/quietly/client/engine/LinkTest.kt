package org.quietly.client.engine

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.quietly.client.db.AttachmentKind
import org.quietly.client.db.AttachmentState
import org.quietly.client.db.ContactState
import org.quietly.client.db.Message
import org.quietly.client.db.MessageStatus
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A phone and a computer with one account (PROTOCOL.md §12), and a friend who notices nothing. */
class LinkTest {
    private val users = mutableListOf<TestUser>()

    @BeforeTest
    fun needsServer() = assumeTrue("QUIETLY_TEST_SERVER is not set", testServer != null)

    private val usual = Own.wait

    @BeforeTest
    fun hurry() {
        Own.wait = 50L..300L
    }

    @AfterTest
    fun close() {
        Own.wait = usual
        users.forEach { it.close() }
    }

    private fun user(prefix: String) = TestUser(TestUser.name(prefix)).register().online().also(users::add)

    private fun TestUser.linked(name: String): TestUser {
        val phone = this
        val computer = TestUser(phone.name).open().also(users::add)
        runBlocking {
            val new = computer.entrance().link(computer.server, name)
            val scanned = async { new.waitForScan() }
            val main = phone.engine.link(new.text)
            scanned.await()
            assertEquals(name, main.deviceName)
            assertEquals(main.digits, new.digits)
            assertEquals(6, main.digits.length)
            assertEquals(phone.name, new.username)
            val done = async { new.finish(computer.db) }
            main.confirm()
            done.await()
        }
        return computer.load().online()
    }

    private fun TestUser.reaches(chat: String, text: String, vararg others: Pair<TestUser, String>): Message {
        val id = engine.send(chat, text)
        for ((u, where) in others) u.waitFor(text) { text in u.texts(where) }
        return engine.store.message(id)!!
    }

    /** A new device list is fetched with the next message, and not twice in a minute. */
    private fun TestUser.knows(other: String, devices: Long) {
        later += 2 * MINUTE
        users.first { it.engine.me == other }.engine.send(engine.me, "look")
        waitFor("$devices devices") { db.query("SELECT count(*) FROM devices WHERE user_id = ? AND peer IS NOT NULL", other) { it.long(0) }.single() == devices }
    }

    private fun friends(a: TestUser, b: TestUser) {
        a.startChat(b.name)
        a.engine.send(b.engine.me, "hi")
        b.waitFor("the request") { b.engine.store.requests().firstOrNull() }
        b.engine.accept(a.engine.me)
        b.reaches(a.engine.me, "hello", a to b.engine.me)
    }

    @Test
    fun aFirstMessageFromTheComputerReachesThePhoneWithItsContact() {
        val phone = user("alice")
        val pc = phone.linked("ПК")
        pc.waitFor("the phone") { pc.db.query("SELECT 1 FROM devices WHERE user_id = ? AND peer IS NOT NULL", pc.engine.me) { true }.singleOrNull() }
        // In the order in which it happened, whatever the delays are.
        Own.wait = 0L..1500L
        val others = List(4) { user("bob$it") }
        for (bob in others) {
            pc.startChat(bob.name)
            pc.engine.send(bob.engine.me, "hi ${bob.name}")
        }
        val due = pc.db.query("SELECT due FROM contents WHERE user_id = ? ORDER BY id", pc.engine.me) { it.long(0) }
        assertEquals(due.sorted(), due)
        for (bob in others) phone.waitFor("hi ${bob.name}") { "hi ${bob.name}" in phone.texts(bob.engine.me) }

        // And if they do get mixed up, the message waits for its contact.
        val late = user("carol")
        Own.wait = 3000L..3001L
        pc.startChat(late.name)
        pc.engine.send(late.engine.me, "am I lost?")
        pc.db.execute("UPDATE contents SET due = due + 3000 WHERE id = (SELECT max(id) FROM contents WHERE user_id = ? AND kind = ?)", pc.engine.me, Sync.CONTACT)
        phone.waitFor("the message alone") { phone.db.query("SELECT 1 FROM early WHERE chat = ?", late.engine.me) { true }.singleOrNull() }
        assertNull(phone.engine.store.contact(late.engine.me))
        phone.waitFor("both") { "am I lost?" in phone.texts(late.engine.me) }
        assertEquals(0L, phone.db.query("SELECT count(*) FROM early") { it.long(0) }.single())
    }

    /** A friend who saw a kept device go refuses the new list for good, and nobody but the computer can notice (§3.5). */
    @Test
    fun aFriendWhoKeepsToTheOldListIsNoticed() {
        val phone = user("alice")
        val bob = user("bob")
        friends(phone, bob)
        val pc = phone.linked("ПК")
        val (a, b) = phone.engine.me to bob.engine.me
        bob.knows(a, devices = 2)
        bob.reaches(a, "to both", pc to b)
        val code = phone.engine.recoveryCode!!
        phone.offline()
        bob.engineLine.block = { "/identity/" in it.url.encodedPath }
        runBlocking { pc.engine.becomeMain(pc.engine.checkRecovery(code), emptySet()) }
        pc.reaches(b, "I am the main one now", bob to a)
        pc.waitFor("a receipt") { pc.messages(b).last { it.outgoing }.status == MessageStatus.DELIVERED }
        bob.reaches(a, "I have not heard of that", pc to b)
        assertEquals(false, pc.engine.notAccepted.value)
        pc.later = 2 * DAY
        bob.reaches(a, "still not", pc to b)
        pc.waitFor("the notice") { pc.engine.notAccepted.value }
        bob.later = 3 * DAY
        bob.engineLine.block = { false }
        pc.reaches(b, "look again", bob to a)
        bob.waitFor("one device") { bob.db.query("SELECT count(*) FROM devices WHERE user_id = ? AND peer IS NOT NULL", a) { it.long(0) }.single() == 1L }
        bob.reaches(a, "now I see", pc to b)
        pc.waitFor("no notice") { !pc.engine.notAccepted.value }
    }

    @Test
    fun aWrongClockSignsNothing() {
        val u = TestUser(TestUser.name("alice")).also(users::add)
        u.later = 10 * MINUTE
        assertFailsWith<org.quietly.client.api.ClockWrong> { u.register() }
        u.later = 2 * MINUTE
        u.db.close()
        u.register().online()
    }

    @Test
    fun bothDevicesShowTheSameChat() {
        val phone = user("alice")
        val bob = user("bob")
        friends(phone, bob)
        val (a, b) = phone.engine.me to bob.engine.me
        phone.engine.rename(b, "Боб з роботи")
        phone.engine.setVerified(b, true)
        val pc = phone.linked("ПК вдома")
        assertEquals(a, pc.engine.me)

        // The contacts came along, and no messages.
        val contact = pc.engine.store.contact(b)!!
        assertEquals("Боб з роботи", contact.name)
        assertEquals(ContactState.ACCEPTED, contact.state)
        assertNotNull(contact.verifiedAtMs)
        assertEquals(emptyList(), pc.texts(b))
        assertContentEquals(phone.engine.safetyNumber(b)!!.qr, pc.engine.safetyNumber(b)!!.qr)
        assertEquals(listOf("ПК вдома"), phone.engine.myDevices().mapNotNull { it.name })
        assertEquals(listOf(true, false), pc.engine.myDevices().map { it.primary })
        assertNull(pc.engine.recoveryCode)

        // Whatever one of the three writes, all have it.
        phone.reaches(b, "I have a computer now", bob to a, pc to b)
        bob.knows(a, devices = 2)
        bob.reaches(a, "to both of you", phone to b, pc to b)
        val m = pc.reaches(b, "from the computer", bob to a, phone to b)
        val copy = phone.waitFor("the copy") { phone.engine.store.message(m.ref) }
        assertTrue(copy.outgoing)
        phone.waitFor("its delivery") { phone.engine.store.message(m.ref)!!.status == MessageStatus.DELIVERED }
        val p = phone.reaches(b, "from the phone", bob to a, pc to b)
        pc.waitFor("its delivery") { pc.engine.store.message(p.ref)!!.status == MessageStatus.DELIVERED }

        // Edits, reactions, reading and deletions.
        val onPc = pc.engine.store.message(p.ref)!!
        pc.engine.react(onPc.id, "👍")
        phone.waitFor("the reaction") { phone.engine.store.message(p.ref)!!.reactions.singleOrNull()?.emoji == "👍" }
        pc.engine.edit(onPc.id, "from the phone, edited on the computer")
        phone.waitFor("the edit") { "from the phone, edited on the computer" in phone.texts(b) }
        bob.waitFor("the edit") { "from the phone, edited on the computer" in bob.texts(a) }
        bob.reaches(a, "unread", phone to b, pc to b)
        assertEquals(1, phone.engine.store.chats().single().unread)
        pc.engine.markRead(b, pc.messages(b).last().id)
        phone.waitFor("nothing unread") { phone.engine.store.chats().single().unread == 0 }
        phone.engine.store.hide(phone.messages(b).last { it.body == "unread" }.id)
        phone.engine.purge()
        pc.waitFor("it is gone") { "unread" !in pc.texts(b) }
        assertTrue("unread" in bob.texts(a))
        phone.engine.deleteForBoth(phone.engine.store.message(m.ref)!!.id)
        bob.waitFor("the deletion") { "from the computer" !in bob.texts(a) }
        pc.waitFor("the deletion") { "from the computer" !in pc.texts(b) }
    }

    @Test
    fun photosGoToOwnDevicesAsObjectsOfTheirOwn() {
        val phone = user("alice")
        val bob = user("bob")
        friends(phone, bob)
        val pc = phone.linked("PC")
        val b = bob.engine.me
        pc.waitFor("the connection") { pc.engine.connection.value == Connection.ONLINE }
        val bytes = ByteArray(700_000) { (it * 31 % 251).toByte() }
        val sent = phone.engine.send(b, listOf(Parcel(AttachmentKind.IMAGE, bytes.size.toLong(), "image/jpeg", width = 30, height = 20) { it(bytes) }), "look")
        val ref = phone.engine.store.message(sent)!!.ref
        val theirs = bob.waitFor("the photo") { bob.engine.store.message(ref)?.attachments?.singleOrNull()?.takeIf { it.state == AttachmentState.READY } }
        val copy = pc.waitFor("the copy", 40) { pc.engine.store.message(ref)?.attachments?.singleOrNull()?.takeIf { it.state == AttachmentState.READY } }
        assertNotEquals(theirs.objectId, copy.objectId)
        assertFalse(theirs.key!!.contentEquals(copy.key!!))
        val out = java.io.ByteArrayOutputStream()
        assertTrue(pc.engine.open(copy) { out.write(it) })
        assertContentEquals(bytes, out.toByteArray())
        assertEquals("look", pc.engine.store.message(ref)!!.body)
        phone.engine.deleteForBoth(sent)
        pc.waitFor("the deletion") { pc.engine.store.message(ref)!!.deleted }
        phone.waitFor("both objects to go") { phone.db.query("SELECT count(*) FROM trash") { it.long(0) }.single() == 0L }
        assertEquals(emptyList(), phone.vault.names())
    }

    @Test
    fun aRemovedDeviceHearsNothingMore() {
        val phone = user("alice")
        val bob = user("bob")
        friends(phone, bob)
        val pc = phone.linked("PC")
        val (a, b) = phone.engine.me to bob.engine.me
        phone.reaches(b, "one", bob to a, pc to b)
        runBlocking { phone.engine.removeDevice(pc.engine.deviceId) }
        pc.waitFor("the warning") { pc.engine.trouble.value == Trouble.REMOVED }
        assertEquals(1, phone.engine.myDevices().size)
        phone.reaches(b, "two", bob to a)
        bob.reaches(a, "three", phone to b)
        Thread.sleep(1_000)
        assertFalse("two" in pc.texts(b) || "three" in pc.texts(b))
        assertTrue("one" in pc.texts(b)) // §3.7: nobody deletes from outside
        // The old token ends, and contacts get the new one.
        bob.waitFor("the new token") { bob.db.query("SELECT token_ver FROM contacts WHERE user_id = ?", a) { it.long(0) }.single() == 2L }
        bob.knows(a, devices = 1)
    }

    @Test
    fun codesThatDoNotFit() = runBlocking<Unit> {
        val phone = user("alice")
        assertEquals(LinkRefused.Why.NOT_A_CODE, assertFailsWith<LinkRefused> { phone.engine.link("https://example.org/join") }.why)
        assertEquals(LinkRefused.Why.NOT_A_CODE, assertFailsWith<LinkRefused> { phone.engine.link("AAAA") }.why)
        val computer = TestUser(phone.name).open().also(users::add)
        val new = computer.entrance().link(computer.server, "PC")
        new.cancel()
        assertEquals(LinkRefused.Why.EXPIRED, assertFailsWith<LinkRefused> { phone.engine.link(new.text) }.why)

        // The digits differ: nothing was added to the account.
        val second = computer.entrance().link(computer.server, "PC")
        val scan = async { second.waitForScan() }
        val main = phone.engine.link(second.text)
        scan.await()
        main.cancel()
        assertEquals(1, phone.engine.myDevices().size)
        // Somebody else took a photo of the code and was faster.
        val third = computer.entrance().link(computer.server, "PC")
        val thief = user("mallory")
        val scan3 = async { third.waitForScan() }
        thief.engine.link(third.text)
        scan3.await()
        assertEquals(thief.name, third.username)
        assertEquals(LinkRefused.Why.DISTURBED, assertFailsWith<LinkRefused> { phone.engine.link(third.text) }.why)
    }
}
