package org.quietly.app

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.quietly.app.core.Answer
import org.quietly.app.core.Conversation
import org.quietly.app.core.MessageItem
import org.quietly.app.core.MessageStatus
import org.quietly.app.core.Note
import org.quietly.app.core.PhotoState
import org.quietly.app.core.Pick
import org.quietly.app.core.PinAnswer
import org.quietly.app.core.PinKind
import org.quietly.app.core.Problem
import org.quietly.app.core.Registration
import org.quietly.app.core.ScanResult
import org.quietly.app.core.SearchKind
import org.quietly.app.core.Stage
import org.quietly.client.api.AddressRule
import org.quietly.client.crypto.JnaLibrary
import org.quietly.client.lock.Stretch
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.exists
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

private val server: String? = System.getenv("QUIETLY_TEST_SERVER")
private val weak = Stretch(16 * 1024, 1, 1)
private val crypto by lazy { JnaLibrary.load() }

private class TestDevice(folder: Path) : DesktopDevice(folder) {
    override val addressRule = AddressRule { true }
    var saved: ByteArray? = null
    val notified = AtomicInteger()
    override suspend fun savePhoto(name: String, mime: String, write: (OutputStream) -> Unit) = true.also { saved = ByteArrayOutputStream().also(write).toByteArray() }
    override suspend fun saveFile(name: String, mime: String, write: (OutputStream) -> Unit) = savePhoto(name, mime, write)
    override fun notifyNewMessage() {
        notified.incrementAndGet()
    }
}

/** The whole app without its windows: everything the screens can ask for, on a real server. */
private class Person(val name: String, val folder: Path = Files.createTempDirectory("quietly-app").resolve("data")) {
    val device = TestDevice(folder)
    val core = RealCore(device, crypto, weak, weak).also { it.start() }

    fun <T> waitFor(what: String, seconds: Int = 20, f: () -> T?): T = runBlocking {
        repeat(seconds * 20) {
            val r = f()
            if (r != null && r != false) return@runBlocking r
            delay(50)
        }
        fail("$name waited in vain for: $what")
    }

    fun register(): Person = runBlocking {
        waitFor("the start") { core.stage.value == Stage.Welcome }
        assertEquals(Answer.Ok(Registration.OPEN), core.entry.askServer(server!!))
        assertEquals(Answer.Ok(Unit), core.entry.register(server, name, null))
        protect()
        this@Person
    }

    suspend fun protect() {
        assertTrue(core.lock.setPassphrase(PHRASE))
        assertTrue(core.lock.setPin(PIN, PinKind.TEXT))
        core.entry.finish()
        assertIs<Stage.Open>(core.stage.value)
    }

    /** Opens the chat the way the screen does. */
    fun talk(id: String): Conversation = core.conversation(id).also { c -> waitFor<Any>("the chat") { c.messages.value.takeIf { it.loaded } } }
    fun Conversation.items() = messages.value.items.filter { it.note == null }
    fun find(c: Conversation, what: String, f: (MessageItem) -> Boolean) = waitFor(what) { c.messages.value.items.lastOrNull(f) }

    /** Ends the process as far as a test can, and starts a new one with the same files. */
    fun restart(): Person {
        runBlocking { core.lock.lockNow() }
        waitFor("the lock") { core.stage.value !is Stage.Open }
        return Person(name, folder)
    }

    companion object {
        const val PHRASE = "one two three four"
        const val PIN = "482913"
        private val n = AtomicInteger()
        fun name(prefix: String) = "${prefix}_${java.lang.Long.toString(System.currentTimeMillis(), 36)}${n.incrementAndGet()}"
    }
}

class RealCoreTest {
    private val people = mutableListOf<Person>()
    private fun person(prefix: String) = Person(Person.name(prefix)).register().also(people::add)

    @BeforeTest
    fun needsServer() = assumeTrue("QUIETLY_TEST_SERVER is not set", server != null)

    @AfterTest
    fun close() = people.forEach { runBlocking { it.core.eraseDevice() } }

