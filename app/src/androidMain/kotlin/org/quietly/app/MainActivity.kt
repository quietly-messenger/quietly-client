package org.quietly.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import io.ktor.client.engine.HttpClientEngine
import org.quietly.client.api.HttpEngines
import org.quietly.client.api.ServerUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.quietly.client.crypto.JnaQuietlyCrypto
import org.quietly.client.crypto.QuietlyCrypto
import org.quietly.client.store.JvmProfileFile
import org.quietly.client.store.ProfileFile
import java.io.File

private class AndroidPlatform(filesDir: File) : Platform {
    override val crypto: QuietlyCrypto = JnaQuietlyCrypto.load()

    // App-private storage: no other app can read it, and it is excluded from backups (see manifest).
    override val profileFile: ProfileFile = JvmProfileFile(File(filesDir, "profiles/default.qstate").toPath())
    override fun httpEngine(server: ServerUrl): HttpClientEngine = HttpEngines.create(server)
    override val addressRule = BuildVariant.addressRule
    override val defaultServer = "https://"
}

/** The controller outlives configuration changes (rotation) for as long as the process lives. */
private object Holder {
    var controller: AppController? = null
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep conversations out of screenshots and the recent-apps thumbnail.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        val controller = Holder.controller ?: AppController(
            AndroidPlatform(applicationContext.filesDir),
            CoroutineScope(SupervisorJob() + Dispatchers.Main),
        ).also { Holder.controller = it }
        setContent { QuietlyApp(controller, dark = isSystemInDarkTheme()) }
    }
}
