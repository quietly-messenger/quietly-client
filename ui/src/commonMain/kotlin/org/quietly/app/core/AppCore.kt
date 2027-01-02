package org.quietly.app.core

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/** Everything the screens ask for. `DemoCore` answers from memory, the real core with a database and a server. */
interface AppCore {
    val stage: StateFlow<Stage>
    val network: StateFlow<Network>
    val security: StateFlow<SecurityState>
    val entry: Entry
    val lock: Lock

    /** Something the user asked for did not work, and the screen that asked may be gone already. */
    val failures: SharedFlow<Problem>

    /** Null while the list is being read. */
    val chats: StateFlow<List<ChatItem>?>
    val devices: StateFlow<List<DeviceItem>>

    /** "Linked a device" stays above the list until it is closed. */
    val linkedNotice: StateFlow<DeviceItem?>
    val push: StateFlow<Boolean>

    /** Something about this account that only the user can sort out. */
    val trouble: StateFlow<Trouble?>

    /** Whether a second device can be linked and the keys replaced. Otherwise nothing offers it. */
    val linking: Boolean

    /** A development build that talks to a server over plain HTTP. */
    val plainHttp: StateFlow<Boolean>
    fun setPush(on: Boolean)

    fun conversation(chatId: String): Conversation
    suspend fun search(query: String, kind: SearchKind): SearchResult

    suspend fun findUser(username: String): Answer<FoundUser>
    suspend fun startChat(user: FoundUser): Answer<String>
    suspend fun acceptRequest(chatId: String)
    suspend fun deleteChat(chatId: String)
    suspend fun setBlocked(chatId: String, blocked: Boolean)
    suspend fun setMuted(chatId: String, muted: Boolean)
    suspend fun rename(chatId: String, name: String)
    suspend fun clear(chatId: String)
    suspend fun safetyNumber(chatId: String): SafetyNumber?

    /** Both friends saw [number]. False if the keys have changed since it was shown. */
    suspend fun verify(chatId: String, number: SafetyNumber): Boolean
    suspend fun clearVerification(chatId: String)
    suspend fun acceptNewKeys(chatId: String)
    suspend fun sharedPhotos(chatId: String, limit: Int): List<Pair<MessageItem, PhotoItem>>

    /** The QR code that a friend scans: identity and username. */
    suspend fun myQr(): QrMatrix?
    suspend fun scanned(text: String, chatId: String?): ScanResult

    /** A decoded picture no larger than it has to be, or null if it is not on this device. */
    suspend fun picture(photo: PhotoItem, maxPx: Int): ImageBitmap?
    fun blurred(photo: PhotoItem): ImageBitmap?
    suspend fun savePhoto(photo: PhotoItem): Boolean
    suspend fun openFile(file: FileItem): Boolean
    suspend fun saveFile(file: FileItem): Boolean

    /** What a friend gets to see of a chosen file, worked out before sending. */
    suspend fun prepare(pick: Pick): Prepared?
    fun discard(prepared: List<Prepared>)

    suspend fun recoveryCode(): String
    suspend fun checkRecoveryGroups(third: String, seventh: String): List<Int>
    fun recoveryLater()

    /** New keys and a new code for this account. */
    suspend fun resetIdentity(): Answer<Unit>
    suspend fun removeDevice(number: Int): Answer<Unit>
    fun closeLinkedNotice()

    /** The phone read the code on a new device. */
    suspend fun linkScanned(text: String): Answer<LinkOffer>
    suspend fun linkConfirm(same: Boolean): Answer<Unit>
    suspend fun deleteAccount(): Answer<Unit>

    /** Removes everything from this device. Only after the user has confirmed it. */
    suspend fun eraseDevice()
}

enum class Trouble {
    /** Somebody else has put new keys on this account. */
    KEY_CHANGED,

    /** This device was removed from the account. */
    REMOVED,

