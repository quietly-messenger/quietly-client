package org.quietly.client.crypto

/** The three shapes of calls into quietly-crypto. Implemented per platform. */
interface CryptoLibrary {
    /** Calls `quietly_v2_[name]` and returns its output, or throws [CryptoException]. [room] is a guess at the output's size. */
    fun call(name: String, input: ByteArray, room: Int): ByteArray
    fun random(size: Int): ByteArray
    fun argon2id(password: ByteArray, salt: ByteArray, time: Int, memoryKiB: Int, threads: Int, length: Int): ByteArray
    fun sha256(data: ByteArray): ByteArray
}

/** [code] is a return code of `ffi/V2.md`. */
class CryptoException(val code: Int, what: String) : Exception("$what: $code") {
    /** Not the message is bad but this device: its own keys are damaged, or the library failed. */
    val ownFault: Boolean get() = code == STORED_DAMAGED || code == -1 || code == -3

    companion object {
        const val MALFORMED = -10
        const val SIGNATURE = -11
        const val FALSE_IDENTITY = -12
        const val LIST_OLDER = -13
        const val LIST_FORKED = -14
        const val SUITE = -18

        /** Somebody with the account key has driven the numbers up. Only a reset helps. */
        const val USED_UP = -19
        const val NOT_FOR_US = -20
        const val NOT_DECRYPTED = -21
        const val REPEATED = -22
        const val TOO_LATE = -23
        const val OUT_OF_REACH = -24
        const val OTHER_IDENTITY = -26
        const val UNANSWERED = -27
        const val STORED_DAMAGED = -29
        const val TYPING_ERROR = -40
        const val OTHER_SERVER = -50
    }
}

class DeviceEntry(val id: Int, val primary: Boolean)

/** What a signed device list says. Only for lists that were verified or made here. */
class ListInfo(val version: Long, val hash: ByteArray, val ref: String, val issuedAtMs: Long, val nextDeviceId: Int, val username: String, val host: String, val devices: List<DeviceEntry>)

/** [peer] is opaque: what the library needs to talk to this device. */
class VerifiedDevice(val id: Int, val primary: Boolean, val createdAtMs: Long, val ident: ByteArray, val peer: ByteArray)

class VerifiedIdentity(
    val fingerprint: ByteArray,
    val keyChanged: Boolean,
    val listChanged: Boolean,
    val devices: List<VerifiedDevice>,
    val removed: List<Int>,
    val list: ListInfo,
)

class SignedList(val list: ByteArray, val signature: ByteArray)

class ResetStep(val statement: ByteArray, val signature: ByteArray)

/** The account key, device list and records as a server gave them, unchecked. */
class ClaimedIdentity(val userId: ByteArray, val aik: ByteArray, val resets: List<ResetStep>, val list: SignedList, val records: List<ByteArray>)

/** [removed] are the devices that were taken out of the account since this key is pinned. They never come back. */
class Pin(val aik: ByteArray, val list: ByteArray, val removed: List<Int> = emptyList())

/** Why there is a new device list. Its version and the ids of new devices follow from that (§3.2, §3.5, §3.6). */
enum class Change { ORDINARY, RESTORE, RESET }

/** How the server's answer about the own account stands to what this device knows. */
enum class Standing { SAME, SERVER_NEWER, SERVER_OLDER, PARTED }

class NewPrekeys(val manifest: ByteArray, val signature: ByteArray, val signedPrekey: ByteArray, val oneTime: List<OneTimeKey>)
class OneTimeKey(val id: Long, val public: ByteArray, val private: ByteArray)

/** [raw] goes back into the library as it is. The rest is for our own tables. */
class SessionInfo(
    val raw: ByteArray,
    val userId: ByteArray,
    val deviceId: Int,
    val ident: ByteArray,
    val tag: ByteArray,
    val initiator: Boolean,
    val generation: Long,
    val replayId: ByteArray,
    val proven: Boolean,
    val confirmed: Boolean,
    val setAside: Boolean,
    val receiveOnly: Boolean,
    val fetchedAtMs: Long,
    val lastDecryptedMs: Long,
    val waitingSinceMs: Long,
)

class Session(val blob: ByteArray, val info: SessionInfo)
class Initiated(val session: Session, val manifestId: Long, val oneTimeKeyWithheld: Boolean)
class Sealed(val blob: ByteArray, val session: Session)
class Opened(val content: ByteArray, val session: Session)

class InitialNames(val ident: ByteArray, val replayId: ByteArray, val generation: Long, val signedPrekeyId: Long, val oneTimeId: Long)

