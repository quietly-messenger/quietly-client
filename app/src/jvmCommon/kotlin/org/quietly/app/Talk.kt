package org.quietly.app

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.quietly.app.core.Conversation
import org.quietly.app.core.EditItem
import org.quietly.app.core.MessageItem
import org.quietly.app.core.Messages
import org.quietly.app.core.Note
import org.quietly.app.core.Prepared
import org.quietly.client.db.ContactState

/** One chat on the screen: a part of its messages, read anew whenever something in it changes. */
internal class Talk(private val core: RealCore, private val s: Session, private val chat: String) : Conversation {
    override val messages = MutableStateFlow(Messages())
    private val store = s.store
    private val items = core.items(s)
    private val one = Mutex()
    private val bell = Channel<Unit>(Channel.CONFLATED)

    /** Rows of the loaded part. The newest messages belong to it as long as [last] is the largest number. */
    private var first = Long.MAX_VALUE
    private var last = Long.MAX_VALUE
    private var firstNew: Long? = null

    private val job = s.scope.launch {
        one.withLock {
            firstNew = store.firstUnread(chat, store.readUpTo(chat))
            val page = store.page(chat)
            first = page.firstOrNull()?.id ?: 0
            // Everything that was not read yet, and a little of what came before it.
            firstNew?.let { new -> if (new <= first) first = store.page(chat, new, AROUND).firstOrNull()?.id ?: new }
            load()
        }
        launch { store.changes.collect { if (it == null || it == chat) bell.trySend(Unit) } }
        launch { s.engine.connection.drop(1).collect { bell.trySend(Unit) } }
        for (x in bell) {
            one.withLock { load() }
            delay(30) // many changes at once are one change on the screen
        }
    }

    fun close() = job.cancel()

    private fun load() {
        val rows = store.between(chat, first, last)
        val older = first > 0 && store.page(chat, first, 1).isNotEmpty()
        val list = ArrayList<MessageItem>(rows.size + 1)
        val contact = store.contact(chat)
        if (!older && contact != null && contact.state == ContactState.ACCEPTED && !contact.answered && rows.none { !it.outgoing }) {
            list += MessageItem("waiting", false, rows.firstOrNull()?.sentAtMs ?: contact.addedAtMs, note = Note.WAITING_FOR_ACCEPT)
        }
        rows.mapTo(list) { items.message(it) }
        messages.value = Messages(list, older, last != Long.MAX_VALUE, firstNew?.toString(), loaded = true)
    }

    private fun move(f: () -> Unit) {
        s.scope.launch {
            one.withLock {
                f()
                load()
            }
        }
    }

    override fun loadOlder() = move { store.page(chat, first).firstOrNull()?.let { first = it.id } }

    override fun loadNewer() = move {
        if (last == Long.MAX_VALUE) return@move
        val more = store.next(chat, last)
        last = if (more.size < MORE) Long.MAX_VALUE else more.last().id
    }

    override suspend fun showAround(messageId: String) = s.use(Unit) {
        val id = messageId.toLongOrNull() ?: return@use
        one.withLock {
            if (id in first..last) return@withLock
            first = store.page(chat, id, AROUND).firstOrNull()?.id ?: id
            val after = store.next(chat, id, AROUND)
            last = if (after.size < AROUND) Long.MAX_VALUE else after.last().id
            load()
        }
    }

    override suspend fun showLatest() = s.use(Unit) {
        one.withLock {
            // What is in between is loaded only if it is not much.
            if (last != Long.MAX_VALUE) first = store.page(chat).firstOrNull()?.id ?: 0
            last = Long.MAX_VALUE
            load()
        }
    }

    override suspend fun find(query: String) = s.use(emptyList()) { store.search(query, chat = chat).map { it.message.id.toString() } }

    override fun read() {
        s.scope.launch { store.page(chat, limit = 1).lastOrNull()?.let { s.engine.markRead(chat, it.id) } }
    }

    override fun saveDraft(text: String) {
        s.scope.launch { if (store.contact(chat)?.draft.orEmpty() != text.trim()) store.setDraft(chat, text.trim()) }
    }

    /** Writing leads back to the newest messages. */
    private suspend fun write(f: () -> Unit) = s.use(Unit) {
        f()
        if (last != Long.MAX_VALUE) showLatest()
    }

    override suspend fun send(text: String, replyTo: String?) = write { s.engine.send(chat, text, replyTo?.toLongOrNull()) }

    override suspend fun sendPrepared(items: List<Prepared>, caption: String, replyTo: String?) = write { core.send(s, chat, items, caption.takeIf { it.isNotBlank() }, replyTo?.toLongOrNull()) }

    private suspend fun on(id: String, f: (Long) -> Unit) = s.use(Unit) { id.toLongOrNull()?.let(f) ?: Unit }

    override suspend fun edit(messageId: String, text: String) = on(messageId) { s.engine.edit(it, text) }

    override suspend fun react(messageId: String, emoji: String) = on(messageId) { id ->
        val mine = store.message(id)?.reactions?.firstOrNull { it.userId == s.engine.me }?.emoji
        s.engine.react(id, emoji.takeIf { it != mine })
    }

    override suspend fun retry(messageId: String) = on(messageId, s.engine::retry)
    override suspend fun cancel(messageId: String) = on(messageId, s.engine::cancel)

    override suspend fun delete(messageId: String, forBoth: Boolean) = on(messageId) {
        if (forBoth) s.engine.deleteForBoth(it) else core.hide(s, it)
    }

    override suspend fun undoDelete(messageId: String) = on(messageId, store::unhide)
    override suspend fun download(messageId: String) = on(messageId, s.engine::download)
    override suspend fun edits(messageId: String) = s.use(emptyList()) { messageId.toLongOrNull()?.let(store::edits).orEmpty().map { EditItem(it.body, it.atMs) } }

    private companion object {
        const val MORE = 80
        const val AROUND = 40
    }
}
