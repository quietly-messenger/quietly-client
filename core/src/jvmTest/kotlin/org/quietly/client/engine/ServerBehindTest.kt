package org.quietly.client.engine

import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import org.quietly.client.crypto.CodeKind
import org.quietly.client.db.int
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A server that is set back to an old backup and has lost its journal, too (PROTOCOL.md §14.2). Needs the database of
 * the test server in QUIETLY_TEST_DATABASE, to take away what the server has learned.
 */
class ServerBehindTest {
    private val users = mutableListOf<TestUser>()
    private val database: String? = System.getenv("QUIETLY_TEST_DATABASE")

    @BeforeTest
    fun needsDatabase() = assumeTrue("QUIETLY_TEST_DATABASE is not set", testServer != null && database != null)

    private val copies = mutableListOf<String>()

    @AfterTest
    fun close() {
        Upkeep.listRefresh = Rules.LIST_REFRESH
        users.forEach { it.close() }
        if (copies.isNotEmpty()) sql("DROP TABLE " + copies.joinToString())
    }

    private fun sql(text: String): String {
        val p = ProcessBuilder("psql", database!!, "-At", "-v", "ON_ERROR_STOP=1", "-c", text).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        check(p.waitFor() == 0) { out }
        return out
    }

    private val tables = listOf("accounts", "account_devices", "manifest_prekeys", "identity_resets")

    /** Remembers the account as it is now, and returns what puts the server back to this. */
    private fun backup(user: String): () -> Unit {
        val name = "b" + user.filter(Char::isLetterOrDigit)
        copies += tables.map { "${name}_$it" }
        sql(tables.joinToString(";") { "CREATE TABLE ${name}_$it AS SELECT * FROM $it WHERE user_id = '$user'" })
        return { sql("BEGIN; DELETE FROM accounts WHERE user_id = '$user'; DELETE FROM identity_resets WHERE user_id = '$user';" + tables.joinToString(";") { "INSERT INTO $it SELECT * FROM ${name}_$it" } + "; COMMIT") }
    }

    private fun version(user: String) = sql("SELECT list_version FROM accounts WHERE user_id = '$user'").toInt()
    private fun user(prefix: String) = TestUser(TestUser.name(prefix)).register().also(users::add)

    private fun TestUser.reaches(other: TestUser, text: String) {
        engine.send(other.engine.me, text)
        other.waitFor(text) { text in other.texts(engine.me) }
    }

    private fun friends(): Pair<TestUser, TestUser> {
        val a = user("alice").online()
        val b = user("bob").online()
        a.startChat(b.name)
        a.engine.send(b.engine.me, "hi")
        b.waitFor("the request") { b.engine.store.requests().firstOrNull() }
        b.engine.accept(a.engine.me)
        b.reaches(a, "hello")
        return a to b
    }

    private fun comeBack(old: TestUser, newKeys: Boolean): TestUser {
        val code = old.engine.recoveryCode!!
        old.offline()
        val a = TestUser(old.name).also(users::add).open()
        runBlocking {
            val r = a.entrance().checkRecovery(a.server, old.name, code)
            if (newKeys) a.entrance().reset(a.db, a.server, r) else a.entrance().restore(a.db, a.server, r, emptySet())
        }
        a.load().online()
        a.waitFor("the connection") { a.engine.connection.value == Connection.ONLINE && a.db.query("SELECT count(*) FROM manifests WHERE upload IS NOT NULL") { it.int(0) }.single() == 0 }
        return a
    }

    @Test
    fun aListAndATokenAreSentAgain() {
        val (a, b) = friends()
        val back = backup(a.engine.me)
        a.offline()
        Upkeep.listRefresh = 0
        a.restart().online()
        a.waitFor("a new list") { version(a.engine.me) > 1 }
        Upkeep.listRefresh = Rules.LIST_REFRESH
        a.offline()
        val newest = version(a.engine.me)
        back()
        assertEquals(1, version(a.engine.me))
        a.restart().online()
        a.waitFor("the list is back") { version(a.engine.me) >= newest }
        b.reaches(a, "still there?")
        a.reaches(b, "yes")
        // The prekeys that the server gives out are new ones.
        a.waitFor("new prekeys") { sql("SELECT manifest_id FROM account_devices WHERE user_id = '${a.engine.me}'").toInt() == a.db.query("SELECT max(id) FROM manifests") { it.int(0) }.single() }
        assertNull(a.engine.trouble.value)
    }

    @Test
    fun aNewMainDeviceIsPutBackInItsPlace() {
        val (old, b) = friends()
        val back = backup(old.engine.me)
        val a = comeBack(old, newKeys = false)
        val newest = version(a.engine.me)
        a.offline()
        back()
        assertEquals(1, version(a.engine.me))
        a.online()
        a.waitFor("the list is back") { version(a.engine.me) == newest }
        a.startChat(b.name)
        a.reaches(b, "it is me")
        b.reaches(a, "I know")
        assertNull(a.engine.trouble.value)
    }

