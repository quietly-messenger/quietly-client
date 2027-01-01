package org.quietly.app

import io.ktor.client.engine.HttpClientEngine
import org.quietly.client.crypto.QuietlyCrypto
import org.quietly.client.store.ProfileFile

/** What the shared UI needs from the platform it runs on. */
interface Platform {
    val crypto: QuietlyCrypto
    val profileFile: ProfileFile
    fun httpEngine(): HttpClientEngine

    /** Desktop development builds may talk plain HTTP to a server on the same machine. */
    val allowsInsecureLoopback: Boolean
    val defaultServer: String
}
