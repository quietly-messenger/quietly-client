package org.quietly.client.engine

import org.junit.Assume.assumeTrue
import org.quietly.client.db.Attachment
import org.quietly.client.db.AttachmentKind
import org.quietly.client.db.AttachmentState
import org.quietly.client.db.Message
import org.quietly.client.db.MessageStatus
import org.quietly.client.db.int
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Photos and files between two people over a real server. */
class MediaTest {
    private val users = mutableListOf<TestUser>()

    @BeforeTest
    fun needsServer() = assumeTrue("QUIETLY_TEST_SERVER is not set", testServer != null)

    @AfterTest
    fun close() = users.forEach { it.close() }

    private fun user(prefix: String) = TestUser(TestUser.name(prefix)).register().also(users::add)

    private fun friends(): Pair<TestUser, TestUser> {
        val a = user("alice").online()
        val b = user("bob").online()
        val chat = a.startChat(b.name)
        a.engine.send(chat, "hi")
        b.waitFor("the request") { b.engine.store.requests().firstOrNull() }
        b.engine.accept(a.engine.me)
        a.waitFor("the token") { a.engine.store.contact(chat)!!.answered }
        b.waitFor("the token") { b.engine.store.contact(a.engine.me)!!.answered }
        return a to b
    }

    private fun photo(bytes: ByteArray) = Parcel(AttachmentKind.IMAGE, bytes.size.toLong(), "image/jpeg", width = 4, height = 3, thumb = ByteArray(25) { 7 }) { it(bytes) }
    private fun file(name: String, bytes: ByteArray) = Parcel(AttachmentKind.FILE, bytes.size.toLong(), "application/pdf", name = name) { take -> bytes.asList().chunked(1000).forEach { take(it.toByteArray()) } }
    private fun TestUser.content(a: Attachment): ByteArray? = ByteArrayOutputStream().let { out -> if (engine.open(a) { out.write(it) }) out.toByteArray() else null }
    private fun TestUser.media(chat: String): Message? = messages(chat).lastOrNull { it.attachments.isNotEmpty() }
    private fun TestUser.ready(chat: String) = waitFor("photos") { media(chat)?.takeIf { m -> m.attachments.all { it.state == AttachmentState.READY } } }

    @Test
    fun anAlbumWithACaptionAndAReply() {
        val (a, b) = friends()
        val pictures = listOf(Random.nextBytes(700_000), Random.nextBytes(20), Random.nextBytes(90_000))
        val before = a.messages(b.engine.me).first()
        val id = a.engine.send(b.engine.me, pictures.map(::photo), "Карпати 🏔", replyTo = before.id)
        // The sender can look at them at once.
        assertContentEquals(pictures[0], a.content(a.engine.store.message(id)!!.attachments[0]))
        val m = b.ready(a.engine.me)
        assertEquals("Карпати 🏔", m.body)
        assertEquals("hi", m.reply!!.quote)
        assertEquals(3, m.attachments.size)
        for ((i, p) in m.attachments.withIndex()) {
            assertContentEquals(pictures[i], b.content(p))
            assertEquals(AttachmentKind.IMAGE, p.kind)
            assertEquals(4 to 3, p.width to p.height)
            assertEquals(25, p.thumb!!.size)
            assertNull(p.name)
            assertTrue(p.expiresAtMs!! > System.currentTimeMillis() + 30L * 24 * 3600 * 1000)
        }
        a.waitFor("delivered") { a.engine.store.message(id)!!.status == MessageStatus.DELIVERED }
        // What lies on the disk is not the photo.
        for (u in listOf(a, b)) for (name in u.vault.names()) {
            val bytes = Files.readAllBytes(u.folder.resolve("files").resolve(name))
            assertFalse(pictures.any { p -> bytes.toString(Charsets.ISO_8859_1).contains(p.copyOf(16).toString(Charsets.ISO_8859_1)) })
        }
    }

