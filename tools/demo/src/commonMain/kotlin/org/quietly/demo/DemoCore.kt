package org.quietly.demo

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.decodeToImageBitmap
import org.quietly.app.core.Answer
import org.quietly.app.core.AppCore
import org.quietly.app.core.Arrived
import org.quietly.app.core.ChatItem
import org.quietly.app.core.Conversation
import org.quietly.app.core.DeviceItem
import org.quietly.app.core.EditItem
import org.quietly.app.core.Entry
import org.quietly.app.core.FileItem
import org.quietly.app.core.FoundUser
import org.quietly.app.core.Hit
import org.quietly.app.core.Invite
import org.quietly.app.core.LinkOffer
import org.quietly.app.core.Lock
import org.quietly.app.core.LockState
import org.quietly.app.core.Me
import org.quietly.app.core.MessageItem
import org.quietly.app.core.MessageStatus
import org.quietly.app.core.Messages
import org.quietly.app.core.Network
import org.quietly.app.core.NewDevice
import org.quietly.app.core.Note
import org.quietly.app.core.PhotoItem
import org.quietly.app.core.PhotoState
import org.quietly.app.core.Pick
import org.quietly.app.core.PinAnswer
import org.quietly.app.core.PinKind
import org.quietly.app.core.Prepared
import org.quietly.app.core.Problem
import org.quietly.app.core.QrMatrix
import org.quietly.app.core.QuoteItem
import org.quietly.app.core.ReactionItem
import org.quietly.app.core.Registration
import org.quietly.app.core.RestoreOffer
import org.quietly.app.core.SafetyNumber
import org.quietly.app.core.ScanResult
import org.quietly.app.core.SearchKind
import org.quietly.app.core.SearchResult
import org.quietly.app.core.SecurityState
import org.quietly.app.core.Stage
import org.quietly.app.core.Trouble
import org.quietly.app.core.Unreadable
import org.quietly.demo.resources.Res

expect fun demoMs(hour: Int, minute: Int, day: Int = 15): Long
expect fun elapsedMs(): Long

/**
 * Plays the part of the real core with made-up people. PIN 111222 opens, 999000 erases. On a computer the passphrase
 * "demo demo demo" opens and "wipe wipe wipe" erases. Waits between wrong tries last a tenth of the real ones.
 */
class DemoCore(private val scope: CoroutineScope, private val phone: Boolean, english: Boolean, private val fast: Boolean = false) : AppCore {
    override val stage = MutableStateFlow<Stage>(Stage.Starting)
    override val network = MutableStateFlow(Network.ONLINE)
    override val security = MutableStateFlow(SecurityState(codeSinceMs = DEMO_NOW - 31 * DAY))
    override val chats = MutableStateFlow<List<ChatItem>?>(null)
    override val devices = MutableStateFlow<List<DeviceItem>>(emptyList())
    override val linkedNotice = MutableStateFlow<DeviceItem?>(null)
    override val push = MutableStateFlow(false)
    override val trouble = MutableStateFlow<Trouble?>(null)
    override val failures = MutableSharedFlow<Problem>()
    override val linking = true
    override val plainHttp = MutableStateFlow(false)

    var people = demoChats()
    var me = Me("denys_p", "quietly.example", mainDevice = phone)
    private val pictures = sharedPictures
    private val talks = HashMap<String, Talk>()
    private var code = RECOVERY
    private var newIds = 0

    var english = english
        set(value) {
            field = value
            publish()
        }

    init {
        devices.value = if (phone) listOf(mainPhone(true)) else listOf(mainPhone(false), DeviceItem(2, "openSUSE", main = false, thisOne = true, sinceMs = DEMO_NOW))
        publish()
    }

    private fun mainPhone(here: Boolean) = DeviceItem(1, null, main = true, thisOne = here, sinceMs = DEMO_NOW - 31 * DAY)

    private fun T.now() = if (english) second else first
    private suspend fun pause(ms: Long) = delay(if (fast) 1 else ms)

