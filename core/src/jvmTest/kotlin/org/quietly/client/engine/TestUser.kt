package org.quietly.client.engine

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.utils.io.InternalAPI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.quietly.client.api.AddressRule
import org.quietly.client.api.HttpEngines
import org.quietly.client.api.Server
import org.quietly.client.api.ServerUrl
import org.quietly.client.crypto.Crypto
import org.quietly.client.crypto.JnaLibrary
import org.quietly.client.db.JdbcDatabase
import org.quietly.client.db.Message
import org.quietly.client.db.MessageStore
import org.quietly.client.db.SqlDatabase
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.text.Normalizer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.test.fail

/** The address of a development server of quietly-server (`make dev-server`), or null: then these tests are left out. */
val testServer: String? = System.getenv("QUIETLY_TEST_SERVER")
val testCrypto: Crypto by lazy { JnaLibrary.load() }

/** Passes everything on, and loses what a test wants to be lost. */
class LossyEngine(private val real: HttpClientEngine) : HttpClientEngine by real {
    /** Requests whose path ends like this reach the server, and their answer does not come back. */
    @Volatile
    var loseAnswersOf: String? = null

    @Volatile
    var dead = false
    val lost = AtomicInteger()

    /** Requests for which this is true never leave. */
    @Volatile
    var block: (HttpRequestData) -> Boolean = { false }

    @InternalAPI
    override fun install(client: HttpClient) = super<HttpClientEngine>.install(client)

    @InternalAPI
    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        if (dead || block(data)) throw IOException("no network")
        val answer = real.execute(data)
        val path = loseAnswersOf
        if (path != null && data.url.encodedPath.endsWith(path)) {
            lost.incrementAndGet()
            throw IOException("the answer was lost")
        }
        return answer
    }
}

private val engines = AtomicInteger()

/** One after the other the engine of the desktop app and that of the Android app. They do not behave alike in everything. */
fun nextEngine(): HttpClientEngine =
    if (engines.getAndIncrement() % 2 == 0) io.ktor.client.engine.okhttp.OkHttp.create { config { followRedirects(false) } } else HttpEngines.create()

/** One installation of the app without its screens. */
class TestUser(val name: String, val folder: Path = Files.createTempDirectory("quietly-$name"), private val key: ByteArray = ByteArray(32) { 5 }) {
    val engineLine = LossyEngine(nextEngine())

    /** Moves this device's clock. */
    var later = 0L
    val now = { System.currentTimeMillis() + later }
    val server = Server(ServerUrl.parse(testServer!!, AddressRule { true }), engineLine, now)
    lateinit var db: SqlDatabase
    lateinit var engine: Engine
    val vault = org.quietly.client.lock.FileVault(folder.resolve("files"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    var crash: Throwable? = null

    fun open(): TestUser {
        db = JdbcDatabase.open(folder.resolve("q.db").toString(), key)
        return this
    }

    fun load(): TestUser {
        engine = Engine(db, MessageStore(db) { Normalizer.normalize(it, Normalizer.Form.NFC) }, testCrypto, server, now, Random.Default, vault)
        return this
    }

    fun register(invite: String? = null): TestUser {
        open()
        runBlocking { entrance().register(db, server, name, invite) }
        return load()
    }

    fun entrance() = Entrance(testCrypto, now, Random.Default)

    fun online(): TestUser {
        job = scope.launch {
            try {
                engine.run()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                crash = e
                e.printStackTrace()
            }
        }
        return this
    }

    fun offline(): TestUser {
        runBlocking { job?.cancelAndJoin() }
        job = null
        return this
    }

    /** Ends the process and starts a new one with the same files. */
    fun restart(): TestUser {
        offline()
        db.close()
        open()
        return load()
    }

    fun startChat(other: String): String = runBlocking { engine.start(engine.find(other)) }

    fun messages(chat: String): List<Message> = engine.store.page(chat)
    fun texts(chat: String) = messages(chat).mapNotNull { it.body }

    fun <T> waitFor(what: String, seconds: Int = 20, check: () -> T?): T = runBlocking {
        repeat(seconds * 20) {
            crash?.let { throw AssertionError("$name stopped", it) }
            val r = check()
            if (r != null && r != false) return@runBlocking r
            delay(50)
        }
        fail("$name waited in vain for: $what")
    }

    fun close() {
        offline()
        db.close()
        server.close()
    }

    companion object {
        private val count = AtomicInteger()

        /** Names that no earlier run has used. */
        fun name(prefix: String) = "${prefix}_${java.lang.Long.toString(System.currentTimeMillis(), 36)}${count.incrementAndGet()}"
    }
}
