package org.quietly.client.db

/** Names a message in the same way on every device (PROTOCOL.md §9.1). */
data class MessageRef(val sender: String, val id: String)

enum class ContactState { ACCEPTED, REQUEST, BLOCKED }

data class Contact(
    val userId: String,
    val username: String,
    val name: String?,
    val state: ContactState,
    val verifiedAtMs: Long?,
    val muted: Boolean,
    val draft: String?,
    val addedAtMs: Long,
    /** The account key changed after it was verified. Nothing is sent until the user decides. */
    val stopped: Boolean = false,
    /** The account does not exist any more. */
    val gone: Boolean = false,
    /** They accepted us: photos can be sent, too. */
    val answered: Boolean = false,
) {
    val displayName: String get() = name ?: username
}

enum class MessageKind { TEXT, MEDIA, UNSUPPORTED, UNDECRYPTABLE, KEYS_CHANGED, KEYS_ACCEPTED, VERIFIED, DEVICE_ADDED, ACCEPTED }

/** Order matters: a status only ever moves forward, apart from FAILED. */
enum class MessageStatus { NONE, FAILED, SENDING, SENT, DELIVERED }

enum class AttachmentKind { IMAGE, FILE }

enum class AttachmentState { WAITING, UPLOADING, DOWNLOADING, READY, EXPIRED, FAILED }

class Attachment(
    val position: Int,
    val kind: AttachmentKind,
    val state: AttachmentState,
    val size: Long,
    val mime: String,
    val name: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val thumb: ByteArray? = null,
    val expiresAtMs: Long? = null,
    val objectId: String? = null,
    val key: ByteArray? = null,
    val digest: ByteArray? = null,
    val file: String? = null,
    val writeKey: ByteArray? = null,
    /** Encrypted bytes that are uploaded or downloaded so far. */
    val moved: Long = 0,
) {
    fun at(position: Int) = Attachment(position, kind, state, size, mime, name, width, height, thumb, expiresAtMs, objectId, key, digest, file, writeKey, moved)
}

data class Reply(val ref: MessageRef, val quote: String)

data class Reaction(val userId: String, val emoji: String)

data class Message(
    val id: Long,
    val chat: String,
    val ref: MessageRef,
    val kind: MessageKind,
    val body: String?,
    val reply: Reply?,
    val sentAtMs: Long,
    val serverAtMs: Long,
    val status: MessageStatus,
    val editedAtMs: Long?,
    val deleted: Boolean,
    /** The session was never confirmed, so somebody else may have written this. */
    val unconfirmed: Boolean = false,
    val reactions: List<Reaction> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
) {
    val outgoing: Boolean get() = ref.sender != chat
}

class Edit(val rev: Int, val body: String, val atMs: Long)

/** One row of the chat list. */
data class ChatSummary(val contact: Contact, val last: Message?, val unread: Int)

class SearchHit(val contact: Contact, val message: Message)

enum class SearchFilter { ALL, PHOTOS, FILES, LINKS }
