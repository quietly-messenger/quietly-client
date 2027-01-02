package org.quietly.client.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.plugins.websocket.WebSocketException
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readRemaining
import io.ktor.websocket.Frame
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.readText
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.quietly.client.Quietly
import org.quietly.client.crypto.Encoding
import org.quietly.client.text.sanitizeForDisplay

/** This device and the server do not agree about the time, and something was about to be signed with it. */
class ClockWrong : Exception("the clocks are more than five minutes apart")

/** An error that the server names (PROTOCOL.md §14). Branch on [code], never on [message]. */
class ApiException(
    val status: Int,
    val code: String,
    override val message: String,
    val retryAfterSeconds: Long? = null,
    val deleted: AccountDeleted? = null,
) : Exception(message)

/** Who signs a request: gives nonce and signature for method, path, time and body. */
class Signer(val userId: String, val deviceId: Int, val sign: (method: String, path: String, atMs: Long, body: ByteArray) -> Pair<String, String>)

/**
 * One home server over HTTP and WebSocket. Everything it sends is untrusted: answers are capped in size, must say
 * `quietly/2`, and no value from an answer becomes part of a path without a check.
 */
class Server(val url: ServerUrl, engine: HttpClientEngine, private val nowMs: () -> Long) : AutoCloseable {
    /** The name that signatures and device lists carry. Always from the address the app was set up with (§14.1). */
    val host: String = url.signedHost