    private fun friends(): Triple<Person, Person, Pair<String, String>> = runBlocking {
        val a = person("olena")
        val b = person("denys")
        val found = assertIs<Answer.Ok<org.quietly.app.core.FoundUser>>(a.core.findUser("@" + b.name.uppercase())).value
        assertFalse(found.known)
        val ab = assertIs<Answer.Ok<String>>(a.core.startChat(found)).value
        val talk = a.talk(ab)
        assertEquals(Note.WAITING_FOR_ACCEPT, talk.messages.value.items.single().note)
        assertTrue(a.core.chats.value!!.single { it.id == ab }.waiting)
        talk.send("Привіт! 🙂", null)
        val request = b.waitFor("the request") { b.core.chats.value?.firstOrNull { it.request } }
        assertEquals(a.name, request.name)
        assertEquals(1, request.unread)
        b.core.acceptRequest(request.id)
        a.find(talk, "the line that they accepted") { it.note == Note.ACCEPTED }
        a.waitFor("no waiting") { a.core.chats.value!!.none { it.waiting } }
        a.find(talk, "delivery") { it.status == MessageStatus.DELIVERED }
        Triple(a, b, ab to request.id)
    }

    private fun pick(name: String, image: Boolean, bytes: ByteArray) = Pick(name, image) { take ->
        bytes.asList().chunked(10_000).forEach { take(it.toByteArray()) }
        true
    }

    @Test
    fun twoPeopleWithPhotosFilesSearchAndARestart() = runBlocking<Unit> {
        val (a, b, ids) = friends()
        val (ab, ba) = ids
        val at = a.talk(ab)
        val bt = b.talk(ba)
        val hello = b.find(bt, "the first message") { it.text == "Привіт! 🙂" }
        bt.send("Їдемо в Карпати?", hello.id)
        val question = a.find(at, "the answer") { it.text == "Їдемо в Карпати?" }
        assertEquals("Привіт! 🙂", question.quote!!.message!!.text)
        assertEquals(true, question.quote!!.mine)
        at.react(question.id, "👍")
        b.find(bt, "a reaction") { m -> m.reactions.singleOrNull()?.let { it.emoji == "👍" && !it.mine } == true }
        at.react(question.id, "👍")
        b.find(bt, "no reaction") { it.text == "Їдемо в Карпати?" && it.reactions.isEmpty() }

        // Photos: two, one of them with the data of the camera, and a file.
        val first = a.core.prepare(pick("IMG_1.jpg", true, withExif(testPhoto(3000, 2000), 6)))!!
        val second = a.core.prepare(pick("IMG_2.png", true, testPhoto(640, 480, org.jetbrains.skia.EncodedImageFormat.PNG)))!!
        val paper = a.core.prepare(pick("Квитки.pdf", false, ByteArray(70_000) { (it % 251).toByte() }))!!
        assertNotNull(first.preview)
        assertTrue(paper.asFile && paper.photoSize == null && paper.fileSize == 70_000L)
        at.sendPrepared(listOf(first, second, paper), "Дивись", null)
        val album = b.find(bt, "photos") { m -> m.photos.size == 2 && m.photos.all { it.state == PhotoState.READY } }
        assertEquals("Дивись", album.text)
        assertEquals(1365 to 2048, album.photos[0].width to album.photos[0].height)
        assertNotNull(b.core.blurred(album.photos[0]))
        assertTrue(b.core.picture(album.photos[0], 300)!!.width >= 300)
        assertTrue(b.core.savePhoto(album.photos[0]))
        assertFalse(String(b.device.saved!!, Charsets.ISO_8859_1).contains("SERIAL-77"))
        val file = b.find(bt, "the file") { it.file != null }
        assertEquals("Квитки.pdf", file.file!!.name)
        assertEquals(PhotoState.ON_SERVER, file.file!!.state)
        bt.download(file.id)
        val here = b.find(bt, "the file on this device") { it.file?.state == PhotoState.READY }
        assertTrue(b.core.saveFile(here.file!!))
        assertContentEquals(ByteArray(70_000) { (it % 251).toByte() }, b.device.saved)
        a.find(at, "delivery") { it.file != null && it.status == MessageStatus.DELIVERED }

        // Search
        assertEquals(listOf("Їдемо в Карпати?"), b.core.search("карпат", SearchKind.ALL).hits.map { it.message.text })
        assertEquals(1, b.core.search(a.name.take(8), SearchKind.PHOTOS).hits.size)
        assertEquals(1, b.core.search("квитки", SearchKind.FILES).hits.size)
        assertEquals(listOf(ba), b.core.search(a.name.take(8), SearchKind.ALL).chats.map { it.id })

        // Edit, delete for me and take it back, delete for both.
        val mine = a.find(at, "my text") { it.text == "Привіт! 🙂" }
        at.edit(mine.id, "Вітаю! 🙂")
        b.find(bt, "the edit") { it.text == "Вітаю! 🙂" && it.editedAtMs != null }
        bt.delete(hello.id, forBoth = false)
        b.waitFor("it is hidden") { bt.messages.value.items.none { it.id == hello.id } }
        bt.undoDelete(hello.id)
        b.find(bt, "it is back") { it.id == hello.id }
        at.delete(album.let { m -> a.find(at, "the album") { it.photos.size == m.photos.size }.id }, forBoth = true)
        b.find(bt, "a deleted album") { it.id == album.id && it.deleted && it.photos.isEmpty() }

        // B restarts and goes on.
        b.core.visible = false
        val again = b.restart().also(people::add)
        again.waitFor("the passphrase") { again.core.stage.value == Stage.NeedPassphrase(false) }
        assertEquals(PinAnswer.WRONG, again.core.lock.openWithPassphrase("wrong words here"))
        at.send("Поки ти спав", null)
        assertEquals(PinAnswer.OK, again.core.lock.openWithPassphrase(Person.PHRASE))
        val t = again.talk(ba)
        again.find(t, "what came meanwhile") { it.text == "Поки ти спав" }
        again.waitFor("a notification") { again.device.notified.get() > 0 }
        t.send("Я тут", null)
        a.find(at, "the answer") { it.text == "Я тут" }
        assertEquals(1, a.core.chats.value!!.single().unread)
        at.read()
        a.waitFor<Any>("nothing unread") { a.core.chats.value!!.single().unread == 0 }
    }

