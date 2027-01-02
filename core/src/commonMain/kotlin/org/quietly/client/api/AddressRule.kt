package org.quietly.client.api

/**
 * Decides which hosts may be reached over plain `http://`.
 *
 * Shared code knows only [HttpsOnly]. Rules that allow more live outside it, in the Android
 * debug source set and in the desktop `dev-http` module, so a release build does not contain them
 * (docs/v2/CLIENT_SECURITY.md §6 in quietly-server).
 */
fun interface AddressRule {
    /** [host] is lower-case, without brackets around an IPv6 address. */
    fun allowsPlainHttp(host: String): Boolean
}

object HttpsOnly : AddressRule {
    override fun allowsPlainHttp(host: String) = false
}
