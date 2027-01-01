package org.quietly.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.quietly.client.api.ApiException
import org.quietly.client.api.QuietlyApi
import org.quietly.client.api.ServerUrl
import org.quietly.client.client.ClientEvent
import org.quietly.client.client.ClientException
import org.quietly.client.client.QuietlyClient
import org.quietly.client.store.ContactState
import org.quietly.client.store.EncryptedProfileStore
import org.quietly.client.store.ProfileInUseException
import org.quietly.client.store.StoredMessage
import org.quietly.client.store.WrongPassphraseException

sealed interface Screen {
    data object Register : Screen
    data object Unlock : Screen
    data object Chats : Screen
}

data class UiState(
    val screen: Screen,
    val busy: String? = null,
    val error: String? = null,
    val notice: String? = null,
    val online: Boolean = false,
    val me: String = "",
    val contacts: List<ContactState> = emptyList(),
    val selected: String? = null, // userId
    val messages: List<StoredMessage> = emptyList(),
)

/** UI logic shared by desktop and Android; the composables only render [state]. */
class AppController(private val platform: Platform, private val scope: CoroutineScope) {
    private val store = EncryptedProfileStore(platform.profileFile, platform.crypto)
    private var client: QuietlyClient? = null
    private var syncJob: Job? = null
    private var eventsJob: Job? = null

    private val _state = MutableStateFlow(UiState(screen = if (store.exists()) Screen.Unlock else Screen.Register))
    val state: StateFlow<UiState> = _state.asStateFlow()

    val allowsInsecureLoopback get() = platform.allowsInsecureLoopback
    val defaultServer get() = platform.defaultServer

    fun register(server: String, username: String, pass: CharArray, repeat: CharArray) = work("Creating your account…") {
        if (!pass.contentEquals(repeat)) throw ClientException("passphrases do not match")
        if (pass.size < EncryptedProfileStore.MIN_PASSPHRASE) {
            throw ClientException("the passphrase needs at least ${EncryptedProfileStore.MIN_PASSPHRASE} characters")
        }
        val url = try {
            ServerUrl.parse(server, platform.allowsInsecureLoopback)
        } catch (e: IllegalArgumentException) {
            throw ClientException(e.message ?: "bad server address")
        }
        try {
            val c = QuietlyClient.register(platform.crypto, QuietlyApi(url, platform.crypto, platform.httpEngine()), store, username, pass)
            start(c)
        } catch (e: Exception) {
            // If the server may have created the account, the profile stays; unlocking finishes it.
            if (store.exists()) _state.value = _state.value.copy(screen = Screen.Unlock)
            throw e
        } finally {
            pass.fill(' '); repeat.fill(' ')
        }
    }

    fun unlock(pass: CharArray) = work("Unlocking…") {
        try {
            val s = store.unlock(pass)
            val api = QuietlyApi(QuietlyClient.serverOf(s), platform.crypto, platform.httpEngine())
            val c = try {
                if (QuietlyClient.isRegistered(s)) {
                    QuietlyClient.open(platform.crypto, api, store, s)
                } else {
                    QuietlyClient.resumeRegistration(platform.crypto, api, store, s)
                }
            } catch (e: Exception) {
                store.lock()
                throw e
            }
            start(c)
        } finally {
            pass.fill(' ')
        }
    }

    /** Deletes the local profile (keys included). Offered on the unlock screen, behind a confirmation. */
    fun deleteProfile() = work("Deleting…") {
        store.deleteProfile()
        _state.value = UiState(screen = Screen.Register)
    }

    fun addContact(username: String) = work("Looking up $username…") {
        val c = client().addContact(username)
        refresh(selected = c.userId)
    }

    fun select(userId: String?) = refresh(selected = userId)

    fun send(text: String) = work(null) {
        val c = client()
        val contact = c.contacts().firstOrNull { it.userId == _state.value.selected } ?: throw ClientException("choose a contact")
        if (contact.username.isEmpty()) throw ClientException("name this contact first")
        c.sendText(contact.username, text)
        refresh()
    }

    fun nameContact(userId: String, username: String) = work("Checking $username…") {
        client().nameUnknownContact(userId, username)
        refresh()
    }