    @Test
    fun thePinLocksAndTheOtherOneErases() = runBlocking<Unit> {
        val (a, b, ids) = friends()
        a.core.lock.lockNow()
        a.waitFor("the lock") { a.core.stage.value == Stage.Locked }
        assertNull(a.core.chats.value)
        b.talk(ids.second).send("ти де?", null)
        assertEquals(PinAnswer.WRONG, a.core.lock.unlock("111111"))
        assertEquals(1, a.core.lock.state.value.wrong)
        assertEquals(PinAnswer.OK, a.core.lock.unlock(Person.PIN))
        a.find(a.talk(ids.first), "the text from when it was locked") { it.text == "ти де?" }

        a.core.lock.setDuress("135790", "erase everything now")
        assertTrue(a.core.security.value.duress)
        assertFalse(a.core.lock.setPin("135790", PinKind.TEXT))
        a.core.lock.lockNow()
        a.waitFor("the lock") { a.core.stage.value == Stage.Locked }
        assertTrue(a.folder.exists())
        assertEquals(PinAnswer.ERASED, a.core.lock.unlock("135790"))
        assertEquals(Stage.Welcome, a.core.stage.value)
        assertFalse(a.folder.exists())
        val again = Person(a.name, a.folder)
        again.waitFor("a new installation") { again.core.stage.value == Stage.Welcome }

        // Five wrong PINs lead back to the passphrase.
        b.core.lock.lockNow()
        b.waitFor("the lock") { b.core.stage.value == Stage.Locked }
        repeat(4) { assertEquals(PinAnswer.WRONG, b.core.lock.unlock("000000")) }
        assertEquals(PinAnswer.LOCKED, b.core.lock.unlock("000000"))
        assertEquals(Stage.NeedPassphrase(true), b.core.stage.value)
        assertEquals(PinAnswer.OK, b.core.lock.openWithPassphrase(Person.PHRASE))
    }

