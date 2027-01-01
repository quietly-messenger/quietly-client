package org.quietly.client.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.utils.io.readRemaining
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.io.readByteArray
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.quietly.client.Quietly
import org.quietly.client.crypto.Encoding
import org.quietly.client.crypto.QuietlyCrypto
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

/** A protocol error from the server (§14). Callers branch on [code], never on [message]. */
class ApiException(
    val status: Int,
    val code: String,
    override val message: String,
    val retryAfterSeconds: Long? = null,
) : Exception(message)

/** The identity a signed request is made as (§5). */
class DeviceCredentials(val userId: String, val deviceId: Int, val sigPriv: ByteArray) {
    init {
        require(Encoding.isCanonicalUuid(userId)) { "user_id must be a canonical UUID" }
        require(deviceId in 1..65535) { "device_id out of range" }
        require(sigPriv.size == 64) { "signing key must be 64 bytes" }
    }
}

/**
 * HTTP and WebSocket client for PROTOCOL.md §12–§13.
 *
 * Everything that reaches this class from the server is untrusted: responses are
 * size-capped before parsing, must carry the `quietly/1` version, and every
 * identifier that later ends up in a URL path is validated against a strict
 * alphabet so a hostile server or peer cannot inject path segments.
 */
@OptIn(ExperimentalTime::class)
class QuietlyApi(
    val server: ServerUrl,
    private val crypto: QuietlyCrypto,
    engine: HttpClientEngine,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : AutoCloseable {

    private val http = HttpClient(engine) {
        expectSuccess = false
        followRedirects = false // a redirect would break request signing and could leak the delivery token
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            requestTimeoutMillis = 60_000
            socketTimeoutMillis = 60_000
        }
        install(WebSockets) {
            maxFrameSize = MAX_RESPONSE_BYTES.toLong()
        }
    }

    internal val json = Json {
        ignoreUnknownKeys = true // §1: unknown fields are ignored by receivers
        coerceInputValues = true // Go encodes empty lists as null
        encodeDefaults = true
        explicitNulls = false
    }

    override fun close() = http.close()

    // ---- unauthenticated endpoints ----

    suspend fun powParams(): PowParams =
        call(HttpMethod.Get, "/v1/accounts/pow-params", null, PowParams.serializer(), null)
            .also { checkVersion(it.v) }

    suspend fun createAccount(req: AccountRequest): AccountResponse {
        val body = json.encodeToString(AccountRequest.serializer(), req).encodeToByteArray()
        val r = call(HttpMethod.Post, "/v1/accounts", body, AccountResponse.serializer(), null)
        checkVersion(r.v)
        if (!Encoding.isCanonicalUuid(r.userId) || r.deviceId !in 1..65535) throw protocolError("bad account response")
        return r
    }

    suspend fun lookupUser(username: String): UserResponse {
        require(Usernames.isValid(username)) { "invalid username" }
        val r = call(HttpMethod.Get, "/v1/users/$username", null, UserResponse.serializer(), null)
        checkVersion(r.v)
        if (!Encoding.isCanonicalUuid(r.userId) || r.devices.any { it !in 1..65535 } || r.devices.size > 64) {
            throw protocolError("bad user response")
        }
        return r
    }

    suspend fun preKeyBundle(userId: String, deviceId: Int): BundleResponse {
        checkTarget(userId, deviceId)
        val r = call(HttpMethod.Get, "/v1/devices/$userId/$deviceId/prekey-bundle", null, BundleResponse.serializer(), null)
        checkVersion(r.v)
        if (r.userId != userId || r.deviceId != deviceId) throw protocolError("bundle for the wrong device")
        return r
    }

    suspend fun deliveryToken(userId: String, deviceId: Int): DeliveryTokenResponse {
        checkTarget(userId, deviceId)
        val r = call(HttpMethod.Get, "/v1/devices/$userId/$deviceId/delivery-token", null, DeliveryTokenResponse.serializer(), null)
        checkVersion(r.v)
        if (r.userId != userId || r.deviceId != deviceId) throw protocolError("token for the wrong device")
        return r
    }

    /** §12.13: unauthenticated on purpose (sealed sender); gated by the recipient's delivery token. */
    suspend fun submitMessage(recipient: Recipient, sealed: ByteArray, deliveryToken: ByteArray): MessageSubmitResponse {
        checkTarget(recipient.userId, recipient.deviceId)
        val body = json.encodeToString(MessageSubmit.serializer(), MessageSubmit(recipient = recipient, sealed = Encoding.b64url(sealed)))
            .encodeToByteArray()
        val r = call(
            HttpMethod.Post, "/v1/messages", body, MessageSubmitResponse.serializer(), null,
            extraHeaders = mapOf("X-Quietly-Delivery-Token" to DeliveryTokens.headerValue(deliveryToken)),
        )
        checkVersion(r.v)
        return r
    }

    // ---- authenticated endpoints (§5) ----

    suspend fun addPreKeys(creds: DeviceCredentials, keys: List<PreKeyJson>): PrekeysResponse {
        val body = json.encodeToString(PrekeysRequest.serializer(), PrekeysRequest(oneTimePreKeys = keys)).encodeToByteArray()
        return call(HttpMethod.Post, "/v1/devices/${creds.deviceId}/prekeys", body, PrekeysResponse.serializer(), creds)
            .also { checkVersion(it.v) }
    }

    suspend fun updateSignedPreKey(creds: DeviceCredentials, spk: SignedPreKeyJson) {
        // quietly-server expects {"v", "signed_prekey": {...}} rather than the bare object §12.10 describes.
        val body = json.encodeToString(SignedPrekeyRequest.serializer(), SignedPrekeyRequest(signedPreKey = spk)).encodeToByteArray()
        callNoContent(HttpMethod.Put, "/v1/devices/${creds.deviceId}/signed-prekey", body, creds)
    }

    suspend fun fetchMessages(creds: DeviceCredentials, limit: Int = FETCH_LIMIT): MessagesResponse {
        require(limit in 1..500)
        val r = call(HttpMethod.Get, "/v1/messages?limit=$limit", null, MessagesResponse.serializer(), creds)
        checkVersion(r.v)
        return r
    }

    suspend fun ack(creds: DeviceCredentials, messageId: String) {
        require(MessageIds.isValid(messageId)) { "invalid message id" }
        callNoContent(HttpMethod.Post, "/v1/messages/$messageId/ack", ByteArray(0), creds)
    }

    /**
     * Opens `/v1/ws` (§13), authenticated by the §5 headers on the upgrade request,
     * and delivers parsed frames to [onFrame] until the socket closes. Pings every
     * `ws_ping_interval_s`. Throws on connection failure; returns on a clean close.
     */
    suspend fun runWebSocket(creds: DeviceCredentials, onFrame: suspend (WsFrame) -> Unit) {
        val path = "/v1/ws"
        val headers = signedHeaders(creds, "GET", path, ByteArray(0))
        http.webSocket(urlString = server.wsOrigin + path, request = {
            headers.forEach { (k, v) -> header(k, v) }
        }) {
            coroutineScope {
                val pinger = launch {
                    while (true) {
                        delay(WS_PING_INTERVAL_MS)
                        outgoing.send(Frame.Text("""{"type":"ping","v":"${Quietly.PROTOCOL_VERSION}"}"""))
                    }
                }
                try {
                    for (frame in incoming) {
                        if (frame !is Frame.Text) continue
                        val parsed = try {
                            json.decodeFromString(WsFrame.serializer(), frame.readText())
                        } catch (e: SerializationException) {
                            continue // ignore frames we cannot parse rather than tearing the socket down
                        } catch (e: IllegalArgumentException) {
                            continue
                        }
                        if (parsed.v != null && parsed.v != Quietly.PROTOCOL_VERSION) continue
                        onFrame(parsed)
                    }
                } finally {
                    pinger.cancel()
                }
            }
        }
    }

    // ---- plumbing ----

    private fun signedHeaders(creds: DeviceCredentials, method: String, pathWithQuery: String, body: ByteArray): Map<String, String> {
        val ts = nowMs()
        val nonce = crypto.authNonce()
        val sig = crypto.signRequest(creds.sigPriv, method, pathWithQuery, ts, nonce, body)
        return mapOf(
            "X-Quietly-Version" to Quietly.PROTOCOL_VERSION,
            "X-Quietly-Device" to "${creds.userId}.${creds.deviceId}",
            "X-Quietly-Timestamp" to ts.toString(),
            "X-Quietly-Nonce" to nonce,
            "X-Quietly-Signature" to Encoding.b64url(sig),
        )
    }

    private suspend fun send(
        method: HttpMethod,
        pathWithQuery: String,
        body: ByteArray?,
        creds: DeviceCredentials?,
        extraHeaders: Map<String, String>,
    ): HttpResponse {
        val payload = body ?: ByteArray(0)
        val headers = if (creds != null) {
            signedHeaders(creds, method.value, pathWithQuery, payload)
        } else {
            mapOf("X-Quietly-Version" to Quietly.PROTOCOL_VERSION)
        }
        return http.request(server.origin + pathWithQuery) {
            this.method = method
            (headers + extraHeaders).forEach { (k, v) -> header(k, v) }
            if (body != null) {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
        }
    }

    private suspend fun readCapped(resp: HttpResponse): ByteArray {
        val declared = resp.contentLength()
        if (declared != null && declared > MAX_RESPONSE_BYTES) throw protocolError("response too large")
        val bytes = resp.bodyAsChannel().readRemaining(MAX_RESPONSE_BYTES.toLong() + 1).readByteArray()
        if (bytes.size > MAX_RESPONSE_BYTES) throw protocolError("response too large")
        return bytes
    }

    private suspend fun failure(resp: HttpResponse): ApiException {
        val bytes = try { readCapped(resp) } catch (e: ApiException) { ByteArray(0) }
        val err = try {
            json.decodeFromString(ErrorResponse.serializer(), bytes.decodeToString())
        } catch (e: Exception) {
            ErrorResponse(code = "http_${resp.status.value}", message = resp.status.description)
        }
        val retry = resp.headers["Retry-After"]?.toLongOrNull()?.coerceIn(0, 86_400)
        // Server-supplied text is shown to users at most; strip control characters so it cannot spoof a terminal.
        val cleanMessage = org.quietly.client.text.sanitizeForDisplay(err.message.take(200), keepNewlines = false)
        val cleanCode = err.code.take(64).filter { it.isLetterOrDigit() || it == '_' }
        return ApiException(resp.status.value, cleanCode.ifEmpty { "http_${resp.status.value}" }, cleanMessage, retry)
    }

    private suspend fun <T> call(
        method: HttpMethod,
        pathWithQuery: String,
        body: ByteArray?,
        serializer: KSerializer<T>,
        creds: DeviceCredentials?,
        extraHeaders: Map<String, String> = emptyMap(),
    ): T {
        val resp = send(method, pathWithQuery, body, creds, extraHeaders)
        if (resp.status.value !in 200..299) throw failure(resp)
        val bytes = readCapped(resp)
        return try {
            json.decodeFromString(serializer, bytes.decodeToString())
        } catch (e: SerializationException) {
            throw protocolError("malformed response")
        } catch (e: IllegalArgumentException) {
            throw protocolError("malformed response")
        }
    }

    private suspend fun callNoContent(method: HttpMethod, path: String, body: ByteArray, creds: DeviceCredentials) {
        val resp = send(method, path, body, creds, emptyMap())
        if (resp.status.value !in 200..299) throw failure(resp)
        readCapped(resp)
    }

    private fun checkVersion(v: String) {
        if (v != Quietly.PROTOCOL_VERSION) throw ApiException(0, "version_mismatch", "server speaks $v")
    }

    private fun checkTarget(userId: String, deviceId: Int) {
        require(Encoding.isCanonicalUuid(userId)) { "invalid user_id" }
        require(deviceId in 1..65535) { "invalid device_id" }
    }

    private fun protocolError(what: String) = ApiException(0, "protocol_error", what)

    companion object {
        /** Cap on any response body. 50 envelopes of the 64 KiB ceiling, base64-encoded, fit comfortably. */
        const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024
        const val FETCH_LIMIT = 50
        const val WS_PING_INTERVAL_MS = 30_000L
    }
}

object Usernames {
    private val regex = Regex("^[a-z0-9_]{3,32}$")

    /** §15 username syntax; usernames are lowercased before use. */
    fun isValid(username: String) = regex.matches(username)

    fun normalize(input: String) = input.trim().lowercase()
}

object MessageIds {
    // ULID: 26 Crockford base32 characters.
    private val regex = Regex("^[0-9A-HJKMNP-TV-Z]{26}$")

    fun isValid(id: String) = regex.matches(id)
}

/**
 * Delivery tokens (§6).
 *
 * The spec leaves the encoding of the `X-Quietly-Delivery-Token` header open.
 * quietly-server hashes the raw header string and compares it with the hash of
 * the token bytes from registration, so a 32-byte binary token cannot be sent
 * in a header at all. This client therefore generates tokens whose 32 bytes are
 * themselves base64url characters (192 bits of entropy), so the raw bytes are a
 * valid header value and the server comparison matches.
 */
object DeliveryTokens {
    const val SIZE = 32

    fun generate(crypto: QuietlyCrypto): ByteArray =
        Encoding.b64url(crypto.randomBytes(24)).encodeToByteArray().also { check(it.size == SIZE) }

    private fun isHeaderSafe(b: Byte) = b in 'a'.code..'z'.code || b in 'A'.code..'Z'.code ||
        b in '0'.code..'9'.code || b == '-'.code.toByte() || b == '_'.code.toByte()

    fun headerValue(token: ByteArray): String {
        require(token.size in 16..64 && token.all { isHeaderSafe(it) }) {
            "this recipient's delivery token cannot be sent in an HTTP header"
        }
        return token.decodeToString()
    }
}