    // ---- from the demo's objects to what the screens show ----

    private fun find(id: String) = people.first { it.id == id }

    private fun photo(m: Msg, name: String) = sizeOf(name).let { (w, h) ->
        PhotoItem(
            "${m.id}/$name", w, h, if (m.onServer != null) PhotoState.ON_SERVER else PhotoState.READY,
            m.onServer ?: 900_000, if (m.onServer != null) demoMs(12, 0) + 45 * DAY else null,
        )
    }

    private fun sizeOf(name: String) = SIZES[name] ?: own[name]?.let { it.width to it.height } ?: (4 to 3)
    private val own = HashMap<String, ImageBitmap>()

    private fun item(c: Chat, m: Msg, quoted: Boolean = true): MessageItem = MessageItem(
        id = m.id, mine = m.mine, atMs = m.at, text = m.text?.now()?.takeIf { it.isNotEmpty() },
        photos = m.photos.map { photo(m, it) },
        file = m.file?.let { FileItem(m.id, it.now(), m.size) },
        quote = if (quoted && m.quote != null) c.messages.firstOrNull { it.id == m.quote }.let { q -> QuoteItem(m.quote, q?.mine, q?.let { item(c, it, false) }) } else null,
        status = m.status, progress = m.progress, editedAtMs = m.edited, deleted = m.deleted,
        unreadable = if (m.unreadable) Unreadable.NOT_DECRYPTED else null, note = m.note,
        reactions = m.reactions.filter { it.value.isNotEmpty() }.map { (e, who) -> ReactionItem(e, who.size, "me" in who) },
    )

    private fun chatItem(c: Chat) = ChatItem(
        id = c.id, name = c.name.now(), username = c.user, colour = c.colour, verifiedAtMs = if (c.verified) demoMs(12, 0, day = 3) else null,
        stopped = c.stopped, muted = c.muted, blocked = c.blocked, request = c.request, waiting = c.waiting, unread = c.unread,
        draft = c.draft?.now(), last = c.messages.lastOrNull()?.let { item(c, it) },
    )

    fun publish() {
        chats.value = people.sortedByDescending { it.messages.lastOrNull()?.at ?: 0 }.map(::chatItem)
        talks.values.forEach { it.publish() }
    }

    fun loading() {
        chats.value = null
    }

    // ---- pictures ----

    private fun nameOf(photo: PhotoItem) = photo.id.substringAfter('/')
    private suspend fun load(name: String): ImageBitmap? = own[name] ?: pictures[name]
        ?: runCatching { Res.readBytes("files/$name.webp").decodeToImageBitmap() }.getOrNull()?.also { pictures[name] = it }

    suspend fun loadPictures() = SIZES.keys.forEach { load(it) }

    override suspend fun picture(photo: PhotoItem, maxPx: Int) = load(nameOf(photo))

    /** The demo has no small previews, so it scales the picture down until nothing can be made out. */
    override fun blurred(photo: PhotoItem): ImageBitmap? {
        val name = nameOf(photo)
        return if (photo.state == PhotoState.READY) own[name] ?: pictures[name] else pictures[name]?.let { tiny.getOrPut(name) { tinyOf(it) } }
    }
    private val tiny = HashMap<String, ImageBitmap>()

    override suspend fun savePhoto(photo: PhotoItem) = true
    override suspend fun openFile(file: FileItem) = true
    override suspend fun saveFile(file: FileItem) = true

    override suspend fun prepare(pick: Pick): Prepared? {
        val bytes = pick.read(100L * 1024 * 1024) ?: return null
        val image = if (pick.image) runCatching { bytes.decodeToImageBitmap() }.getOrNull() else null
        val size = if (own.isEmpty() && fast) 9_400_000 else bytes.size.toLong()
        return Prepared(pick.name, image, if (image != null) minOf(size, 900_000) else null, size, image == null || asFile, pick)
    }