    fun approveKeys(username: String, deviceId: Int) = work(null) {
        client().approveKeyChange(username, deviceId)
        refresh(notice = "New keys accepted. Compare the safety number again.")
    }

    fun markVerified(username: String, deviceId: Int) = work(null) {
        client().markVerified(username, deviceId)
        refresh()
    }

    fun safetyNumber(username: String, deviceId: Int): String = client().safetyNumber(username, deviceId)

    fun displayName(userId: String): String = client?.displayName(userId) ?: userId

    fun dismissMessages() {
        _state.value = _state.value.copy(error = null, notice = null)
    }

    fun lock() {
        scope.launch { shutdown() }
    }

    /** Stops syncing, waits until nothing is mid-save, then locks the profile. */
    suspend fun shutdown() {
        syncJob?.cancelAndJoin()
        eventsJob?.cancel()
        client?.shutdown()
        client = null
        _state.value = UiState(screen = if (store.exists()) Screen.Unlock else Screen.Register)
    }

    private fun start(c: QuietlyClient) {
        client = c
        _state.value = _state.value.copy(screen = Screen.Chats, me = c.username)
        refresh()
        eventsJob = scope.launch {
            c.events.collect { e ->
                when (e) {
                    is ClientEvent.Connection -> _state.value = _state.value.copy(online = e.online)
                    is ClientEvent.IdentityChanged -> refresh(
                        error = "${e.username.ifEmpty { e.userId }} (device ${e.deviceId}) has new security keys. " +
                            "Check with them before approving.",
                    )
                    ClientEvent.UndecryptableMessage -> refresh(notice = "A message could not be decrypted and was dropped.")
                    is ClientEvent.PeerCouldNotDecrypt -> refresh(
                        notice = "${e.username.ifEmpty { "A contact" }} could not read your recent messages. Resend anything important.",
                    )
                    is ClientEvent.UnknownSender -> refresh(notice = "A message arrived from someone who is not in your contacts.")
                    is ClientEvent.NewDevice -> refresh(
                        error = "${e.username.ifEmpty { "A contact" }} has a new device. Nothing is sent to it until you check with them and approve it.",
                    )
                    else -> refresh()
                }
            }
        }
        syncJob = scope.launch(Dispatchers.Default) {
            try {
                c.runSync()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(online = false, error = describe(e))
            }
        }
    }

    private fun refresh(selected: String? = _state.value.selected, error: String? = _state.value.error, notice: String? = _state.value.notice) {
        val c = client ?: return
        val all = c.contacts()
        val lastActivity = HashMap<String, Long>()
        val selectedId = selected?.takeIf { id -> all.any { it.userId == id } }
        val selectedMessages = ArrayList<StoredMessage>()
        for (m in c.allMessages()) {
            lastActivity[m.peerUserId] = m.receivedAtMs
            if (m.peerUserId == selectedId) selectedMessages += m
        }
        val contacts = all.sortedByDescending { lastActivity[it.userId] ?: it.addedAtMs }
        _state.value = _state.value.copy(
            contacts = contacts,
            selected = selectedId,
            messages = selectedMessages,
            error = error,
            notice = notice,
        )
    }

    private fun client(): QuietlyClient = client ?: throw ClientException("locked")

    private fun work(busy: String?, block: suspend () -> Unit) {
        scope.launch {
            _state.value = _state.value.copy(busy = busy, error = null)
            try {
                // Crypto, disk and network calls block: keep them off the UI thread.
                withContext(Dispatchers.Default) { block() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.value = _state.value.copy(error = describe(e))
            } finally {
                _state.value = _state.value.copy(busy = null)
            }
        }
    }

    private fun describe(e: Exception): String = when (e) {
        is WrongPassphraseException -> "Wrong passphrase."
        is ProfileInUseException -> "Quietly is already open with this profile in another window or process."
        is ApiException -> when (e.code) {
            "user_not_found" -> "No such user."
            "username_taken" -> "That username is taken."
            "username_invalid" -> "Usernames are 3–32 characters: a–z, 0–9 and _."
            "rate_limited" -> "The server is rate limiting; try again later."
            else -> "Server error: ${e.code}"
        }
        else -> e.message ?: "Something went wrong."
    }
}
