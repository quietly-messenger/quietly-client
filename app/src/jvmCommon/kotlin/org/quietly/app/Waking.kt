package org.quietly.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.quietly.app.core.Stage
import org.quietly.client.api.Server
import org.quietly.client.api.ServerUrl
import org.quietly.client.engine.Connection
import org.quietly.client.engine.WakeSocket

/**
 * How a phone hears of a message while the account is locked (PROTOCOL.md §14.3 and §14.4): over a connection of its own,
 * or over the distributor that the user chose. Either way it learns only that something has arrived.
 */
class Waking internal constructor(private val core: RealCore) {
    private val small get() = core.small
    val push = MutableStateFlow(false)
    private val bell = Channel<Unit>(Channel.CONFLATED)

    /** Whether this phone has to keep a connection: always, unless a push endpoint has proved that it works. */
    val ownConnection: Boolean get() = small.content.let { it.wakeToken != null && !(it.push && it.pushActive) }

    internal fun load() {
        push.value = small.content.push
    }

    /** With an open account: the server has to know the token before the account is locked. */
    internal fun prepare(s: Session) {
        if (!core.device.phone) return
        val token = small.content.wakeToken ?: core.crypto.random(32)
        small.change(write = true) { copy(server = s.server.url.origin, wakeToken = token) }
        s.scope.launch {
            val hash = core.crypto.sha256(token)
            var asked = false
            suspend fun registerAll() {
                // A server that was set back to a backup has lost the token and the endpoint.
                val wanted = "${s.engine.serverForgot} ${hash.contentToString()}"
                if (s.store.setting(WAKE) != wanted) {
                    s.engine.registerWake(hash)
                    s.store.setSetting(WAKE, wanted)
                    asked = false
                }
                if (!asked && small.content.pushActive && !s.engine.pushActive()) {
                    small.change(write = true) { copy(pushActive = false, pushActivation = null) }
                    core.device.connectionChanged()
                }
                asked = true
                registerPush(s)
            }
            s.engine.connection.collectLatest {
                if (it != Connection.ONLINE) return@collectLatest
                do {
                    try {
                        registerAll()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // The next connection or the next change tries again.
                    }
                    bell.receive()
                } while (true)
            }
        }
    }

    private suspend fun registerPush(s: Session) {
        val c = small.content
        if (!c.push) {
            if (s.store.setting(PUSH) == "1") {
                s.engine.registerPush(null, null, null, null)
                s.store.setSetting(PUSH, "0")
            }
            return
        }
        if (c.pushEndpoint == null) return core.device.startPush(s.engine.pushKey())
        if (c.pushActive) return
        s.store.setSetting(PUSH, "1")
        // Without an activation the server sends one to the endpoint. It comes back through [message].
        val active = s.engine.registerPush(c.pushEndpoint, c.pushKey, c.pushAuth, c.pushActivation)
        if (active) {
            small.change(write = true) { if (pushEndpoint == c.pushEndpoint) copy(pushActive = true) else this }
            core.device.connectionChanged()
        }
    }

    internal fun choose(on: Boolean) {
        if (!on) core.device.stopPush()
        small.change(write = true) { copy(push = on, pushEndpoint = null, pushKey = null, pushAuth = null, pushActivation = null, pushActive = false) }
        push.value = on
        bell.trySend(Unit)
        core.device.connectionChanged()
    }

    // ---- from the distributor ----

    /** An endpoint, possibly the same as before. Until the server has used it once, the own connection goes on. */
    fun endpoint(url: String, p256dh: String, auth: String) {
        val c = small.content
        if (!c.push || c.pushEndpoint == url && c.pushKey == p256dh && c.pushAuth == auth) return
        small.change(write = true) { copy(pushEndpoint = url, pushKey = p256dh, pushAuth = auth, pushActivation = null, pushActive = false) }
        bell.trySend(Unit)
        core.device.connectionChanged()
    }

    fun message(content: ByteArray) {
        if (!small.content.push) return
        val m = try {
            Json.parseToJsonElement(content.decodeToString()) as? JsonObject
        } catch (e: SerializationException) {
            null
        } ?: return
        fun field(name: String) = try {
            m[name]?.jsonPrimitive?.content
        } catch (e: IllegalArgumentException) {
            null
        }
        when (field("type")) {
            "wake" -> woken()
            "activate" -> {
                val value = field("value")?.takeIf { it.length in 1..100 } ?: return
                small.change(write = true) { copy(pushActivation = value) }
                bell.trySend(Unit)
            }
        }
    }

    /** The distributor is gone, or it has dropped this app. With [retry] it is asked for another endpoint. */
    fun endpointLost(retry: Boolean) {
        if (!small.content.push) return
        small.change(write = true) { copy(pushEndpoint = null, pushKey = null, pushAuth = null, pushActivation = null, pushActive = false) }
        if (retry) bell.trySend(Unit)
        core.device.connectionChanged()
    }

    private fun woken() {
        // An open account fetches the message and knows whether its chat is muted.
        if (core.stage.value is Stage.Open) core.networkChanged() else if (!core.visible) core.device.notifyNewMessage()
    }

    /** For the service that waits while the account is locked. Null without an account. */
    fun socket(): WakeSocket? {
        val c = small.content
        val token = c.wakeToken ?: return null
        val url = try {
            ServerUrl.parse(c.server ?: return null, core.device.addressRule)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return WakeSocket(Server(url, core.device.httpEngine(url), core.now), token, core.random) { woken() }
    }

    private companion object {
        const val WAKE = "wake"
        const val PUSH = "push"
    }
}