    override fun discard(prepared: List<Prepared>) = Unit

    // ---- conversations ----

    override fun conversation(chatId: String): Conversation = talks.getOrPut(chatId) { Talk(find(chatId)) }

    private inner class Talk(private val chat: Chat) : Conversation {
        override val messages = MutableStateFlow(Messages())
        private var from = (chat.messages.size - PART).coerceAtLeast(0)
        private var to = Int.MAX_VALUE
        private val firstNew = if (chat.unread > 0) chat.messages.getOrNull(chat.messages.size - chat.unread)?.id else null
        private val removed = HashMap<String, Pair<Int, Msg>>()

        init {
            publish()
        }

        fun publish() {
            val all = chat.messages
            val end = minOf(to, all.size)
            messages.value = Messages(all.subList(from.coerceAtMost(end), end).map { item(chat, it) }, from > 0, end < all.size, firstNew, loaded = true)
        }

        private fun change(f: () -> Unit) {
            f()
            this@DemoCore.publish()
        }

        private fun msg(id: String) = chat.messages.firstOrNull { it.id == id }

        override fun loadOlder() {
            from = (from - PART).coerceAtLeast(0)
            publish()
        }

        override fun loadNewer() {
            if (to != Int.MAX_VALUE) to = if (to + PART >= chat.messages.size) Int.MAX_VALUE else to + PART
            publish()
        }

        override suspend fun showAround(messageId: String) {
            val i = chat.messages.indexOfFirst { it.id == messageId }
            if (i < 0 || i >= from && i < to) return
            from = (i - PART / 2).coerceAtLeast(0)
            to = (i + PART / 2).let { if (it >= chat.messages.size) Int.MAX_VALUE else it }
            publish()
        }

        override suspend fun showLatest() {
            to = Int.MAX_VALUE
            if (from < chat.messages.size - 3 * PART) from = (chat.messages.size - PART).coerceAtLeast(0)
            publish()
        }

        override suspend fun find(query: String) = chat.messages.filter { it.words().contains(query, ignoreCase = true) }.map { it.id }.reversed()

        override fun read() {
            if (chat.unread > 0) change { chat.unread = 0 }
        }

        override fun saveDraft(text: String) {
            val draft = text.trim().takeIf { it.isNotEmpty() }?.let { it to it }
            if (draft != chat.draft && draft?.first != chat.draft?.now()) change { chat.draft = draft }
        }

        private fun add(m: Msg) {
            change { chat.messages += m }
            deliver(m)
        }

        private fun next() = "x${++newIds}"

        override suspend fun send(text: String, replyTo: String?) = add(Msg(next(), DEMO_NOW, true, text to text, status = MessageStatus.WAITING, quote = replyTo))

        override suspend fun sendPrepared(items: List<Prepared>, caption: String, replyTo: String?) {
            val shown = items.filter { !it.asFile && it.preview != null }
            val names = shown.map { p -> "own${++newIds}".also { own[it] = p.preview!! } }
            val text = caption.takeIf { it.isNotEmpty() }?.let { it to it }
            if (names.isNotEmpty()) add(Msg(next(), DEMO_NOW, true, text, names, status = MessageStatus.SENDING, quote = replyTo))
            for (f in items - shown.toSet()) add(Msg(next(), DEMO_NOW, true, file = f.name to f.name, size = f.fileSize, status = MessageStatus.SENDING))
        }

        private fun deliver(m: Msg) {
            scope.launch {
                while (network.value != Network.ONLINE) network.collect { if (it == Network.ONLINE) return@collect }
                if (m.photos.isNotEmpty() || m.file != null) {
                    while (m.progress < 100) {
                        pause(320)
                        if (m !in chat.messages) return@launch
                        change { m.progress = (m.progress + 14).coerceAtMost(100) }
                    }
                }
                pause(450)
                change { m.status = MessageStatus.SENT }
                if (chat.waiting) {
                    pause(4_200)
                    if (chat.waiting) {
                        change {
                            chat.waiting = false
                            chat.messages.filter { it.mine }.forEach { it.status = MessageStatus.DELIVERED }
                            chat.messages += Msg(next(), DEMO_NOW + 60_000, false, note = Note.ACCEPTED)
                        }
                    }
                    return@launch
                }
                pause(1_050)
                change { m.status = MessageStatus.DELIVERED }
                if (chat.id == "olena" && !answered) {
                    answered = true
                    pause(1_900)
                    change { chat.messages += Msg(next(), DEMO_NOW + 60_000, false, "Домовились 👌" to "Deal 👌") }
                }
            }
        }

        override suspend fun edit(messageId: String, text: String) = change {
            msg(messageId)?.let {
                it.old = it.text
                it.text = text to text
                it.edited = DEMO_NOW
            }
        }

        override suspend fun react(messageId: String, emoji: String) = change {
            msg(messageId)?.let { m ->
                val had = m.reactions[emoji]?.contains("me") == true
                m.reactions.values.forEach { it -= "me" }
                if (!had) m.reactions.getOrPut(emoji) { mutableSetOf() } += "me"
                m.reactions.entries.removeAll { it.value.isEmpty() }
            }
        }

        override suspend fun retry(messageId: String) {
            val m = msg(messageId) ?: return
            change { m.status = MessageStatus.WAITING }
            deliver(m)
        }

        override suspend fun cancel(messageId: String) = change { chat.messages.removeAll { it.id == messageId } }

        override suspend fun delete(messageId: String, forBoth: Boolean) = change {
            val i = chat.messages.indexOfFirst { it.id == messageId }
            if (i < 0) return@change
            if (forBoth) {
                chat.messages[i].apply {
                    deleted = true
                    photos = emptyList()
                    file = null
                    reactions.clear()
                }
            } else {
                removed[messageId] = i to chat.messages.removeAt(i)
            }
        }

        override suspend fun undoDelete(messageId: String) = change { removed.remove(messageId)?.let { (i, m) -> chat.messages.add(i.coerceAtMost(chat.messages.size), m) } }
        override suspend fun download(messageId: String) = change { msg(messageId)?.onServer = null }
        override suspend fun edits(messageId: String) = msg(messageId)?.old?.let { listOf(EditItem(it.now(), DEMO_NOW)) }.orEmpty()
    }

