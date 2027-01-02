package org.quietly.phonecheck

import android.content.Context
import com.sun.jna.Library
import com.sun.jna.Native
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.security.SecureRandom

private interface CryptoLib : Library {
    @Suppress("FunctionName")
    fun quietly_argon2id(
        out: ByteArray, outLen: Int, password: ByteArray, passwordLen: Int, salt: ByteArray, saltLen: Int,
        time: Int, memory: Int, threads: Byte,
    ): Int
}

/** The PIN hash and the encrypted database, with the settings of CLIENT_SECURITY.md §2 and §3.2. */
class LibraryChecks(private val context: Context, private val out: Results) {
    fun run() {
        try {
            argon2()
        } catch (e: Throwable) {
            out.put("30argon", Mark.BAD, "Argon2id: ${KeystoreChecks.describe(e)}")
        }
        try {
            database()
        } catch (e: Throwable) {
            out.put("31db", Mark.BAD, "База: ${KeystoreChecks.describe(e)}")
        }
    }

    private fun argon2() {
        val lib = Native.load("quietly_crypto", CryptoLib::class.java)
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val times = List(3) {
            val t = android.os.SystemClock.elapsedRealtime()
            val key = ByteArray(32)
            check(lib.quietly_argon2id(key, 32, "314159".toByteArray(), 6, salt, 16, 3, 64 * 1024, 1) == 0)
            android.os.SystemClock.elapsedRealtime() - t
        }
        out.put("30argon", Mark.OK, "Argon2id 64 МіБ: ${times.joinToString()} мс")
    }

    private fun database() {
        System.loadLibrary("sqlcipher")
        val file = File(context.noBackupFilesDir, "check.db")
        val all = listOf(file, File(file.path + "-wal"), File(file.path + "-shm"))
        all.forEach { it.delete() }
        val dek = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val bad = mutableListOf<String>()
        val db = open(file, dek)
        fun value(sql: String, vararg args: String) = db.rawQuery(sql, args).use { if (it.moveToFirst()) it.getString(0) else null }
        db.rawExecSQL("PRAGMA synchronous = FULL")
        db.rawExecSQL("PRAGMA secure_delete = ON")
        if (value("PRAGMA synchronous") != "2") bad += "synchronous"
        db.execSQL("CREATE VIRTUAL TABLE s USING fts5(body, tokenize = 'unicode61 remove_diacritics 0', prefix = '2 3')")
        db.execSQL("INSERT INTO s(s, rank) VALUES ('secure-delete', 1)")
        db.execSQL("INSERT INTO s VALUES (?)", arrayOf("Їжак орендував КВАРТИРУ у Львові"))
        for (q in listOf("кварт*", "їжа*", "львов*")) if (value("SELECT count(*) FROM s WHERE s MATCH ?", q) != "1") bad += "пошук $q"
        if (value("SELECT count(*) FROM s WHERE s MATCH ?", "іжак*") != "0") bad += "ї = і"
        val t = android.os.SystemClock.elapsedRealtime()
        for (i in 1..50) db.execSQL("INSERT INTO s VALUES (?)", arrayOf("Повідомлення номер $i"))
        val perCommit = (android.os.SystemClock.elapsedRealtime() - t) / 50.0
        val version = value("PRAGMA cipher_version")
        db.close()
        if (file.readBytes().decodeToString().contains("SQLite format 3")) bad += "файл не зашифрований"
        val opensWrong = try {
            open(file, ByteArray(32)).close()
            true
        } catch (e: Exception) {
            false
        }
        if (opensWrong) bad += "відкрилась чужим ключем"
        all.forEach { it.delete() }
        if (bad.isEmpty()) {
            out.put("31db", Mark.OK, "База SQLCipher $version, пошук українською; запис ${"%.1f".format(perCommit)} мс")
        } else {
            out.put("31db", Mark.BAD, "База: ${bad.joinToString()}")
        }
    }

    /** The 32-byte key itself, never a passphrase. */
    private fun open(file: File, dek: ByteArray): SQLiteDatabase {
        val raw = ("x'" + dek.joinToString("") { "%02x".format(it) } + "'").toByteArray()
        return SQLiteDatabase.openOrCreateDatabase(file, raw, null, null, null)
    }
}
