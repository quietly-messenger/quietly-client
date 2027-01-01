package org.quietly.client.api

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.java.Java
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters

/**
 * The HTTP engine for desktop: the JDK's HttpClient, restricted to TLS 1.3 as
 * PROTOCOL.md §1 requires. (Ktor's own CIO engine only speaks TLS 1.2.)
 * [sslContext] is for tests that trust a local certificate.
 */
object HttpEngines {
    fun create(sslContext: SSLContext? = null): HttpClientEngine = Java.create {
        config {
            sslParameters(SSLParameters().apply { protocols = arrayOf("TLSv1.3") })
            if (sslContext != null) sslContext(sslContext)
        }
    }
}
