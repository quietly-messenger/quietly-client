package org.quietly.client.api

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsParameters
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.runBlocking
import org.quietly.client.crypto.JnaQuietlyCrypto
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

/** PROTOCOL.md §1 requires TLS 1.3; the desktop engine must speak it and refuse anything older. */
class TlsTest {
    private val crypto = JnaQuietlyCrypto.load()

    private fun keystore(): Pair<File, CharArray> {
        val dir = Files.createTempDirectory("tls").toFile()
        val ks = File(dir, "ks.p12")
        val pass = "changeit".toCharArray()
        val keytool = File(System.getProperty("java.home"), "bin/keytool").absolutePath
        val p = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "srv", "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2",
            "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-keystore", ks.absolutePath,
            "-storetype", "PKCS12", "-storepass", String(pass), "-keypass", String(pass),
        ).redirectErrorStream(true).start()
        check(p.waitFor() == 0) { p.inputStream.readAllBytes().decodeToString() }
        return ks to pass
    }

    private fun serve(protocol: String, block: (port: Int, trust: SSLContext) -> Unit) {
        val (ksFile, pass) = keystore()
        val ks = KeyStore.getInstance("PKCS12").apply { ksFile.inputStream().use { load(it, pass) } }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, pass) }
        val serverCtx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, null) }
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.httpsConfigurator = object : HttpsConfigurator(serverCtx) {
            override fun configure(params: HttpsParameters) {
                params.setSSLParameters(serverCtx.defaultSSLParameters.apply { protocols = arrayOf(protocol) })
            }
        }
        server.createContext("/") { ex ->
            val body = """{"v":"quietly/1","algorithm":"sha256-leading-zero-bits","difficulty":1,"window_ms":1}""".encodeToByteArray()
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        val trust = SSLContext.getInstance("TLS").apply { init(null, tmf.trustManagers, null) }
        try {
            block(server.address.port, trust)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun speaksTls13() = serve("TLSv1.3") { port, trust ->
        runBlocking {
            QuietlyApi(ServerUrl.parse("https://localhost:$port"), crypto, HttpEngines.create(trust)).use {
                assertEquals(1, it.powParams().difficulty)
            }
        }
    }

    @Test
    fun refusesTls12() = serve("TLSv1.2") { port, trust ->
        runBlocking<Unit> {
            assertFails {
                QuietlyApi(ServerUrl.parse("https://localhost:$port"), crypto, HttpEngines.create(trust)).use { it.powParams() }
            }
        }
    }
}