/** An envelope without its outer layer. The names are only claimed until the message decrypts. */
class Envelope(val inner: ByteArray, val userId: ByteArray, val deviceId: Int, val type: Int, val tag: ByteArray, val initial: InitialNames?)

class Choice(val index: Int?, val delete: List<Int>)
class SafetyDigits(val digits: String, val qr: ByteArray)

/** What the new device shows as a QR code, and what it puts into the mailbox [id]. */
class LinkCode(val state: ByteArray, val offer: ByteArray, val qr: ByteArray, val id: ByteArray)
class LinkHello(val state: ByteArray, val digits: String, val userId: ByteArray, val aik: ByteArray, val username: String, val reveal: ByteArray)

/** A device that has just become part of an account. */
class Joined(val self: ByteArray, val record: ByteArray, val deviceId: Int, val verified: VerifiedIdentity)

enum class CodeKind(val code: Int) { RECOVERY(1), INVITE(2) }
enum class RecoveryStatus { FOREIGN, REPLACED, CURRENT }

/** quietly-crypto with names and types. No byte of the protocol is laid out here (PROTOCOL.md §2). */
class Crypto(private val library: CryptoLibrary) {
    fun random(size: Int) = library.random(size)
    fun sha256(data: ByteArray) = library.sha256(data)
    fun argon2id(password: ByteArray, salt: ByteArray, time: Int, memoryKiB: Int, threads: Int, length: Int) =
        library.argon2id(password, salt, time, memoryKiB, threads, length)

    private inline fun <T> call(name: String, room: Int = 4096, write: FieldWriter.() -> Unit = {}, read: FieldReader.() -> T): T {
        val input = FieldWriter().apply(write).toByteArray()
        val output = try {
            library.call(name, input, room)
        } finally {
            input.fill(0)
        }
        return try {
            FieldReader(output).read()
        } finally {
            output.fill(0)
        }
    }

    // ---- codes and the account ----

    fun newCode(kind: CodeKind): Pair<ByteArray, String> = call("code_new", write = { u8(kind.code) }) { bytes() to text() }
    fun parseCode(kind: CodeKind, text: String): ByteArray = call("code_parse", write = { u8(kind.code).text(text) }) { bytes() }
    fun formatCode(code: ByteArray): String = call("code_format", write = { bytes(code) }) { text() }

    /** The account key and the user id that belongs to an account's first code. */
    fun accountKey(recovery: ByteArray): Pair<ByteArray, ByteArray> = call("account_key", write = { bytes(recovery) }) { bytes() to bytes() }
    fun fingerprint(userId: ByteArray, aik: ByteArray): ByteArray = call("fingerprint", write = { bytes(userId).bytes(aik) }) { bytes() }

    fun newDeviceKeys(): ByteArray = call("device_new", 4096) { bytes().also { bytes(); bytes() } }
    fun newRecord(deviceKeys: ByteArray, userId: ByteArray, deviceId: Int, nowMs: Long): ByteArray =
        call("record_new", write = { bytes(deviceKeys).bytes(userId).u16(deviceId).u64(nowMs) }) { bytes() }
    fun newSelf(deviceKeys: ByteArray, aik: ByteArray, record: ByteArray): ByteArray =
        call("self_new", 8192, { bytes(deviceKeys).bytes(aik).bytes(record) }) { bytes() }

    fun firstList(recovery: ByteArray, record: ByteArray, username: String, host: String, nowMs: Long): SignedList =
        call("list_first", 8192, { bytes(recovery).bytes(record).text(username).text(host).u64(nowMs) }) { SignedList(bytes(), bytes()) }

    /** The id for a new device, to be taken before its record is made. [seen] in a reset: all ids that any list of the account ever had. */
    fun newDeviceId(currentList: ByteArray, seen: List<Int>, change: Change): Int =
        call("device_id_new", write = {
            bytes(currentList)
            list(seen) { u16(it) }
            u8(change.ordinal)
        }) { u16() }

    fun nextList(recovery: ByteArray, currentAik: ByteArray, current: SignedList, nowMs: Long, add: List<ByteArray>, remove: List<Int>, primary: Int, change: Change = Change.ORDINARY): SignedList =
        call("list_next", 8192, {
            bytes(recovery).bytes(currentAik).bytes(current.list).bytes(current.signature).u64(nowMs)
            list(add) { bytes(it) }
            list(remove) { u16(it) }
            u16(primary)
            u8(change.ordinal)
        }) { SignedList(bytes(), bytes()) }

    fun listInfo(list: ByteArray): ListInfo = call("list_info", write = { bytes(list) }) { listInfo() }

