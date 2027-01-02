package org.quietly.app

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.quietly.app.core.Answer
import org.quietly.app.core.AppCore
import org.quietly.app.core.Arrived
import org.quietly.app.core.ChatItem
import org.quietly.app.core.Conversation
import org.quietly.app.core.DeviceItem
import org.quietly.app.core.FileItem
import org.quietly.app.core.FoundUser
import org.quietly.app.core.Hit
import org.quietly.app.core.LinkOffer
import org.quietly.app.core.Me
import org.quietly.app.core.MessageItem
import org.quietly.app.core.Messages
import org.quietly.app.core.Network
import org.quietly.app.core.PhotoItem
import org.quietly.app.core.PhotoState
import org.quietly.app.core.Pick
import org.quietly.app.core.Prepared
import org.quietly.app.core.Problem
import org.quietly.app.core.QrMatrix
import org.quietly.app.core.SafetyNumber
import org.quietly.app.core.ScanResult
import org.quietly.app.core.SearchKind
import org.quietly.app.core.SearchResult
import org.quietly.app.core.SecurityState
import org.quietly.app.core.Stage
import org.quietly.app.core.Trouble
import org.quietly.app.ui.colourOf
import org.quietly.client.api.ApiException
import org.quietly.client.api.ClockWrong
import org.quietly.client.api.Server
import org.quietly.client.api.ServerUrl
import org.quietly.client.api.Usernames
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.RecoveryStatus
import org.quietly.client.crypto.CryptoException
import org.quietly.client.crypto.Encoding
import org.quietly.client.db.Attachment
import org.quietly.client.db.AttachmentKind
import org.quietly.client.db.ContactState
import org.quietly.client.db.MessageStore
import org.quietly.client.db.SearchFilter
import org.quietly.client.engine.Account
import org.quietly.client.engine.Connection
import org.quietly.client.engine.Engine
import org.quietly.client.engine.Entrance
import org.quietly.client.engine.Found
import org.quietly.client.engine.LinkRefused
import org.quietly.client.engine.LinkToMain
import org.quietly.client.engine.Recovered
import org.quietly.client.engine.RecoveryRefused
import org.quietly.client.engine.Parcel
import org.quietly.client.lock.AppLock
import org.quietly.client.lock.FileVault
import org.quietly.client.lock.Stretch
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.random.asKotlinRandom
import org.quietly.client.engine.Trouble as AccountTrouble

/**
 * The app behind the screens: the lock, the open account and what the screens see of it. One per process.
 *
 * Everything about the lock runs on one thread of its own. An account exists here only between unlocking and locking.
 */
class RealCore(internal val device: Device, internal val crypto: Crypto, stretch: Stretch? = null, pinStretch: Stretch = Stretch.PHONE) : AppCore {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    internal val lockThread = Executors.newSingleThreadExecutor { Thread(it, "quietly-lock").apply { isDaemon = true } }.asCoroutineDispatcher()
    internal val random = SecureRandom().asKotlinRandom()
    internal val now: () -> Long = System::currentTimeMillis
    internal val entrance = Entrance(crypto, now, random)
    val small = SmallFile(device.folder, device)

    internal val appLock = AppLock(
        device.folder, device.databases, crypto::argon2id, device.clock, device.phoneKeys, device.biometricKeys,
        object : AppLock.Events {
            override fun closing() = endSession()
            override fun erased() {
                small.forget()
                waking.load()
                device.erased()
            }
        },
        stretch ?: if (device.phoneKeys != null) Stretch.PHONE else Stretch.COMPUTER, pinStretch,
    )

    @Volatile
    internal var session: Session? = null

