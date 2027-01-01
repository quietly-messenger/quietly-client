package org.quietly.client.api

/**
 * A validated home-server origin: `https://host[:port]` with no path, query or
 * credentials. The §5.1 signature covers the request path exactly as sent, so a
 * path prefix or a rewriting proxy would break every signed request; plain HTTP
 * would expose request metadata and delivery tokens (§1 requires TLS 1.3).
 *
 * Plain `http://` is accepted only for a loopback host and only when the caller
 * explicitly opts in, for local development against a server on the same machine.
 */
class ServerUrl private constructor(val scheme: String, val host: String, val port: Int?) {
    val origin: String get() = "$scheme://${hostForUrl()}${port?.let { ":$it" } ?: ""}"
    val wsOrigin: String get() = "${if (scheme == "https") "wss" else "ws"}://${hostForUrl()}${port?.let { ":$it" } ?: ""}"

    private fun hostForUrl() = if (host.contains(':')) "[$host]" else host

    override fun toString() = origin

    companion object {
        private val hostRegex = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*$")
        private val loopbackHosts = setOf("localhost", "127.0.0.1", "::1")

        fun parse(text: String, allowInsecureLoopback: Boolean = false): ServerUrl {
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
                "http" -> require(allowInsecureLoopback && host in loopbackHosts) {
                    "plain http is only allowed for a local development server on loopback"
                }
                else -> throw IllegalArgumentException("server URL must use https")
            }
            return ServerUrl(scheme, host, port)
        }
    }
}