    private var answered = false

    /** Photos start out as files in the preview. */
    var asFile = false
    private fun Msg.words() = if (deleted || unreadable || note != null) "" else listOfNotNull(text?.now(), file?.now()).joinToString(" ")

    override suspend fun search(query: String, kind: SearchKind): SearchResult {
        val open = people.filter { !it.request }.sortedByDescending { it.messages.lastOrNull()?.at ?: 0 }
        if (kind == SearchKind.ALL && query.isEmpty()) return SearchResult(query, kind, open.take(5).map(::chatItem), emptyList())
        val hits = open.flatMap { c -> c.messages.filter { !it.deleted && !it.unreadable && it.note == null }.map { c to it } }.filter { (c, m) ->
            when (kind) {
                SearchKind.ALL -> true
                SearchKind.PHOTOS -> m.photos.isNotEmpty() && m.onServer == null
                SearchKind.FILES -> m.file != null
                SearchKind.LINKS -> "http" in m.words()
            } && (m.words() + if (kind == SearchKind.PHOTOS) c.name.now() else "").contains(query, ignoreCase = true)
        }
        val sorted = if (kind == SearchKind.PHOTOS) hits else hits.sortedByDescending { it.second.at }
        val names = if (kind == SearchKind.ALL) open.filter { "${it.name.now()} ${it.user}".contains(query, ignoreCase = true) } else emptyList()
        return SearchResult(query, kind, names.map(::chatItem), sorted.map { (c, m) -> Hit(chatItem(c), item(c, m)) })
    }

    // ---- people ----

