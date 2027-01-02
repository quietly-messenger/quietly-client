package org.quietly.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.quietly.client.api.Server
import org.quietly.client.crypto.Crypto
import org.quietly.client.db.DatabaseException
import org.quietly.client.db.MessageStore
import org.quietly.client.db.SqlDatabase
import org.quietly.client.engine.Engine
import java.util.concurrent.ConcurrentHashMap

/** The open account. Ends when the app locks, and then nothing of it may be used any more. */
internal class Session(val db: SqlDatabase, val store: MessageStore, val engine: Engine, val server: Server, private val crypto: Crypto) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val talks = ConcurrentHashMap<String, Talk>()

    @Volatile
    var closed = false
        private set

    /** The engine, started again if something unexpected stops it. Nothing is lost by that: everything it does is in the database. */
    fun run() {
        work = scope.launch { work() }
    }

    private var work: Job? = null

    /** Does something that must not happen while the engine is at work. */
    suspend fun pause(block: suspend () -> Unit) {
        work?.cancelAndJoin()
        try {
            block()
        } finally {
            if (!closed) run()
        }
    }

    private suspend fun work() {
        var failures = 0
        while (true) {
            try {
                engine.run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                System.err.println("the connection stopped: ${e::class.simpleName}")
                delay(minOf(5_000L shl minOf(failures++, 6), 300_000L))
            }
        }
    }

    fun talk(chat: String, make: () -> Talk): Talk = make().also { talks.put(chat, it)?.close() }

    /** Runs something for the screens, or gives [otherwise] if the app locks in the middle. */
    suspend fun <T> use(otherwise: T, block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            if (closed) otherwise else block()
        } catch (e: DatabaseException) {
            if (closed) otherwise else throw e
        } catch (e: IllegalStateException) {
            if (closed) otherwise else throw e
        }
    }

    /** Called on the thread of the lock, just before the database closes. */
    fun close() {
        closed = true
        scope.coroutineContext.job.cancel()
        runBlocking { withTimeoutOrNull(3_000) { scope.coroutineContext.job.join() } }
        crypto.dropStreams()
        server.close()
    }
}