    /** Compares the whole public state of the own account with a server's answer. With SERVER_OLDER also the statements that the server lacks. */
    fun compareAccount(mine: ClaimedIdentity, answer: ClaimedIdentity): Pair<Standing, List<ResetStep>> =
        call("account_compare", 65536, {
            bytes(mine.userId)
            state(mine)
            state(answer)
        }) { Standing.entries[u8()] to list { record { ResetStep(bytes(), bytes()) } } }

    private fun FieldWriter.state(c: ClaimedIdentity) {
        bytes(c.aik)
        list(c.resets) { r -> bytes(FieldWriter().bytes(r.statement).bytes(r.signature).toByteArray()) }
        bytes(c.list.list).bytes(c.list.signature)
    }

    fun signReset(oldRecovery: ByteArray, userId: ByteArray, newAik: ByteArray, newList: ByteArray): ResetStep =
        call("reset_sign", 16384, { bytes(oldRecovery).bytes(userId).bytes(newAik).bytes(newList) }) { ResetStep(bytes(), bytes()) }

    fun signDelete(recovery: ByteArray, userId: ByteArray, nowMs: Long): ByteArray =
        call("delete_sign", 8192, { bytes(recovery).bytes(userId).u64(nowMs) }) { bytes() }

    /**
     * Checks a server's answer about an account. With a [pin] the answer has to follow from it. Never pass null for
     * an account that was pinned before: that means "trust whatever the server says". [username] is given whenever the
     * account was looked up by name.
     */
    fun verifyIdentity(claim: ClaimedIdentity, host: String, username: String?, pin: Pin?): VerifiedIdentity =
        call("identity_verify", 65536, { claim(claim, host, username, pin) }) { identity() }

    /** Step 2 of a restore. Nothing may go to the server unless the status is CURRENT. */
    fun checkRecovery(recovery: ByteArray, claim: ClaimedIdentity, host: String, username: String, pin: Pin?): Pair<RecoveryStatus, VerifiedIdentity> =
        call("recovery_check", 65536, { bytes(recovery).claim(claim, host, username, pin) }) { RecoveryStatus.entries[u8()] to identity() }

    private fun FieldWriter.claim(claim: ClaimedIdentity, host: String, username: String?, pin: Pin?) {
        bytes(claim.userId).text(host).text(username.orEmpty()).bytes(pin?.aik).bytes(pin?.list)
        list(pin?.removed.orEmpty()) { u16(it) }
        bytes(claim.aik)
        list(claim.resets) { r -> bytes(FieldWriter().bytes(r.statement).bytes(r.signature).toByteArray()) }
        bytes(claim.list.list).bytes(claim.list.signature)
        list(claim.records) { bytes(it) }
    }

    private fun FieldReader.identity() = VerifiedIdentity(
        fingerprint = bytes(),
        keyChanged = flag(),
        listChanged = flag(),
        devices = list { record { VerifiedDevice(u16(), flag(), u64(), bytes(), bytes()) } },
        removed = list { u16() },
        list = listInfo(),
    )

    private fun FieldReader.listInfo() = ListInfo(u32(), bytes(), text(), u64(), u16(), text(), text(), list { record { DeviceEntry(u16(), flag()) } })

    fun newPrekeys(self: ByteArray, manifestId: Long, nowMs: Long, signedPrekeyId: Long, firstOneTimeId: Long, count: Int): NewPrekeys =
        call("prekeys_new", 128 * 1024, { bytes(self).u32(manifestId).u64(nowMs).u32(signedPrekeyId).u32(firstOneTimeId).u8(count) }) {
            NewPrekeys(bytes(), bytes(), bytes(), list { record { OneTimeKey(u32(), bytes(), bytes()) } })
        }

    fun safetyNumber(own: ByteArray, other: ByteArray): SafetyDigits = call("safety_number", write = { bytes(own).bytes(other) }) { SafetyDigits(text(), bytes()) }
    fun safetyMatches(scanned: ByteArray, own: ByteArray, other: ByteArray): Boolean =
        call("safety_match", write = { bytes(scanned).bytes(own).bytes(other) }) { flag() }

    /** The values of `X-Quietly-Nonce` and `X-Quietly-Signature`. */
    fun signRequest(self: ByteArray, host: String, method: String, path: String, nowMs: Long, body: ByteArray): Pair<String, String> =
        call("request_sign", 8192, { bytes(self).text(host).text(method).text(path).u64(nowMs).bytes(body) }) { text() to text() }

