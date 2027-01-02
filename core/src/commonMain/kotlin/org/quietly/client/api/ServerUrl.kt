package org.quietly.client.api

/**
 * A validated home-server origin: `https://host[:port]` with no path, query or
 * credentials. A request signature covers the path exactly as sent, so a path
 * prefix or a rewriting proxy would break every signed request; plain HTTP would
 * expose request metadata and delivery tokens (§1 requires TLS 1.3).
 *
 * Plain `http://` is accepted only for a host that the caller's [AddressRule] allows. Release
 * builds only have [HttpsOnly].
 */
class ServerUrl private constructor(val scheme: String, val host: String, val port: Int?) {
    val origin: String get() = "$scheme://${hostForUrl()}${port?.let { ":$it" } ?: ""}"
    val wsOrigin: String get() = "${if (scheme == "https") "wss" else "ws"}://${hostForUrl()}${port?.let { ":$it" } ?: ""}"

    /** HOST of PROTOCOL.md §14.1: the port only if it is not 443, whatever the scheme. */
    val signedHost: String get() = hostForUrl() + (port ?: if (scheme == "http") 80 else 443).let { if (it == 443) "" else ":$it" }

    private fun hostForUrl() = if (host.contains(':')) "[$host]" else host

    override fun toString() = origin

    companion object {
        private val hostRegex = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*$")

        fun parse(text: String, rule: AddressRule = HttpsOnly): ServerUrl {
            val t = text.trim().trimEnd('/')
            val schemeEnd = t.indexOf("://")
            require(schemeEnd > 0) { "server URL must start with https://" }
            val scheme = t.substring(0, schemeEnd).lowercase()
            val rest = t.substring(schemeEnd + 3)
            require(rest.isNotEmpty() && rest.none { it in "/?#@\\ " }) {
                "server URL must be just scheme://host[:port], without path, query or credentials"
            }
            val host: String
            val portText: String?
            if (rest.startsWith("[")) {
                val close = rest.indexOf(']')
                require(close > 1) { "bad IPv6 literal" }
                host = rest.substring(1, close).lowercase()
                val after = rest.substring(close + 1)
                portText = if (after.isEmpty()) null else after.removePrefix(":").also { require(after.startsWith(":")) { "bad port" } }
                require(host.all { it.isDigit() || it in 'a'..'f' || it == ':' || it == '.' }) { "bad IPv6 literal" }
            } else {
                val colon = rest.lastIndexOf(':')
                host = (if (colon >= 0) rest.substring(0, colon) else rest).lowercase()
                portText = if (colon >= 0) rest.substring(colon + 1) else null
                require(hostRegex.matches(host)) { "bad host name" }
            }
            val port = portText?.let {
                val p = it.toIntOrNull()
                require(p != null && p in 1..65535 && it == p.toString()) { "bad port" }
                p
            }
            when (scheme) {
                "https" -> {}
                "http" -> require(rule.allowsPlainHttp(host)) {
                    "server URL must start with https://"
                }
                else -> throw IllegalArgumentException("server URL must use https")
            }
            return ServerUrl(scheme, host, port)
        }
    }
}
