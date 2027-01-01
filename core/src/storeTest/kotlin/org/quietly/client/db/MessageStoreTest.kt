package org.quietly.client.db

import org.junit.After
import org.junit.Test
import java.io.File
import java.security.SecureRandom
import java.text.Normalizer
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MessageStoreTest {
    private val folder = testFolder()
    private val path = File(folder, "store.db").path
    private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private var db = testDatabases.open(path, key)
    private var store = newStore()
    private var n = 0

    private fun newStore() = MessageStore(db) { Normalizer.normalize(it, Normalizer.Form.NFC) }

    private val me = "me"
    private val olena = "olena-id"
    private val taras = "taras-id"

    init {
        store.addContact(olena, "olena_k", ContactState.ACCEPTED, 1)
        store.addContact(taras, "t_bilyk", ContactState.ACCEPTED, 2)
    }

    @After
    fun cleanUp() {
        db.close()
        folder.deleteRecursively()
    }

    private fun reopen() {
        db.close()
        db = testDatabases.open(path, key)
        store = newStore()
    }

    private fun receive(from: String, text: String, ts: Long = 1000L + n) =
        store.add(from, MessageRef(from, "in${n++}"), MessageKind.TEXT, text, ts, ts)!!

    private fun send(to: String, text: String, ts: Long = 1000L + n) =
        store.add(to, MessageRef(me, "out${n++}"), MessageKind.TEXT, text, ts, status = MessageStatus.SENDING)!!

    private fun found(text: String, filter: SearchFilter = SearchFilter.ALL, chat: String? = null) =
        store.search(text, filter, chat).map { it.message.body }

    @Test
    fun chatListShowsTheLastMessageAndWhatIsUnread() {
        receive(olena, "one")
        receive(olena, "two")
        send(taras, "hello")
        receive(olena, "three")
        var chats = store.chats()
        assertEquals(listOf("olena_k", "t_bilyk"), chats.map { it.contact.username })
        assertEquals("three", chats[0].last?.body)
        assertEquals(3, chats[0].unread)
        assertEquals(0, chats[1].unread)

        store.markRead(olena, store.page(olena)[1].id)
        assertEquals(1, store.chats()[0].unread)
        store.markRead(olena, 1) // never goes back
        assertEquals(1, store.chats()[0].unread)
        send(olena, "answer")
        assertEquals(0, store.chats()[0].unread)
        reopen()
        chats = store.chats()
        assertEquals("answer", chats[0].last?.body)
        assertTrue(chats[0].last!!.outgoing)
    }

    @Test
    fun aRepeatedMessageIsIgnored() {
        val ref = MessageRef(olena, "same")
        assertNotNull(store.add(olena, ref, MessageKind.TEXT, "first", 1, 1))
        assertNull(store.add(olena, ref, MessageKind.TEXT, "second", 2, 2))
        // Another author may pick the same id.
        assertNotNull(store.add(taras, MessageRef(taras, "same"), MessageKind.TEXT, "third", 3, 3))
        assertEquals("first", store.message(ref)?.body)
    }

    @Test
    fun pagesGoBackInTime() {
        repeat(200) { receive(olena, "m$it") }
        val last = store.page(olena, limit = 50)
        assertEquals((150..199).map { "m$it" }, last.map { it.body })
        val earlier = store.page(olena, before = last.first().id, limit = 50)
        assertEquals((100..149).map { "m$it" }, earlier.map { it.body })
        assertEquals(50, store.since(olena, last.first().id).size)
    }

    @Test
    fun searchFindsUkrainianByTheBeginningOfWords() {
        receive(olena, "Здаємо КВАРТИРУ біля метро")
        receive(olena, "Їжак прийшов")
        receive(olena, "Іжак з помилкою")
        receive(olena, "Мій йогурт")
        receive(taras, "Квартира, але інша; ціна: 100%")
        assertEquals(listOf<String?>("Квартира, але інша; ціна: 100%", "Здаємо КВАРТИРУ біля метро"), found("кварт"))
        assertEquals(listOf<String?>("Їжак прийшов"), found("їжа"))
        assertEquals(listOf<String?>("Їжак прийшов"), found("ї\u0438".replace("\u0438", "ж")))
        assertEquals(listOf<String?>("Їжак прийшов"), found("\u0456\u0308жак"), "ї typed as two code points")
        assertEquals(emptyList(), found("иогурт"))
        assertEquals(listOf<String?>("Здаємо КВАРТИРУ біля метро"), found("метро квар"))
        assertEquals(listOf<String?>("Квартира, але інша; ціна: 100%"), found("кварт", chat = taras))
        assertEquals(emptyList(), found("вартира"), "only the beginning of a word counts")
    }

    @Test
    fun textWrittenInTwoCodePointsIsFoundByOne() {
        receive(olena, "\u0456\u0308жак")
        assertEquals(1, found("їжак").size)
    }

    @Test
    fun whatLooksLikeQuerySyntaxIsJustText() {
        receive(olena, "ціна \"100\" OR більше * (разом) NEAR body:тест")
        for (q in listOf("\"", "*", "OR", "(", "NEAR", "body:", "\"100\"", "a\"b", "-", "'", "; DROP TABLE messages", "^ціна", "{body}")) {
            found(q) // must not throw
        }
        assertEquals(1, found("OR").size)
        assertEquals(1, found("body:тест").size)
        assertEquals(emptyList(), found("body:ціна тесто"))
        assertEquals(emptyList(), found("   "))
    }

    @Test
    fun searchFollowsEditsAndDeletions() {
        val id = receive(olena, "зустріч о п'ятій")
        store.edit(id, 1, "зустріч о шостій", 5)
        assertEquals(emptyList(), found("п'ятій"))
        assertEquals(1, found("шостій").size)
        assertEquals(listOf("зустріч о п'ятій"), store.edits(id).map { it.body })

        val reply = store.add(olena, MessageRef(me, "r"), MessageKind.TEXT, "ок", 9, reply = Reply(store.message(id)!!.ref, "зустріч о шостій"))!!
        store.erase(id)
        assertEquals(emptyList(), found("шостій"))
        val gone = store.message(id)!!
        assertTrue(gone.deleted)
        assertNull(gone.body)
        assertEquals(0, store.edits(id).size)
        assertEquals("", store.message(reply)!!.reply!!.quote, "the quote of a deleted message goes too")
        assertNull(store.add(olena, gone.ref, MessageKind.TEXT, "зустріч", 1, 1), "a repeat must not bring it back")
        db.query("INSERT INTO search (search) VALUES ('integrity-check') RETURNING rowid") { }
    }

    @Test
    fun deletedTextLeavesTheFile() {
        // Encryption would hide it from this test, so look at the pages through the database itself.
        val id = receive(olena, "одноразовий пароль абракадабра")
        store.erase(id)
        val left = db.query("SELECT count(*) FROM search WHERE search MATCH ?", "\"абракадабра\"") { it.int(0) }.single()
        assertEquals(0, left)
        val segments = db.query("SELECT block FROM search_data") { it.blob(0).decodeToString() }
        assertFalse(segments.any { "абракадабра" in it }, "the index must not keep a deleted word")
        assertEquals(0, File("$path-wal").length())
    }

    @Test
    fun hidingCanBeTakenBack() {
        val id = receive(olena, "секрет")
        receive(olena, "далі")
        store.hide(id)
        assertEquals(listOf<String?>("далі"), store.page(olena).map { it.body })
        assertEquals(emptyList(), found("секрет"))
        store.unhide(id)
        assertEquals(1, found("секрет").size)
        store.hide(id)
        assertEquals(emptyList(), store.purgeHidden())
        store.unhide(id)
        assertEquals(1, store.page(olena).size)
        assertEquals(emptyList(), found("секрет"))
    }

    @Test
    fun theLastReactionWins() {
        val id = receive(olena, "гарно")
        assertTrue(store.react(id, me, "👍", 10))
        assertFalse(store.react(id, me, "❤️", 5), "an older one that came late")
        assertTrue(store.react(id, olena, "😂", 7))
        assertEquals(setOf(Reaction(me, "👍"), Reaction(olena, "😂")), store.message(id)!!.reactions.toSet())
        assertTrue(store.react(id, me, null, 11))
        assertFalse(store.react(id, me, "👍", 10), "a late repeat must not undo the removal")
        assertEquals(listOf(Reaction(olena, "😂")), store.message(id)!!.reactions)
    }

    @Test
    fun statusOnlyMovesForward() {
        val id = send(olena, "привіт")
        store.advance(id, MessageStatus.DELIVERED, 50)
        store.advance(id, MessageStatus.SENT, 60)
        val m = store.message(id)!!
        assertEquals(MessageStatus.DELIVERED, m.status)
        assertEquals(50, m.serverAtMs)
        store.setStatus(id, MessageStatus.FAILED)
        store.advance(id, MessageStatus.SENDING)
        assertEquals(MessageStatus.SENDING, store.message(id)!!.status)
    }

    @Test
    fun photosAndFilesAreFoundAndCleanedUp() {
        fun image(p: Int, file: String?) = Attachment(p, AttachmentKind.IMAGE, AttachmentState.READY, 100, "image/jpeg", width = 4, height = 3, thumb = byteArrayOf(1), file = file)
        val album = store.add(olena, MessageRef(olena, "p"), MessageKind.MEDIA, "з літа", 1, 1, attachments = listOf(image(0, "a"), image(1, "b")))!!
        store.add(
            taras, MessageRef(taras, "f"), MessageKind.MEDIA, null, 2, 2,
            attachments = listOf(Attachment(0, AttachmentKind.FILE, AttachmentState.WAITING, 9, "application/pdf", name = "Договір оренди.pdf")),
        )
        receive(taras, "дивись https://quietly.example/x")
        assertEquals(2, store.message(album)!!.attachments.size)
        assertEquals(1, store.search("", SearchFilter.PHOTOS).size)
        assertEquals(1, store.search("літ", SearchFilter.PHOTOS).size)
        assertEquals(1, store.search("догов", SearchFilter.ALL).size, "file names are searched too")
        assertEquals(1, store.search("", SearchFilter.FILES).size)
        assertEquals(1, store.search("", SearchFilter.LINKS).size)
        assertEquals(0, store.search("").size)
        store.setAttachmentState(store.search("", SearchFilter.FILES).single().message.id, 0, AttachmentState.READY, "c")
        assertEquals(setOf("a", "b", "c"), store.attachmentFiles())
        assertEquals(listOf("a", "b"), store.erase(album).sorted())
        assertEquals(listOf("c"), store.clearChat(taras))
        assertEquals(emptyList(), store.page(taras))
        assertEquals(emptySet(), store.attachmentFiles())
    }

    @Test
    fun requestsStayApart() {
        store.addContact("stranger", "andrii_velo", ContactState.REQUEST, 3)
        store.add("stranger", MessageRef("stranger", "1"), MessageKind.TEXT, "ваш велосипед готовий", 1, 1)
        assertEquals(1, store.requests().size)
        assertEquals(2, store.chats().size)
        assertEquals(emptyList(), found("велосипед"))
        store.setContactState("stranger", ContactState.ACCEPTED)
        assertEquals(1, found("велосипед").size)
        store.deleteContact("stranger")
        assertNull(store.contact("stranger"))
        assertEquals(emptyList(), found("велосипед"))
    }

    @Test
    fun namesDraftsAndSettingsAreKept() {
        store.rename(olena, " Олена ")
        store.setDraft(olena, "недописане")
        store.setMuted(olena, true)
        store.setVerified(olena, 77)
        store.setSetting("theme", "dark")
        reopen()
        val c = store.contact(olena)!!
        assertEquals("Олена", c.displayName)
        assertEquals("недописане", c.draft)
        assertTrue(c.muted)
        assertEquals(77, c.verifiedAtMs)
        assertEquals("dark", store.setting("theme"))
        store.setDraft(olena, "  ")
        store.rename(olena, "")
        store.setSetting("theme", null)
        assertEquals("olena_k", store.contact(olena)!!.displayName)
        assertNull(store.contact(olena)!!.draft)
        assertNull(store.setting("theme"))
    }

    @Test
    fun newerDataIsNotTouched() {
        db.execute("PRAGMA user_version = 99")
        assertFailsWith<DatabaseException> { newStore() }
    }

    @Test
    fun tenThousandMessagesStaySearchable() {
        db.transaction { repeat(10_000) { receive(if (it % 2 == 0) olena else taras, "повідомлення номер $it про справи") } }
        val t = System.nanoTime()
        assertEquals(1, found("9999").size)
        assertEquals(200, found("повідом").size)
        store.page(olena)
        store.chats()
        val ms = (System.nanoTime() - t) / 1_000_000
        assertTrue(ms < 3_000, "took $ms ms")
    }
}
