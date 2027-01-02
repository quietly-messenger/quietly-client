package org.quietly.devhttp

import org.quietly.client.api.AddressRule

/** Allows `http://localhost` when QUIETLY_ALLOW_INSECURE_LOCAL=1 is set. Found through ServiceLoader. */
class LocalHttp(private val enabled: Boolean) : AddressRule {
    constructor() : this(System.getenv("QUIETLY_ALLOW_INSECURE_LOCAL") == "1")

    override fun allowsPlainHttp(host: String) = enabled && host in setOf("localhost", "127.0.0.1", "::1")
}