    @Test
    fun aFileComesOnlyWhenItIsAskedFor() {
        val (a, b) = friends()
        val bytes = Random.nextBytes(1_500_000)
        a.engine.send(b.engine.me, listOf(file("../Договір\u202Efdp.exe", bytes)), null)
        val m = b.waitFor("the file") { b.media(a.engine.me) }
        Thread.sleep(1500)
        assertEquals(AttachmentState.WAITING, b.media(a.engine.me)!!.attachments.single().state)
        assertEquals("_Договірfdp.exe", m.attachments.single().name)
        b.engine.download(m.id)
        assertContentEquals(bytes, b.content(b.ready(a.engine.me).attachments.single()))
        assertTrue(b.engine.store.search("договір").isNotEmpty())
    }

    @Test
    fun anUploadGoesOnAfterARestart() {
        var (a, b) = friends()
        val sent = AtomicInteger()
        a.engineLine.block = { it.url.encodedPath.contains("/parts/") && sent.incrementAndGet() > 3 }
        val bytes = Random.nextBytes(3_000_000)
        val id = a.engine.send(b.engine.me, listOf(photo(bytes)), null)
        a.waitFor("a part") { sent.get() > 3 }
        val done = a.waitFor("progress") { a.engine.store.message(id)!!.attachments.single().moved.takeIf { it > 0 } }
        assertEquals(3L * 512 * 1024, done)
        assertEquals(MessageStatus.SENDING, a.engine.store.message(id)!!.status)
        a = a.restart()
        val again = AtomicInteger()
        a.engineLine.block = {
            if (it.url.encodedPath.contains("/parts/")) again.incrementAndGet()
            false
        }
        a.online()
        assertContentEquals(bytes, b.content(b.ready(a.engine.me).attachments.single()))
        assertEquals(3, again.get(), "the parts that the server had were sent again")
    }

    @Test
    fun aDownloadGoesOnWhereItStopped() {
        var (a, b) = friends()
        b.offline()
        val bytes = Random.nextBytes(2_000_000)
        val id = a.engine.send(b.engine.me, listOf(photo(bytes)), null)
        a.waitFor("sent") { a.engine.store.message(id)!!.status == MessageStatus.SENT }
        b.engineLine.block = { it.url.encodedPath.endsWith("/attachments") }
        b.online()
        val m = b.waitFor("the message") { b.media(a.engine.me) }
        b.waitFor("the first try") { b.engine.store.message(m.id)!!.attachments.single().file }
        b.offline()
        // Half of it was already there when the connection broke.
        val name = b.engine.store.message(m.id)!!.attachments.single().file!!
        val object_ = a.engine.store.message(id)!!.attachments.single().file!!
        val half = a.vault.read(object_, 0, 1_000_000)
        b.vault.append(name).use { it.write(half) }
        val ranges = mutableListOf<String?>()
        b = b.restart()
        b.engineLine.block = {
            if (it.url.encodedPath.endsWith("/attachments")) ranges += it.headers["Range"]
            false
        }
        b.online()
        assertContentEquals(bytes, b.content(b.ready(a.engine.me).attachments.single()))
        assertEquals<List<String?>>(listOf("bytes=1000000-"), ranges)
    }

    @Test
    fun damagedBytesAreNotAPhoto() {
        val (a, b) = friends()
        b.offline()
        val bytes = Random.nextBytes(1_000_000)
        val id = a.engine.send(b.engine.me, listOf(photo(bytes)), null)
        a.waitFor("sent") { a.engine.store.message(id)!!.status == MessageStatus.SENT }
        b.engineLine.block = { it.url.encodedPath.endsWith("/attachments") }
        b.online()
        val m = b.waitFor("the message") { b.media(a.engine.me) }
        val name = b.waitFor("the first try") { b.engine.store.message(m.id)!!.attachments.single().file }
        b.offline()
        b.vault.append(name).use { it.write(ByteArray(500_000)) }
        b.engineLine.block = { false }
        b.online()
        b.waitFor("failure") { b.engine.store.message(m.id)!!.attachments.single().state == AttachmentState.FAILED }
        assertTrue(b.vault.names().isEmpty())
        // Asking again starts from the beginning.
        b.engine.download(m.id)
        assertContentEquals(bytes, b.content(b.ready(a.engine.me).attachments.single()))
    }

