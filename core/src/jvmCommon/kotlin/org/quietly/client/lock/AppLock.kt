package org.quietly.client.lock

import org.quietly.client.db.SqlDatabase
import org.quietly.client.db.SqlDatabases
import java.nio.ByteBuffer
import java.nio.file.Path
import java.security.MessageDigest
import java.text.Normalizer
import javax.crypto.Cipher
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

/**
 * PIN, passphrase and erasing (CLIENT_SECURITY.md §3 and §4). Owns the database key and everything in [folder].
 *
 * On a phone ([phone] is given) a PIN opens the lock file with the help of single-use keys in the Keystore.
 * On a computer a passphrase opens it at every start, and a PIN locks and unlocks the running app.
 *
 * Calls block, some for a second or longer, and are run one after another.
 */
class AppLock(
    private val folder: Path,
    private val databases: SqlDatabases,
    private val argon: Argon2id,
    private val clock: LockClock,
    private val phone: PhoneKeys? = null,
    private val finger: BiometricKeys? = null,
    private val events: Events = object : Events {},
    private val stretch: Stretch = if (phone != null) Stretch.PHONE else Stretch.COMPUTER,
    private val pinStretch: Stretch = Stretch.PHONE,
) {
    interface Events {
        /** The database is about to close: stop everything that uses it. */
        fun closing() {}

        /** Notifications, shortcuts and whatever else is outside [folder]. Called after the keys are gone. */
        fun erased() {}
    }

    enum class State {
        /** Nothing here, as after installing. Also while an account is being set up. */
        EMPTY,

        /** Computer only: after the start, or after five wrong PINs. */
        NEEDS_PASSPHRASE,
        LOCKED,
        OPEN,

        /** The lock file is missing or unreadable, but its keys exist. Nothing is deleted without being asked. */
        DAMAGED,
    }

    enum class Answer { OK, WRONG, WAIT, LOCKED, ERASED }

    private val lockPath = folder.resolve("lock")
    private val triesPath = folder.resolve("tries")
    private val fingerPath = folder.resolve("finger")
    private val setupPath = folder.resolve("setup")
    private val databasePath = folder.resolve("quietly.db")

    /** Photos and files, still encrypted as they came. */
    val attachments: Path = folder.resolve("files")

    private var file: LockFile? = null
    private var tries: Tries? = null
    private var dek: ByteArray? = null
    private var db: SqlDatabase? = null
    private var pinWrap: PinWrap? = null
    private var wrongPins = 0
    private var wrongInside = 0

    @Volatile
    var state = State.EMPTY
        private set

    /** True after five wrong PINs on a computer. */
    @Volatile
    var afterWrongPins = false
        private set

    val database: SqlDatabase? get() = db
    val textPin: Boolean get() = if (phone != null) file?.text == true else pinWrap?.text ?: (setting(PIN_TEXT) != null)
    val wrongTries: Int @Synchronized get() = if (phone != null) tries?.wrong ?: 0 else wrongPins
    val waitUntil: Long @Synchronized get() = tries?.waitUntil() ?: 0
    val eraseAfterTen: Boolean get() = file?.limited ?: true
    val countedInHardware: Boolean get() = phone?.countedInHardware == true && eraseAfterTen
    val hasErasePin: Boolean get() = setting(ERASE) != null
    val hasPin: Boolean get() = phone != null || setting(PIN) != null

    // ---- start ----

    /** Finishes an interrupted erase, removes keys that nothing refers to, and says what to show. */
    @Synchronized
    fun start(): State {
        check(db == null) { "already running" }
        removeOldRemains()
        val bytes = DurableFiles.read(lockPath)
        val found = bytes?.let(LockFile::decode)?.takeIf { (it.mode == LockFile.Mode.PHONE) == (phone != null) }
        state = if (found == null) {
            when {
                // An account whose PIN had not been set yet. Its key was only in memory.
                bytes == null && setupPath.exists() -> State.EMPTY.also { eraseEverything() }
                phone != null && phone.aliases().isNotEmpty() -> State.DAMAGED
                phone == null && bytes != null -> State.DAMAGED
                else -> State.EMPTY.also { if (folder.exists()) eraseEverything() }
            }
        } else {
            file = found
            if (phone != null) tidyKeys(found, phone)
            when {
                phone == null -> State.NEEDS_PASSPHRASE
                found.pairs.none { p -> phone.aliases().any { it.contentEquals(p.alias) } } -> State.EMPTY.also { eraseEverything() }
                else -> {
                    tries = Tries(triesPath, clock)
                    fingerBlob()
                    State.LOCKED
                }
            }
        }
        return state
    }

    /** Only keys of this app's own kinds that the lock file does not name. */
    private fun tidyKeys(file: LockFile, phone: PhoneKeys) {
        for (a in phone.aliases()) if (file.pairs.none { it.alias.contentEquals(a) }) phone.delete(a)
        finger?.let { f -> for (a in f.aliases()) if (!a.contentEquals(file.biometric)) f.delete(a) }
    }

    // ---- setting up ----

    /** A new, empty store for an account that is about to be made. Its key is on disk only after [setPin] or [setPassphrase]. */
    @Synchronized
    fun begin(): SqlDatabase {
        check(state == State.EMPTY) { "there is an account already" }
        closeDatabase()
        eraseEverything()
        DurableFiles.createFolder(folder)
        DurableFiles.write(setupPath, ByteArray(1))
        val key = Sealing.bytes(LockFile.KEY)
        dek = key
        return openDatabase(key)
    }

    /** Gives up an account that did not come about. */
    @Synchronized
    fun abandon() {
        if (state != State.EMPTY) return
        closeDatabase()
        eraseEverything()
    }

    /** The account is complete and protected. */
    @Synchronized
    fun finishSetup() {
        check(state == State.EMPTY && file != null && hasPin) { "PIN and passphrase first" }
        if (phone != null) tries = Tries(triesPath, clock)
        DurableFiles.delete(setupPath)
        state = State.OPEN
    }

    private val usable get() = db != null && (state == State.OPEN || state == State.EMPTY)

    // ---- opening ----

    /** The lock screen. On a phone every call uses up one key. */
    @Synchronized
    fun unlock(pin: String): Answer {
        check(state == State.LOCKED)
        return if (phone != null) unlockPhone(pin, phone) else unlockComputer(pin)
    }

    private fun unlockPhone(pin: String, phone: PhoneKeys): Answer {
        val file = file!!
        val tries = tries!!
        if (!tries.mayTry()) return Answer.WAIT
        val secret = stretched(pin, file.salt, file.stretch)
        try {
            tries.count()
            val payload = tryPairs(file, tries, phone, secret)
            if (payload == null) {
                if (file.limited && (tries.wrong >= Tries.LIMIT || keysLeft(file, phone) == 0)) return erase()
                if (file.limited && keysLeft(file, phone) < MIN_KEYS_FOR_FINGER) dropFinger()
                return Answer.WRONG
            }
            if (payload.erase) return erase()
            try {
                open(payload.dek)
            } catch (e: Exception) {
                // The PIN was right and the storage is the problem. That must not use up keys until everything is erased.
                replaceUsed(file, phone, secret, null, payload.dek)
                tries.forget(pairs = false)
                throw e
            }
            if (!settle(secret)) replaceUsed(file, phone, secret, setting(ERASE), dek!!)
            tries.forget(pairs = true)
            renewFinger()
            return Answer.OK
        } finally {
            secret.fill(0)
        }
    }

    /** The first pair that still has its key answers. A pair without one was used before, whatever the counter says. */
    private fun tryPairs(file: LockFile, tries: Tries, phone: PhoneKeys, secret: ByteArray): LockFile.Payload? {
        val first = if (file.limited && tries.nextPair < file.pairs.size) tries.nextPair else 0
        for (i in first until file.pairs.size) {
            val pair = file.pairs[i]
            if (file.limited) tries.usedPair(i)
            val answer = phone.hmac(pair.alias, secret) ?: continue
            return file.open(pair, slotKey(answer, secret, i))
        }
        return null
    }

    private fun keysLeft(file: LockFile, phone: PhoneKeys): Int {
        val alive = phone.aliases()
        return file.pairs.count { p -> alive.any { it.contentEquals(p.alias) } }
    }

    /**
     * A change of PIN or passphrase writes the database first and the lock file second. If the app was stopped in
     * between, the secret that just worked is the right one, and the file is written anew. True if it was.
     */
    private fun settle(secret: ByteArray): Boolean {
        if (setting(FILE_ID).contentEquals(file!!.store)) return false
        write(file!!, secret, setting(ERASE)?.takeIf { !same(secret, it) })
        return true
    }

    private fun unlockComputer(pin: String): Answer {
        val wrap = pinWrap!!
        val secret = stretched(pin, wrap.salt, pinStretch)
        val opened = wrap.open(secret)
        secret.fill(0)
        if (opened == null) return wrongPin()
        if (opened.erase) return erase()
        open(opened.dek)
        pinWrap = null
        wrongPins = 0
        return Answer.OK
    }

    private fun wrongPin(): Answer {
        if (++wrongPins < COMPUTER_LIMIT) return Answer.WRONG
        wrongPins = 0
        pinWrap?.wipe()
        pinWrap = null
        if (db != null) close()
        afterWrongPins = true
        state = State.NEEDS_PASSPHRASE
        return Answer.LOCKED
    }

    /** Computer, at the start. Guessing is slowed down by the key derivation alone. */
    @Synchronized
    fun openWithPassphrase(phrase: String): Answer {
        check(state == State.NEEDS_PASSPHRASE)
        val file = file!!
        val secret = stretched(phrase, file.salt, file.stretch)
        val payload = file.open(file.pairs[0], computerKey(secret)) ?: return Answer.WRONG
        if (payload.erase) return erase()
        open(payload.dek)
        settle(secret)
        secret.fill(0)
        afterWrongPins = false
        return Answer.OK
    }

    private fun open(key: ByteArray) {
        openDatabase(key)
        dek = key
        wrongInside = 0
        state = State.OPEN
    }

    private fun openDatabase(key: ByteArray): SqlDatabase = databases.open(databasePath.toString(), key).also { db = it }

    // ---- questions inside the open app ----

    /** Before something important. Uses no key, but a wrong answer counts, and three in a row lock the app. */
    @Synchronized
    fun confirm(pin: String): Answer {
        check(state == State.OPEN)
        val tries = tries
        if (tries != null && !tries.mayTry()) return Answer.WAIT
        val secret = pinSecret(pin)
        val right = same(secret, setting(if (phone != null) MAIN else PIN))
        val erase = same(secret, setting(if (phone != null) ERASE else PIN_ERASE))
        secret.fill(0)
        if (erase) return erase()
        if (right) {
            tries?.forget(pairs = false)
            wrongPins = 0
            wrongInside = 0
            return Answer.OK
        }
        if (tries != null) {
            tries.count()
            if (file!!.limited && tries.wrong >= Tries.LIMIT) return erase()
        } else if (wrongPin() == Answer.LOCKED) {
            return Answer.LOCKED
        }
        if (++wrongInside < INSIDE_LIMIT) return Answer.WRONG
        dropFinger()
        lock()
        return Answer.LOCKED
    }

    @Synchronized
    fun confirmPassphrase(phrase: String): Answer {
        check(state == State.OPEN && phone == null)
        val secret = stretched(phrase, file!!.salt, file!!.stretch)
        val right = same(secret, setting(MAIN))
        val erase = same(secret, setting(ERASE))
        secret.fill(0)
        return if (erase) erase() else if (right) Answer.OK else Answer.WRONG
    }

    /** Whether the secret that opens the app is the one given. Counts nothing: it is asked about a new one. */
    @Synchronized
    fun isPassphrase(phrase: String): Boolean = usable && stretched(phrase, file!!.salt, file!!.stretch).let { same(it, setting(MAIN)) }

    @Synchronized
    fun isPin(pin: String): Boolean = usable && same(pinSecret(pin), setting(if (phone != null) MAIN else PIN))

    // ---- changing ----

    /** False if it is the PIN that erases. */
    @Synchronized
    fun setPin(pin: String, text: Boolean): Boolean {
        check(usable)
        if (phone != null) {
            val file = file ?: LockFile.new(LockFile.Mode.PHONE, text, limited = true, stretch)
            val secret = stretched(pin, file.salt, file.stretch)
            if (same(secret, setting(ERASE))) return false
            write(file.with(text = text), secret, setting(ERASE))
        } else {
            val salt = setting(PIN_SALT) ?: Sealing.bytes(16).also { set(PIN_SALT, it) }
            val secret = stretched(pin, salt, pinStretch)
            if (same(secret, setting(PIN_ERASE))) return false
            set(PIN, secret)
            set(PIN_TEXT, if (text) byteArrayOf(1) else null)
        }
        return true
    }

    /** Computer only. False if it is the passphrase that erases. */
    @Synchronized
    fun setPassphrase(phrase: String): Boolean {
        check(usable && phone == null)
        val file = file ?: LockFile.new(LockFile.Mode.COMPUTER, text = true, limited = false, stretch)
        val secret = stretched(phrase, file.salt, file.stretch)
        if (same(secret, setting(ERASE))) return false
        write(file, secret, setting(ERASE))
        return true
    }

    /** [phrase] is for a computer, where the start and the running app ask for different things. */
    @Synchronized
    fun setErase(pin: String, phrase: String?) {
        check(state == State.OPEN && (phrase == null) == (phone != null))
        val file = file!!
        val atStart = stretched(phrase ?: pin, file.salt, file.stretch)
        require(!same(atStart, setting(MAIN))) { "the same secret cannot open and erase" }
        if (phone == null) {
            val running = pinSecret(pin)
            require(!same(running, setting(PIN))) { "the same secret cannot open and erase" }
            set(PIN_ERASE, running)
        }
        write(file, setting(MAIN)!!, atStart)
    }

    @Synchronized
    fun clearErase() {
        check(state == State.OPEN)
        set(PIN_ERASE, null)
        write(file!!, setting(MAIN)!!, null)
    }

    /** Off means keys without a limit, and waits that stay at three hours. */
    @Synchronized
    fun setEraseAfterTen(on: Boolean) {
        check(state == State.OPEN && phone != null)
        write(file!!.with(limited = on), setting(MAIN)!!, setting(ERASE))
    }

    /** Wraps the database key anew everywhere. The old file is replaced before its keys are deleted. */
    private fun write(old: LockFile, main: ByteArray, erase: ByteArray?) {
        val named = old.renamed()
        val new = named.with(pairs = List(old.mode.pairs) { newPair(named, it, main, erase, dek!!) })
        db!!.transaction {
            set(FILE_ID, named.store)
            set(MAIN, main)
            set(ERASE, erase)
        }
        replace(new)
        tries?.forget(pairs = true)
    }

    private fun newPair(file: LockFile, index: Int, main: ByteArray, erase: ByteArray?, dek: ByteArray): LockFile.Pair {
        val alias = Sealing.bytes(LockFile.ALIAS)
        if (phone == null) return file.pair(alias, computerKey(main), erase?.let(::computerKey), dek)
        val key = Sealing.bytes(LockFile.KEY)
        try {
            val open = slotKey(Sealing.hmac(key, main), main, index)
            val wipe = erase?.let { slotKey(Sealing.hmac(key, it), it, index) }
            phone.create(alias, key, once = file.limited)
            return file.pair(alias, open, wipe, dek)
        } finally {
            key.fill(0)
        }
    }

    /** After a right PIN: pairs whose key was used get new ones, the others stay as they are. */
    private fun replaceUsed(old: LockFile, phone: PhoneKeys, main: ByteArray, erase: ByteArray?, dek: ByteArray) {
        if (!old.limited) return
        val alive = phone.aliases()
        val used = tries!!.nextPair
        replace(old.with(pairs = old.pairs.mapIndexed { i, p -> if (i < used || alive.none { it.contentEquals(p.alias) }) newPair(old, i, main, erase, dek) else p }))
    }

    private fun replace(new: LockFile) {
        DurableFiles.write(lockPath, new.encode())
        file = new
        if (phone != null) tidyKeys(new, phone)
    }

    // ---- fingerprint ----

    val fingerPossible: Boolean get() = finger?.possible == true
    val fingerOn: Boolean get() = setting(FINGER) != null

    /** Whether a finger is enough right now: not after a restart, a day, "Lock now" or too many wrong tries. */
    val fingerNow: Boolean @Synchronized get() = state == State.LOCKED && fingerBlob() != null

    @Synchronized
    fun setFinger(on: Boolean): Boolean {
        check(state == State.OPEN)
        dropFinger()
        set(FINGER, null)
        if (!on) return true
        if (!fingerPossible) return false
        set(FINGER, byteArrayOf(1))
        renewFinger()
        return fingerBlob() != null
    }

    @Synchronized
    fun fingerCipher(): Cipher? {
        if (fingerBlob() == null) return null
        return finger?.cipher(file!!.biometric!!) ?: null.also { dropFinger() }
    }

    @Synchronized
    fun unlockWithFinger(cipher: Cipher): Answer {
        check(state == State.LOCKED)
        val blob = fingerBlob() ?: return Answer.WRONG
        val key = finger!!.unwrap(file!!.biometric!!, cipher, blob)
        if (key == null) {
            dropFinger()
            return Answer.WRONG
        }
        open(key)
        return Answer.OK
    }

    /** From here on only the PIN opens the app. */
    @Synchronized
    fun dropFinger() {
        val f = finger ?: return
        DurableFiles.delete(fingerPath)
        val old = file ?: return
        if (old.biometric != null) replace(old.with(biometric = null))
        f.aliases().forEach(f::delete)
    }

    private fun renewFinger() {
        val f = finger ?: return
        if (setting(FINGER) == null) return
        dropFinger()
        val alias = Sealing.bytes(LockFile.ALIAS)
        val blob = try {
            f.wrap(alias, dek!!)
        } catch (e: java.security.GeneralSecurityException) {
            // No finger is enrolled any more, or the phone refuses: the PIN is enough.
            f.delete(alias)
            return
        }
        replace(file!!.with(biometric = alias))
        DurableFiles.write(fingerPath, ByteBuffer.allocate(12 + blob.size).putInt(clock.boot()).putLong(clock.elapsed()).put(blob).array())
    }

    private fun fingerBlob(): ByteArray? {
        if (finger == null || file?.biometric == null) return null
        val bytes = DurableFiles.read(fingerPath)
        if (bytes != null && bytes.size > 12) {
            val b = ByteBuffer.wrap(bytes)
            val sameBoot = b.getInt() == clock.boot()
            val age = clock.elapsed() - b.getLong()
            if (sameBoot && age in 0 until FINGER_MS) return bytes.copyOfRange(12, bytes.size)
        }
        dropFinger()
        return null
    }

    // ---- locking ----

    /** [now] is "Lock now": after it only the PIN opens the app, not the fingerprint. */
    @Synchronized
    fun lock(now: Boolean = false) {
        if (state != State.OPEN) return
        if (phone == null) {
            val pin = setting(PIN)
            pinWrap = pin?.let { PinWrap(setting(PIN_SALT)!!, setting(PIN_TEXT) != null, it, setting(PIN_ERASE), dek!!) }
            close()
            state = if (pin == null) State.NEEDS_PASSPHRASE else State.LOCKED
        } else {
            if (now) dropFinger()
            close()
            state = State.LOCKED
        }
    }

    private fun close() {
        events.closing()
        closeDatabase()
        wrongInside = 0
    }

    private fun closeDatabase() {
        db?.close()
        db = null
        dek?.fill(0)
        dek = null
    }

    // ---- erasing ----

    /** Keys first: from then on nobody can read what is left on this phone. Then the files. */
    @Synchronized
    fun erase(): Answer {
        eraseKeys()
        if (db != null) {
            try {
                events.closing()
            } finally {
                closeDatabase()
            }
        }
        eraseEverything()
        state = State.EMPTY
        return Answer.ERASED
    }

    private fun eraseKeys() {
        if (phone != null) {
            phone.aliases().forEach(phone::delete)
            finger?.let { f -> f.aliases().forEach(f::delete) }
        } else {
            DurableFiles.overwrite(lockPath)
        }
    }

    private fun eraseEverything() {
        eraseKeys()
        pinWrap?.wipe()
        pinWrap = null
        file = null
        tries = null
        wrongPins = 0
        wrongInside = 0
        afterWrongPins = false
        if (folder.exists()) {
            DurableFiles.delete(lockPath)
            // Photos can be many: the folder gets out of the way at once and is emptied afterwards.
            val old = folder.resolveSibling("${folder.name}$REMAINS${System.nanoTime()}")
            val moved = try {
                java.nio.file.Files.move(folder, old)
                true
            } catch (e: java.io.IOException) {
                false
            }
            if (!moved) {
                DurableFiles.deleteTree(folder)
            } else {
                Thread({ DurableFiles.deleteTree(old) }, "quietly-erase").start()
            }
        }
        events.erased()
    }

    /** What an erase left behind when the app was stopped in the middle. */
    private fun removeOldRemains() {
        val parent = folder.toAbsolutePath().parent
        if (!parent.exists()) return
        parent.listDirectoryEntries("${folder.name}$REMAINS*").forEach(DurableFiles::deleteTree)
    }

    // ---- small things ----

    private fun setting(key: String): ByteArray? = db?.query("SELECT value FROM account WHERE key = ?", key) { it.blob(0) }?.firstOrNull()

    private fun set(key: String, value: ByteArray?) {
        if (value == null) {
            db!!.execute("DELETE FROM account WHERE key = ?", key)
        } else {
            db!!.execute("INSERT INTO account (key, value) VALUES (?, ?) ON CONFLICT (key) DO UPDATE SET value = excluded.value", key, value)
        }
    }

    private fun pinSecret(pin: String): ByteArray =
        if (phone != null) stretched(pin, file!!.salt, file!!.stretch) else stretched(pin, setting(PIN_SALT)!!, pinStretch)

    private fun stretched(secret: String, salt: ByteArray, s: Stretch): ByteArray {
        // The same letters must give the same bytes, whichever keyboard typed them.
        val bytes = Normalizer.normalize(secret, Normalizer.Form.NFC).toByteArray()
        return argon.hash(bytes, salt, s.time, s.memoryKiB, s.threads, LockFile.KEY).also { bytes.fill(0) }
    }

    private fun same(a: ByteArray, b: ByteArray?) = b != null && MessageDigest.isEqual(a, b)

    private fun slotKey(answer: ByteArray, secret: ByteArray, index: Int) = Sealing.hkdf(answer + secret, "quietly/2 unlock-slot".toByteArray() + index.toByte())

    /** The database key while a computer is locked: in memory only, under the two PINs. */
    private class PinWrap(val salt: ByteArray, val text: Boolean, open: ByteArray, erase: ByteArray?, dek: ByteArray) {
        private val file = LockFile.new(LockFile.Mode.COMPUTER, text, limited = false, Stretch.PHONE)
        private val pair = file.pair(Sealing.bytes(LockFile.ALIAS), pinKey(open), erase?.let(::pinKey), dek)

        fun open(secret: ByteArray) = file.open(pair, pinKey(secret))
        fun wipe() = pair.slots.forEach { it.fill(0) }
        private fun pinKey(secret: ByteArray) = Sealing.hkdf(secret, "quietly/2 running-slot".toByteArray())
    }

    companion object {
        private const val MAIN = "lock.main"
        private const val ERASE = "lock.erase"
        private const val FILE_ID = "lock.file"
        private const val PIN = "lock.pin"
        private const val PIN_ERASE = "lock.pin_erase"
        private const val PIN_SALT = "lock.pin_salt"
        private const val PIN_TEXT = "lock.pin_text"
        private const val FINGER = "lock.finger"
        private const val REMAINS = ".erased-"
        private const val MIN_KEYS_FOR_FINGER = 5
        private const val COMPUTER_LIMIT = 5
        private const val INSIDE_LIMIT = 3
        private const val FINGER_MS = 24 * 3600 * 1000L

        private fun computerKey(secret: ByteArray) = Sealing.hkdf(secret, "quietly/2 computer-slot".toByteArray())
    }
}