    /** Blocks for up to minutes on a slow phone. */
    fun registrationWork(challenge: ByteArray, username: String, bits: Int): Long =
        call("pow_register", write = { bytes(challenge).text(username).u32(bits.toLong()) }) { u64() }
    fun introWork(nowMs: Long, userId: ByteArray, deviceId: Int, sealed: ByteArray, bits: Int): Long =
        call("pow_intro", write = { u64(nowMs).bytes(userId).u16(deviceId).bytes(sealed).u32(bits.toLong()) }) { u64() }

    // ---- sessions ----

    fun initiate(
        self: ByteArray, peer: ByteArray, manifest: ByteArray, signature: ByteArray, oneTime: Pair<Long, ByteArray>?,
        lastManifestId: Long, fetchedAtMs: Long, generation: Long,
    ): Initiated = call("session_initiate", 32768, {
        bytes(self).bytes(peer).bytes(manifest).bytes(signature).u32(oneTime?.first ?: 0).bytes(oneTime?.second).u32(lastManifestId).u64(fetchedAtMs).u32(generation)
    }) { Initiated(session(), u32(), flag()) }

    /** The size of the sealed blob that [contentLength] bytes need in this session. */
    fun bucket(session: ByteArray, contentLength: Int): Int = call("session_bucket", write = { bytes(session).u32(contentLength.toLong()) }) { u32().toInt() }

    fun seal(self: ByteArray, session: ByteArray, content: ByteArray, minSize: Int, nowMs: Long): Sealed =
        call("session_seal", 100_000, { bytes(self).bytes(session).bytes(content).u32(minSize.toLong()).u64(nowMs) }) { Sealed(bytes(), session()) }

    fun openEnvelope(self: ByteArray, blob: ByteArray): Envelope = call("envelope_open", 70_000, { bytes(self).bytes(blob) }) {
        Envelope(bytes(), bytes(), u16(), u8(), bytes(), bytes().takeIf { it.isNotEmpty() }?.let { f -> FieldReader(f).run { InitialNames(bytes(), bytes(), u32(), u32(), u32()) } })
    }

    fun open(self: ByteArray, session: ByteArray, envelope: ByteArray, nowMs: Long): Opened =
        call("session_open", 100_000, { bytes(self).bytes(session).bytes(envelope).u64(nowMs) }) { Opened(bytes(), session()) }

    fun respond(self: ByteArray, peer: ByteArray, envelope: ByteArray, signedPrekey: Pair<Long, ByteArray>, oneTime: Pair<Long, ByteArray>?, nowMs: Long): Opened =
        call("session_respond", 100_000, {
            bytes(self).bytes(peer).bytes(envelope).u32(signedPrekey.first).bytes(signedPrekey.second).u32(oneTime?.first ?: 0).bytes(oneTime?.second).u64(nowMs)
        }) { Opened(bytes(), session()) }

    /** False if the stored session itself is unreadable, and not the keys of this device. */
    fun isSession(session: ByteArray): Boolean = try {
        call("session_info", write = { bytes(session) }) { bytes() }
        true
    } catch (e: CryptoException) {
        false
    }

    fun markSetAside(session: ByteArray): Session = call("session_mark", 32768, { bytes(session).u8(1) }) { session() }
    fun markReceiveOnly(session: ByteArray): Session = call("session_mark", 32768, { bytes(session).u8(2) }) { session() }

    /**
     * [infos] are all sessions with one device, [processing] the one whose message is being handled. [everConfirmed] and
     * [waitingSince] are kept for the device, because its sessions come and go.
     */
    fun choose(infos: List<ByteArray>, everConfirmed: Boolean, waitingSince: Long, processing: Int?, nowMs: Long): Choice =
        call("session_choose", write = { list(infos) { bytes(it) }.flag(everConfirmed).u64(waitingSince).u32(processing?.toLong() ?: NONE).u64(nowMs) }) {
            Choice(u32().takeIf { it != NONE }?.toInt(), list { u32().toInt() })
        }

    fun answerDue(infos: List<ByteArray>, index: Int, type: Int, holding: Boolean): Boolean =
        call("answer_due", write = { list(infos) { bytes(it) }.u32(index.toLong()).u8(type).flag(holding) }) { flag() }

    fun nextGeneration(highest: Long, restored: Boolean): Long = call("next_generation", write = { u32(highest).flag(restored) }) { u32() }

    private fun FieldReader.session() = Session(bytes(), info(bytes()))

    fun info(raw: ByteArray): SessionInfo = FieldReader(raw).run {
        val user = bytes()
        val device = u16()
        val ident = bytes()
        val tag = bytes()
        val initiator = flag()
        val generation = u32()
        bytes() // transcript, only for the library's own choice
        SessionInfo(raw, user, device, ident, tag, initiator, generation, bytes(), flag(), flag(), flag(), flag(), u64(), u64(), u64())
    }

