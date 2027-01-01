package org.quietly.client.api

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.ConnectionSpec
import okhttp3.TlsVersion

/**
 * The HTTP engine for Android: OkHttp, restricted to TLS 1.3 as PROTOCOL.md §1
 * requires, with no cleartext connection spec at all.
 */
object HttpEngines {
    fun create(): HttpClientEngine = OkHttp.create {
        config {
            connectionSpecs(
                listOf(ConnectionSpec.Builder(ConnectionSpec.RESTRICTED_TLS).tlsVersions(TlsVersion.TLS_1_3).build()),
            )
            followRedirects(false)
            followSslRedirects(false)
        }
    }
}
