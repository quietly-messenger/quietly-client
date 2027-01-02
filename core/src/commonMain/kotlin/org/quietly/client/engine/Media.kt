package org.quietly.client.engine

import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.quietly.client.api.ApiException
import org.quietly.client.api.NewAttachment
import org.quietly.client.api.Server
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.CryptoException
import org.quietly.client.crypto.Encoding
import org.quietly.client.db.Attachment
import org.quietly.client.db.AttachmentKind
import org.quietly.client.db.AttachmentState
import org.quietly.client.db.Message
import org.quietly.client.db.MessageStatus
import org.quietly.client.db.MessageStore
import org.quietly.client.db.int
import org.quietly.client.db.longOrNull
import org.quietly.client.media.ThumbHash
import org.quietly.client.text.sanitizeForDisplay

/** The encrypted files of this device. Nothing that is readable without the database is ever written there. */
interface Vault {
    interface Out : AutoCloseable {
        fun write(piece: ByteArray)

        /** Returns once the bytes are on the disk. */
        fun finish()
    }

    /** 0 if there is no such file. */
    fun size(name: String): Long
    fun append(name: String): Out
    fun read(name: String, from: Long, size: Int): ByteArray
    fun delete(name: String)
    fun names(): List<String>
}

private class CutOff : Exception("the download ended early")

/** A photo or file to send. [pieces] hands over exactly [size] bytes. */
class Parcel(
    val kind: AttachmentKind,
    val size: Long,
    val mime: String,
    val name: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val thumb: ByteArray? = null,
    val pieces: (take: (ByteArray) -> Unit) -> Unit,
)

/**
 * Photos and files (PROTOCOL.md §10): encrypted once, kept encrypted, sent in parts and fetched in parts.
 * Like the [Sender], everything that is decided stands in the database first, so both directions go on after a restart.
 */