    override val stage = MutableStateFlow<Stage>(Stage.Starting)
    override val network = MutableStateFlow(Network.ONLINE)
    override val security = MutableStateFlow(SecurityState())
    override val chats = MutableStateFlow<List<ChatItem>?>(null)
    override val devices = MutableStateFlow<List<DeviceItem>>(emptyList())
    override val linkedNotice = MutableStateFlow<DeviceItem?>(null)
    val waking = Waking(this)
    override val push get() = waking.push
    override val trouble = MutableStateFlow<Trouble?>(null)
    override val plainHttp = MutableStateFlow(false)
    override val failures = MutableSharedFlow<Problem>(extraBufferCapacity = 8)
    override val linking = true
    override val lock = RealLock(this)
    override val entry = RealEntry(this)

    /** Whether somebody looks at the app. Then a new message needs no notification. */
    @Volatile
    var visible = false
        set(v) {
            field = v
            if (v) device.clearNotifications()
        }

    /** The look is needed before the first frame, the lock right after it. */
    fun start() {
        small.load()
        waking.load()
        scope.launch {
            withContext(lockThread) {
                device.deleteOpenedFiles()
                appLock.start()
                showLock()
            }
        }
    }

    // ---- opening and closing ----

    /** On the thread of the lock. */
    internal fun openSession() {
        val db = appLock.database!!
        val account = Account(db, crypto)
        val url = ServerUrl.parse(account.server!!, device.addressRule)
        val server = Server(url, device.httpEngine(url), now)
        val store = MessageStore(db) { Normalizer.normalize(it, Normalizer.Form.NFC) }
        val engine = Engine(db, store, crypto, server, now, random, FileVault(appLock.attachments))
        val s = Session(db, store, engine, server, crypto)
        session = s
        plainHttp.value = url.scheme == "http"
        showChats(s)
        showDevices(s)
        showSecurity()
        network.value = Network.ONLINE
        watch(s)
        s.run()
        showMe(s)
        waking.prepare(s)
        device.connectionChanged()
    }

    internal fun showMe(s: Session) {
        stage.value = Stage.Open(Me(s.engine.username, s.engine.host, arrived(s.engine), s.engine.myDevices().any { it.current && it.primary }))
    }

    private fun arrived(e: Engine) = Arrived.entries.firstOrNull { it.name == e.arrived } ?: Arrived.NEW

    private fun watch(s: Session) {
        val bell = Channel<Unit>(Channel.CONFLATED)
        s.scope.launch { s.store.changes.collect { bell.trySend(Unit) } }
        s.scope.launch { s.engine.connection.collect { bell.trySend(Unit) } }
        s.scope.launch {
            for (x in bell) {
                showChats(s)
                showDevices(s)
                delay(50)
            }
        }
        s.scope.launch {
            s.engine.connection.collectLatest {
                // A connection that comes back at once is not worth a word.
                if (it != Connection.ONLINE) delay(1_500)
                network.value = when (it) {
                    Connection.ONLINE -> Network.ONLINE
                    Connection.CONNECTING -> Network.CONNECTING
                    Connection.OFFLINE -> Network.OFFLINE
                }
                showDevices(s)
            }
        }
        s.scope.launch {
            combine(s.engine.trouble, s.engine.gap, s.engine.clockWrong, s.engine.notAccepted) { t, gap, clock, refused ->
                when (t) {
                    AccountTrouble.KEY_CHANGED -> Trouble.KEY_CHANGED
                    AccountTrouble.REMOVED -> Trouble.REMOVED
                    AccountTrouble.NEEDS_CODE -> Trouble.NEEDS_CODE
                    null -> if (gap != null) Trouble.GAP else if (clock) Trouble.CLOCK else if (refused) Trouble.NOT_ACCEPTED else null
                }
            }.collect { trouble.value = it }
        }
        s.scope.launch { s.engine.news.collect { chat -> if (!visible && s.store.contact(chat)?.muted != true) device.notifyNewMessage() } }
    }

    /** The database is about to close. Called on the thread of the lock. */
    private fun endSession() {
        val s = session ?: return
        session = null
        s.close()
        chats.value = null
        devices.value = emptyList()
        trouble.value = null
        linkedNotice.value = null
        synchronized(cache) {
            cache.clear()
            cached = 0
        }
        thumbs.clear()
        found.clear()
        device.deleteOpenedFiles()
    }

