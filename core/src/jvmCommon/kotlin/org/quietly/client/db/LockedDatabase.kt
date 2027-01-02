package org.quietly.client.db

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** What both drivers share: one caller at a time, nested transactions, and the settings of CLIENT_SECURITY.md §2. */
abstract class LockedDatabase : SqlDatabase {
    private val lock = ReentrantLock()
    private var depth = 0
    private var broken = false
    private var checkpointDue = false
    private var closed = false

    protected abstract fun rawExecute(sql: String, args: Array<out Any?>): Int
    protected abstract fun rawInsert(sql: String, args: Array<out Any?>): Long
    protected abstract fun <T> rawQuery(sql: String, args: Array<out Any?>, map: (Row) -> T): List<T>
    protected abstract fun rawClose()

    /** Call once after the key is set. Throws if the key is wrong or a setting did not take effect. */
    protected fun configure() {
        try {
            rawQuery("SELECT count(*) FROM sqlite_master", emptyArray()) { it.long(0) }
        } catch (e: Exception) {
            throw DatabaseKeyException("the key does not open this database")
        }
        pragma("journal_mode = WAL", "journal_mode", "wal")
        pragma("synchronous = FULL", "synchronous", "2")
        pragma("secure_delete = ON", "secure_delete", "1")
        pragma("foreign_keys = ON", "foreign_keys", "1")
        pragma("temp_store = MEMORY", "temp_store", "2")
        // Without this, a checkpoint leaves old pages in the log file until they are overwritten.
        pragma("journal_size_limit = 0", "journal_size_limit", "0")
    }

    private fun pragma(set: String, name: String, expected: String) {
        rawQuery("PRAGMA $set", emptyArray()) { }
        val now = rawQuery("PRAGMA $name", emptyArray()) { it.text(0) }.firstOrNull()
        check(now.equals(expected, ignoreCase = true)) { "PRAGMA $name is $now instead of $expected" }
    }

    override fun execute(sql: String, vararg args: Any?): Int = locked { rawExecute(sql, args) }

    override fun insert(sql: String, vararg args: Any?): Long = locked { rawInsert(sql, args) }

    override fun <T> query(sql: String, vararg args: Any?, map: (Row) -> T): List<T> = locked { rawQuery(sql, args, map) }

    override fun <T> transaction(block: () -> T): T = lock.withLock {
        open()
        if (depth > 0) {
            depth++
            try {
                return block()
            } catch (e: Throwable) {
                broken = true
                throw e
            } finally {
                depth--
            }
        }
        wrap { rawExecute("BEGIN IMMEDIATE", emptyArray()) }
        depth = 1
        broken = false
        val result = try {
            block()
        } catch (e: Throwable) {
            depth = 0
            rollback()
            throw e
        }
        depth = 0
        if (broken) {
            rollback()
            throw DatabaseException("a part of this transaction failed")
        }
        try {
            rawExecute("COMMIT", emptyArray())
        } catch (e: Exception) {
            rollback()
            throw DatabaseException("the commit failed", e)
        }
        if (checkpointDue) checkpoint()
        result
    }

    override fun checkpoint(): Unit = locked {
        // Only possible between transactions, so the one that is running does it at its end.
        if (depth > 0) {
            checkpointDue = true
            return
        }
        checkpointDue = false
        rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", emptyArray()) { }
    }

    override fun close(): Unit = lock.withLock {
        if (closed) return
        check(depth == 0) { "close inside a transaction" }
        closed = true
        rawClose()
    }

    private fun rollback() {
        try {
            rawExecute("ROLLBACK", emptyArray())
        } catch (e: Exception) {
            // SQLite already rolled back by itself, for example when the disk is full.
        }
    }

    private fun open() {
        if (closed) throw DatabaseException("the database is closed")
    }

    private inline fun <T> locked(block: () -> T): T = lock.withLock {
        open()
        wrap(block)
    }

    private inline fun <T> wrap(block: () -> T): T = try {
        block()
    } catch (e: java.sql.SQLException) {
        throw DatabaseException(e.message ?: "database error", e)
    } catch (e: RuntimeException) {
        if (isSqlError(e)) throw DatabaseException(e.message ?: "database error", e) else throw e
    }

    /** True for the driver's own unchecked exceptions. */
    protected open fun isSqlError(e: RuntimeException): Boolean = false
}
