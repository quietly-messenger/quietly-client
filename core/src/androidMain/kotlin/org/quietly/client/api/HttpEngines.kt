package org.quietly.client.api

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.ConnectionSpec
import okhttp3.TlsVersion

/**
 * The HTTP engine for Android: OkHttp, restricted to TLS 1.3 as PROTOCOL.md §1
 * requires. A cleartext connection spec is added only for a server whose address the
 * build's [AddressRule] accepted as plain HTTP, which a release build never does.
 */
object HttpEngines {
    fun create(server: ServerUrl): HttpClientEngine = OkHttp.create {
        config {
            connectionSpecs(
                if (server.scheme == "http") {
                    listOf(ConnectionSpec.CLEARTEXT)
                } else {
                    listOf(ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS).tlsVersions(TlsVersion.TLS_1_3).build())
                },
            )
            followRedirects(false)
            followSslRedirects(false)
        }
    }
}