    private val http = HttpClient(engine) {
        expectSuccess = false
        followRedirects = false // a redirect would break signatures and could carry a token elsewhere
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            requestTimeoutMillis = 60_000
            socketTimeoutMillis = 60_000
        }
        install(WebSockets)
    }

    /** How far the server's clock is ahead of this device. A wrong clock here must not stop signed requests. */
    @kotlin.concurrent.Volatile
    private var clockOffset = 0L

    /** The server's time, for everything that the server checks against its clock. */
    fun time(): Long = nowMs() + clockOffset

    /** A list is signed with the time in it, and contacts keep the newest one. So the two clocks have to agree (§3.3). */
    val clockRight: Boolean get() = clockOffset in -CLOCK_MS..CLOCK_MS

    fun signingTime(): Long {
        if (!clockRight) throw ClockWrong()
        return time()
    }

    /** How far the clock of this device is behind the server's, as of the last answer. */
    val clockDifference: Long get() = clockOffset

    override fun close() = http.close()

    // ---- without an account ----

    suspend fun info(): ServerInfo = get("/v2/server", ServerInfo.serializer()).also {
        version(it.v)
        if (it.serverTime > 0) clockOffset = it.serverTime - nowMs()
    }

    suspend fun createAccount(signer: Signer, account: NewAccount) = send(HttpMethod.Post, "/v2/accounts", body(NewAccount.serializer(), account), signer) { }

    suspend fun user(username: String): IdentityJson {
        require(Usernames.isValid(username)) { "invalid username" }
        return identity(get("/v2/users/$username", IdentityJson.serializer())).also {
            if (it.username != username) throw bad("another username")
        }
    }

    suspend fun identity(userId: String): IdentityJson {
        require(Encoding.isCanonicalUuid(userId))
        return identity(get("/v2/identity/$userId", IdentityJson.serializer())).also {
            if (it.userId != userId) throw bad("another user")
        }
    }

    private fun identity(i: IdentityJson): IdentityJson {
        version(i.v)
        if (!Encoding.isCanonicalUuid(i.userId) || !Usernames.isValid(i.username)) throw bad("identity")
        return i
    }

    suspend fun bundle(userId: String, deviceId: Int): BundleJson {
        require(Encoding.isCanonicalUuid(userId) && deviceId in 1..65535)
        return get("/v2/identity/$userId/devices/$deviceId/bundle", BundleJson.serializer()).also { version(it.v) }
    }

    // ---- signed by this device ----

    suspend fun putDeviceList(signer: Signer, list: DeviceListJson) = send(HttpMethod.Put, "/v2/device-list", body(DeviceListJson.serializer(), list), signer) { }
    suspend fun putPrekeys(signer: Signer, keys: PrekeysJson) = send(HttpMethod.Put, "/v2/devices/self/prekeys", body(PrekeysJson.serializer(), keys), signer) { }
    suspend fun putIntroToken(signer: Signer, t: IntroTokenJson) = send(HttpMethod.Put, "/v2/account/intro-token", body(IntroTokenJson.serializer(), t), signer) { }
    suspend fun putContactToken(signer: Signer, t: ContactTokenJson) = send(HttpMethod.Put, "/v2/account/contact-token", body(ContactTokenJson.serializer(), t), signer) { }
    suspend fun accountState(signer: Signer, start: Long?): AccountState =
        send(HttpMethod.Get, "/v2/account/state" + (start?.let { "?start=$it" } ?: ""), null, signer) { parse(it, AccountState.serializer()) }.also { version(it.v) }
    suspend fun restore(signer: Signer, r: RestoreJson) = send(HttpMethod.Post, "/v2/account/restore", body(RestoreJson.serializer(), r), signer) { }
    suspend fun reset(signer: Signer, r: ResetAccountJson): ResetAnswer =
        send(HttpMethod.Post, "/v2/account/reset", body(ResetAccountJson.serializer(), r), signer) { parse(it, ResetAnswer.serializer()) }.also { version(it.v) }
    suspend fun deleteAccount(signer: Signer, d: DeleteAccountJson) = send(HttpMethod.Delete, "/v2/account", body(DeleteAccountJson.serializer(), d), signer) { }
    suspend fun putWake(signer: Signer, hash: ByteArray?) = send(HttpMethod.Put, "/v2/devices/self/wake", body(WakeJson.serializer(), WakeJson(hash)), signer) { }
    suspend fun putPush(signer: Signer, p: PushJson): Boolean =
        send(HttpMethod.Put, "/v2/devices/self/push", body(PushJson.serializer(), p), signer) { if (it.status.value == 204) false else parse(it, PushAnswer.serializer()).active }

    suspend fun messages(signer: Signer, limit: Int = FETCH): MessagesJson =
        send(HttpMethod.Get, "/v2/messages?limit=$limit", null, signer) { parse(it, MessagesJson.serializer()) }.also { version(it.v) }
    suspend fun ack(signer: Signer, ids: List<String>, gap: Long?) = send(HttpMethod.Post, "/v2/messages/ack", body(AckJson.serializer(), AckJson(ids, gap)), signer) { }

    // ---- without a name: the server must not learn who sends (§7) ----

    suspend fun submit(token: ByteArray, m: SubmitJson): SubmitAnswer =
        send(HttpMethod.Post, "/v2/messages", body(SubmitJson.serializer(), m), null, mapOf(TOKEN to Encoding.b64url(token))) { parse(it, SubmitAnswer.serializer()) }

    suspend fun newAttachment(token: ByteArray, a: NewAttachment): AttachmentAnswer =
        send(HttpMethod.Post, "/v2/attachments", body(NewAttachment.serializer(), a), null, mapOf(TOKEN to Encoding.b64url(token))) { parse(it, AttachmentAnswer.serializer()) }

    suspend fun putPart(id: ByteArray, writeKey: ByteArray, part: Int, data: ByteArray) =
        send(HttpMethod.Put, "/v2/attachments/parts/$part", data, null, write(id, writeKey), ContentType.Application.OctetStream, timeoutMs = 130_000) { }
    suspend fun parts(id: ByteArray, writeKey: ByteArray): PartsAnswer =
        send(HttpMethod.Get, "/v2/attachments/parts", null, null, write(id, writeKey)) { parse(it, PartsAnswer.serializer()) }
    suspend fun completeAttachment(id: ByteArray, writeKey: ByteArray) = send(HttpMethod.Post, "/v2/attachments/complete", ByteArray(0), null, write(id, writeKey)) { }
    suspend fun deleteAttachment(id: ByteArray, writeKey: ByteArray) = send(HttpMethod.Delete, "/v2/attachments", null, null, write(id, writeKey)) { }

    /** Hands the object from byte [from] on to [read]. */
    suspend fun download(id: ByteArray, from: Long, read: suspend (ByteReadChannel) -> Unit) {
        val range = if (from > 0) mapOf("Range" to "bytes=$from-") else emptyMap()
        send(HttpMethod.Get, "/v2/attachments", null, null, mapOf(OBJECT to Encoding.b64url(id)) + range, timeoutMs = Long.MAX_VALUE) {
            if (from > 0 && it.status.value != 206) throw bad("the whole object instead of a part")
            read(it.bodyAsChannel())
        }
    }

    private fun write(id: ByteArray, key: ByteArray) = mapOf(OBJECT to Encoding.b64url(id), "X-Quietly-Write-Key" to Encoding.b64url(key))

    // ---- the mailbox for linking a device. Whoever knows its id may use it (§12) ----

    suspend fun putLink(id: ByteArray, field: String, data: ByteArray) =
        send(HttpMethod.Put, "/v2/link/$field", data, null, mapOf(LINK to Encoding.b64url(id)), ContentType.Application.OctetStream) { }

    /** Null as long as the other side has not written it. */
    suspend fun getLink(id: ByteArray, field: String): ByteArray? = try {
        send(HttpMethod.Get, "/v2/link/$field", null, null, mapOf(LINK to Encoding.b64url(id))) { capped(it) }
    } catch (e: ApiException) {
        if (e.code != "not_found") throw e
        null
    }
    suspend fun deleteLink(id: ByteArray) = send(HttpMethod.Delete, "/v2/link", null, null, mapOf(LINK to Encoding.b64url(id))) { }

    // ---- sockets ----

    /** OkHttp, and so Android, refuses this setting and ends the connection if it is made for the whole client. */
    private fun WebSocketSession.limitFrames() = try {
        maxFrameSize = MAX_ANSWER.toLong()
    } catch (e: WebSocketException) {
        // What is too long is thrown away by [text].
    }

    private fun Frame.text(): String? = if (this is Frame.Text && data.size <= MAX_ANSWER) readText() else null

    /** The sending side of an open socket. */
    fun interface Acks {
        suspend fun ack(ids: List<String>)
    }

    /** Runs until the socket closes. [onOpen] is called once it is open, which is the moment to fetch what waited. */
    suspend fun listen(signer: Signer, onOpen: suspend (Acks) -> Unit, onFrame: suspend (SocketFrame) -> Unit) {
        val path = "/v2/ws"
        val headers = signed(signer, "GET", path, ByteArray(0))
        http.webSocket(url.wsOrigin + path, { headers.forEach { (k, v) -> header(k, v) } }) {
            limitFrames()
            coroutineScope {
                val pings = launch {
                    while (true) {
                        delay(PING_MS)
                        outgoing.send(Frame.Text("""{"type":"ping"}"""))
                    }
                }
                launch { onOpen { ids -> outgoing.send(Frame.Text(JSON.encodeToString(SocketAck.serializer(), SocketAck(ids)))) } }
                try {
                    for (frame in incoming) {
                        val text = frame.text() ?: continue
                        val parsed = try {
                            JSON.decodeFromString(SocketFrame.serializer(), text)
                        } catch (e: IllegalArgumentException) {
                            continue
                        }
                        if (parsed.v == null || parsed.v == Quietly.PROTOCOL_VERSION) onFrame(parsed)
                    }
                } finally {
                    pings.cancel()
                    // Without this the server can take a locked phone for a connected one for a minute and a half,
                    // and would hand messages to nobody instead of waking it.
                    withContext(NonCancellable) {
                        withTimeoutOrNull(CLOSE_MS) {
                            try {
                                outgoing.send(Frame.Close())
                                flush()
                            } catch (e: Exception) {
                                // It is closed already.
                            }
                        }
                    }
                }
            }
        }
    }

    /** The socket of a locked phone (§14.3). It carries one kind of frame, and [onWake] is called for each. */
    suspend fun waitForWake(token: ByteArray, onOpen: () -> Unit, onWake: suspend () -> Unit) {
        http.webSocket(url.wsOrigin + "/v2/wake", {
            header("X-Quietly-Version", Quietly.PROTOCOL_VERSION)
            header("X-Quietly-Wake-Token", Encoding.b64url(token))
        }) {
            limitFrames()
            onOpen()
            for (frame in incoming) if ("\"wake\"" in frame.text().orEmpty()) onWake()
        }
    }

    // ---- plumbing ----

    private fun signed(s: Signer, method: String, path: String, body: ByteArray): Map<String, String> {
        val at = time()
        val (nonce, signature) = s.sign(method, path, at, body)
        return mapOf(
            "X-Quietly-Version" to Quietly.PROTOCOL_VERSION,
            "X-Quietly-Device" to "${s.userId}.${s.deviceId}",
            "X-Quietly-Timestamp" to at.toString(),
            "X-Quietly-Nonce" to nonce,
            "X-Quietly-Signature" to signature,
        )
    }

    private suspend fun <T> get(path: String, serializer: KSerializer<T>): T = send(HttpMethod.Get, path, null, null) { parse(it, serializer) }

    private fun <T> body(serializer: KSerializer<T>, value: T) = JSON.encodeToString(serializer, value).encodeToByteArray()

    private suspend fun <T> send(
        method: HttpMethod,
        path: String,
        body: ByteArray?,
        signer: Signer?,
        extra: Map<String, String> = emptyMap(),
        type: ContentType = ContentType.Application.Json,
        timeoutMs: Long? = null,
        read: suspend (HttpResponse) -> T,
    ): T {
        var again = signer != null
        while (true) {
            val headers = (if (signer != null) signed(signer, method.value, path, body ?: ByteArray(0)) else mapOf("X-Quietly-Version" to Quietly.PROTOCOL_VERSION)) + extra
            val request = http.prepareRequest(url.origin + path) {
                this.method = method
                headers.forEach { (k, v) -> header(k, v) }
                if (timeoutMs != null) timeout { requestTimeoutMillis = timeoutMs }
                if (body != null) {
                    contentType(type)
                    setBody(body)
                }
            }
            val failure = request.execute { r ->
                if (r.status.value in 200..299) return@execute null to read(r)
                failure(r) to null
            }
            val error = failure.first
            if (error == null) {
                @Suppress("UNCHECKED_CAST")
                return failure.second as T
            }
            if (again && error.code == "timestamp_out_of_window") {
                again = false
                info()
                continue
            }
            throw error
        }
    }

    private suspend fun <T> parse(r: HttpResponse, serializer: KSerializer<T>): T = try {
        JSON.decodeFromString(serializer, capped(r).decodeToString())
    } catch (e: SerializationException) {
        throw bad("answer")
    } catch (e: IllegalArgumentException) {
        throw bad("answer")
    }

    private suspend fun capped(r: HttpResponse): ByteArray {
        if ((r.contentLength() ?: 0) > MAX_ANSWER) throw bad("answer too large")
        val bytes = r.bodyAsChannel().readRemaining(MAX_ANSWER + 1L).readByteArray()
        if (bytes.size > MAX_ANSWER) throw bad("answer too large")
        return bytes
    }

    private suspend fun failure(r: HttpResponse): ApiException {
        val error = try {
            JSON.decodeFromString(ErrorJson.serializer(), capped(r).decodeToString())
        } catch (e: IllegalArgumentException) {
            ErrorJson()
        } catch (e: ApiException) {
            ErrorJson()
        }
        val code = error.code.take(64).filter { it.isLetterOrDigit() || it == '_' }.ifEmpty { "http_${r.status.value}" }
        return ApiException(
            r.status.value, code, sanitizeForDisplay(error.message.take(200), keepNewlines = false),
            r.headers["Retry-After"]?.toLongOrNull()?.coerceIn(0, 86_400), error.deleted,
        )
    }

    private fun version(v: String) {
        if (v != Quietly.PROTOCOL_VERSION) throw ApiException(0, "version_mismatch", "the server speaks $v")
    }

    private fun bad(what: String) = ApiException(0, "bad_answer", what)

    companion object {
        /** More than the 4 MiB of content that one fetch holds, as base64. */
        private const val MAX_ANSWER = 8 * 1024 * 1024
        private const val FETCH = 100
        private const val CLOCK_MS = 5 * 60_000L
        private const val PING_MS = 30_000L
        private const val CLOSE_MS = 500L
        private const val TOKEN = "X-Quietly-Delivery-Token"
        private const val LINK = "X-Quietly-Link"
        private const val OBJECT = "X-Quietly-Object"

        val JSON = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true // Go writes an empty list as null
            encodeDefaults = true
            explicitNulls = false
        }
    }
}

object Usernames {
    private val form = Regex("^[a-z0-9_]{3,32}$")

    fun isValid(username: String) = form.matches(username)
    fun tidy(input: String) = input.trim().removePrefix("@").lowercase()
}