    override suspend fun findUser(username: String): Answer<FoundUser> {
        pause(300)
        if (username == me.username) return Answer.No(Problem.YOURSELF)
        people.firstOrNull { it.user == username }?.let { return Answer.Ok(FoundUser(it.id, it.user, it.name.now(), it.colour, true)) }
        return if (username == "roman_h") Answer.Ok(FoundUser("roman", username, username, 6, false)) else Answer.No(Problem.NOT_FOUND)
    }

    override suspend fun startChat(user: FoundUser): Answer<String> {
        if (people.none { it.id == user.id }) people += roman(greeted = false)
        publish()
        return Answer.Ok(user.id)
    }

    private fun update(id: String, f: Chat.() -> Unit) {
        find(id).f()
        publish()
    }

    override suspend fun acceptRequest(chatId: String) = update(chatId) { request = false }
    override suspend fun deleteChat(chatId: String) {
        people.removeAll { it.id == chatId }
        publish()
    }
    override suspend fun setBlocked(chatId: String, blocked: Boolean) = if (find(chatId).request) deleteChat(chatId) else update(chatId) { this.blocked = blocked }
    override suspend fun setMuted(chatId: String, muted: Boolean) = update(chatId) { this.muted = muted }
    override suspend fun rename(chatId: String, name: String) = update(chatId) { this.name = if (name.isEmpty()) user to user else name to name }
    override suspend fun clear(chatId: String) = update(chatId) { messages.clear() }

    override suspend fun safetyNumber(chatId: String): SafetyNumber {
        val digits = if (find(chatId).stopped) "40417 88215 03964 71520 66183 29407 51376 90842 17735 62098 34451 80263" else "84564 40869 92207 07669 58942 53929 63039 26551 15498 97606 90702 61515"
        return SafetyNumber(digits.split(' '), demoQr)
    }

    override suspend fun verify(chatId: String, number: SafetyNumber): Boolean = true.also { setVerified(chatId, true) }
    override suspend fun clearVerification(chatId: String) = setVerified(chatId, false)
    private fun setVerified(chatId: String, verified: Boolean) = update(chatId) {
        this.verified = verified
        if (verified) {
            stopped = false
            messages += Msg("v${++newIds}", DEMO_NOW, false, note = Note.VERIFIED)
        }
    }

    override suspend fun acceptNewKeys(chatId: String) = update(chatId) {
        stopped = false
        verified = false
        messages += Msg("v${++newIds}", DEMO_NOW, false, note = Note.KEYS_ACCEPTED)
    }

    override suspend fun sharedPhotos(chatId: String, limit: Int): List<Pair<MessageItem, PhotoItem>> = find(chatId).let { c ->
        c.messages.filter { it.photos.isNotEmpty() && it.onServer == null && !it.deleted }.flatMap { m -> item(c, m).let { i -> i.photos.map { i to it } } }.takeLast(limit).reversed()
    }

    override suspend fun myQr(): QrMatrix = demoQr
    override suspend fun scanned(text: String, chatId: String?): ScanResult {
        if (chatId != null) setVerified(chatId, true)
        return ScanResult.VERIFIED
    }

    // ---- recovery, devices, account ----

    override suspend fun recoveryCode() = code
    override suspend fun checkRecoveryGroups(third: String, seventh: String): List<Int> {
        val g = code.chunked(4)
        val bad = listOfNotNull(3.takeIf { third != g[2] }, 7.takeIf { seventh != g[6] })
        if (bad.isEmpty()) security.value = security.value.copy(codeSaved = true)
        return bad
    }

    override fun recoveryLater() {
        security.value = security.value.copy(codeSaved = false, codeSinceMs = DEMO_NOW)
    }

    override suspend fun resetIdentity(): Answer<Unit> {
        pause(1_700)
        code = if (code == RECOVERY) RECOVERY_2 else RECOVERY
        devices.value = devices.value.filter { it.thisOne }
        linkedNotice.value = null
        security.value = security.value.copy(codeSaved = false)
        return Answer.Ok(Unit)
    }

