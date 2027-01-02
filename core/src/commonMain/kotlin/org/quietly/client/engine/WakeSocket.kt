package org.quietly.client.engine

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import org.quietly.client.api.Server
import kotlin.random.Random

/**
 * Waits for "something has arrived" while the account is locked (PROTOCOL.md §14.3). The token allows nothing else:
 * no message can be fetched, acknowledged or counted with it.
 */
class WakeSocket(private val server: Server, private val token: ByteArray, private val random: Random, private val onWake: suspend () -> Unit) {
    val connected = MutableStateFlow(false)
    private val again = Channel<Unit>(Channel.CONFLATED)

    /** There is another network, or the connection seems to be dead. */
    fun reconnect() {
        again.trySend(Unit)
    }

    /** Runs until it is cancelled. */
    suspend fun run(): Unit = coroutineScope {
        var wait = FIRST
        while (true) {
            val socket = launch {
                try {
                    server.waitForWake(token, { connected.value = true }, onWake)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // No network, or the server does not know the token. Both may be different later.
                }
            }
            val asked = select {
                socket.onJoin { false }
                again.onReceive { true }
            }
            socket.cancelAndJoin()
            if (connected.value || asked) wait = FIRST
            connected.value = false
            if (!asked && withTimeoutOrNull(wait + random.nextLong(wait)) { again.receive() } == null) wait = minOf(wait * 2, LAST)
        }
    }

    private companion object {
        const val FIRST = 1_000L
        const val LAST = 10 * 60_000L
    }
}