    /** What the lock says is what the app shows. On the thread of the lock. */
    internal fun showLock() {
        lock.publish()
        stage.value = when (appLock.state) {
            AppLock.State.EMPTY -> Stage.Welcome
            AppLock.State.NEEDS_PASSPHRASE -> Stage.NeedPassphrase(appLock.afterWrongPins)
            AppLock.State.LOCKED -> Stage.Locked
            AppLock.State.DAMAGED -> Stage.Damaged
            AppLock.State.OPEN -> return
        }
        if (appLock.state == AppLock.State.EMPTY) {
            security.value = SecurityState()
            plainHttp.value = false
        }
        device.connectionChanged()
    }

    override suspend fun eraseDevice() = withContext(lockThread) {
        appLock.erase()
        showLock()
    }

    /** The phone has a network again, or another one. */
    fun networkChanged() {
        session?.engine?.reconnect()
    }

    // ---- what the screens see ----

    internal fun items(s: Session) = Items(s, thumbs)

    private fun showChats(s: Session) {
        val items = items(s)
        // Blocked strangers have nothing to show. They are found by their username.
        val list = (s.store.requests() + s.store.chats()).filter { it.contact.state != ContactState.BLOCKED || it.last != null }.map(items::chat)
        if (!s.closed) chats.value = list
    }

    private fun showDevices(s: Session) {
        fun item(d: Engine.MyDevice) = DeviceItem(d.id, d.name, d.primary, d.current, d.sinceMs)
        val all = s.engine.myDevices().map(::item)
        val notice = s.engine.linkedNotice?.let(::item)
        if (s.closed) return
        devices.value = all
        linkedNotice.value = notice
    }

    internal fun showSecurity() {
        val s = session ?: return
        security.value = lock.security(s)
    }