    override suspend fun removeDevice(number: Int): Answer<Unit> {
        devices.value = devices.value.filter { it.number != number }
        linkedNotice.value = null
        return Answer.Ok(Unit)
    }

    override fun closeLinkedNotice() {
        linkedNotice.value = null
    }

    override suspend fun linkScanned(text: String): Answer<LinkOffer> = Answer.Ok(LinkOffer("openSUSE", "482913"))
    override suspend fun linkConfirm(same: Boolean): Answer<Unit> {
        if (same) {
            pause(600)
            linkComputer()
        }
        return Answer.Ok(Unit)
    }

    fun linkComputer() {
        val d = DeviceItem(2, "openSUSE", main = false, thisOne = false, sinceMs = DEMO_NOW)
        devices.value = devices.value.filter { it.number != 2 } + d
        linkedNotice.value = d
    }

    override suspend fun deleteAccount(): Answer<Unit> {
        erase()
        return Answer.Ok(Unit)
    }

    override suspend fun eraseDevice() = erase()

    override fun setPush(on: Boolean) {
        push.value = on
    }

    private fun erase() {
        people = mutableListOf()
        talks.clear()
        publish()
        security.value = SecurityState(codeSinceMs = DEMO_NOW)
        linkedNotice.value = null
        devices.value = listOf(mainPhone(phone))
        pin = PIN
        duressPin = WIPE_PIN
        phrase = PHRASE
        lockState.value = LockState()
        stage.value = Stage.Welcome
    }

    // ---- lock ----

    private var pin = PIN
    private var duressPin: String? = WIPE_PIN
    private var phrase = PHRASE
    private var duressPhrase: String? = WIPE_PHRASE

    val lockState = MutableStateFlow(LockState())
    override val lock = object : Lock {
        override val state = lockState
        private var row = 0
        override fun now() = elapsedMs()

        private suspend fun check(entered: String, inside: Boolean): PinAnswer {
            if (state.value.waitUntil > now()) return PinAnswer.WAIT
            pause(500)
            if (entered == duressPin) {
                erase()
                return PinAnswer.ERASED
            }
            if (entered == pin) {
                row = 0
                state.value = LockState()
                return PinAnswer.OK
            }
            val wrong = state.value.wrong + 1
            row++
            if (!phone && wrong >= 5) {
                state.value = LockState()
                stage.value = Stage.NeedPassphrase(afterWrongPins = true)
                return PinAnswer.LOCKED
            }
            if (wrong >= 10 && security.value.wipeAfterTen) {
                erase()
                return PinAnswer.ERASED
            }
            val wait = if (phone) WAITS.getOrElse(minOf(wrong, 9)) { 0 } else 0
            state.value = LockState(wrong, if (wait > 0) now() + wait * 100L else 0)
            if (inside && row >= 3) {
                row = 0
                security.value = security.value.copy(fingerprint = false)
                state.value = state.value.copy(lockedAfterThree = true)
                stage.value = Stage.Locked
                return PinAnswer.LOCKED
            }
            return PinAnswer.WRONG
        }

        override suspend fun unlock(pin: String) = check(pin, inside = false).also { if (it == PinAnswer.OK) stage.value = Stage.Open(me) }
        override suspend fun unlockWithFingerprint(): PinAnswer {
            stage.value = Stage.Open(me)
            return PinAnswer.OK
        }

        override suspend fun openWithPassphrase(phrase: String): PinAnswer {
            pause(900)
            return when (phrase) {
                this@DemoCore.phrase -> PinAnswer.OK.also { stage.value = Stage.Open(me) }
                duressPhrase -> PinAnswer.ERASED.also { erase() }
                else -> PinAnswer.WRONG
            }
        }

        override suspend fun confirmPin(pin: String) = check(pin, inside = true)
        override suspend fun confirmPassphrase(phrase: String) = if (isPassphrase(phrase)) PinAnswer.OK else PinAnswer.WRONG
        override suspend fun isPassphrase(phrase: String) = phrase == this@DemoCore.phrase

        override suspend fun setPin(pin: String, kind: PinKind): Boolean {
            if (security.value.duress && pin == duressPin) return false
            this@DemoCore.pin = pin
            security.value = security.value.copy(pinKind = kind)
            return true
        }

        override suspend fun setPassphrase(phrase: String): Boolean {
            if (security.value.duress && phrase == duressPhrase) return false
            this@DemoCore.phrase = phrase
            return true
        }

        override suspend fun setDuress(pin: String, phrase: String?) {
            duressPin = pin
            duressPhrase = phrase
            security.value = security.value.copy(duress = true)
        }

        override suspend fun clearDuress() {
            duressPin = null
            duressPhrase = null
            security.value = security.value.copy(duress = false)
        }

        override suspend fun setFingerprint(on: Boolean): Boolean {
            security.value = security.value.copy(fingerprint = on)
            return true
        }

        override fun setAutoLock(index: Int) {
            security.value = security.value.copy(autoLock = index)
        }

        override suspend fun setWipeAfterTen(on: Boolean) {
            security.value = security.value.copy(wipeAfterTen = on)
        }

        override fun setHideContents(on: Boolean) {
            security.value = security.value.copy(hideContents = on)
        }

        override fun suggestPassphrase(english: Boolean) = (if (english) WORDS_EN else WORDS_UK).shuffled().take(6).joinToString(" ")

        override fun lockNow() {
            state.value = state.value.copy(fingerprintNow = security.value.fingerprint && state.value.wrong <= 5)
            stage.value = Stage.Locked
        }
    }

