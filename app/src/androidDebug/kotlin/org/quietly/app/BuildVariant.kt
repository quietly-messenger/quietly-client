package org.quietly.app

import org.quietly.client.api.AddressRule

/**
 * Debug builds may use plain HTTP to a test server that is not on the internet: this phone itself
 * (with `adb reverse`), the emulator's host, or a private address on the local network.
 */
internal object BuildVariant {
    /** The test server on the computer, after `adb reverse tcp:8080 tcp:8080`. */
    const val defaultServer = "http://localhost:8080"

    val addressRule = AddressRule { host ->
        host == "localhost" || host == "::1" || isLinkLocalV6(host) || isLocalV4(host)
    }

    private fun isLinkLocalV6(host: String) = host.contains(':') && Regex("^fe[89ab][0-9a-f]:").containsMatchIn(host)

    private fun isLocalV4(host: String): Boolean {
        val parts = host.split('.')
        // "010" is octal for some resolvers, so only the plain decimal form counts.
        val n = parts.map { p -> p.toIntOrNull()?.takeIf { it in 0..255 && it.toString() == p } ?: return false }
        if (n.size != 4) return false
        return n[0] == 127 || n[0] == 10 || (n[0] == 172 && n[1] in 16..31) || (n[0] == 192 && n[1] == 168) || (n[0] == 169 && n[1] == 254)
    }
}
