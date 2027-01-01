package org.quietly.client.db

import android.database.Cursor
import android.database.sqlite.SQLiteException
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SQLiteStatement
import java.io.File

/** Android: SQLCipher, opened with the raw key and never with a passphrase. */
class AndroidDatabase private constructor(private val db: SQLiteDatabase) : LockedDatabase() {
    companion object : SqlDatabases {
        init {
            System.loadLibrary("sqlcipher")
        }

        private val HEX = "0123456789abcdef".toByteArray()

        override fun open(path: String, key: ByteArray): SqlDatabase {
            require(key.size == 32) { "the database key must be 32 bytes" }
            // SQLCipher takes the characters x'…' with 64 hex digits as the key itself. Kept in an array that can be wiped.
            val raw = ByteArray(67)
            raw[0] = 'x'.code.toByte()
            raw[1] = '\''.code.toByte()
            key.forEachIndexed { i, b ->
                raw[2 + 2 * i] = HEX[(b.toInt() shr 4) and 15]
                raw[3 + 2 * i] = HEX[b.toInt() and 15]
            }
            raw[66] = '\''.code.toByte()
            val db = try {
                // The error handler does nothing: the default one deletes a file that it takes for damaged.
                SQLiteDatabase.openOrCreateDatabase(File(path), raw, null, { _, _ -> }, null)
            } catch (e: SQLiteException) {
                throw DatabaseKeyException("the key does not open this database")
            }
            return AndroidDatabase(db).apply {
                try {
                    configure()
                } catch (e: Exception) {
                    db.close()
                    throw e
                }
            }
        }
    }

    override fun isSqlError(e: RuntimeException) = e is android.database.SQLException

    private fun <T> prepared(sql: String, args: Array<out Any?>, block: (SQLiteStatement) -> T): T = db.compileStatement(sql).use { s ->
        args.forEachIndexed { i, a ->
            when (a) {
                null -> s.bindNull(i + 1)
                is Long -> s.bindLong(i + 1, a)
                is Int -> s.bindLong(i + 1, a.toLong())
                is Boolean -> s.bindLong(i + 1, if (a) 1 else 0)
                is String -> s.bindString(i + 1, a)
                is ByteArray -> s.bindBlob(i + 1, a)
                else -> throw IllegalArgumentException("unsupported argument ${a::class}")
            }
        }
        block(s)
    }

    override fun rawExecute(sql: String, args: Array<out Any?>): Int {
        // The library follows transactions itself, to keep them on one connection.
        when (sql) {
            "BEGIN IMMEDIATE" -> db.beginTransactionNonExclusive()
            "COMMIT" -> {
                db.setTransactionSuccessful()
                db.endTransaction()
            }
            "ROLLBACK" -> if (db.inTransaction()) db.endTransaction()
            else -> return prepared(sql, args) { it.executeUpdateDelete() }
        }
        return 0
    }

    override fun rawInsert(sql: String, args: Array<out Any?>): Long = prepared(sql, args) { it.executeInsert() }

    override fun <T> rawQuery(sql: String, args: Array<out Any?>, map: (Row) -> T): List<T> {
        val bound = Array(args.size) { i ->
            when (val a = args[i]) {
                is Int -> a.toLong()
                is Boolean -> if (a) 1L else 0L
                else -> a
            }
        }
        return db.query(sql, bound).use { c ->
            val row = CursorRow(c)
            buildList { while (c.moveToNext()) add(map(row)) }
        }
    }

    private class CursorRow(private val c: Cursor) : Row {
        override fun isNull(column: Int) = c.isNull(column)
        override fun long(column: Int) = c.getLong(column)
        override fun text(column: Int): String = c.getString(column)
        override fun blob(column: Int): ByteArray = c.getBlob(column)
    }

    override fun rawClose() = db.close()
}