    /** The server went back to an old state and does not take the new one. */
    NEEDS_CODE,

    /** The mailbox was full for a while, and some messages did not arrive. */
    GAP,

    /** The date or time of this device is wrong by more than a day. */
    CLOCK,

    /** Friends refuse the device that took over, because of another one that stayed. */
    NOT_ACCEPTED,
}

sealed interface Stage {
    data object Starting : Stage

    /** No account on this device. Also what is left after everything was erased. */
    data object Welcome : Stage

    /** Desktop, at every start, and after five wrong PINs. */
    data class NeedPassphrase(val afterWrongPins: Boolean) : Stage
    data object Locked : Stage

    /** The file that guards the keys is missing or unreadable. Nothing is deleted until the user says so. */
    data object Damaged : Stage
    data class Open(val me: Me) : Stage
}

@androidx.compose.runtime.Immutable
data class Me(val username: String, val server: String, val arrived: Arrived = Arrived.NEW, val mainDevice: Boolean = true)

/** What the empty list says after the first start. */
enum class Arrived { NEW, RESTORED, RESTORED_WITH_DEVICES, LINKED }

enum class Network { ONLINE, CONNECTING, OFFLINE }

/** Either a value or the reason that there is none. */
sealed interface Answer<out T> {
    data class Ok<T>(val value: T) : Answer<T>
    data class No(val why: Problem) : Answer<Nothing>
}

enum class Problem { NETWORK, LIMIT, NOT_FOUND, TAKEN, INVITE, CLOSED, YOURSELF, VERSION, NOT_SECURE, CODE_REPLACED, CODE_OTHER_USER, BAD_CODE, EXPIRED, CODE_USED, OTHER_SERVER, TOO_MANY_DEVICES, NO_PUSH_APP, CLOCK, OTHER }

/** [OLD_CODE]: a contact code whose keys are not the ones that the account has now, or somebody else's. */
enum class ScanResult { VERIFIED, DIFFERENT, OLD_CODE, NOT_OURS, FAILED }

interface Conversation {
    val messages: StateFlow<Messages>
    fun loadOlder()
    fun loadNewer()

    /** Loads the part around a message, for a search hit or a quote. */
    suspend fun showAround(messageId: String)
    suspend fun showLatest()
    suspend fun find(query: String): List<String>
    fun read()
    fun saveDraft(text: String)
    suspend fun send(text: String, replyTo: String?)
    suspend fun sendPrepared(items: List<Prepared>, caption: String, replyTo: String?)
    suspend fun edit(messageId: String, text: String)
    suspend fun react(messageId: String, emoji: String)
    suspend fun retry(messageId: String)
    suspend fun cancel(messageId: String)
    suspend fun delete(messageId: String, forBoth: Boolean)
    suspend fun undoDelete(messageId: String)
    suspend fun download(messageId: String)
    suspend fun edits(messageId: String): List<EditItem>
}

/** A file the user chose. [pieces] hands over its content, on a background thread. False if it cannot be read. */
class Pick(val name: String, val image: Boolean, val pieces: (take: (ByteArray) -> Unit) -> Boolean) {
    /** All of it, or null if it cannot be read or is larger than [limit]. */
    fun read(limit: Long): ByteArray? {
        val parts = ArrayList<ByteArray>()
        var size = 0L
        val complete = pieces {
            size += it.size
            if (size <= limit) parts += it else parts.clear()
        }
        if (!complete || size > limit) return null
        val all = ByteArray(size.toInt())
        var at = 0
        for (p in parts) {
            p.copyInto(all, at)
            at += p.size
        }
        return all
    }
}

/** [photo] is ready to send without its metadata, [original] is the untouched file. */
class Prepared(val name: String, val preview: ImageBitmap?, val photoSize: Long?, val fileSize: Long, var asFile: Boolean, val handle: Any)

data class LinkOffer(val deviceName: String, val digits: String)

// ---- lock ----

