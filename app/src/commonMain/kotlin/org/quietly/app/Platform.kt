package org.quietly.app

import io.ktor.client.engine.HttpClientEngine
import org.quietly.client.api.AddressRule
import org.quietly.client.api.ServerUrl
import org.quietly.client.crypto.QuietlyCrypto
import org.quietly.client.store.ProfileFile

/** What the shared UI needs from the platform it runs on. */
interface Platform {
    val crypto: QuietlyCrypto
    val profileFile: ProfileFile
    fun httpEngine(server: ServerUrl): HttpClientEngine

    /** [HttpsOnly][org.quietly.client.api.HttpsOnly] in every release build. */
    val addressRule: AddressRule
    val defaultServer: String
}
