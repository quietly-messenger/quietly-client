package org.quietly.app.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.inputmethod.EditorInfo
import androidx.activity.BackEventCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import org.quietly.app.core.Pick

private const val MAX_FILE = 100L * 1024 * 1024

/** Pickers, clipboard and vibration of a phone. Create it in `onCreate`, before the activity starts. */
abstract class AndroidHost(private val activity: ComponentActivity) : Host {
    override val phone = true

    private var waiting: CompletableDeferred<List<Uri>>? = null
    private fun answer(uris: List<Uri>) {
        waiting?.complete(uris)
        waiting = null
    }

    private val photos = activity.registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_PHOTOS), ::answer)
    private val files = activity.registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), ::answer)
    private val camera = activity.registerForActivityResult(ActivityResultContracts.TakePicture()) { ok -> answer(listOfNotNull(cameraFile.takeIf { ok })) }

    /** Where the camera app puts a new photo. Null turns the camera off. */
    protected open val cameraFile: Uri? = null

    override suspend fun pick(source: PickSource): List<Pick> {
        answer(emptyList())
        val result = CompletableDeferred<List<Uri>>().also { waiting = it }
        try {
            when (source) {
                PickSource.PHOTOS -> photos.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                PickSource.FILE -> files.launch(arrayOf("*/*"))
                PickSource.CAMERA -> cameraFile?.let(camera::launch) ?: answer(emptyList())
            }
        } catch (_: ActivityNotFoundException) {
            answer(emptyList())
        }
        return result.await().map(::pickOf)
    }

    private fun pickOf(uri: Uri): Pick {
        val resolver = activity.applicationContext.contentResolver
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment ?: "file"
        val image = resolver.getType(uri)?.startsWith("image/") ?: false
        return Pick(name, image) {
            runCatching {
                resolver.openInputStream(uri)?.use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val part = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(part)
                        if (n < 0) break
                        out.write(part, 0, n)
                        if (out.size() > MAX_FILE) return@use null
                    }
                    out.toByteArray()
                }
            }.getOrNull()
        }
    }

    override fun copy(text: String, secret: Boolean) {
        val clip = ClipData.newPlainText("Quietly", text)
        // Messages stay out of the preview that Android shows after copying.
        if (Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }

    override fun openLink(url: String) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return
        open(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
    }

    override fun openNotificationSettings() = open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))

    private fun open(intent: Intent) {
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // Nothing on this phone can show it.
        }
    }

    override fun buzz() {
        activity.window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }
}

@Composable
actual fun Modifier.fileDrop(onHover: (Boolean) -> Unit, onDrop: (List<Pick>) -> Unit): Modifier = this

@OptIn(ExperimentalComposeUiApi::class)
@Composable
actual fun PrivateKeyboard(content: @Composable () -> Unit) = InterceptPlatformTextInput(
    interceptor = { request, next ->
        next.startInputMethod(
            PlatformTextInputMethodRequest { info ->
                request.createInputConnection(info).also { info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
            },
        )
    },
    content = content,
)

/** The app on a phone: system bars, keyboard and the back gesture that shows where it leads. */
@Composable
fun PhoneApp(ui: AppUi, now: Long? = null) {
    val gesture = remember { BackGesture() }
    PredictiveBackHandler(ui.canGoBack) { events ->
        val page = ui.top
        val moves = ui.overlay == null
        try {
            events.collect { e ->
                gesture.fromLeft = e.swipeEdge == BackEventCompat.EDGE_LEFT
                gesture.progress = e.progress
                if (moves) gesture.active = true
            }
            if (moves) {
                page.pulledFromLeft = gesture.fromLeft
                page.pulled = gesture.progress
            }
            ui.back()
        } catch (e: CancellationException) {
            throw e
        } finally {
            gesture.active = false
            gesture.progress = 0f
        }
    }
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.union(WindowInsets.ime).asPaddingValues().calculateBottomPadding()
    QuietlyApp(ui, Bars(top, bottom), gesture, now)
}

internal actual val emojiFont: androidx.compose.ui.text.font.FontFamily? = null