enum class PinKind { DIGITS, TEXT }

data class SecurityState(
    val pinKind: PinKind = PinKind.DIGITS,
    val fingerprint: Boolean = false,
    val fingerprintPossible: Boolean = true,
    /** Index into 0, 1, 5, 15 and 60 minutes. */
    val autoLock: Int = 2,
    val wipeAfterTen: Boolean = true,
    val hideContents: Boolean = true,
    val duress: Boolean = false,
    val countedInHardware: Boolean = false,
    val codeSaved: Boolean = true,

    /** When the recovery code was made. Null if this device got it from the user and cannot know. */
    val codeSinceMs: Long? = null,
)

/** Wrong tries so far, counted for the lock screen and for questions inside the app together. */
data class LockState(
    val wrong: Int = 0,
    /** Milliseconds of [now] until which no try is possible. */
    val waitUntil: Long = 0,
    val fingerprintNow: Boolean = false,
    val lockedAfterThree: Boolean = false,
)

/** [FAILED] is a problem of this device, such as a full disk, and says nothing about the PIN. */
enum class PinAnswer { OK, WRONG, WAIT, LOCKED, ERASED, FAILED }

interface Lock {
    val state: StateFlow<LockState>

    /** A clock that runs on while the phone sleeps. */
    fun now(): Long
    suspend fun unlock(pin: String): PinAnswer
    suspend fun unlockWithFingerprint(): PinAnswer
    suspend fun openWithPassphrase(phrase: String): PinAnswer
    suspend fun confirmPin(pin: String): PinAnswer
    suspend fun confirmPassphrase(phrase: String): PinAnswer

    /** Compares without counting a wrong try: the duress passphrase must be another one. */
    suspend fun isPassphrase(phrase: String): Boolean

    /** False if it is the duress PIN. */
    suspend fun setPin(pin: String, kind: PinKind): Boolean
    suspend fun setPassphrase(phrase: String): Boolean
    suspend fun setDuress(pin: String, phrase: String?)
    suspend fun clearDuress()
    suspend fun setFingerprint(on: Boolean): Boolean
    fun setAutoLock(index: Int)
    suspend fun setWipeAfterTen(on: Boolean)
    fun setHideContents(on: Boolean)
    fun suggestPassphrase(english: Boolean): String
    fun lockNow()
}

// ---- first start and coming back ----

enum class Registration { OPEN, INVITE, CLOSED }

data class Invite(val server: String, val code: String)

data class RestoreOffer(val linked: List<DeviceItem>, val oldPhone: Int)

sealed interface NewDevice {
    data object Preparing : NewDevice
    /** [text] is the same as the code, for a main device without a camera. */
    data class Code(val qr: QrMatrix, val text: String) : NewDevice
    data class Digits(val digits: String, val username: String) : NewDevice
    data object Linked : NewDevice
    data class Failed(val why: Problem) : NewDevice
}

interface Entry {
    val defaultServer: String
    suspend fun askServer(address: String): Answer<Registration>

    /** Upper case, 0 for O, 1 for I and L, nothing else that does not belong. */
    fun tidyCode(text: String): String
    fun inviteOk(code: String): Boolean
    fun recoveryOk(code: String): Boolean
    fun readInvite(text: String): Invite?
    suspend fun register(server: String, username: String, invite: String?): Answer<Unit>

    /** [server] and [username] are null on a linked computer, which knows them. */
    suspend fun checkRecovery(server: String?, username: String?, code: String): Answer<RestoreOffer>
    suspend fun restore(keep: Set<Int>): Answer<Unit>
    suspend fun restoreWithNewKeys(): Answer<Unit>

    /** This device shows a code and waits. */
    fun waitForLink(server: String): Flow<NewDevice>
    suspend fun linkConfirm(same: Boolean)

    /** After registration, restore or linking: the account opens once passphrase and PIN are set. */
    suspend fun finish()
}