    @Test
    fun theRecoveryCodeBringsTheUsernameBack() = runBlocking<Unit> {
        for (newKeys in listOf(false, true)) {
            val (a, b, ids) = friends()
            val code = a.core.recoveryCode()
            assertEquals(34, code.length)
            assertFalse(a.core.security.value.codeSaved)
            assertEquals(listOf(7), a.core.checkRecoveryGroups(code.substring(8, 12), "0000"))
            assertEquals(emptyList(), a.core.checkRecoveryGroups(code.substring(8, 12), code.substring(24, 28)))
            assertTrue(a.core.security.value.codeSaved)
            a.core.lock.lockNow()

            val c = Person(a.name).also(people::add)
            c.waitFor("the start") { c.core.stage.value == Stage.Welcome }
            assertEquals(Answer.No(Problem.CODE_OTHER_USER), c.core.entry.checkRecovery(server, b.name, code))
            val offer = assertIs<Answer.Ok<org.quietly.app.core.RestoreOffer>>(c.core.entry.checkRecovery(server, a.name, code)).value
            assertEquals(1 to 0, offer.oldPhone to offer.linked.size)
            assertEquals(Answer.Ok(Unit), if (newKeys) c.core.entry.restoreWithNewKeys() else c.core.entry.restore(emptySet()))
            c.protect()
            assertEquals(newKeys, c.core.recoveryCode() != code)
            val found = assertIs<Answer.Ok<org.quietly.app.core.FoundUser>>(c.core.findUser(b.name)).value
            val cb = assertIs<Answer.Ok<String>>(c.core.startChat(found)).value
            c.talk(cb).send("це знову я", null)
            val t = b.talk(ids.second)
            b.find(t, "the text", ) { it.text == "це знову я" }
            b.find(t, "a line") { it.note == if (newKeys) Note.KEYS_CHANGED_UNVERIFIED else Note.DEVICE_ADDED }
            t.send("вітаю", null)
            c.find(c.talk(cb), "the answer") { it.text == "вітаю" }
        }
    }

    @Test
    fun safetyNumbersCodesAndBlocking() = runBlocking<Unit> {
        val (a, b, ids) = friends()
        val x = a.core.safetyNumber(ids.first)!!
        assertEquals(12, x.groups.size)
        assertEquals(x.groups, b.core.safetyNumber(ids.second)!!.groups)
        val raw = String(b.core.session!!.engine.safetyNumber(ids.second)!!.qr, Charsets.ISO_8859_1)
        assertEquals(ScanResult.NOT_OURS, a.core.scanned("https://example.org", ids.first))
        assertEquals(ScanResult.VERIFIED, a.core.scanned(raw, null))
        a.waitFor("the mark") { a.core.chats.value!!.single().verifiedAtMs != null }

        val c = person("carol")
        val code = Codes.contact(Codes.Contact(c.core.session!!.engine.host, c.name, c.core.session!!.engine.fingerprint()))
        val forged = Codes.contact(Codes.Contact(c.core.session!!.engine.host, c.name, ByteArray(32)))
        assertEquals(ScanResult.DIFFERENT, a.core.scanned(forged, null))
        assertEquals(1, a.core.chats.value!!.size)
        assertEquals(ScanResult.VERIFIED, a.core.scanned(code, null))
        a.waitFor("the new chat") { a.core.chats.value!!.any { it.username == c.name && it.verifiedAtMs != null } }

        // A stranger who is blocked leaves nothing behind.
        val cb = assertIs<Answer.Ok<String>>(c.core.startChat(assertIs<Answer.Ok<org.quietly.app.core.FoundUser>>(c.core.findUser(b.name)).value)).value
        c.talk(cb).send("купи слона", null)
        val request = b.waitFor("the request") { b.core.chats.value?.firstOrNull { it.request } }
        b.core.setBlocked(request.id, true)
        b.waitFor("it is gone") { b.core.chats.value!!.none { it.id == request.id } }
        assertEquals(Answer.No(Problem.YOURSELF), b.core.findUser(b.name))
        assertEquals(Answer.No(Problem.NOT_FOUND), b.core.findUser("nobody_at_all_1"))
        assertEquals(Answer.Ok(Unit), c.core.deleteAccount())
        assertEquals(Stage.Welcome, c.core.stage.value)
        assertEquals(Answer.No(Problem.NOT_FOUND), a.core.findUser(c.name))
    }

    @Test
    fun registrationProblems() = runBlocking<Unit> {
        val a = person("olena")
        val p = Person(a.name).also(people::add)
        p.waitFor("the start") { p.core.stage.value == Stage.Welcome }
        assertEquals(Answer.No(Problem.TAKEN), p.core.entry.register(server!!, a.name, null))
        assertEquals(Answer.No(Problem.NETWORK), p.core.entry.askServer("http://localhost:1"))
        assertEquals(Answer.Ok(Unit), p.core.entry.register(server, Person.name("other"), null))
        p.protect()
    }
}
