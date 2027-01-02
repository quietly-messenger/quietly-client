package org.quietly.demo

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.quietly.app.core.Stage
import org.quietly.app.ui.AndroidHost
import org.quietly.app.ui.AppUi
import org.quietly.app.ui.Look
import org.quietly.app.ui.Overlay
import org.quietly.app.ui.PhoneApp
import org.quietly.app.ui.ThemeChoice

class DemoActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val core = DemoCore(scope, phone = true, english = false)
        val host = object : AndroidHost(this) {
            override val canScan = true
            override fun saveLook(look: Look) {
                core.english = look.english
            }

            /** The demo has no camera: every scan succeeds. */
            override suspend fun scanQr(title: String): String {
                delay(600)
                return "quietly-invite:family.example#${DemoCore.INVITE}"
            }
        }
        val ui = AppUi(core, host, Look(), scope)
        ui.start()
        scope.launch {
            core.loadPictures()
            core.stage.value = Stage.Locked
        }
        setContent {
            val dark = when (ui.look.theme) {
                ThemeChoice.SYSTEM -> isSystemInDarkTheme()
                ThemeChoice.LIGHT -> false
                ThemeChoice.DARK -> true
            }
            val black = ui.overlay is Overlay.Full
            LaunchedEffect(dark, black) {
                val clear = android.graphics.Color.TRANSPARENT
                val style = if (dark || black) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
                enableEdgeToEdge(style, style)
            }
            PhoneApp(ui, now = DEMO_NOW)
        }
    }
}
