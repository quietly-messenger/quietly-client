package org.quietly.demo

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.quietly.app.core.Stage
import org.quietly.app.ui.AppUi
import org.quietly.app.ui.Bars
import org.quietly.app.ui.DesktopHost
import org.quietly.app.ui.Look
import org.quietly.app.ui.QuietlyApp
import org.quietly.app.ui.onKey
import java.awt.Frame

fun main() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val core = DemoCore(scope, phone = false, english = false)
    var frame: Frame? = null
    val host = object : DesktopHost({ frame }) {
        override fun saveLook(look: Look) {
            core.english = look.english
        }
    }
    val ui = AppUi(core, host, Look(), scope)
    ui.start()
    scope.launch {
        core.loadPictures()
        core.stage.value = Stage.NeedPassphrase(afterWrongPins = false)
    }
    application {
        Window(::exitApplication, rememberWindowState(size = DpSize(1240.dp, 780.dp)), title = "Quietly demo", onPreviewKeyEvent = ui::onKey) {
            frame = window
            QuietlyApp(ui, Bars(), now = DEMO_NOW)
        }
    }
}
