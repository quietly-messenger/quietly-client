package org.quietly.app

import org.quietly.app.core.ChatItem
import org.quietly.app.core.FileItem
import org.quietly.app.core.MessageItem
import org.quietly.app.core.Note
import org.quietly.app.core.PhotoItem
import org.quietly.app.core.PhotoState
import org.quietly.app.core.QuoteItem
import org.quietly.app.core.ReactionItem
import org.quietly.app.core.Unreadable
import org.quietly.app.ui.colourOf
import org.quietly.client.db.Attachment
import org.quietly.client.db.AttachmentKind
import org.quietly.client.db.AttachmentState
import org.quietly.client.db.ChatSummary
import org.quietly.client.db.Contact
import org.quietly.client.db.ContactState
import org.quietly.client.db.Message
import org.quietly.client.db.MessageKind
import org.quietly.client.db.MessageStatus
import org.quietly.client.engine.Connection
import org.quietly.app.core.MessageStatus as Shown

/** Turns what the database holds into what the screens show. */
internal class Items(private val session: Session, private val thumbs: MutableMap<String, ByteArray>) {
    private val me = session.engine.me

    fun chat(c: ChatSummary): ChatItem = chat(c.contact, c.unread, c.last)

    fun chat(c: Contact, unread: Int = 0, last: Message? = null) = ChatItem(
        id = c.userId, name = c.displayName, username = c.username, colour = colourOf(c.userId), verifiedAtMs = c.verifiedAtMs,
        stopped = c.stopped, muted = c.muted, blocked = c.state == ContactState.BLOCKED, request = c.state == ContactState.REQUEST,
        waiting = c.state == ContactState.ACCEPTED && !c.answered, unread = unread, draft = c.draft, last = last?.let { message(it, quoted = false) },
    )

    fun message(m: Message, quoted: Boolean = true): MessageItem {
        val images = m.attachments.filter { it.kind == AttachmentKind.IMAGE }
        val moving = m.attachments.filter { it.state == AttachmentState.UPLOADING || it.state == AttachmentState.DOWNLOADING }
        return MessageItem(
            id = m.id.toString(), mine = m.outgoing && m.kind <= MessageKind.UNDECRYPTABLE, atMs = m.sentAtMs, text = m.body?.takeIf { it.isNotEmpty() && m.kind <= MessageKind.MEDIA },
            photos = images.map { photo(m, it) },
            file = m.attachments.firstOrNull { it.kind == AttachmentKind.FILE }?.let { FileItem(idOf(m, it), it.name ?: "file", it.size, state(m, it)) },
            quote = if (quoted) m.reply?.let { quote(m, it.ref, it.quote) } else null,
            status = status(m), progress = progress(moving), editedAtMs = m.editedAtMs, deleted = m.deleted,
            unreadable = when (m.kind) {
                MessageKind.UNDECRYPTABLE -> Unreadable.NOT_DECRYPTED
                MessageKind.UNSUPPORTED -> Unreadable.NEWER_VERSION
                else -> null
            },
            note = when (m.kind) {
                MessageKind.KEYS_CHANGED -> if (m.body == "verified") Note.KEYS_CHANGED else Note.KEYS_CHANGED_UNVERIFIED
                MessageKind.KEYS_ACCEPTED -> Note.KEYS_ACCEPTED
                MessageKind.VERIFIED -> Note.VERIFIED
                MessageKind.DEVICE_ADDED -> Note.DEVICE_ADDED
                MessageKind.ACCEPTED -> Note.ACCEPTED
                else -> null
            },
            reactions = m.reactions.groupBy { it.emoji }.map { (e, who) -> ReactionItem(e, who.size, who.any { it.userId == me }) },
            unconfirmed = m.unconfirmed,
        )
    }

    private fun status(m: Message) = when {
        !m.outgoing || m.kind > MessageKind.MEDIA -> Shown.NONE
        m.status == MessageStatus.DELIVERED -> Shown.DELIVERED
        m.status == MessageStatus.SENT -> Shown.SENT
        m.status == MessageStatus.FAILED -> Shown.FAILED
        m.attachments.any { it.state == AttachmentState.UPLOADING } && session.engine.connection.value == Connection.ONLINE -> Shown.SENDING
        else -> Shown.WAITING
    }

    private fun progress(moving: List<Attachment>): Int {
        val all = moving.sumOf { it.size }
        return if (all == 0L) 0 else (moving.sumOf { minOf(it.moved, it.size) } * 100 / all).toInt().coerceIn(0, 100)
    }

    private fun quote(m: Message, ref: org.quietly.client.db.MessageRef, text: String): QuoteItem {
        val original = session.store.message(ref)?.takeIf { it.chat == m.chat && !it.deleted }
        return when {
            original != null -> QuoteItem(original.id.toString(), original.outgoing, message(original, quoted = false))
            text.isEmpty() -> QuoteItem("", null, null)
            // Not on this device: shown as the sender quotes it.
            else -> QuoteItem("", ref.sender == me, MessageItem("", ref.sender == me, m.sentAtMs, text))
        }
    }

    private fun state(m: Message, a: Attachment) = when (a.state) {
        AttachmentState.UPLOADING, AttachmentState.READY -> if (a.file != null) PhotoState.READY else PhotoState.EXPIRED
        AttachmentState.DOWNLOADING -> if (m.outgoing) PhotoState.READY else PhotoState.LOADING
        AttachmentState.WAITING, AttachmentState.FAILED -> PhotoState.ON_SERVER
        AttachmentState.EXPIRED -> PhotoState.EXPIRED
    }

    private fun photo(m: Message, a: Attachment) = PhotoItem(
        idOf(m, a).also { id -> a.thumb?.let { thumbs[id] = it } }, a.width ?: 4, a.height ?: 3, state(m, a), a.size, a.expiresAtMs.takeIf { a.state != AttachmentState.READY },
    )

    /** The attachment that a photo or file on the screen stands for. */
    fun attachment(id: String): Attachment? {
        val (m, position) = id.split('/').takeIf { it.size == 2 } ?: return null
        return session.store.message(m.toLongOrNull() ?: return null)?.attachments?.firstOrNull { it.position.toString() == position }
    }

    private fun idOf(m: Message, a: Attachment) = "${m.id}/${a.position}"
}
