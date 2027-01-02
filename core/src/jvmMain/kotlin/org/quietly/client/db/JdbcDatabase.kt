package org.quietly.client.db

import org.sqlite.SQLiteErrorCode
import org.sqlite.SQLiteException
import org.sqlite.mc.SQLiteMCSqlCipherConfig
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException

/** Desktop: SQLite3 Multiple Ciphers through JDBC, using the SQLCipher 4 file format. */
class JdbcDatabase private constructor(private val connection: Connection) : LockedDatabase() {
    companion object : SqlDatabases {
        override fun open(path: String, key: ByteArray): SqlDatabase {
            require(key.size == 32) { "the database key must be 32 bytes" }
            val file = Path.of(path).toAbsolutePath()
            if (!Files.exists(file)) createPrivately(file)
            val connection = try {
                SQLiteMCSqlCipherConfig.getV4Defaults().withRawUnsaltedKey(key.copyOf()).build().createConnection("jdbc:sqlite:$file")
            } catch (e: SQLiteException) {
                if (e.resultCode == SQLiteErrorCode.SQLITE_NOTADB) throw DatabaseKeyException("the key does not open this database")
                throw DatabaseException(e.message ?: "cannot open the database", e)
            }
            return JdbcDatabase(connection).apply {
                try {
                    configure()
                } catch (e: Exception) {
                    connection.close()
                    throw e
                }
            }
        }

        /** SQLite gives the log files the same permissions as the database file. */
        private fun createPrivately(file: Path) {
            if ("posix" in file.fileSystem.supportedFileAttributeViews()) {
                Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
            } else {
                Files.createFile(file)
            }
        }
    }

    // Sessions and messages use the same few dozen statements over and over.
    private val statements = object : LinkedHashMap<String, PreparedStatement>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, PreparedStatement>): Boolean =
            (size > 64).also { if (it) eldest.value.close() }
    }

    private fun prepared(sql: String, args: Array<out Any?>): PreparedStatement {
        val s = statements.getOrPut(sql) { connection.prepareStatement(sql) }
        s.clearParameters()
        args.forEachIndexed { i, a ->
            when (a) {
                null -> s.setNull(i + 1, java.sql.Types.NULL)
                is Long -> s.setLong(i + 1, a)
                is Int -> s.setLong(i + 1, a.toLong())
                is Boolean -> s.setLong(i + 1, if (a) 1 else 0)
                is String -> s.setString(i + 1, a)
                is ByteArray -> s.setBytes(i + 1, a)
                else -> throw IllegalArgumentException("unsupported argument ${a::class}")
            }
        }
        return s
    }

    override fun rawExecute(sql: String, args: Array<out Any?>): Int {
        if (args.isEmpty()) return connection.createStatement().use { it.executeUpdate(sql) }
        return prepared(sql, args).executeUpdate()
    }

    override fun rawInsert(sql: String, args: Array<out Any?>): Long {
        if (prepared(sql, args).executeUpdate() == 0) return -1
        return rawQuery("SELECT last_insert_rowid()", emptyArray()) { it.long(0) }.single()
    }

    override fun <T> rawQuery(sql: String, args: Array<out Any?>, map: (Row) -> T): List<T> {
        if (sql.startsWith("PRAGMA")) {
            return connection.createStatement().use { s -> if (s.execute(sql)) s.resultSet.use { read(it, map) } else emptyList() }
        }
        return prepared(sql, args).executeQuery().use { read(it, map) }
    }

    private fun <T> read(r: ResultSet, map: (Row) -> T): List<T> {
        val row = object : Row {
            override fun isNull(column: Int) = r.getObject(column + 1) == null
            override fun long(column: Int) = r.getLong(column + 1)
            override fun text(column: Int): String = r.getString(column + 1) ?: throw SQLException("column $column is NULL")
            override fun blob(column: Int): ByteArray = r.getBytes(column + 1) ?: throw SQLException("column $column is NULL")
        }
        return buildList { while (r.next()) add(map(row)) }
    }

    override fun rawClose() {
        statements.values.forEach { it.close() }
        statements.clear()
        connection.close()
    }
}
