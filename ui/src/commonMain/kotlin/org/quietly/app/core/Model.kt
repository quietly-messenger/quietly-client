package org.quietly.app.core

import androidx.compose.runtime.Immutable

/** What the screens show. The core fills these in; nothing here knows about keys, sessions or the server. */

@Immutable
data class ChatItem(
    val id: String,
    val name: String,
    val username: String,
    /** Index into the avatar colours, the same on every start. */
    val colour: Int,
    val verifiedAtMs: Long? = null,
    /** The keys changed after the code had been compared. Sending waits for a decision. */
    val stopped: Boolean = false,
    val muted: Boolean = false,
    val blocked: Boolean = false,
    /** A stranger who wrote first and has not been answered. */
    val request: Boolean = false,
    /** The other person has not accepted yet: text only. */
    val waiting: Boolean = false,
    val unread: Int = 0,
    val draft: String? = null,
    val last: MessageItem? = null,
)

enum class MessageStatus { NONE, WAITING, SENDING, SENT, DELIVERED, FAILED }

/** A line in the chat that is not a message from anybody. */
enum class Note { KEYS_CHANGED, KEYS_CHANGED_UNVERIFIED, DEVICE_ADDED, KEYS_ACCEPTED, VERIFIED, WAITING_FOR_ACCEPT, ACCEPTED }

enum class Unreadable { NOT_DECRYPTED, NEWER_VERSION }

@Immutable
data class MessageItem(
    val id: String,
    val mine: Boolean,
    val atMs: Long,
    val text: String? = null,
    val photos: List<PhotoItem> = emptyList(),
    val file: FileItem? = null,
    val quote: QuoteItem? = null,
    val status: MessageStatus = MessageStatus.NONE,
    /** 0–100 while an attachment is on its way. */
    val progress: Int = 0,
    val editedAtMs: Long? = null,
    val deleted: Boolean = false,
    val unreadable: Unreadable? = null,
    val note: Note? = null,
    val reactions: List<ReactionItem> = emptyList(),
    /** Nobody has confirmed yet that this really came from them. */
    val unconfirmed: Boolean = false,
) {
    val plain: Boolean get() = !deleted && unreadable == null && note == null
}

enum class PhotoState { READY, ON_SERVER, LOADING, EXPIRED }

@Immutable
data class PhotoItem(
    val id: String,
    val width: Int,
    val height: Int,
    val state: PhotoState = PhotoState.READY,
    val sizeBytes: Long = 0,
    val expiresAtMs: Long? = null,
) {
    val ratio: Float get() = if (width > 0 && height > 0) width.toFloat() / height else 1f
}

@Immutable
data class FileItem(val id: String, val name: String, val sizeBytes: Long, val state: PhotoState = PhotoState.READY)

/** [mine] is null when the quoted message is gone. */
@Immutable
data class QuoteItem(val id: String, val mine: Boolean?, val message: MessageItem?)

@Immutable
data class ReactionItem(val emoji: String, val count: Int, val mine: Boolean)

@Immutable
data class EditItem(val text: String, val atMs: Long)

/** The part of a chat that is loaded, oldest first. */
@Immutable
data class Messages(
    val items: List<MessageItem> = emptyList(),
    val hasOlder: Boolean = false,
    val hasNewer: Boolean = false,
    /** The first message that had not been read when the chat was opened. */
    val firstNew: String? = null,
    val loaded: Boolean = false,
)

@Immutable
data class Hit(val chat: ChatItem, val message: MessageItem)

enum class SearchKind { ALL, PHOTOS, FILES, LINKS }

@Immutable
data class SearchResult(val query: String, val kind: SearchKind, val chats: List<ChatItem>, val hits: List<Hit>)

@Immutable
data class DeviceItem(
    val number: Int,
    /** Known only for devices that this one linked or is. */
    val name: String?,
    val main: Boolean,
    val thisOne: Boolean,
    val sinceMs: Long,
)

@Immutable
data class SafetyNumber(val groups: List<String>, val qr: QrMatrix)

@Immutable
class QrMatrix(val size: Int, private val dark: BooleanArray) {
    operator fun get(x: Int, y: Int) = dark[y * size + x]
}

@Immutable
data class FoundUser(val id: String, val username: String, val name: String, val colour: Int, val known: Boolean)
