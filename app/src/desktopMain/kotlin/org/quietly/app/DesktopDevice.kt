package org.quietly.app

import io.ktor.client.engine.HttpClientEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.quietly.client.api.AddressRule
import org.quietly.client.api.HttpEngines
import org.quietly.client.api.HttpsOnly
import org.quietly.client.api.ServerUrl
import org.quietly.client.db.JdbcDatabase
import org.quietly.client.lock.DurableFiles
import org.quietly.client.lock.LockClock
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.ServiceLoader
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.name

/** The `dev-http` module provides a rule for plain HTTP. Only development builds have it on the class path. */
internal fun desktopAddressRule(): AddressRule = ServiceLoader.load(AddressRule::class.java).firstOrNull() ?: HttpsOnly

open class DesktopDevice(final override val folder: Path) : Device {
    /** Set once there is one. Dialogs belong to it. */
    var window: Frame? = null

    /** While a dialog is open, the window has lost the focus without the user having left. */
    @Volatile
    var asking = false

    /** For the text of a notification. */
    var english = { false }

    override val databases = JdbcDatabase
    override val name: String by lazy {
        System.getenv("COMPUTERNAME") ?: System.getenv("HOSTNAME") ?: try {
            java.net.InetAddress.getLocalHost().hostName
        } catch (e: java.io.IOException) {
            ""
        }
    }
    override val phone = false
    override val pictures = DesktopPictures
    override val addressRule = desktopAddressRule()
    override val defaultServer: String = System.getenv("QUIETLY_SERVER") ?: if (addressRule == HttpsOnly) "" else "http://localhost:8080"
    override fun httpEngine(server: ServerUrl): HttpClientEngine = HttpEngines.create()
    override val clock = object : LockClock {
        override fun boot() = 0
        override fun elapsed() = System.nanoTime() / 1_000_000
    }

    private val opened = folder.resolveSibling("${folder.name}.opened")

    override suspend fun savePhoto(name: String, mime: String, write: (OutputStream) -> Unit): Boolean {
        val target = downloads()
        return save(free(target, name), write)
    }

    override suspend fun saveFile(name: String, mime: String, write: (OutputStream) -> Unit): Boolean? {
        val target = withContext(Dispatchers.Main) {
            asking = true
            try {
                val dialog = FileDialog(window, "Quietly", FileDialog.SAVE)
                dialog.directory = downloads().toString()
                dialog.file = name
                dialog.isVisible = true // returns when the dialog is closed
                dialog.files.firstOrNull()?.toPath()
            } finally {
                asking = false
            }
        } ?: return null
        return save(target, write)
    }

    private fun save(target: Path, write: (OutputStream) -> Unit): Boolean = try {
        Files.newOutputStream(target).use(write)
        true
    } catch (e: IOException) {
        Files.deleteIfExists(target) // half a file looks like a whole one
        false
    }

    private fun free(folder: Path, name: String): Path {
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        return generateSequence(0) { it + 1 }.map { folder.resolve(if (it == 0) name else name.take(dot) + " ($it)" + name.drop(dot)) }.first { !it.exists() }
    }

    private fun downloads(): Path {
        val home = Path.of(System.getProperty("user.home"))
        return (output("xdg-user-dir", "DOWNLOAD")?.takeIf { it.isNotEmpty() }?.let(Path::of) ?: home.resolve("Downloads")).takeIf { it.isDirectory() } ?: home
    }

    private fun output(vararg command: String): String? = try {
        val p = ProcessBuilder(*command).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        if (p.waitFor(2, TimeUnit.SECONDS) && p.exitValue() == 0) p.inputStream.bufferedReader().readText().trim() else null
    } catch (e: IOException) {
        null
    }

    override suspend fun openFile(name: String, mime: String, write: (OutputStream) -> Unit): Boolean {
        if (!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) return saveFile(name, mime, write) ?: true
        DurableFiles.createFolder(opened)
        val file = free(opened, name)
        if (!save(file, write)) return false
        return try {
            Desktop.getDesktop().open(file.toFile())
            true
        } catch (e: IOException) {
            false // no app for it
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    override fun deleteOpenedFiles() {
        DurableFiles.deleteTree(opened)
    }

    private val linux = System.getProperty("os.name").startsWith("Linux")
    private val tray: TrayIcon? by lazy {
        if (linux || !SystemTray.isSupported()) null else TrayIcon(BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), "Quietly").also { SystemTray.getSystemTray().add(it) }
    }

    /** Without a name or a word of the message, as everywhere. */
    override fun notifyNewMessage() {
        val text = if (english()) "New message" else "Нове повідомлення"
        if (linux) output("notify-send", "--app-name=Quietly", "--hint=string:x-canonical-private-synchronous:quietly", "Quietly", text) else tray?.displayMessage("Quietly", text, TrayIcon.MessageType.NONE)
    }

    override fun clearNotifications() = Unit
    override fun erased() = Unit

    companion object {
        /** Where the system keeps the data of apps. [profile] is for trying out two users on one computer. */
        fun folderOf(profile: String): Path {
            require(Regex("^[A-Za-z0-9._-]{1,40}$").matches(profile) && !profile.startsWith(".")) { "QUIETLY_PROFILE is a short name" }
            val home = Path.of(System.getProperty("user.home"))
            val os = System.getProperty("os.name")
            val base = when {
                os.startsWith("Mac") -> home.resolve("Library/Application Support/Quietly")
                os.startsWith("Windows") -> (System.getenv("APPDATA")?.let(Path::of) ?: home).resolve("Quietly")
                else -> (System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotEmpty() }?.let(Path::of) ?: home.resolve(".local/share")).resolve("quietly")
            }
            return base.resolve("$profile.v2")
        }
    }
}
