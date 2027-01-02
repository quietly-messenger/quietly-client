package org.quietly.app

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.quietly.app.core.Answer
import org.quietly.app.core.Conversation
import org.quietly.app.core.LinkOffer
import org.quietly.app.core.MessageItem
import org.quietly.app.core.NewDevice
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
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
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

private class TestDevice(folder: Path, override val phone: Boolean = false) : DesktopDevice(folder) {
    var pushKey: String? = null
    override fun hasPush() = true
    override fun startPush(key: String?) {
        pushKey = key
    }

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
private class Person(val name: String, val folder: Path = Files.createTempDirectory("quietly-app").resolve("data"), phone: Boolean = false) {
    val device = TestDevice(folder, phone)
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
            val contactCode = a.core.session!!.engine.let { Codes.contact(Codes.Contact(it.host, it.username, it.fingerprint())) }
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
            c.waitFor("the connection") { c.core.session!!.engine.connection.value == org.quietly.client.engine.Connection.ONLINE }
            // Before the friend's app has heard of the new keys: an old contact code fits what it knows, and still counts no more.
            assertEquals(if (newKeys) ScanResult.OLD_CODE else ScanResult.VERIFIED, b.core.scanned(contactCode, ids.second))
            if (!newKeys) b.core.clearVerification(ids.second)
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
        val raw = org.quietly.client.crypto.Encoding.b64url(b.core.session!!.engine.safetyNumber(ids.second)!!.qr)
        assertEquals(ScanResult.NOT_OURS, a.core.scanned("https://example.org", ids.first))
        assertEquals(ScanResult.VERIFIED, a.core.scanned(raw, null))
        a.waitFor("the mark") { a.core.chats.value!!.single().verifiedAtMs != null }

        val c = person("carol")
        val code = Codes.contact(Codes.Contact(c.core.session!!.engine.host, c.name, c.core.session!!.engine.fingerprint()))
        val forged = Codes.contact(Codes.Contact(c.core.session!!.engine.host, c.name, ByteArray(32)))
        assertEquals(ScanResult.OLD_CODE, a.core.scanned(forged, null))
        assertEquals(1, a.core.chats.value!!.size)
        assertEquals(ScanResult.VERIFIED, a.core.scanned(code, null))
        a.waitFor("the new chat") { a.core.chats.value!!.any { it.username == c.name && it.verifiedAtMs != null } }

        // In a chat, a code of somebody else does not count either, and numbers only as long as they are the chat's.
        val cc = a.core.chats.value!!.single { it.username == c.name }.id
        a.core.clearVerification(ids.first)
        assertEquals(ScanResult.OLD_CODE, a.core.scanned(code, ids.first))
        assertEquals(ScanResult.DIFFERENT, a.core.scanned(raw, cc))
        assertFalse(a.core.verify(ids.first, a.core.safetyNumber(cc)!!))
        a.waitFor("no mark") { a.core.chats.value!!.single { it.id == ids.first }.verifiedAtMs == null }
        assertTrue(a.core.verify(ids.first, x))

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