    @Test
    fun newAccountKeysAreNotLost() {
        val (old, b) = friends()
        val back = backup(old.engine.me)
        val a = comeBack(old, newKeys = true)
        // And once more, on the device itself. The server has to hear of both.
        val first = a.engine.recoveryCode!!
        a.offline()
        runBlocking { a.engine.resetKeys() }
        a.online()
        a.waitFor("the second reset") { sql("SELECT count(*) FROM identity_resets WHERE user_id = '${a.engine.me}'") == "2" }
        val newest = version(a.engine.me)
        a.offline()
        back()
        assertEquals("0", sql("SELECT count(*) FROM identity_resets WHERE user_id = '${a.engine.me}'"))
        a.online()
        a.waitFor("the new keys are back") { version(a.engine.me) == newest }
        a.startChat(b.name)
        a.reaches(b, "new keys")
        b.reaches(a, "I see")
        assertNull(a.engine.trouble.value)
        // The old codes are worth nothing again.
        for (code in listOf(old.engine.recoveryCode!!, first)) {
            val e = kotlin.runCatching { runBlocking { a.entrance().checkRecovery(a.server, a.name, code) } }.exceptionOrNull()
            assertTrue(e is RecoveryRefused, e.toString())
        }
        assertTrue(a.entrance().codeOk(CodeKind.RECOVERY, a.engine.recoveryCode!!))
    }

    /** The server has forgotten the computer, and the phone is gone: what the computer knows and the code are enough. */
    @Test
    fun aComputerTakesOverAlthoughTheServerHasForgottenIt() {
        val (phone, b) = friends()
        val back = backup(phone.engine.me)
        val pc = phone.linked()
        pc.waitFor("the connection") { pc.engine.connection.value == Connection.ONLINE }
        val code = phone.engine.recoveryCode!!
        phone.offline()
        pc.offline()
        back()
        pc.online()
        Thread.sleep(2000)
        runBlocking { pc.engine.becomeMain(pc.engine.checkRecovery(code), emptySet()) }
        pc.engine.reconnect()
        pc.waitFor("the server to know the computer alone") { sql("SELECT string_agg(device_id::text, ',') FROM account_devices WHERE user_id = '${pc.engine.me}'") == pc.engine.deviceId.toString() }
        pc.reaches(b, "from the computer")
        b.reaches(pc, "I see")
        assertEquals(code, pc.engine.recoveryCode)
        assertNull(pc.engine.trouble.value)
    }

    /** An old copy of the phone has linked another computer since, under the id that ours had. */
    @Test
    fun aStrangersDeviceWithTheIdOfOursGoesAndOursIsLinkedAgain() {
        val (phone, b) = friends()
        val back = backup(phone.engine.me)
        phone.offline()
        phone.db.close()
        val copy = Files.createTempDirectory("quietly-old")
        Files.copy(phone.folder.resolve("q.db"), copy.resolve("q.db"))
        phone.open().load().online()
        phone.linked().offline()
        val ours = phone.engine.myDevices().map { it.id }
        phone.offline()
        back()
        val old = TestUser(phone.name, copy).open().load().online().also(users::add)
        old.linked().offline()
        assertEquals(ours, old.engine.myDevices().map { it.id })
        old.offline()
        phone.restart().online()
        phone.waitFor("a list without it") { sql("SELECT string_agg(device_id::text, ',') FROM account_devices WHERE user_id = '${phone.engine.me}'") == "1" }
        phone.waitFor("the same list here") { phone.engine.myDevices().map { it.id } == listOf(1) }
        b.reaches(phone, "which one are you?")
        phone.reaches(b, "the real one")
        assertNull(phone.engine.trouble.value)
    }

    private fun TestUser.linked(): TestUser {
        val phone = this
        val pc = TestUser(name).open().also(users::add)
        runBlocking {
            val new = pc.entrance().link(pc.server, "ПК")
            val scanned = async { new.waitForScan() }
            val main = phone.engine.link(new.text)
            scanned.await()
            val done = async { new.finish(pc.db) }
            main.confirm()
            done.await()
        }
        pc.load().online()
        pc.waitFor("the connection") { pc.engine.connection.value == Connection.ONLINE }
        return pc
    }

    /** What was registered with the server for one device is registered again. */
    @Test
    fun theDeviceNoticesThatTheServerForgot() {
        val a = user("alice").online()
        a.waitFor("the connection") { a.engine.connection.value == Connection.ONLINE }
        val back = backup(a.engine.me)
        a.restart().online()
        a.waitFor("the connection") { a.engine.connection.value == Connection.ONLINE }
        assertEquals(0, a.engine.serverForgot)
        a.offline()
        back()
        a.restart().online()
        a.waitFor("the connection") { a.engine.connection.value == Connection.ONLINE }
        assertEquals(1, a.engine.serverForgot)
    }

    /** An account that the server has lost entirely cannot be repaired, and the app says so and deletes nothing. */
    @Test
    fun aLostAccountKeepsItsMessages() {
        val (a, b) = friends()
        a.offline()
        val back = backup(a.engine.me)
        sql("DELETE FROM accounts WHERE user_id = '${a.engine.me}'")
        a.online()
        a.waitFor("the warning") { a.engine.trouble.value == Trouble.REMOVED }
        assertEquals(listOf("hi", "hello"), a.texts(b.engine.me).filter { it in setOf("hi", "hello") }.sortedDescending())
        back()
        a.engine.reconnect()
        a.reaches(b, "back again")
    }
}
