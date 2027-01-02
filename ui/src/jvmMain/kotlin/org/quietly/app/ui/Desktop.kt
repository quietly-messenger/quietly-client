package org.quietly.app.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.platform.SystemFont
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.quietly.app.core.Pick
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Image
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import javax.imageio.ImageIO

private val IMAGES = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")

/** Files over this size are not read. The protocol allows no larger ones. */
private const val MAX_FILE = 100L * 1024 * 1024

fun pickOf(file: File) = Pick(file.name, file.extension.lowercase() in IMAGES) { if (file.length() <= MAX_FILE) runCatching { file.readBytes() }.getOrNull() else null }

/** Windows, clipboard and file dialogs of a computer. */
open class DesktopHost(private val window: () -> Frame?) : Host {
    override val phone = false
    override val keyName = if (System.getProperty("os.name").startsWith("Mac")) "⌘" else "Ctrl"
    override val canScan = false

    override fun copy(text: String, secret: Boolean) {
        runCatching { Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null) }
    }

    override fun openLink(url: String) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return
        runCatching { Desktop.getDesktop().browse(URI(url)) }
    }

    override suspend fun scanQr(title: String): String? = null

    override suspend fun pick(source: PickSource): List<Pick> = withContext(Dispatchers.Main) {
        val dialog = FileDialog(window(), "Quietly", FileDialog.LOAD)
        dialog.isMultipleMode = true
        if (source == PickSource.PHOTOS) dialog.setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in IMAGES }
        dialog.isVisible = true // returns when the dialog is closed
        dialog.files.map(::pickOf)
    }

    override fun pictureFromClipboard(): Pick? = runCatching {
        val clipboard = Toolkit.getDefaultToolkit().systemClipboard
        if (!clipboard.isDataFlavorAvailable(DataFlavor.imageFlavor)) return null
        val image = clipboard.getData(DataFlavor.imageFlavor) as Image
        Pick("photo.png", true) { png(image) }
    }.getOrNull()

    private fun png(image: Image): ByteArray? {
        val buffered = image as? BufferedImage ?: BufferedImage(image.getWidth(null), image.getHeight(null), BufferedImage.TYPE_INT_ARGB).also {
            val g = it.createGraphics()
            g.drawImage(image, 0, 0, null)
            g.dispose()
        }
        return ByteArrayOutputStream().also { ImageIO.write(buffered, "png", it) }.toByteArray()
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
@Composable
actual fun Modifier.fileDrop(onHover: (Boolean) -> Unit, onDrop: (List<Pick>) -> Unit): Modifier {
    val hover by rememberUpdatedState(onHover)
    val drop by rememberUpdatedState(onDrop)
    val target = remember {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) = hover(true)
            override fun onExited(event: DragAndDropEvent) = hover(false)
            override fun onEnded(event: DragAndDropEvent) = hover(false)
            override fun onDrop(event: DragAndDropEvent): Boolean {
                hover(false)
                val files = runCatching { event.awtTransferable.getTransferData(DataFlavor.javaFileListFlavor) as List<*> }.getOrNull().orEmpty()
                val picks = files.filterIsInstance<File>().filter { it.isFile }.map(::pickOf)
                if (picks.isNotEmpty()) drop(picks)
                return picks.isNotEmpty()
            }
        }
    }
    return dragAndDropTarget({ e -> runCatching { e.awtTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor) }.getOrDefault(false) }, target)
}

@Composable
actual fun PrivateKeyboard(content: @Composable () -> Unit) = content()

@OptIn(ExperimentalTextApi::class)
internal actual val emojiFont: FontFamily? = System.getProperty("os.name").lowercase().let { os ->
    val name = if (os.startsWith("mac")) "Apple Color Emoji" else if (os.startsWith("win")) "Segoe UI Emoji" else "Noto Color Emoji"
    // Without that font Compose would fail; then the system decides as for every other letter.
    if (FontMgr.default.matchFamilyStyle(name, FontStyle.NORMAL) == null) null else FontFamily(SystemFont(name))
}
