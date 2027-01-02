package org.quietly.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.quietly.app.core.Pick
import org.quietly.app.core.Stage
import org.quietly.app.ui.AndroidHost
import org.quietly.app.ui.AppUi
import org.quietly.app.ui.Look
import org.quietly.app.ui.Overlay
import org.quietly.app.ui.PhoneApp
import org.quietly.app.ui.PickSource
import org.quietly.app.ui.Route
import org.quietly.app.ui.ThemeChoice
import org.quietly.app.ui.askUnrestricted
import java.io.File

class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + CoroutineExceptionHandler { _, e -> android.util.Log.e("Quietly", "the screens: ${e::class.simpleName}: ${e.stackTrace.firstOrNull()}") })
    private lateinit var ui: AppUi
    private val device get() = quietly.device

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        secure(true)
        val core = quietly.core
        device.activity = this
        ui = AppUi(core, PhoneHost(), core.look(), scope, fresh = Look(english = !speaksUkrainian()))
        invited(intent)
        ui.start()
        scope.launch {
            val secret = snapshotFlow { ui.stack.any { it.route is Route.Pin || it.route is Route.Phrase || it.route is Route.Code || it.route is Route.Recovery } }
            combine(core.stage, core.security, secret) { stage, security, s -> stage !is Stage.Open || security.hideContents || s }.collect(::secure)
        }
        scope.launch { askToNotify() }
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
            val closing by quietly.autoLock.closing.collectAsState()
            if (closing) Box(Modifier.fillMaxSize().background(Color(0xFF0B0B0A))) else PhoneApp(ui)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        invited(intent)
    }

    /** An invite means something only on a phone without an account. */
    private fun invited(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) intent.dataString?.let(Codes::invite)?.let(ui::openInvite)
    }

    override fun onDestroy() {
        if (device.activity === this) device.activity = null
        scope.cancel()
        super.onDestroy()
    }

    /** Keeps what is on the screen out of screenshots and out of the list of recent apps. */
    private fun secure(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    // ---- other apps ----

    /** Starts something that the user comes back from, so that "lock at once" waits for a moment. */
    fun leaveFor(start: () -> Unit) {
        quietly.autoLock.expectReturn()
        start()
    }

    private var waiting: CompletableDeferred<Intent?>? = null
    private val results = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        waiting?.complete(r.data.takeIf { r.resultCode == Activity.RESULT_OK })
        waiting = null
    }

    private suspend fun ask(intent: Intent): Intent? {
        waiting?.complete(null)
        val answer = CompletableDeferred<Intent?>().also { waiting = it }
        try {
            leaveFor { results.launch(intent) }
        } catch (e: ActivityNotFoundException) {
            return null
        }
        return answer.await()
    }

    suspend fun askWhereTo(name: String, mime: String): Uri? =
        ask(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name))?.data

    private var permission: CompletableDeferred<Boolean>? = null
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        permission?.complete(it)
        permission = null
    }

    private suspend fun allowed(name: String): Boolean {
        if (checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED) return true
        permission?.complete(false)
        val answer = CompletableDeferred<Boolean>().also { permission = it }
        leaveFor { permissions.launch(name) }
        return answer.await()
    }

    /** Asks when there is something to be notified of: after the first chat (CLIENT_SECURITY.md §5). */
    private suspend fun askToNotify() {
        val core = quietly.core
        core.chats.first { all -> all.orEmpty().any { !it.request } }
        if (core.small.content.askedToNotify) return
        core.small.change(write = true) { copy(askedToNotify = true) }
        if (Build.VERSION.SDK_INT >= 33 && !allowed(Manifest.permission.POST_NOTIFICATIONS)) return
        if (ui.host.restricted && core.waking.ownConnection) ui.askUnrestricted()
    }

    private inner class PhoneHost : AndroidHost(this) {
        override fun saveLook(look: Look) = quietly.core.save(look)

        override val canScan = packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

        override suspend fun scanQr(title: String): String? {
            if (!camera()) return null
            return ask(Intent(this@MainActivity, ScanActivity::class.java).putExtra(ScanActivity.TITLE, title))?.getStringExtra(ScanActivity.TEXT)
        }

        private suspend fun camera(): Boolean = allowed(Manifest.permission.CAMERA).also { if (!it) ui.say(ui.strings.cameraRefused) }

        private val photo = File(device.camera, "photo.jpg")
        override val cameraFile: Uri get() = device.share(photo)

        override suspend fun pick(source: PickSource): List<Pick> {
            if (source == PickSource.CAMERA) {
                // Apps that may use the camera need this permission even to open the camera app.
                if (!camera()) return emptyList()
                device.camera.mkdirs()
                photo.delete()
            }
            quietly.autoLock.expectReturn()
            return super.pick(source)
        }

        override val restricted get() = !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)

        @SuppressLint("BatteryLife") // A messenger without Google services is what this is for.
        override fun askUnrestricted() = try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: ActivityNotFoundException) {
            // This phone has no such question.
        }
    }
}