    @Test
    fun deletingTakesThePhotoFromBothSidesAndTheServer() {
        val (a, b) = friends()
        val id = a.engine.send(b.engine.me, listOf(photo(Random.nextBytes(50_000))), "x")
        val m = b.ready(a.engine.me)
        a.engine.deleteForBoth(id)
        b.waitFor("deletion") { b.engine.store.message(m.id)!!.deleted }
        b.waitFor("the file is gone") { b.vault.names().isEmpty() }
        assertTrue(a.vault.names().isEmpty())
        a.waitFor("the server is told") { a.db.query("SELECT count(*) FROM trash") { it.int(0) }.single() == 0 }
        val answer = kotlinx.coroutines.runBlocking {
            runCatching { b.server.download(org.quietly.client.crypto.Encoding.fromB64url(m.attachments.single().objectId!!), 0) { } }
        }
        assertEquals(404, (answer.exceptionOrNull() as org.quietly.client.api.ApiException).status)
    }

    @Test
    fun aPhotoThatTheServerDeletedIsExpired() {
        val (a, b) = friends()
        b.engineLine.block = { it.url.encodedPath.endsWith("/attachments") }
        val id = a.engine.send(b.engine.me, listOf(photo(Random.nextBytes(50_000))), null)
        val m = b.waitFor("the message") { b.media(a.engine.me) }
        val p = a.engine.store.message(id)!!.attachments.single()
        kotlinx.coroutines.runBlocking { a.server.deleteAttachment(org.quietly.client.crypto.Encoding.fromB64url(p.objectId!!), p.writeKey!!) }
        b.engineLine.block = { false }
        b.engine.download(m.id)
        b.waitFor("expired") { b.engine.store.message(m.id)!!.attachments.single().state == AttachmentState.EXPIRED }
    }

    @Test
    fun cancellingAnUpload() {
        val (a, b) = friends()
        a.engineLine.block = { it.url.encodedPath.contains("/parts/") }
        val id = a.engine.send(b.engine.me, listOf(photo(Random.nextBytes(900_000))), "never")
        a.waitFor("a place on the server") { a.engine.store.message(id)!!.attachments.single().objectId }
        a.engine.cancel(id)
        a.engineLine.block = { false }
        assertTrue(a.vault.names().isEmpty())
        a.engine.send(b.engine.me, "after")
        b.waitFor("the text") { "after" in b.texts(a.engine.me) }
        assertNull(b.media(a.engine.me))
    }

    @Test
    fun noPhotosFromStrangersAndLeftoversAreRemoved() {
        var a = user("alice")
        val b = user("bob").online()
        a.online()
        val chat = a.startChat(b.name)
        a.engine.send(chat, "hello")
        b.waitFor("the request") { b.engine.store.requests().firstOrNull() }
        // The screens do not offer it before they answered. Here it waits for the token.
        val id = a.engine.send(chat, listOf(photo(ByteArray(10))), null)
        Thread.sleep(1500)
        assertNull(a.engine.store.message(id)!!.attachments.single().objectId)
        b.engine.accept(a.engine.me)
        b.ready(a.engine.me)

        a.offline()
        a.vault.append("A".repeat(22)).use { it.write(ByteArray(5)) }
        a = a.restart()
        assertEquals(1, a.vault.names().size)
    }

    @Test
    fun aFileThatIsShorterThanItSaidIsNotSent() {
        val (a, b) = friends()
        assertFailsWith<Exception> { a.engine.send(b.engine.me, listOf(Parcel(AttachmentKind.FILE, 100, "a/b", "x") { it(ByteArray(99)) }), null) }
        assertTrue(a.vault.names().isEmpty())
        assertNull(a.media(b.engine.me))
    }

    @Test
    fun namesOfFiles() {
        assertEquals("file", Media.fileName(" .. "))
        assertEquals("a_b_c.txt", Media.fileName("a/b\\c.txt\n"))
        val long = Media.fileName("ї".repeat(300) + ".pdf")
        assertTrue(long.endsWith(".pdf") && long.encodeToByteArray().size <= 255)
    }
}
