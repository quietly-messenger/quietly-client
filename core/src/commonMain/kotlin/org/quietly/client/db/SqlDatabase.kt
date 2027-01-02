package org.quietly.client.db

/**
 * One open, encrypted SQLite database (docs/v2/CLIENT_SECURITY.md §2). A thin layer over the
 * platform's library: SQLCipher on Android, SQLite3 Multiple Ciphers in its SQLCipher mode on desktop.
 *
 * Calls block and may come from any thread; they are run one after another.
 * Arguments are null, Long, Int, Boolean (stored as 0 or 1), String or ByteArray.
 */
interface SqlDatabase : AutoCloseable {
    /** Runs one statement and returns the number of rows it changed. */
    fun execute(sql: String, vararg args: Any?): Int

    /** Runs one INSERT and returns the row id, or -1 if the row was ignored. */
    fun insert(sql: String, vararg args: Any?): Long

    fun <T> query(sql: String, vararg args: Any?, map: (Row) -> T): List<T>

    /**
     * Runs [block] in one transaction. It is on disk when this returns (`synchronous = FULL`).
     * A nested call joins the outer transaction; if it fails, the outer one cannot commit any more.
     */
    fun <T> transaction(block: () -> T): T

    /** Moves the write-ahead log into the database and empties it, so that deleted text does not stay there. Waits for the end of a transaction. */
    fun checkpoint()
}

interface Row {
    fun isNull(column: Int): Boolean
    fun long(column: Int): Long
    fun text(column: Int): String
    fun blob(column: Int): ByteArray
}

fun Row.int(column: Int): Int = long(column).toInt()
fun Row.bool(column: Int): Boolean = long(column) != 0L
fun Row.longOrNull(column: Int): Long? = if (isNull(column)) null else long(column)
fun Row.textOrNull(column: Int): String? = if (isNull(column)) null else text(column)
fun Row.blobOrNull(column: Int): ByteArray? = if (isNull(column)) null else blob(column)

/** The key does not open the file, or the file is damaged. */
class DatabaseKeyException(message: String) : Exception(message)

/** A statement or a commit failed. Everything since the transaction began is undone. */
class DatabaseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Opens databases; implemented per platform. */
fun interface SqlDatabases {
    /** Opens or creates the file at [path] with the raw 32-byte [key]. The caller may wipe [key] afterwards. */
    fun open(path: String, key: ByteArray): SqlDatabase
}
