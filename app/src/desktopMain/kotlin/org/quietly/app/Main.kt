package org.quietly.app

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.ktor.client.engine.HttpClientEngine
import org.quietly.client.api.HttpEngines
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.quietly.client.crypto.JnaQuietlyCrypto
import org.quietly.client.crypto.QuietlyCrypto
import org.quietly.client.store.JvmProfileFile
import org.quietly.client.store.ProfileFile

private class DesktopPlatform(profile: String) : Platform {
    override val crypto: QuietlyCrypto = JnaQuietlyCrypto.load()
    override val profileFile: ProfileFile = JvmProfileFile(JvmProfileFile.defaultPath(profile))
    override fun httpEngine(): HttpClientEngine = HttpEngines.create()

    // Development only: lets the desktop app talk plain HTTP to a server on this machine.
    override val allowsInsecureLoopback = System.getenv("QUIETLY_ALLOW_INSECURE_LOCAL") == "1"
    override val defaultServer = System.getenv("QUIETLY_SERVER") ?: "https://"
}

fun main() {
    // A packaged app ships libquietly_crypto in its resources directory.
    System.getProperty("compose.application.resources.dir")?.let {
        if (System.getProperty("jna.library.path") == null) System.setProperty("jna.library.path", it)
    }
    val profile = System.getenv("QUIETLY_PROFILE") ?: "default"
    val controller = AppController(DesktopPlatform(profile), CoroutineScope(SupervisorJob() + Dispatchers.Main))
    application {
        Window(
            onCloseRequest = {
                // Wait for any save in progress before the profile is locked and the process exits.
                runBlocking { withTimeoutOrNull(5_000) { controller.shutdown() } }
                exitApplication()
            },
            title = "Quietly",
            state = rememberWindowState(size = DpSize(980.dp, 680.dp)),
        ) {
            QuietlyApp(controller)
        }
    }
}