    /** A list version as a pin, for a contact of whom another own device has told only that. */
    fun pinnedVersion(version: Long): ByteArray = ByteArray(4) { (version ushr (24 - 8 * it)).toByte() }

    // ---- linking (§12) ----
    // Every state is stored before what comes with it is sent, and used once.

    fun linkOffer(deviceKeys: ByteArray, deviceName: String, host: String): LinkCode =
        call("link_offer_new", 16384, { bytes(deviceKeys).text(deviceName).text(host) }) { LinkCode(bytes(), bytes(), bytes(), bytes()) }

    /** The mailbox that a scanned code belongs to. */
    fun linkMailbox(scanned: ByteArray, host: String): ByteArray = call("link_code_read", write = { bytes(scanned).text(host) }) { bytes() }
    fun linkDeviceName(scanned: ByteArray, host: String, offer: ByteArray): String =
        call("link_offer_open", write = { bytes(scanned).text(host).bytes(offer) }) { text() }
    fun linkHello(scanned: ByteArray, offer: ByteArray, userId: ByteArray, aik: ByteArray, username: String, host: String): Pair<ByteArray, ByteArray> =
        call("link_hello_new", 32768, { bytes(scanned).bytes(offer).bytes(userId).bytes(aik).text(username).text(host) }) { bytes() to bytes() }
    fun openLinkHello(state: ByteArray, hello: ByteArray): LinkHello =
        call("link_hello_open", 32768, { bytes(state).bytes(hello) }) { LinkHello(bytes(), text(), bytes(), bytes(), text(), bytes()) }
    fun openLinkReveal(state: ByteArray, reveal: ByteArray): Pair<ByteArray, String> =
        call("link_reveal_open", 32768, { bytes(state).bytes(reveal) }) { bytes() to text() }
    fun linkRecord(state: ByteArray, deviceId: Int, nowMs: Long): ByteArray =
        call("link_record", 16384, { bytes(state).u16(deviceId).u64(nowMs) }) { bytes() }
    fun linkGrant(state: ByteArray, content: ByteArray): ByteArray = call("link_grant_new", content.size + 70_000, { bytes(state).bytes(content) }) { bytes() }
    fun openLinkGrant(state: ByteArray, grant: ByteArray): ByteArray = call("link_grant_open", grant.size + 4096, { bytes(state).bytes(grant) }) { bytes() }

    /** Checks the server's answer about the account against what the main device said about itself. */
    fun finishLink(deviceKeys: ByteArray, state: ByteArray, claim: ClaimedIdentity): Joined = call("link_finish", 65536, {
        bytes(deviceKeys).bytes(state).bytes(claim.aik)
        list(claim.resets) { r -> bytes(FieldWriter().bytes(r.statement).bytes(r.signature).toByteArray()) }
        bytes(claim.list.list).bytes(claim.list.signature)
        list(claim.records) { bytes(it) }
    }) { Joined(bytes(), bytes(), u16(), identity()) }

    // ---- attachments ----

    /** Encrypts or decrypts a file piece by piece. Close it in every case. */
    inner class Stream internal constructor(private var handle: Long, val key: ByteArray) : AutoCloseable {
        fun update(piece: ByteArray): ByteArray = call("attachment_update", piece.size + 140_000, { u64(handle).bytes(piece) }) { bytes() }

        /** The rest of the output and, when encrypting, the digest. When decrypting, the file is complete only after this. */
        fun finish(): Pair<ByteArray, ByteArray> {
            val h = handle
            handle = 0
            return call("attachment_finish", 200_000, { u64(h) }) { bytes() to bytes() }
        }

        override fun close() {
            val h = handle
            handle = 0
            if (h != 0L) {
                try {
                    call("attachment_free", write = { u64(h) }) { }
                } catch (e: CryptoException) {
                    // It was freed by the error that brought us here.
                }
            }
        }
    }

    fun objectSize(fileSize: Long): Long = call("attachment_size", write = { u64(fileSize) }) { u64() }
    fun encryptFile(size: Long): Stream = call("attachment_encrypt", write = { u64(size) }) { Stream(u64(), bytes()) }
    fun decryptFile(key: ByteArray, digest: ByteArray, size: Long): Stream = call("attachment_decrypt", write = { bytes(key).bytes(digest).u64(size) }) { Stream(u64(), key) }

    /** For locking: no file stays open with its key in memory. */
    fun dropStreams() = call("attachment_free", write = { u64(0) }) { }

    private companion object {
        const val NONE = 0xffffffffL
    }
}

/** Best-effort wipe of secret material held in a JVM/Kotlin array. */
fun ByteArray.wipe() = fill(0)