    // ---- first start ----

    override val entry = object : Entry {
        override val defaultServer = "quietly.example"
        private val digits = MutableStateFlow<Boolean?>(null)
        private var arrived = Arrived.NEW

        override suspend fun askServer(address: String): Answer<Registration> {
            pause(300)
            return when (address.lowercase().removePrefix("https://")) {
                "quietly.example" -> Answer.Ok(Registration.OPEN)
                "family.example" -> Answer.Ok(Registration.INVITE)
                "closed.example" -> Answer.Ok(Registration.CLOSED)
                else -> Answer.No(Problem.NETWORK)
            }
        }

        override fun tidyCode(text: String) = text.uppercase().replace('O', '0').replace('I', '1').replace('L', '1').filter { it in "0123456789ABCDEFGHJKMNPQRSTVWXYZ" }
        override fun inviteOk(code: String) = code == INVITE || code == INVITE_OLD
        override fun recoveryOk(code: String) = code == RECOVERY || code == RECOVERY_2
        override fun readInvite(text: String) = Regex("^quietly-invite:([^#]+)#(.+)$").find(text.trim())?.let { Invite(it.groupValues[1], tidyCode(it.groupValues[2])) }

        private fun begin(name: String, server: String, how: Arrived) {
            me = Me(name, server, how, mainDevice = how != Arrived.LINKED)
            arrived = how
            people = mutableListOf()
            talks.clear()
            publish()
        }

        override suspend fun register(server: String, username: String, invite: String?): Answer<Unit> {
            pause(1_700)
            if (username == "olena_k") return Answer.No(Problem.TAKEN)
            if (invite == INVITE_OLD) return Answer.No(Problem.INVITE)
            code = RECOVERY
            security.value = security.value.copy(codeSaved = false)
            begin(username, server, Arrived.NEW)
            return Answer.Ok(Unit)
        }

        override suspend fun checkRecovery(server: String?, username: String?, code: String): Answer<RestoreOffer> {
            pause(1_100)
            if (username != null && username != "denys_p" && username != me.username) return Answer.No(if (username == "olena_k") Problem.CODE_OTHER_USER else Problem.NOT_FOUND)
            if (code != this@DemoCore.code) return Answer.No(Problem.CODE_REPLACED)
            return Answer.Ok(offer(username == null))
        }

        override suspend fun restore(keep: Set<Int>): Answer<Unit> {
            pause(1_700)
            if (phone || stage.value !is Stage.Open) begin("denys_p", "quietly.example", if (keep.isEmpty()) Arrived.RESTORED else Arrived.RESTORED_WITH_DEVICES)
            return Answer.Ok(Unit)
        }

        override suspend fun restoreWithNewKeys(): Answer<Unit> {
            pause(1_700)
            code = RECOVERY_2
            if (phone || stage.value !is Stage.Open) begin("denys_p", "quietly.example", Arrived.RESTORED)
            return Answer.Ok(Unit)
        }

        override fun waitForLink(server: String): Flow<NewDevice> = flow {
            digits.value = null
            emit(NewDevice.Code(demoLinkQr, "demo"))
            pause(4_000)
            emit(NewDevice.Digits("482913", "denys_p"))
            digits.collect { same ->
                if (same == true) {
                    pause(1_700)
                    begin("denys_p", "quietly.example", Arrived.LINKED)
                    emit(NewDevice.Linked)
                    digits.value = null
                }
            }
        }

        override suspend fun linkConfirm(same: Boolean) {
            digits.value = same
        }

        override suspend fun finish() {
            stage.value = Stage.Open(me)
        }
    }

