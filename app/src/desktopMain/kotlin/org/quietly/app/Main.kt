package org.quietly.app

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.quietly.app.ui.AppUi
import org.quietly.app.ui.Bars
import org.quietly.app.ui.DesktopHost
import org.quietly.app.ui.Look
import org.quietly.app.ui.QuietlyApp
import org.quietly.app.ui.onKey
import org.quietly.client.crypto.JnaLibrary
import java.awt.AWTEvent
import java.awt.Toolkit
import java.awt.event.WindowEvent
import java.awt.event.WindowFocusListener
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import javax.swing.JOptionPane
import kotlin.system.exitProcess

/** Two processes with one database would use the same keys twice. Held until the process ends. */
private fun onlyOne(folder: Path): FileChannel? {
    Files.createDirectories(folder.parent)
    val channel = FileChannel.open(folder.resolveSibling("${folder.fileName}.running"), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
    val lock = try {
        channel.tryLock()
    } catch (e: OverlappingFileLockException) {
        null
    }
    return if (lock == null) null.also { channel.close() } else channel
}

fun main(args: Array<String>) {
    // A packaged app ships libquietly_crypto in its resources directory.
    System.getProperty("compose.application.resources.dir")?.let {
        if (System.getProperty("jna.library.path") == null) System.setProperty("jna.library.path", it)
    }
    val folder = DesktopDevice.folderOf(System.getenv("QUIETLY_PROFILE") ?: "default")
    val running = onlyOne(folder)
    if (running == null) {
        JOptionPane.showMessageDialog(null, if (speaksUkrainian()) "Quietly вже запущено." else "Quietly is already running.", "Quietly", JOptionPane.INFORMATION_MESSAGE)
        exitProcess(1)
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, e -> System.err.println("the screens: ${e::class.simpleName}: ${e.stackTrace.firstOrNull()}") })
    val device = DesktopDevice(folder)
    val core = RealCore(device, JnaLibrary.load())
    core.start()
    val host = object : DesktopHost({ device.window }) {
        override fun saveLook(look: Look) = core.save(look)
        override suspend fun pick(source: org.quietly.app.ui.PickSource) = try {
            device.asking = true
            super.pick(source)
        } finally {
            device.asking = false
        }
    }
    val ui = AppUi(core, host, core.look(), scope, fresh = Look(english = !speaksUkrainian()))
    device.english = { ui.look.english }
    args.firstOrNull()?.let { ui.invite = Codes.invite(it) }
    ui.start()
    application {
        val state = rememberWindowState(size = DpSize(1240.dp, 780.dp))
        Window(::exitApplication, state, title = "Quietly", onPreviewKeyEvent = ui::onKey) {
            LaunchedEffect(Unit) {
                device.window = window
                window.minimumSize = java.awt.Dimension(420, 560)
                AutoLock(core, device, scope).watch(window)
            }
            QuietlyApp(ui, Bars())
        }
    }
    running.close()
}

/** Locks after a time without input (CLIENT_SECURITY.md §3.5). */
private class AutoLock(private val core: RealCore, private val device: DesktopDevice, private val scope: CoroutineScope) {
    @Volatile
    private var last = System.nanoTime()

    fun watch(window: java.awt.Window) {
        Toolkit.getDefaultToolkit().addAWTEventListener({ last = System.nanoTime() }, AWTEvent.KEY_EVENT_MASK or AWTEvent.MOUSE_EVENT_MASK or AWTEvent.MOUSE_MOTION_EVENT_MASK or AWTEvent.MOUSE_WHEEL_EVENT_MASK)
        window.addWindowFocusListener(object : WindowFocusListener {
            override fun windowGainedFocus(e: WindowEvent) {
                core.visible = true
            }

            override fun windowLostFocus(e: WindowEvent) {
                core.visible = false
                if (core.lock.autoLockMs > 0 || device.asking || e.oppositeWindow != null) return
                scope.launch {
                    delay(1_000) // the focus may only be on its way to another window of this app
                    if (!window.isFocused && !device.asking) core.lock.lockQuietly()
                }
            }
        })
        core.visible = window.isFocused
        scope.launch {
            var before = System.currentTimeMillis()
            while (true) {
                delay(5_000)
                val now = System.currentTimeMillis()
                // Much more than five seconds: the computer was asleep, and somebody else may have woken it.
                val slept = now - before > 60_000
                before = now
                val limit = core.lock.autoLockMs
                if (slept || limit > 0 && System.nanoTime() - last > limit * 1_000_000) core.lock.lockQuietly()
            }
        }
    }
}