internal class Media(
    private val ledger: Ledger,
    private val store: MessageStore,
    private val people: People,
    private val crypto: Crypto,
    private val server: Server,
    private val vault: Vault,
    private val now: () -> Long,
    private val uploaded: () -> Unit,
) {
    private val db get() = ledger.db

    /** Files without a message are left over from a crash, or from a message that was deleted at the wrong moment. */
    fun tidy() {
        val used = store.attachmentFiles()
        vault.names().filter { it !in used }.forEach(vault::delete)
    }

    // ---- encrypting ----

    /** Encrypts into a file of its own. */
    fun lockAway(p: Parcel, position: Int): Attachment {
        val file = newId(crypto)
        try {
            val (key, digest) = crypto.encryptFile(p.size).use { stream ->
                vault.append(file).use { out ->
                    p.pieces { piece -> for (part in cut(piece)) out.write(stream.update(part)) }
                    val (rest, digest) = stream.finish()
                    out.write(rest)
                    out.finish()
                    stream.key to digest
                }
            }
            return Attachment(
                position, p.kind, AttachmentState.UPLOADING, p.size, p.mime, p.name, p.width, p.height, p.thumb,
                key = key, digest = digest, file = file, writeKey = crypto.random(32),
            )
        } catch (e: Throwable) {
            vault.delete(file)
            throw e
        }
    }

    private fun cut(piece: ByteArray) =
        if (piece.size <= PIECE) listOf(piece) else (piece.indices step PIECE).map { piece.copyOfRange(it, minOf(it + PIECE, piece.size)) }

    /** Hands the content on, piece by piece. It is complete only when this returns true. */
    fun unlock(a: Attachment, take: (ByteArray) -> Unit): Boolean {
        val file = a.file ?: return false
        val total = crypto.objectSize(a.size)
        if (vault.size(file) != total) return false
        return try {
            crypto.decryptFile(a.key!!, a.digest!!, a.size).use { stream ->
                var at = 0L
                while (at < total) {
                    val piece = vault.read(file, at, minOf(PIECE.toLong(), total - at).toInt())
                    at += piece.size
                    stream.update(piece).let { if (it.isNotEmpty()) take(it) }
                }
                stream.finish()
            }
            true
        } catch (e: CryptoException) {
            false
        }
    }

    // ---- pointers in messages ----

    private fun pointer(a: Attachment): JsonObject = buildJsonObject {
        put("k", if (a.kind == AttachmentKind.IMAGE) "img" else "file")
        put("id", a.objectId)
        put("key", Encoding.b64url(a.key!!))
        put("sha", Encoding.b64url(a.digest!!))
        put("size", a.size)
        put("exp", a.expiresAtMs)
        put("mime", a.mime)
        a.name?.let { put("name", it) }
        a.width?.let { put("w", it) }
        a.height?.let { put("h", it) }
        a.thumb?.let { put("th", Encoding.b64url(it)) }
    }

    /** What a contact sent, as far as it makes sense. Nothing is fetched here. */
    fun received(list: List<Incoming>, fetch: Boolean): List<Attachment> = list.take(MAX).mapNotNull { p ->
        val kind = when (p.text("k")) {
            "img" -> AttachmentKind.IMAGE
            "file" -> AttachmentKind.FILE
            else -> return@mapNotNull null
        }
        val id = p.bytes("id", 32) ?: return@mapNotNull null
        val size = p.number("size")?.takeIf { it in 1..MAX_SIZE } ?: return@mapNotNull null
        val side = { name: String -> p.number(name)?.takeIf { it in 1..100_000 }?.toInt() }
        Attachment(
            0, kind, if (fetch && automatic(kind, size)) AttachmentState.DOWNLOADING else AttachmentState.WAITING, size,
            mime = p.text("mime")?.takeIf { it.length <= 100 && MIME.matches(it) } ?: "application/octet-stream",
            name = if (kind == AttachmentKind.FILE) fileName(p.text("name").orEmpty()) else null,
            width = side("w"), height = side("h"),
            thumb = p.text("th")?.takeIf { it.length <= 44 }?.let {
                try {
                    Encoding.fromB64url(it)
                } catch (e: IllegalArgumentException) {
                    null
                }
            }?.takeIf { it.size <= ThumbHash.MAX_BYTES },
            expiresAtMs = p.number("exp")?.takeIf { it > 0 },
            objectId = Encoding.b64url(id), key = p.bytes("key", 32) ?: return@mapNotNull null, digest = p.bytes("sha", 32) ?: return@mapNotNull null,
        )
    }.mapIndexed { i, a -> a.at(i) }

    private fun automatic(kind: AttachmentKind, size: Long) = kind == AttachmentKind.IMAGE && size <= AUTOMATIC

    /** The sender of this message is confirmed now, so its photos may come. */
    fun fetchPhotos(message: Long) {
        db.execute(
            "UPDATE attachments SET state = ? WHERE message = ? AND state = ? AND kind = ? AND size <= ?",
            AttachmentState.DOWNLOADING.ordinal, message, AttachmentState.WAITING.ordinal, AttachmentKind.IMAGE.ordinal, AUTOMATIC,
        )
    }

    /** The user asks for it. */
    fun fetch(message: Long) {
        db.execute(
            "UPDATE attachments SET state = ?, next_try = 0, tries = 0 WHERE message = ? AND state IN (?, ?, ?) AND object_id IS NOT NULL AND write_key IS NULL",
            AttachmentState.DOWNLOADING.ordinal, message, AttachmentState.WAITING.ordinal, AttachmentState.FAILED.ordinal, AttachmentState.DOWNLOADING.ordinal,
        )
    }

    fun tryAgain(message: Long?) {
        if (message == null) db.execute("UPDATE attachments SET next_try = 0 WHERE next_try > 0") else db.execute("UPDATE attachments SET next_try = 0, tries = 0 WHERE message = ?", message)
    }

    /** The server deletes objects after some weeks. */
    fun expire() {
        db.execute("UPDATE attachments SET state = ? WHERE state IN (?, ?) AND expires_at < ? AND write_key IS NULL", AttachmentState.EXPIRED.ordinal, AttachmentState.WAITING.ordinal, AttachmentState.FAILED.ordinal, now())
    }

    // ---- what to do next ----

    private class Job(val message: Message, val attachment: Attachment, val tries: Int)

    private fun next(state: AttachmentState, outgoing: Boolean): Job? {
        val row = db.query(
            """
            SELECT a.message, a.position, a.tries FROM attachments a JOIN messages m ON m.id = a.message JOIN contacts c ON c.user_id = m.chat
            WHERE a.state = ? AND a.next_try <= ? AND c.state = 0 ${if (outgoing) "AND c.token IS NOT NULL AND c.stopped = 0 AND c.gone = 0" else "AND m.unconfirmed = 0"}
            ORDER BY a.message ${if (outgoing) "" else "DESC"}, a.position LIMIT 1
            """,
            state.ordinal, now(),
        ) { Triple(it.long(0), it.int(1), it.int(2)) }.firstOrNull() ?: return null
        val m = store.message(row.first) ?: return null
        return Job(m, m.attachments.first { it.position == row.second }, row.third)
    }

    private fun nextTry(state: AttachmentState) = db.query("SELECT min(next_try) FROM attachments WHERE state = ? AND next_try > ?", state.ordinal, now()) { it.longOrNull(0) }.single()

    private fun set(j: Job, column: String, value: Any?): Boolean =
        db.execute("UPDATE attachments SET $column = ? WHERE message = ? AND position = ?", value, j.message.id, j.attachment.position) > 0

    private fun progress(j: Job, bytes: Long): Boolean {
        val there = set(j, "moved", bytes)
        store.changed(j.message.chat)
        return there
    }

    private fun later(j: Job, e: Exception) {
        val wait = (e as? ApiException)?.retryAfterSeconds?.times(1000) ?: BACK_OFF[minOf(j.tries, BACK_OFF.size - 1)]
        db.transaction {
            set(j, "tries", j.tries + 1)
            set(j, "next_try", now() + wait)
            if (e is ApiException && j.message.outgoing && (j.tries > 1 || e.code == "storage_full") && j.message.status == MessageStatus.SENDING) {
                store.setStatus(j.message.id, MessageStatus.FAILED)
            }
        }
    }

    /** One failure must not stop the others, and not the connection. */
    private suspend fun work(j: Job, f: suspend () -> Unit) {
        try {
            f()
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            later(j, e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            later(j, e)
        } catch (e: Exception) {
            if (!offline(e)) throw e
            later(j, e)
        }
    }

    // ---- uploading ----

    suspend fun upload(): Long? {
        while (true) {
            clearTrash()
            val j = next(AttachmentState.UPLOADING, outgoing = true) ?: return nextTry(AttachmentState.UPLOADING)
            work(j) { upload(j) }
        }
    }

    private suspend fun upload(j: Job) {
        val a = j.attachment
        val key = a.writeKey!!
        val size = crypto.objectSize(a.size)
        var id = a.objectId?.let(Encoding::fromB64url)
        val have = HashSet<Int>()
        if (id != null) {
            try {
                val answer = server.parts(id, key)
                have += answer.have
                if (answer.complete) return finished(j)
            } catch (e: ApiException) {
                if (e.status != 404) throw e
                id = null // it was not finished in time, and the server has forgotten it
            }
        }
        if (id == null) {
            val token = people.find(j.message.chat)?.token ?: return
            val answer = try {
                server.newAttachment(token, NewAttachment(j.message.chat, size, crypto.sha256(key)))
            } catch (e: ApiException) {
                // Their token changed. This goes on when the next "hello" brings the new one.
                if (e.code == "delivery_rejected") people.set(j.message.chat, "token", null)
                throw e
            }
            id = answer.id
            if (!set(j, "object_id", Encoding.b64url(id))) return
            set(j, "expires_at", answer.expiresAt)
        }
        val part = server.info().limits.attachmentPartBytes.coerceIn(1, 4 * 1024 * 1024)
        val parts = ((size + part - 1) / part).toInt()
        for (n in 0 until parts) {
            if (n in have) continue
            val from = n.toLong() * part
            server.putPart(id, key, n, vault.read(a.file!!, from, minOf(part.toLong(), size - from).toInt()))
            if (!progress(j, minOf((n + 1L) * part, size))) return // the message is gone
        }
        server.completeAttachment(id, key)
        finished(j)
    }

    private fun finished(j: Job) {
        db.transaction {
            if (!set(j, "state", AttachmentState.READY.ordinal)) return@transaction
            val m = store.message(j.message.id) ?: return@transaction
            if (m.attachments.any { it.state != AttachmentState.READY }) return@transaction
            val content = db.query("SELECT id, body FROM contents WHERE message = ? AND ready = 0", m.id) { it.long(0) to it.text(1) }.firstOrNull() ?: return@transaction
            val body = Server.JSON.parseToJsonElement(content.second) as JsonObject
            val full = JsonObject(mapOf("att" to JsonArray(m.attachments.map(::pointer))) + body)
            db.execute("UPDATE contents SET body = ?, ready = 1, due = ? WHERE id = ?", full.toString(), now(), content.first)
            ledger.check(m.chat, null, now())
        }
        store.changed(j.message.chat)
        uploaded()
    }

    /** What the server still has of a message that is about to be deleted here. */
    fun trash(message: Long) {
        db.execute("INSERT OR IGNORE INTO trash (object_id, write_key) SELECT object_id, write_key FROM attachments WHERE message = ? AND object_id IS NOT NULL AND write_key IS NOT NULL", message)
    }

    private suspend fun clearTrash() {
        for ((id, key) in db.query("SELECT object_id, write_key FROM trash") { it.text(0) to it.blob(1) }) {
            try {
                server.deleteAttachment(Encoding.fromB64url(id), key)
            } catch (e: ApiException) {
                if (e.status >= 500 || e.status == 429) return
            }
            db.execute("DELETE FROM trash WHERE object_id = ?", id)
        }
    }

    // ---- downloading ----

    suspend fun download(): Long? {
        while (true) {
            val j = next(AttachmentState.DOWNLOADING, outgoing = false) ?: return nextTry(AttachmentState.DOWNLOADING)
            work(j) { download(j) }
        }
    }

    private suspend fun download(j: Job) {
        val a = j.attachment
        val total = crypto.objectSize(a.size)
        val file = a.file ?: newId(crypto).also { if (!set(j, "file", it)) return }
        var have = vault.size(file)
        if (have > total) {
            vault.delete(file)
            have = 0
        }
        if (have < total) {
            try {
                server.download(Encoding.fromB64url(a.objectId!!), have) { channel ->
                    vault.append(file).use { out ->
                        val buffer = ByteArray(PIECE)
                        var shown = have
                        while (true) {
                            val n = withTimeout(SILENCE) { channel.readAvailable(buffer) }
                            if (n < 0) break
                            have += n
                            if (have > total) break
                            out.write(buffer.copyOf(n))
                            if (have - shown >= STEP) {
                                shown = have
                                if (!progress(j, have)) return@use
                            }
                        }
                        out.finish()
                    }
                }
            } catch (e: ApiException) {
                if (e.status != 404) throw e
                vault.delete(file)
                db.transaction {
                    set(j, "file", null)
                    set(j, "moved", 0)
                    set(j, "state", AttachmentState.EXPIRED.ordinal)
                }
                store.changed(j.message.chat)
                return
            }
        }
        if (have < total) throw CutOff()
        // The whole digest before anybody decodes a byte of it.
        val good = have == total && unlock(Attachment(a.position, a.kind, a.state, a.size, a.mime, key = a.key, digest = a.digest, file = file)) { }
        if (!good) vault.delete(file)
        val there = db.transaction {
            if (!good) set(j, "file", null)
            set(j, "moved", if (good) total else 0)
            set(j, "state", (if (good) AttachmentState.READY else AttachmentState.FAILED).ordinal)
        }
        if (!there) vault.delete(file)
        store.changed(j.message.chat)
    }

    companion object {
        /** In one message. */
        const val MAX = 10
        const val MAX_SIZE = 100L * 1024 * 1024
        private const val AUTOMATIC = 10L * 1024 * 1024
        private const val PIECE = 128 * 1024
        private const val STEP = 512 * 1024
        private const val SILENCE = 60_000L
        private val MIME = Regex("^[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+-]+$")
        private val BACK_OFF = longArrayOf(5_000, 30_000, 2 * MINUTE, 10 * MINUTE, HOUR, 6 * HOUR)

        /** A name without a path and without characters that disguise it, no longer than 255 bytes. */
        fun fileName(name: String): String {
            val plain = sanitizeForDisplay(name, keepNewlines = false).map { if (it in "/\\:*?\"<>|") '_' else it }.joinToString("").trim(' ', '.').ifEmpty { "file" }
            if (plain.encodeToByteArray().size <= 255) return plain
            val end = plain.substringAfterLast('.', "").take(16).let { if (it.isEmpty() || it.encodeToByteArray().size > 32) "" else ".$it" }
            var n = plain.length
            while ((take(plain, n) + end).encodeToByteArray().size > 255) n--
            return take(plain, n) + end
        }
    }
}
