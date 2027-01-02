package org.quietly.client.db

import org.junit.After
import org.junit.Test
import java.io.File
import java.security.SecureRandom
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Runs on desktop and, from the same source, on an Android device. */
class SqlDatabaseTest {
    private val folder = testFolder()
    private val path = File(folder, "test.db").path
    private val key = ByteArray(32).also { SecureRandom().nextBytes(it) }

    @After
    fun cleanUp() {
        folder.deleteRecursively()
    }

    private fun open(k: ByteArray = key) = testDatabases.open(path, k)

    @Test
    fun everyTypeComesBackAsItWent() {
        open().use { db ->
            db.execute("CREATE TABLE t (a, b, c, d, e)")
            assertEquals(1, db.insert("INSERT INTO t VALUES (?, ?, ?, ?, ?)", Long.MAX_VALUE, 7, "Їжак 🙂", byteArrayOf(0, -1, 127), null))
            db.insert("INSERT INTO t (a, b) VALUES (?, ?)", true, false)
            val first = db.query("SELECT a, b, c, d, e FROM t WHERE c = ?", "Їжак 🙂") { r ->
                assertEquals(Long.MAX_VALUE, r.long(0))
                assertEquals(7, r.int(1))
                assertEquals("Їжак 🙂", r.text(2))
                assertContentEquals(byteArrayOf(0, -1, 127), r.blob(3))
                assertTrue(r.isNull(4))
                assertEquals(null, r.textOrNull(4))
            }
            assertEquals(1, first.size)
            assertEquals(1, db.query("SELECT count(*) FROM t WHERE a = ? AND b = ?", 1L, 0L) { it.int(0) }.single())
            assertEquals(2, db.execute("UPDATE t SET e = ?", "x"))
        }
    }

    @Test
    fun onlyTheRightKeyOpensIt() {
        open().use { it.execute("CREATE TABLE secret (x)") }
        assertFailsWith<DatabaseKeyException> { open(ByteArray(32)) }
        assertFailsWith<IllegalArgumentException> { open(ByteArray(16)) }
        assertTrue(File(path).length() > 0, "a wrong key must not destroy the file")
        open().use { assertEquals(0, it.query("SELECT * FROM secret") { }.size) }
    }

    @Test
    fun nothingReadableReachesTheDisk() {
        val marker = "дуже помітний рядок"
        open().use { db ->
            db.execute("CREATE TABLE t (x)")
            db.insert("INSERT INTO t VALUES (?)", marker)
            // While the database is open the text may also be in the write-ahead log.
            for (f in folder.listFiles()!!) assertFalse(f.readBytes().decodeToString().contains(marker), f.name)
            assertFalse(File(path).readBytes().decodeToString().startsWith("SQLite format 3"))
            db.checkpoint()
            assertEquals(0, File("$path-wal").length(), "the log must be empty after a checkpoint")
        }
    }

    @Test
    fun aFailedTransactionLeavesNothing() {
        open().use { db ->
            db.execute("CREATE TABLE t (x INTEGER PRIMARY KEY)")
            assertFailsWith<IllegalStateException> {
                db.transaction {
                    db.insert("INSERT INTO t VALUES (1)")
                    error("stop")
                }
            }
            // A nested failure that the outer code swallows must still undo everything.
            assertFailsWith<DatabaseException> {
                db.transaction {
                    db.insert("INSERT INTO t VALUES (2)")
                    runCatching { db.transaction { error("inner") } }
                }
            }
            assertFailsWith<DatabaseException> {
                db.transaction {
                    db.insert("INSERT INTO t VALUES (3)")
                    db.insert("INSERT INTO t VALUES (3)")
                }
            }
            assertEquals(0, db.query("SELECT x FROM t") { it.long(0) }.size)
            db.transaction { db.transaction { db.insert("INSERT INTO t VALUES (4)") } }
            assertEquals(listOf(4L), db.query("SELECT x FROM t") { it.long(0) })
        }
        open().use { assertEquals(listOf(4L), it.query("SELECT x FROM t") { r -> r.long(0) }) }
    }

    @Test
    fun aClosedDatabaseRefusesWork() {
        val db = open()
        db.close()
        db.close()
        assertFailsWith<DatabaseException> { db.execute("CREATE TABLE t (x)") }
        assertFailsWith<DatabaseException> { db.transaction { } }
    }

    @Test
    fun manyThreadsTakeTurns() {
        open().use { db ->
            db.execute("CREATE TABLE t (x INTEGER)")
            db.insert("INSERT INTO t VALUES (?)", 0)
            val threads = List(4) {
                Thread {
                    repeat(25) {
                        db.transaction {
                            val n = db.query("SELECT x FROM t") { it.long(0) }.single()
                            db.execute("UPDATE t SET x = ?", n + 1)
                        }
                    }
                }.apply { start() }
            }
            threads.forEach { it.join() }
            assertEquals(100, db.query("SELECT x FROM t") { it.int(0) }.single())
        }
    }
}
