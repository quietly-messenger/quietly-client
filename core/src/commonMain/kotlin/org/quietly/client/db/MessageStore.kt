package org.quietly.client.db

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Contacts, messages and search, in the encrypted database.
 *
 * Every method is one transaction, or joins the caller's: the client wraps the new session state
 * and the message it belongs to in one [SqlDatabase.transaction]. Calls block.
 *
 * [nfc] brings text to Unicode normalisation form C. Without it, `ї` typed as two code points would
 * not be found by `ї` typed as one.
 */
class MessageStore(val db: SqlDatabase, private val nfc: (String) -> String) {
    private val _changes = MutableSharedFlow<String?>(extraBufferCapacity = 256, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The chat that changed, or null for a change that concerns all of them. Emitted after the write. */
    val changes: SharedFlow<String?> = _changes.asSharedFlow()

    init {
        Schema.migrate(db)
    }

    fun changed(chat: String?) {
        _changes.tryEmit(chat)
    }

    // ------------------------------------------------------------------ settings

    fun setting(key: String): String? = db.query("SELECT value FROM settings WHERE key = ?", key) { it.text(0) }.firstOrNull()

    fun setSetting(key: String, value: String?) {
        if (value == null) {
            db.execute("DELETE FROM settings WHERE key = ?", key)
        } else {
            db.execute("INSERT INTO settings (key, value) VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value", key, value)
        }
        changed(null)
    }

    // ------------------------------------------------------------------ contacts

    fun contacts(): List<Contact> = db.query("SELECT $CONTACT FROM contacts c ORDER BY c.username", map = ::contact)

    fun contact(userId: String): Contact? = db.query("SELECT $CONTACT FROM contacts c WHERE c.user_id = ?", userId, map = ::contact).firstOrNull()

    fun contactByUsername(username: String): Contact? =
        db.query("SELECT $CONTACT FROM contacts c WHERE c.username = ?", username, map = ::contact).firstOrNull()

    fun addContact(userId: String, username: String, state: ContactState, nowMs: Long) {
        db.execute(
            "INSERT INTO contacts (user_id, username, state, added_at) VALUES (?, ?, ?, ?)",
            userId, username, state.ordinal, nowMs,
        )
        changed(userId)
    }

    fun setContactState(userId: String, state: ContactState) = updateContact(userId, "state", state.ordinal)
    fun setVerified(userId: String, atMs: Long?) = updateContact(userId, "verified_at", atMs)
    fun setMuted(userId: String, muted: Boolean) = updateContact(userId, "muted", muted)
    fun setDraft(userId: String, draft: String?) = updateContact(userId, "draft", draft?.takeIf { it.isNotBlank() })
    fun rename(userId: String, name: String?) = updateContact(userId, "name", name?.trim()?.takeIf { it.isNotEmpty() })

    private fun updateContact(userId: String, column: String, value: Any?) {
        db.execute("UPDATE contacts SET $column = ? WHERE user_id = ?", value, userId)
        changed(userId)
    }

    /** Removes the person with every message. The caller deletes the files named by [attachmentFiles] first. */
    fun deleteContact(userId: String) {
        db.transaction {
            db.execute("DELETE FROM messages WHERE chat = ?", userId)
            db.execute("DELETE FROM contacts WHERE user_id = ?", userId)
        }
        db.checkpoint()
        changed(userId)
    }

    // ------------------------------------------------------------------ chats

    /** Accepted and blocked contacts with their last message, the most recent first. */
    fun chats(): List<ChatSummary> = summaries("c.state <> ${ContactState.REQUEST.ordinal}")

    fun requests(): List<ChatSummary> = summaries("c.state = ${ContactState.REQUEST.ordinal}")

    private fun summaries(where: String): List<ChatSummary> = db.transaction {
        data class Line(val contact: Contact, val last: Long?, val unread: Int)
        val lines = db.query(
            """
            SELECT $CONTACT, (SELECT max(m.id) FROM messages m WHERE m.chat = c.user_id AND m.deleted < $HIDDEN),
              (SELECT count(*) FROM messages m WHERE m.chat = c.user_id AND m.id > c.read_up_to
                 AND m.sender = m.chat AND m.deleted = 0 AND m.kind <= ${MessageKind.UNDECRYPTABLE.ordinal})
            FROM contacts c WHERE $where
            """,
        ) { Line(contact(it), it.longOrNull(CONTACT_COLUMNS), it.int(CONTACT_COLUMNS + 1)) }
        val last = messagesById(lines.mapNotNull { it.last }).associateBy { it.id }
        lines.sortedByDescending { it.last?.let(last::get)?.let(::activity) ?: it.contact.addedAtMs }
            .map { ChatSummary(it.contact, it.last?.let(last::get), it.unread) }
    }

    private fun activity(m: Message) = if (m.serverAtMs > 0) m.serverAtMs else m.sentAtMs

    fun markRead(chat: String, upTo: Long) {
        if (db.execute("UPDATE contacts SET read_up_to = ? WHERE user_id = ? AND read_up_to < ?", upTo, chat, upTo) > 0) changed(chat)
    }

    fun readUpTo(chat: String): Long = db.query("SELECT read_up_to FROM contacts WHERE user_id = ?", chat) { it.long(0) }.firstOrNull() ?: 0

    // ------------------------------------------------------------------ messages

    /** The [limit] messages before [before] (or the last ones), oldest first. */
    fun page(chat: String, before: Long = Long.MAX_VALUE, limit: Int = PAGE): List<Message> =
        load("WHERE m.chat = ? AND m.id < ? ORDER BY m.id DESC LIMIT ?", chat, before, limit).asReversed()

    /** Everything from [from] to the newest message, oldest first. */
    fun since(chat: String, from: Long): List<Message> = load("WHERE m.chat = ? AND m.id >= ? ORDER BY m.id", chat, from)

    /** The [limit] messages after [after], oldest first. */
    fun next(chat: String, after: Long, limit: Int = PAGE): List<Message> = load("WHERE m.chat = ? AND m.id > ? ORDER BY m.id LIMIT ?", chat, after, limit)

    /** Everything from [from] to [to], both included, oldest first. */
    fun between(chat: String, from: Long, to: Long): List<Message> = load("WHERE m.chat = ? AND m.id BETWEEN ? AND ? ORDER BY m.id", chat, from, to)

    /** The first message of the other person after [after]. */
    fun firstUnread(chat: String, after: Long): Long? = db.query(
        "SELECT min(id) FROM messages WHERE chat = ? AND sender = chat AND id > ? AND deleted = 0 AND kind <= ${MessageKind.UNDECRYPTABLE.ordinal}", chat, after,
    ) { it.longOrNull(0) }.single()

    fun message(ref: MessageRef): Message? = load("WHERE m.sender = ? AND m.msg_id = ?", ref.sender, ref.id).firstOrNull()

    fun message(id: Long): Message? = messagesById(listOf(id)).firstOrNull()

    /**
     * Adds a message and returns its row id, or null if this author already used this id: a repeat
     * of something that was received before.
     */
    fun add(
        chat: String,
        ref: MessageRef,
        kind: MessageKind,
        body: String?,
        sentAtMs: Long,
        serverAtMs: Long = 0,
        status: MessageStatus = MessageStatus.NONE,
        reply: Reply? = null,
        attachments: List<Attachment> = emptyList(),
        seen: Boolean = true,
    ): Long? {
        val row = db.transaction {
            val id = db.insert(
                """
                INSERT OR IGNORE INTO messages (chat, sender, msg_id, kind, body, files, reply_sender, reply_id, reply_quote, sent_at, server_at, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                chat, ref.sender, ref.id, kind.ordinal, body?.let(nfc),
                attachments.mapNotNull { it.name }.joinToString("\n").takeIf { it.isNotEmpty() }?.let(nfc),
                reply?.ref?.sender, reply?.ref?.id, reply?.quote, sentAtMs, serverAtMs, status.ordinal,
            )
            if (id == -1L) return@transaction null
            db.execute("INSERT OR IGNORE INTO ids (sender, msg_id, at) VALUES (?, ?, ?)", ref.sender, ref.id, if (serverAtMs > 0) serverAtMs else sentAtMs)
            for (a in attachments) putAttachment(id, a)
            if (seen && ref.sender != chat && kind <= MessageKind.UNDECRYPTABLE) {
                // Writing in a chat means having seen it.
                db.execute("UPDATE contacts SET read_up_to = ? WHERE user_id = ?", id, chat)
            }
            id
        }
        if (row != null) changed(chat)
        return row
    }

    /** Whether this message is or was here. Remembered for some time after it was deleted. */
    fun known(ref: MessageRef): Boolean = db.query(
        "SELECT 1 FROM ids WHERE sender = ? AND msg_id = ? UNION ALL SELECT 1 FROM messages WHERE sender = ? AND msg_id = ? LIMIT 1", ref.sender, ref.id, ref.sender, ref.id,
    ) { true }.isNotEmpty()

    /** As if it had never been here. Returns the files that the caller has to remove. */
    fun forget(id: Long, ref: MessageRef): List<String> = db.transaction {
        db.execute("DELETE FROM ids WHERE sender = ? AND msg_id = ?", ref.sender, ref.id)
        filesOf("message = ?", id).also { db.execute("DELETE FROM messages WHERE id = ?", id) }
    }

    /** Moves the status forward. A late "sent" does not replace "delivered". */
    fun advance(id: Long, status: MessageStatus, serverAtMs: Long? = null) {
        db.transaction {
            db.execute("UPDATE messages SET status = ? WHERE id = ? AND status < ?", status.ordinal, id, status.ordinal)
            if (serverAtMs != null) db.execute("UPDATE messages SET server_at = ? WHERE id = ? AND server_at = 0", serverAtMs, id)
        }
        chatOf(id)?.let(::changed)
    }

    /** Failed, or back to sending for another try. */
    fun setStatus(id: Long, status: MessageStatus) {
        db.execute("UPDATE messages SET status = ? WHERE id = ?", status.ordinal, id)
        chatOf(id)?.let(::changed)
    }

    private fun chatOf(id: Long) = db.query("SELECT chat FROM messages WHERE id = ?", id) { it.text(0) }.firstOrNull()

    /** Replaces the text and keeps the old one for "Details". The rules of PROTOCOL.md §9.2 are checked by the caller. */
    fun edit(id: Long, rev: Int, body: String, atMs: Long) {
        db.transaction {
            db.execute("INSERT OR IGNORE INTO edits (message, rev, body, at) SELECT id, edit_rev, body, coalesce(edited_at, sent_at) FROM messages WHERE id = ? AND body IS NOT NULL", id)
            db.execute("UPDATE messages SET body = ?, edit_rev = ?, edited_at = ? WHERE id = ?", nfc(body), rev, atMs, id)
        }
        chatOf(id)?.let(::changed)
    }

    fun editRevision(id: Long): Int = db.query("SELECT edit_rev FROM messages WHERE id = ?", id) { it.int(0) }.firstOrNull() ?: 0

    fun edits(id: Long): List<Edit> = db.query("SELECT rev, body, at FROM edits WHERE message = ? ORDER BY rev", id) { Edit(it.int(0), it.text(1), it.long(2)) }

    /**
     * Empties a message and leaves "message deleted" (§9.2 `del`). Returns the files that the caller has to remove.
     * The row stays, so that a repeat of the same message does not come back.
     */
    fun erase(id: Long): List<String> {
        val files = db.transaction {
            val names = filesOf("message = ?", id)
            db.execute("DELETE FROM attachments WHERE message = ?", id)
            db.execute("DELETE FROM reactions WHERE message = ?", id)
            db.execute("DELETE FROM edits WHERE message = ?", id)
            db.execute(
                "UPDATE messages SET body = NULL, files = NULL, reply_sender = NULL, reply_id = NULL, reply_quote = NULL, edited_at = NULL, deleted = 1 WHERE id = ?",
                id,
            )
            // A reply carries the beginning of the text it answers.
            db.execute(
                "UPDATE messages SET reply_quote = '' WHERE reply_quote IS NOT NULL AND (reply_sender, reply_id) = (SELECT sender, msg_id FROM messages WHERE id = ?)",
                id,
            )
            names
        }
        db.checkpoint()
        chatOf(id)?.let(::changed)
        return files
    }

    /** "Delete for me": hides the message here. It can be taken back with [unhide] until [purgeHidden]. */
    fun hide(id: Long) = setHidden(id, true)
    fun unhide(id: Long) = setHidden(id, false)

    private fun setHidden(id: Long, hidden: Boolean) {
        db.execute("UPDATE messages SET deleted = ? WHERE id = ? AND deleted = ?", if (hidden) HIDDEN else 0, id, if (hidden) 0 else HIDDEN)
        chatOf(id)?.let(::changed)
    }

    /** Removes the content of hidden messages. Returns the files that the caller has to remove. */
    fun purgeHidden(only: Long? = null): List<String> {
        val ids = db.query("SELECT id FROM messages WHERE deleted = $HIDDEN AND (? IS NULL OR id = ?)", only, only) { it.long(0) }
        if (ids.isEmpty()) return emptyList()
        return db.transaction {
            ids.flatMap { id ->
                val names = filesOf("message = ?", id)
                db.execute("DELETE FROM attachments WHERE message = ?", id)
                db.execute("DELETE FROM reactions WHERE message = ?", id)
                db.execute("DELETE FROM edits WHERE message = ?", id)
                db.execute("UPDATE messages SET body = NULL, files = NULL, reply_quote = NULL, deleted = $GONE WHERE id = ?", id)
                names
            }
        }.also { db.checkpoint() }
    }

    /** Messages that [purgeHidden] will remove. */
    fun hidden(): List<MessageRef> = db.query("SELECT sender, msg_id FROM messages WHERE deleted = $HIDDEN") { MessageRef(it.text(0), it.text(1)) }

    /** Empties a chat on this device. Returns the files that the caller has to remove. */
    fun clearChat(chat: String): List<String> {
        val files = db.transaction {
            val names = filesOf("message IN (SELECT id FROM messages WHERE chat = ?)", chat)
            db.execute("DELETE FROM messages WHERE chat = ?", chat)
            names
        }
        db.checkpoint()
        changed(chat)
        return files
    }

    fun filesOfChat(chat: String): List<String> = filesOf("message IN (SELECT id FROM messages WHERE chat = ?)", chat)

    /** Removes a message that nobody else has seen, without a trace. Returns the files that the caller has to remove. */
    fun remove(id: Long): List<String> {
        val chat = chatOf(id)
        val files = db.transaction {
            val names = filesOf("message = ?", id)
            db.execute("DELETE FROM messages WHERE id = ?", id)
            names
        }
        db.checkpoint()
        chat?.let(::changed)
        return files
    }

    private fun filesOf(where: String, arg: Any): List<String> =
        db.query("SELECT file FROM attachments WHERE file IS NOT NULL AND $where", arg) { it.text(0) }

    // ------------------------------------------------------------------ reactions

    /** The latest [ts] wins (§9.2). Returns false for one that came too late. */
    fun react(id: Long, userId: String, emoji: String?, ts: Long): Boolean {
        val n = db.execute(
            """
            INSERT INTO reactions (message, user_id, emoji, ts) VALUES (?, ?, ?, ?)
            ON CONFLICT (message, user_id) DO UPDATE SET emoji = excluded.emoji, ts = excluded.ts WHERE excluded.ts > reactions.ts
            """,
            id, userId, emoji, ts,
        )
        if (n > 0) chatOf(id)?.let(::changed)
        return n > 0
    }

    // ------------------------------------------------------------------ attachments

    fun putAttachment(message: Long, a: Attachment) {
        db.execute(
            """
            INSERT OR REPLACE INTO attachments (message, position, kind, state, object_id, enc_key, digest, size, expires_at, mime, name, width, height, thumb, file, write_key)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            message, a.position, a.kind.ordinal, a.state.ordinal, a.objectId, a.key, a.digest, a.size, a.expiresAtMs, a.mime,
            a.name, a.width, a.height, a.thumb, a.file, a.writeKey,
        )
    }

    fun setAttachmentState(message: Long, position: Int, state: AttachmentState, file: String? = null) {
        db.execute("UPDATE attachments SET state = ?, file = coalesce(?, file) WHERE message = ? AND position = ?", state.ordinal, file, message, position)
        chatOf(message)?.let(::changed)
    }

    /** Every file that a message still refers to. Anything else in the attachment folder is left over from a crash. */
    fun attachmentFiles(): Set<String> = db.query("SELECT file FROM attachments WHERE file IS NOT NULL") { it.text(0) }.toSet()

    // ------------------------------------------------------------------ search

    /**
     * Messages that contain words beginning with every word of [text], the newest first. With an
     * empty [text], [SearchFilter.ALL] finds nothing and the other filters list everything of that kind.
     */
    fun search(text: String, filter: SearchFilter = SearchFilter.ALL, chat: String? = null, limit: Int = 200): List<SearchHit> = db.transaction {
        val match = ftsQuery(nfc(text))
        if (match == null && (filter == SearchFilter.ALL || text.isNotBlank())) return@transaction emptyList()
        val where = StringBuilder("WHERE m.deleted = 0")
        val args = mutableListOf<Any?>()
        if (match != null) {
            where.append(" AND m.id IN (SELECT rowid FROM search WHERE search MATCH ?)")
            args += match
        }
        when (filter) {
            SearchFilter.ALL -> {}
            SearchFilter.PHOTOS -> where.append(" AND EXISTS (SELECT 1 FROM attachments a WHERE a.message = m.id AND a.kind = ${AttachmentKind.IMAGE.ordinal})")
            SearchFilter.FILES -> where.append(" AND EXISTS (SELECT 1 FROM attachments a WHERE a.message = m.id AND a.kind = ${AttachmentKind.FILE.ordinal})")
            SearchFilter.LINKS -> where.append(" AND (m.body LIKE '%http://%' OR m.body LIKE '%https://%')")
        }
        if (chat != null) {
            where.append(" AND m.chat = ?")
            args += chat
        } else {
            where.append(" AND m.chat IN (SELECT user_id FROM contacts WHERE state <> ${ContactState.REQUEST.ordinal})")
        }
        args += limit
        val found = load("$where ORDER BY m.id DESC LIMIT ?", *args.toTypedArray())
        val people = found.map { it.chat }.distinct().mapNotNull(::contact).associateBy { it.userId }
        found.mapNotNull { m -> people[m.chat]?.let { SearchHit(it, m) } }
    }

    // ------------------------------------------------------------------ loading

    private fun messagesById(ids: List<Long>): List<Message> =
        ids.chunked(500).flatMap { part -> load("WHERE m.id IN (${part.joinToString(",")})") }

    private fun load(tail: String, vararg args: Any?): List<Message> = db.transaction {
        val plain = db.query(
            """
            SELECT m.id, m.chat, m.sender, m.msg_id, m.kind, m.body, m.reply_sender, m.reply_id, m.reply_quote, m.sent_at, m.server_at, m.status, m.edited_at, m.deleted, m.unconfirmed
            FROM messages m ${tail.replaceFirst("WHERE ", "WHERE m.deleted < $HIDDEN AND ")}
            """,
            *args,
        ) { r ->
            Message(
                id = r.long(0), chat = r.text(1), ref = MessageRef(r.text(2), r.text(3)), kind = MessageKind.entries[r.int(4)],
                body = r.textOrNull(5),
                reply = r.textOrNull(6)?.let { Reply(MessageRef(it, r.text(7)), r.textOrNull(8).orEmpty()) },
                sentAtMs = r.long(9), serverAtMs = r.long(10), status = MessageStatus.entries[r.int(11)],
                editedAtMs = r.longOrNull(12), deleted = r.bool(13), unconfirmed = r.bool(14),
            )
        }
        if (plain.isEmpty()) return@transaction plain
        val reactions = HashMap<Long, MutableList<Reaction>>()
        val attachments = HashMap<Long, MutableList<Attachment>>()
        for (part in plain.chunked(500)) {
            val ids = part.joinToString(",") { it.id.toString() }
            db.query("SELECT message, user_id, emoji FROM reactions WHERE emoji IS NOT NULL AND message IN ($ids) ORDER BY ts") {
                reactions.getOrPut(it.long(0)) { mutableListOf() } += Reaction(it.text(1), it.text(2))
            }
            db.query("SELECT message, $ATTACHMENT FROM attachments WHERE message IN ($ids) ORDER BY message, position") {
                attachments.getOrPut(it.long(0)) { mutableListOf() } += attachment(it)
            }
        }
        plain.map { m -> m.copy(reactions = reactions[m.id].orEmpty(), attachments = attachments[m.id].orEmpty()) }
    }

    private fun attachment(r: Row) = Attachment(
        position = r.int(1), kind = AttachmentKind.entries[r.int(2)], state = AttachmentState.entries[r.int(3)], size = r.long(4), mime = r.text(5),
        name = r.textOrNull(6), width = r.longOrNull(7)?.toInt(), height = r.longOrNull(8)?.toInt(), thumb = r.blobOrNull(9), expiresAtMs = r.longOrNull(10),
        objectId = r.textOrNull(11), key = r.blobOrNull(12), digest = r.blobOrNull(13), file = r.textOrNull(14), writeKey = r.blobOrNull(15), moved = r.long(16),
    )

    private fun contact(r: Row) = Contact(
        userId = r.text(0), username = r.text(1), name = r.textOrNull(2), state = ContactState.entries[r.int(3)], verifiedAtMs = r.longOrNull(4),
        muted = r.bool(5), draft = r.textOrNull(6), addedAtMs = r.long(7), stopped = r.bool(8), gone = r.bool(9), answered = r.bool(10),
    )

    companion object {
        const val PAGE = 80

        /** Values of `messages.deleted`: 1 shows "message deleted", 2 is hidden but can come back, 3 is an empty row that only stops repeats. */
        private const val HIDDEN = 2
        private const val GONE = 3

        private const val CONTACT = "c.user_id, c.username, c.name, c.state, c.verified_at, c.muted, c.draft, c.added_at, c.stopped, c.gone, c.token_ver > 0"
        private const val CONTACT_COLUMNS = 11
        private const val ATTACHMENT = "position, kind, state, size, mime, name, width, height, thumb, expires_at, object_id, enc_key, digest, file, write_key, moved"

        /**
         * Turns what the user typed into an FTS5 query: every word must occur, as the beginning of a
         * word. Words are quoted, so nothing in the input is read as query syntax. Null if there is no word.
         */
        internal fun ftsQuery(text: String): String? = words(text).takeIf { it.isNotEmpty() }?.joinToString(" ") { "\"$it\"*" }

        /** The same split as FTS5's unicode61 tokenizer: letters and digits belong to a word, everything else separates. */
        fun words(text: String): List<String> = text.split(Regex("[^\\p{L}\\p{N}\\p{M}\\p{Co}]+")).filter { it.isNotEmpty() }.take(20)
    }
}