    private suspend fun <T> use(otherwise: T, f: suspend (Session) -> T): T {
        val s = session ?: return otherwise
        return try {
            s.use(otherwise) { f(s) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(e)
            otherwise
        }
    }

    internal fun report(e: Exception) {
        // Most of what fails here is this device: a full disk, a file that is gone.
        failures.tryEmit(if (e is ApiException) problem(e) else Problem.OTHER)
    }

    internal suspend fun <T> ask(f: suspend (Session) -> T): Answer<T> {
        val s = session ?: return Answer.No(Problem.OTHER)
        return try {
            s.use(null) { f(s) }?.let { Answer.Ok(it) } ?: Answer.No(Problem.OTHER)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Answer.No(problem(e))
        }
    }

    internal fun problem(e: Exception): Problem {
        device.failed(e)
        return explain(e)
    }

    private fun explain(e: Exception): Problem = when {
        e is LinkRefused -> when (e.why) {
            LinkRefused.Why.NOT_A_CODE -> Problem.BAD_CODE
            LinkRefused.Why.OTHER_SERVER -> Problem.OTHER_SERVER
            LinkRefused.Why.TOO_MANY -> Problem.TOO_MANY_DEVICES
            LinkRefused.Why.EXPIRED -> Problem.EXPIRED
            LinkRefused.Why.DISTURBED -> Problem.CODE_USED
        }
        e is ClockWrong -> Problem.CLOCK
        e is RecoveryRefused -> if (e.status == RecoveryStatus.REPLACED) Problem.CODE_REPLACED else Problem.CODE_OTHER_USER
        e is ApiException -> when (e.code) {
            "rate_limited", "queue_full", "storage_full", "pow_stale" -> Problem.LIMIT
            "username_taken" -> Problem.TAKEN
            "username_invalid" -> Problem.NOT_FOUND
            "invite_invalid" -> Problem.INVITE
            "registration_closed" -> Problem.CLOSED
            "user_not_found" -> Problem.NOT_FOUND
            "version_mismatch" -> Problem.VERSION
            else -> if (e.status >= 500 || e.code == "bad_answer" || e.code == "http_404") Problem.NETWORK else Problem.OTHER
        }
        e is IOException || e is kotlinx.coroutines.TimeoutCancellationException -> Problem.NETWORK
        e is CryptoException || e is RuntimeException -> Problem.OTHER
        else -> Problem.NETWORK
    }

    // ---- chats ----

    override fun conversation(chatId: String): Conversation {
        val s = session ?: return Gone
        return s.talk(chatId) { Talk(this, s, chatId) }
    }

    /** For a screen that asks in the moment in which the app locks. */
    private object Gone : Conversation {
        override val messages = MutableStateFlow(Messages())
        override fun loadOlder() = Unit
        override fun loadNewer() = Unit
        override suspend fun showAround(messageId: String) = Unit
        override suspend fun showLatest() = Unit
        override suspend fun find(query: String) = emptyList<String>()
        override fun read() = Unit
        override fun saveDraft(text: String) = Unit
        override suspend fun send(text: String, replyTo: String?) = Unit
        override suspend fun sendPrepared(items: List<Prepared>, caption: String, replyTo: String?) = Unit
        override suspend fun edit(messageId: String, text: String) = Unit
        override suspend fun react(messageId: String, emoji: String) = Unit
        override suspend fun retry(messageId: String) = Unit
        override suspend fun cancel(messageId: String) = Unit
        override suspend fun delete(messageId: String, forBoth: Boolean) = Unit
        override suspend fun undoDelete(messageId: String) = Unit
        override suspend fun download(messageId: String) = Unit
        override suspend fun edits(messageId: String) = emptyList<org.quietly.app.core.EditItem>()
    }

    override suspend fun search(query: String, kind: SearchKind): SearchResult = use(SearchResult(query, kind, emptyList(), emptyList())) { s ->
        val items = items(s)
        val all = chats.value.orEmpty().filter { !it.request }
        if (kind == SearchKind.ALL && query.isBlank()) return@use SearchResult(query, kind, all.take(5), emptyList())
        val named = all.filter { it.name.contains(query, ignoreCase = true) || it.username.contains(query, ignoreCase = true) }
        val filter = SearchFilter.entries[kind.ordinal]
        var hits = s.store.search(query, filter)
        // Few photos have words of their own, so the name of the chat finds them as well.
        if (kind == SearchKind.PHOTOS && query.isNotBlank()) hits = (hits + named.flatMap { s.store.search("", filter, it.id) }).distinctBy { it.message.id }.sortedByDescending { it.message.id }
        SearchResult(query, kind, if (kind == SearchKind.ALL) named else emptyList(), hits.map { Hit(items.chat(it.contact), items.message(it.message)) })
    }

    private val found = ConcurrentHashMap<String, Found>()

    override suspend fun findUser(username: String): Answer<FoundUser> {
        val name = Usernames.tidy(username)
        if (name == session?.engine?.username) return Answer.No(Problem.YOURSELF)
        if (!Usernames.isValid(name)) return Answer.No(Problem.NOT_FOUND)
        return ask { s ->
            val f = s.engine.find(name)
            found[f.userId] = f
            val known = s.store.contact(f.userId)
            FoundUser(f.userId, f.username, known?.displayName ?: f.username, colourOf(f.userId), known != null)
        }
    }

    override suspend fun startChat(user: FoundUser): Answer<String> = ask { s -> s.engine.start(found[user.id] ?: s.engine.find(user.username)).also { showChats(s) } }

    override suspend fun acceptRequest(chatId: String) = use(Unit) { it.engine.accept(chatId) }
    override suspend fun deleteChat(chatId: String) = use(Unit) { it.engine.forget(chatId) }
    override suspend fun setBlocked(chatId: String, blocked: Boolean) = use(Unit) { s ->
        val stranger = s.store.contact(chatId)?.state == ContactState.REQUEST
        s.engine.setBlocked(chatId, blocked)
        if (stranger) s.engine.clear(chatId)
    }

    override suspend fun setMuted(chatId: String, muted: Boolean) = use(Unit) { it.engine.setMuted(chatId, muted) }
    override suspend fun rename(chatId: String, name: String) = use(Unit) { it.engine.rename(chatId, name) }
    override suspend fun clear(chatId: String) = use(Unit) { it.engine.clear(chatId) }
    override suspend fun setVerified(chatId: String, verified: Boolean) = use(Unit) { it.engine.setVerified(chatId, verified) }
    override suspend fun acceptNewKeys(chatId: String) = use(Unit) { it.engine.acceptKeys(chatId) }

    override suspend fun safetyNumber(chatId: String): SafetyNumber? = use(null) { s ->
        s.engine.safetyNumber(chatId)?.let { SafetyNumber(it.digits.filter(Char::isDigit).chunked(5), QrCodes.of(Encoding.b64url(it.qr))) }
    }

    override suspend fun myQr(): QrMatrix? = use(null) { s -> QrCodes.of(Codes.contact(Codes.Contact(s.engine.host, s.engine.username, s.engine.fingerprint()))) }

    override suspend fun scanned(text: String, chatId: String?): ScanResult = use(ScanResult.FAILED) { s ->
        val person = Codes.contact(text)
        val bytes = QrCodes.bytes(text)
        val matches: (String) -> Boolean? = { chat ->
            if (person == null) bytes?.let { s.engine.safetyMatches(chat, it) }
            else if (person.server != s.engine.host || person.username != s.store.contact(chat)?.username) null
            else s.engine.hasFingerprint(chat, person.fingerprint)
        }
        val chat: String
        val same: Boolean?
        if (chatId != null) {
            chat = chatId
            same = matches(chat)
        } else if (person == null) {
            // The code on a friend's safety number page is for one chat, and this finds out which.
            val all = s.store.contacts().filter { it.state == ContactState.ACCEPTED }.map { it.userId to matches(it.userId) }
            chat = all.firstOrNull { it.second == true }?.first.orEmpty()
            same = if (all.any { it.second == true }) true else if (all.any { it.second == false }) false else null
        } else {
            if (person.server != s.engine.host || person.username == s.engine.username) return@use ScanResult.NOT_OURS
            val f = try {
                s.engine.find(person.username)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                return@use ScanResult.FAILED
            }
            // The server may give out other keys than the ones on the friend's screen. Then nothing is stored.
            same = f.fingerprint.contentEquals(person.fingerprint)
            chat = if (same) s.engine.start(f) else f.userId
        }
        if (same == true) s.engine.setVerified(chat, true)
        when (same) {
            true -> ScanResult.VERIFIED
            false -> ScanResult.DIFFERENT
            null -> ScanResult.NOT_OURS
        }
    }

    /** "Delete for me" can be taken back as long as the message at the bottom of the screen offers it. */
    internal fun hide(s: Session, message: Long) {
        s.store.hide(message)
        s.scope.launch {
            delay(UNDO)
            s.engine.purge()
        }
    }

    // ---- photos and files ----

    private val thumbs = ConcurrentHashMap<String, ByteArray>()
    private val cache = LinkedHashMap<String, ImageBitmap>(16, 0.75f, true)
    private var cached = 0L
    private val decoders = Semaphore(2)

    private fun remember(key: String, image: ImageBitmap) = synchronized(cache) {
        if (session == null) return@synchronized
        cache.put(key, image)?.let { cached -= it.bytes }
        cached += image.bytes
        val oldest = cache.entries.iterator()
        while (cached > (if (device.phone) 64L else 192L) * 1024 * 1024 && oldest.hasNext()) {
            cached -= oldest.next().value.bytes
            oldest.remove()
        }
    }

    private val ImageBitmap.bytes get() = 4L * width * height

    private fun seen(photo: PhotoItem, side: Int = 0) = synchronized(cache) { SIDES.firstNotNullOfOrNull { if (it >= side) cache["${photo.id}@$it"] else null } }

    override suspend fun picture(photo: PhotoItem, maxPx: Int): ImageBitmap? {
        val side = SIDES.firstOrNull { it >= maxPx } ?: SIDES.last()
        seen(photo, side)?.let { return it }
        return use(null) { s ->
            decoders.withPermit {
                val bytes = s.store.let { items(s).attachment(photo.id) }?.let { content(s, it) } ?: return@withPermit null
                device.pictures.decode(bytes, side)?.also { remember("${photo.id}@$side", it) }
            }
        }
    }

    private fun content(s: Session, a: Attachment): ByteArray? {
        if (a.size > PHOTO_BYTES) return null
        val out = ByteArrayOutputStream(a.size.toInt())
        return if (s.engine.open(a) { out.write(it) }) out.toByteArray() else null
    }

    override fun blurred(photo: PhotoItem): ImageBitmap? {
        if (photo.state == PhotoState.READY) seen(photo)?.let { return it }
        val key = "${photo.id}@tiny"
        synchronized(cache) { cache[key] }?.let { return it }
        val small = thumbs[photo.id]?.let(org.quietly.client.media.ThumbHash::decode) ?: return null
        return device.pictures.bitmap(small.width, small.height, small.argb).also { remember(key, it) }
    }

    override suspend fun savePhoto(photo: PhotoItem): Boolean = use(false) { s ->
        val bytes = items(s).attachment(photo.id)?.let { content(s, it) } ?: return@use false
        val type = Pictures.typeOf(bytes) ?: return@use false
        val name = "Quietly-" + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-" + photo.id.replace('/', '-')
        device.savePhoto("$name.${if (type == "image/jpeg") "jpg" else type.substringAfter('/')}", type) { it.write(bytes) }
    }

    /** The type comes from the name, because what the sender declared may be anything. */
    private fun typeOf(name: String) = java.net.URLConnection.guessContentTypeFromName(name) ?: "application/octet-stream"

    private fun write(s: Session, id: String): (java.io.OutputStream) -> Unit = { out ->
        val a = items(s).attachment(id) ?: throw IOException("the file is gone")
        if (!s.engine.open(a) { out.write(it) }) throw IOException("the file is damaged")
    }

    override suspend fun openFile(file: FileItem): Boolean = use(false) { s -> device.openFile(file.name, typeOf(file.name), write(s, file.id)) }
    override suspend fun saveFile(file: FileItem): Boolean = use(false) { s ->
        device.saveFile(file.name, typeOf(file.name), write(s, file.id))?.also { if (!it) failures.tryEmit(Problem.OTHER) } ?: false
    }

    private class Chosen(val pick: Pick, val photo: NewPhoto?, val size: Long)

    override suspend fun prepare(pick: Pick): Prepared? = withContext(Dispatchers.IO) {
        try {
            if (pick.image) {
                val original = pick.read(PHOTO_BYTES)
                val photo = original?.let { decoders.withPermit { device.pictures.prepare(it) } }
                if (photo != null) return@withContext Prepared(pick.name, photo.preview, photo.jpeg.size.toLong(), original.size.toLong(), false, Chosen(pick, photo, original.size.toLong()))
            }
            var size = 0L
            if (!pick.pieces { size += it.size } || size !in 1..FILE_BYTES || crypto.objectSize(size) > FILE_BYTES) return@withContext null
            Prepared(pick.name, null, null, size, true, Chosen(pick, null, size))
        } catch (e: IOException) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    override fun discard(prepared: List<Prepared>) = Unit

    /** Photos go together in one message, every file in one of its own. */
    internal fun send(s: Session, chat: String, items: List<Prepared>, caption: String?, replyTo: Long?) {
        val (photos, files) = items.partition { !it.asFile && (it.handle as Chosen).photo != null }
        if (photos.isNotEmpty()) {
            val parcels = photos.map { p ->
                val photo = (p.handle as Chosen).photo!!
                Parcel(AttachmentKind.IMAGE, photo.jpeg.size.toLong(), "image/jpeg", null, photo.width, photo.height, photo.thumb) { it(photo.jpeg) }
            }
            s.engine.send(chat, parcels, caption, replyTo)
        }
        files.forEachIndexed { i, p ->
            val chosen = p.handle as Chosen
            val first = i == 0 && photos.isEmpty()
            val parcel = Parcel(AttachmentKind.FILE, chosen.size, typeOf(p.name), org.quietly.client.engine.fileName(p.name)) { if (!chosen.pick.pieces(it)) throw IOException("the file cannot be read any more") }
            s.engine.send(chat, listOf(parcel), caption.takeIf { first }, replyTo.takeIf { first })
        }
    }

    override suspend fun sharedPhotos(chatId: String, limit: Int): List<Pair<MessageItem, PhotoItem>> = use(emptyList()) { s ->
        val items = items(s)
        s.store.search("", SearchFilter.PHOTOS, chatId, limit).asSequence().map { items.message(it.message) }
            .flatMap { m -> m.photos.reversed().filter { it.state == PhotoState.READY }.map { m to it } }.take(limit).toList()
    }

    // ---- the account ----

    override suspend fun recoveryCode(): String = use("") { it.engine.recoveryCode?.filter(Char::isLetterOrDigit).orEmpty() }

    override suspend fun checkRecoveryGroups(third: String, seventh: String): List<Int> = use(listOf(3, 7)) { s ->
        val groups = s.engine.recoveryCode?.filter(Char::isLetterOrDigit).orEmpty().chunked(4)
        val bad = listOfNotNull(3.takeIf { groups.getOrNull(2) != third }, 7.takeIf { groups.getOrNull(6) != seventh })
        if (bad.isEmpty()) {
            s.engine.recoverySaved = true
            withContext(lockThread) { showSecurity() }
        }
        bad
    }

    override fun recoveryLater() {
        scope.launch(lockThread) { showSecurity() }
    }

    override suspend fun resetIdentity(): Answer<Unit> = newKeys(null)

    /** The connection stops for that, because it works with the old ones. */
    internal suspend fun newKeys(r: Recovered?): Answer<Unit> = ask { s ->
        s.pause { s.engine.resetKeys(r) }
        withContext(lockThread) { showSecurity() }
        showDevices(s)
    }

    override suspend fun removeDevice(number: Int): Answer<Unit> = ask { it.engine.removeDevice(number) }

    override fun closeLinkedNotice() {
        linkedNotice.value = null
        val s = session ?: return
        s.scope.launch { s.engine.closeLinkedNotice() }
    }

    private var joining: LinkToMain? = null

    override suspend fun linkScanned(text: String): Answer<LinkOffer> = ask { s ->
        joining?.cancel()
        joining = null
        s.engine.link(text).let {
            joining = it
            LinkOffer(it.deviceName, it.digits)
        }
    }

    override suspend fun linkConfirm(same: Boolean): Answer<Unit> = ask {
        val j = joining ?: throw LinkRefused(LinkRefused.Why.EXPIRED)
        joining = null
        if (same) j.confirm() else j.cancel()
    }

    override suspend fun deleteAccount(): Answer<Unit> {
        val a = ask { it.engine.deleteAccount() }
        if (a is Answer.Ok) eraseDevice()
        return a
    }

    // ---- waking a locked phone ----

    override fun setPush(on: Boolean) {
        if (on && !device.hasPush()) failures.tryEmit(Problem.NO_PUSH_APP) else waking.choose(on)
    }

    internal companion object {
        /** Sizes in which pictures are decoded, so that one serves several places. */
        val SIDES = listOf(256, 512, 1024, 2048, Pictures.SHOW_SIDE)
        const val PHOTO_BYTES = 60L * 1024 * 1024

        /** Encrypted and padded, as the server counts it. */
        const val FILE_BYTES = 100L * 1024 * 1024
        const val UNDO = 8_000L
    }
}
