package org.quietly.client.api

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.quietly.client.api.HttpEngines
import kotlinx.coroutines.runBlocking
import org.quietly.client.crypto.Encoding
import org.quietly.client.crypto.JnaQuietlyCrypto
import java.net.InetSocketAddress
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Exercises the HTTP layer against canned responses from a loopback server. */
class QuietlyApiTest {
    private val crypto = JnaQuietlyCrypto.load()
    private var http: HttpServer? = null

    private fun serve(handler: (HttpExchange) -> Unit): QuietlyApi {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { ex -> ex.use { handler(it) } }
        s.start()
        http = s
        val url = ServerUrl.parse("http://127.0.0.1:${s.address.port}", allowInsecureLoopback = true)
        return QuietlyApi(url, crypto, HttpEngines.create()) { 1_785_340_800_000 }
    }

    private fun HttpExchange.reply(status: Int, body: String, vararg headers: Pair<String, String>) {
        headers.forEach { (k, v) -> responseHeaders.add(k, v) }
        val bytes = body.encodeToByteArray()
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.write(bytes)
    }

    @AfterTest
    fun stop() {
        http?.stop(0)
    }

    @Test
    fun signedRequestCarriesSpecHeadersAndVerifies() = runBlocking<Unit> {
        val kp = crypto.generateSigningKeyPair()
        val creds = DeviceCredentials("7c9e6679-7425-40de-944b-e07fc1f90ae7", 2, kp.privateKey)
        var seen: Map<String, String> = emptyMap()
        var path = ""
        serve { ex ->
            path = ex.requestURI.rawPath + "?" + ex.requestURI.rawQuery
            seen = ex.requestHeaders.mapValues { it.value.first() }.mapKeys { it.key.lowercase() }
            ex.reply(200, """{"v":"quietly/1","messages":[],"remaining":0}""")
        }.use { it.fetchMessages(creds, 50) }
        assertEquals("/v1/messages?limit=50", path)
        assertEquals("quietly/1", seen["x-quietly-version"])
        assertEquals("7c9e6679-7425-40de-944b-e07fc1f90ae7.2", seen["x-quietly-device"])
        assertEquals("1785340800000", seen["x-quietly-timestamp"])
        val nonce = seen.getValue("x-quietly-nonce")
        assertEquals(22, nonce.length)
        val sig = Encoding.fromB64url(seen.getValue("x-quietly-signature"))
        // Re-sign the same canonical string: Ed25519 is deterministic, so this proves the
        // client signed exactly METHOD, PATH-with-query, TIMESTAMP, NONCE and the empty body.
        val expected = crypto.signRequest(kp.privateKey, "GET", "/v1/messages?limit=50", 1_785_340_800_000, nonce, ByteArray(0))
        assertTrue(expected.contentEquals(sig))
    }

    @Test
    fun nullListsFromGoAreEmpty() = runBlocking<Unit> {
        val creds = DeviceCredentials("7c9e6679-7425-40de-944b-e07fc1f90ae7", 1, ByteArray(64))
        val r = serve { ex -> ex.reply(200, """{"v":"quietly/1","messages":null,"remaining":0}""") }.use { it.fetchMessages(creds) }
        assertEquals(0, r.messages.size)
    }

    @Test
    fun errorsMapToCodes() = runBlocking<Unit> {
        val e = assertFailsWith<ApiException> {
            serve { ex ->
                ex.reply(429, """{"v":"quietly/1","code":"rate_limited","message":"slow\u001b[2Jdown"}""", "Retry-After" to "60")
            }.use { it.powParams() }
        }
        assertEquals("rate_limited", e.code)
        assertEquals(60, e.retryAfterSeconds)
        assertTrue(e.message.none { it < ' ' })
    }

    @Test
    fun oversizedResponseIsRejected() = runBlocking<Unit> {
        val big = "a".repeat(QuietlyApi.MAX_RESPONSE_BYTES + 10)
        val e = assertFailsWith<ApiException> { serve { ex -> ex.reply(200, big) }.use { it.powParams() } }
        assertEquals("protocol_error", e.code)
    }