    companion object {
        const val PIN = "111222"
        const val WIPE_PIN = "999000"
        const val PHRASE = "demo demo demo"
        const val WIPE_PHRASE = "wipe wipe wipe"
        const val RECOVERY = "K7QM4XTR9HBD2VWEJ5N8C0PG6FSY3AZTM1"
        const val RECOVERY_2 = "W4GX8ND2QB6TY0KR5HCV7MPA3JZE9SFK2D"
        const val INVITE = "7QK4M2XD9HTR3VWBEJ0C5N8APG6F"
        const val INVITE_OLD = "2BNT8KQ4YH3R0MXC6VDJW9PE5GAS"
        private const val PART = 80
        private val WAITS = listOf(0, 0, 0, 0, 30, 60, 300, 900, 3600, 10800)
        private val SIZES = mapOf(
            "stream" to (756 to 500), "house" to (756 to 500), "lake" to (756 to 500), "window" to (756 to 500), "town" to (756 to 500), "coast" to (756 to 500),
            "lighthouse" to (500 to 756), "sails" to (500 to 756), "island" to (756 to 500), "door" to (756 to 500), "parrots" to (756 to 500), "coffee" to (600 to 400),
            "cat" to (451 to 300), "plane" to (756 to 500),
        )
        private val WORDS_UK = listOf("човен", "листопад", "ключ", "гора", "сорока", "вітер", "ліхтар", "горіх", "стрічка", "берег", "перець", "сходи")
        private val WORDS_EN = listOf("harbor", "violet", "kettle", "orbit", "maple", "tunnel", "candle", "walnut", "ribbon", "glacier", "pepper", "lantern")

        fun offer(here: Boolean) = RestoreOffer(
            listOfNotNull(DeviceItem(2, null, false, false, demoMs(12, 0, day = 3)).takeIf { !here }, DeviceItem(3, null, false, false, demoMs(12, 0, day = 3) - 6 * DAY)), 1,
        )
    }
}

private val sharedPictures = HashMap<String, ImageBitmap>()

/** The picture in a few pixels. Drawn large, it is only a blur. */
private fun tinyOf(image: ImageBitmap): ImageBitmap {
    val out = ImageBitmap(24, 16)
    androidx.compose.ui.graphics.Canvas(out).drawImageRect(
        image, dstSize = androidx.compose.ui.unit.IntSize(24, 16),
        paint = androidx.compose.ui.graphics.Paint().apply { filterQuality = androidx.compose.ui.graphics.FilterQuality.High },
    )
    return out
}