    /** An app like ntfy: gives out an address, and hands over what arrives there, decrypted as RFC 8291 says. */
    private class Distributor(val onMessage: (ByteArray) -> Unit) : AutoCloseable {
        private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        private val auth = ByteArray(16) { it.toByte() }
        private val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/up") { x ->
                val body = x.requestBody.readBytes()
                x.sendResponseHeaders(201, -1)
                x.close()
                onMessage(open(body))
            }
            start()
        }
        val url = "http://127.0.0.1:${http.address.port}/up"
        private val public = point(keys.public as ECPublicKey)
        val p256dh: String = b64(public)
        val secret: String = b64(auth)
        private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        private fun fixed(n: BigInteger) = n.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else ByteArray(32 - it.size) + it }
        private fun point(k: ECPublicKey) = byteArrayOf(4) + fixed(k.w.affineX) + fixed(k.w.affineY)
        private fun hmac(key: ByteArray, data: ByteArray) = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

        private fun open(body: ByteArray): ByteArray {
            val salt = body.copyOf(16)
            val theirs = body.copyOfRange(21, 21 + body[20])
            val spec = ECPublicKeySpec(ECPoint(BigInteger(1, theirs.copyOfRange(1, 33)), BigInteger(1, theirs.copyOfRange(33, 65))), (keys.public as ECPublicKey).params)
            val shared = KeyAgreement.getInstance("ECDH").run {
                init(keys.private)
                doPhase(KeyFactory.getInstance("EC").generatePublic(spec), true)
                generateSecret()
            }
            val one = byteArrayOf(1)
            val ikm = hmac(hmac(auth, shared), "WebPush: info\u0000".toByteArray() + public + theirs + one)
            val prk = hmac(salt, ikm)
            val key = hmac(prk, "Content-Encoding: aes128gcm\u0000".toByteArray() + one).copyOf(16)
            val nonce = hmac(prk, "Content-Encoding: nonce\u0000".toByteArray() + one).copyOf(12)
            val plain = Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                doFinal(body, 21 + body[20], body.size - 21 - body[20])
            }
            return plain.copyOf(plain.indexOfLast { it != 0.toByte() }) // without the padding and its mark
        }

        override fun close() = http.stop(0)
    }

    @Test
    fun aPhoneIsWokenThroughAPushAppOnceThatHasProvedToWork() = runBlocking<Unit> {
        val a = person("olena")
        val b = Person(Person.name("denys"), phone = true).register().also(people::add)
        assertTrue(b.core.waking.ownConnection)
        b.core.setPush(true)
        b.waitFor("the key of the server") { b.device.pushKey }
        assertTrue(b.core.waking.ownConnection) // until the other way works
        Distributor(b.core.waking::message).use { d ->
            b.core.waking.endpoint(d.url, d.p256dh, d.secret)
            b.waitFor("the activation") { !b.core.waking.ownConnection }
            b.core.visible = false
            b.core.lock.lockNow()
            b.waitFor("the lock") { b.core.stage.value == Stage.Locked }
            val chat = assertIs<Answer.Ok<String>>(a.core.startChat(assertIs<Answer.Ok<org.quietly.app.core.FoundUser>>(a.core.findUser(b.name)).value)).value
            a.talk(chat).send("привіт", null)
            b.waitFor("the notification", 50) { b.device.notified.get() == 1 }

            // Back to the own connection.
            assertEquals(PinAnswer.OK, b.core.lock.unlock(Person.PIN))
            b.core.setPush(false)
            assertTrue(b.core.waking.ownConnection)
            b.core.acceptRequest(b.waitFor("the request") { b.core.chats.value?.firstOrNull { it.request } }.id)
            a.find(a.talk(chat), "the line that they accepted") { it.note == Note.ACCEPTED }
            b.waitFor("the server to forget the endpoint") { b.core.session!!.store.setting("push") == "0" }
            Thread.sleep(1_000) // the server wakes again only after everything was acknowledged
            b.core.lock.lockNow()
            b.waitFor("the lock") { b.core.stage.value == Stage.Locked }
        }
        val before = b.device.notified.get()
        val socket = b.core.waking.socket()!!
        val job = launch(kotlinx.coroutines.Dispatchers.Default) { socket.run() }
        b.waitFor("the own connection") { socket.connected.value }
        a.talk(a.core.chats.value!!.single().id).send("ти тут?", null)
        // At once, or after 30 seconds if the server has not noticed yet that the app is closed (PROTOCOL.md §14.3).
        b.waitFor("the notification", 50) { b.device.notified.get() == before + 1 }
        job.cancel()

        // Nothing that arrives after erasing brings the small file back.
        b.core.eraseDevice()
        b.core.waking.endpointLost(retry = true)
        b.core.waking.message("""{"type":"activate","value":"x"}""".toByteArray())
        assertFalse(b.folder.exists())
        assertNull(b.core.waking.socket())
    }

    @Test
    fun aComputerJoinsAndTakesOverWhenThePhoneIsLost() = runBlocking<Unit> {
        val (phone, friend, ids) = friends()
        val chat = ids.first
        phone.core.rename(chat, "Друг")
        val pc = Person(phone.name).also(people::add)
        pc.waitFor("the start") { pc.core.stage.value == Stage.Welcome }
        val digits = kotlinx.coroutines.CompletableDeferred<String>()
        val linked = kotlinx.coroutines.CompletableDeferred<Unit>()
        val job = launch(kotlinx.coroutines.Dispatchers.Default) {
            pc.core.entry.waitForLink(server!!).collect { st ->
                when (st) {
                    is NewDevice.Code -> launch {
                        val offer = assertIs<Answer.Ok<LinkOffer>>(phone.core.linkScanned(st.text)).value
                        assertTrue(offer.deviceName.isNotBlank())
                        digits.complete(offer.digits)
                    }
                    is NewDevice.Digits -> {
                        assertEquals(digits.await(), st.digits)
                        assertEquals(phone.name, st.username)
                        launch { assertEquals(Answer.Ok(Unit), phone.core.linkConfirm(true)) }
                        pc.core.entry.linkConfirm(true)
                    }
                    NewDevice.Linked -> linked.complete(Unit)
                    is NewDevice.Failed -> fail("linking failed: ${st.why}")
                    NewDevice.Preparing -> {}
                }
            }
        }
        kotlinx.coroutines.withTimeout(60_000) { linked.await() }
        job.join()
        pc.protect()
        assertEquals(false, (pc.core.stage.value as Stage.Open).me.mainDevice)
        assertEquals("Друг", pc.waitFor("the contact") { pc.core.chats.value?.singleOrNull() }.name)
        val notice = phone.waitFor("the notice") { phone.core.linkedNotice.value }
        assertNotNull(notice.name)
        phone.core.closeLinkedNotice()
        phone.waitFor("no notice") { phone.core.linkedNotice.value == null }
        pc.talk(chat).send("З компʼютера", null)
        friend.find(friend.talk(ids.second), "the text") { it.text == "З компʼютера" }
        phone.waitFor("the copy") { phone.talk(chat).messages.value.items.any { it.text == "З компʼютера" && it.mine } }

        // The phone is gone. Its code makes the computer the main device.
        val code = phone.core.recoveryCode()
        assertIs<Answer.Ok<*>>(pc.core.entry.checkRecovery(null, null, code))
        assertEquals(Answer.Ok(Unit), pc.core.entry.restore(emptySet()))
        assertTrue((pc.core.stage.value as Stage.Open).me.mainDevice)
        phone.waitFor("the warning") { phone.core.trouble.value == org.quietly.app.core.Trouble.REMOVED }
        assertEquals(code, pc.core.recoveryCode())

        // And to be sure, new keys as well.
        assertEquals(Answer.Ok(Unit), pc.core.resetIdentity())
        assertTrue(pc.core.recoveryCode() != code)
        assertFalse(pc.core.security.value.codeSaved)
        pc.talk(chat).send("Нові ключі", null)
        friend.find(friend.talk(ids.second), "the text after the reset") { it.text == "Нові ключі" }
        friend.talk(ids.second).send("Бачу", null)
        pc.find(pc.talk(chat), "the answer") { it.text == "Бачу" }
        assertEquals(1, pc.core.devices.value.size)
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

    /** Needs a server that wants invites, and one of them: QUIETLY_TEST_INVITE=quietly-invite:localhost:8081#… */
    @Test
    fun anInviteWorksOnce() = runBlocking<Unit> {
        val link = System.getenv("QUIETLY_TEST_INVITE")
        assumeTrue("QUIETLY_TEST_INVITE is not set", link != null)
        val invite = Codes.invite(link!!)!!
        val a = Person(Person.name("olena")).also(people::add)
        a.waitFor("the start") { a.core.stage.value == Stage.Welcome }
        assertEquals(Answer.Ok(Registration.INVITE), a.core.entry.askServer(invite.server))
        assertTrue(a.core.entry.inviteOk(invite.code))
        assertFalse(a.core.entry.inviteOk(invite.code.reversed()))
        assertEquals(Answer.No(Problem.INVITE), a.core.entry.register(invite.server, a.name, null))
        assertEquals(Answer.Ok(Unit), a.core.entry.register(invite.server, a.name, invite.code))
        a.protect()
        val b = Person(Person.name("denys")).also(people::add)
        b.waitFor("the start") { b.core.stage.value == Stage.Welcome }
        assertEquals(Answer.No(Problem.INVITE), b.core.entry.register(invite.server, b.name, invite.code))
    }
}