    @Test
    fun wrongVersionIsRejected() = runBlocking<Unit> {
        val e = assertFailsWith<ApiException> {
            serve { ex -> ex.reply(200, """{"v":"quietly/2","algorithm":"x","difficulty":1,"window_ms":1}""") }.use { it.powParams() }
        }
        assertEquals("version_mismatch", e.code)
    }

    @Test
    fun bundleForAnotherDeviceIsRejected() = runBlocking<Unit> {
        val body = """{"v":"quietly/1","user_id":"00000000-0000-4000-8000-000000000000","device_id":1,
            "identity_key_dh":"","identity_key_sig":"","identity_binding":"",
            "signed_prekey":{"id":1,"public_key":"","signature":""},"delivery_token":""}"""
        val e = assertFailsWith<ApiException> {
            serve { ex -> ex.reply(200, body) }.use { it.preKeyBundle("7c9e6679-7425-40de-944b-e07fc1f90ae7", 1) }
        }
        assertEquals("protocol_error", e.code)
    }

    @Test
    fun redirectsAreNotFollowed() = runBlocking<Unit> {
        var token = ""
        val e = assertFailsWith<ApiException> {
            serve { ex ->
                token = ex.requestHeaders.getFirst("X-Quietly-Delivery-Token")
                ex.reply(302, "", "Location" to "https://evil.example/v1/messages")
            }.use {
                it.submitMessage(Recipient("7c9e6679-7425-40de-944b-e07fc1f90ae7", 1), ByteArray(10), DeliveryTokens.generate(crypto))
            }
        }
        assertEquals(302, e.status)
        assertEquals(32, token.length)
    }

    @Test
    fun pathInputsAreValidatedBeforeAnyRequest() = runBlocking<Unit> {
        serve { error("must not be called") }.use { api ->
            assertFailsWith<IllegalArgumentException> { api.lookupUser("../v1/messages") }
            assertFailsWith<IllegalArgumentException> { api.lookupUser("Alice") }
            assertFailsWith<IllegalArgumentException> { api.preKeyBundle("not-a-uuid", 1) }
            assertFailsWith<IllegalArgumentException> { api.preKeyBundle("7c9e6679-7425-40de-944b-e07fc1f90ae7", 0) }
            val creds = DeviceCredentials("7c9e6679-7425-40de-944b-e07fc1f90ae7", 1, ByteArray(64))
            assertFailsWith<IllegalArgumentException> { api.ack(creds, "../../accounts") }
            assertFailsWith<IllegalArgumentException> {
                api.submitMessage(Recipient("7c9e6679-7425-40de-944b-e07fc1f90ae7", 1), ByteArray(1), ByteArray(32) { 0x0a })
            }
        }
    }

    @Test
    fun serverUrlPolicy() {
        assertEquals("https://chat.example:8443", ServerUrl.parse("https://chat.example:8443/").origin)
        assertEquals("wss://chat.example", ServerUrl.parse("https://chat.example").wsOrigin)
        assertFailsWith<IllegalArgumentException> { ServerUrl.parse("http://chat.example") }
        assertFailsWith<IllegalArgumentException> { ServerUrl.parse("http://localhost:8080") }
        assertEquals("http://localhost:8080", ServerUrl.parse("http://localhost:8080", allowInsecureLoopback = true).origin)
        assertFailsWith<IllegalArgumentException> { ServerUrl.parse("http://10.0.0.1:8080", allowInsecureLoopback = true) }
        assertFailsWith<IllegalArgumentException> { ServerUrl.parse("https://user:pw@chat.example") }
        assertFailsWith<IllegalArgumentException> { ServerUrl.parse("https://chat.example/prefix") }
        assertFailsWith<IllegalArgumentException> { ServerUrl.parse("https://chat.example:99999") }
        assertFailsWith<IllegalArgumentException> { ServerUrl.parse("ftp://chat.example") }
    }

    @Test
    fun deliveryTokensAreHeaderSafe() {
        val t = DeliveryTokens.generate(crypto)
        assertEquals(32, t.size)
        assertEquals(t.decodeToString(), DeliveryTokens.headerValue(t))
    }
}
