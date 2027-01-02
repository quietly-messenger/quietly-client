package org.quietly.app

import androidx.compose.ui.graphics.ImageBitmap
import io.ktor.client.engine.HttpClientEngine
import org.quietly.client.api.AddressRule
import org.quietly.client.api.ServerUrl
import org.quietly.client.db.SqlDatabases
import org.quietly.client.lock.BiometricKeys
import org.quietly.client.lock.LockClock
import org.quietly.client.lock.PhoneKeys
import java.io.OutputStream
import java.nio.file.Path
import javax.crypto.Cipher

/** What the app needs from the phone or computer it runs on. */
interface Device {
    /** Everything of this app that is kept, in one folder. */
    val folder: Path
    val databases: SqlDatabases
    val phone: Boolean

    /** What this device is called when it joins an account. Only the user's own main device gets to see it. */
    val name: String
    val phoneKeys: PhoneKeys? get() = null
    val biometricKeys: BiometricKeys? get() = null
    val clock: LockClock
    val pictures: Pictures

    /** `HttpsOnly` in every release build. */
    val addressRule: AddressRule
    val defaultServer: String
    fun httpEngine(server: ServerUrl): HttpClientEngine

    /** Encrypts the small file that is needed while the app is locked, if this device can. */
    fun seal(data: ByteArray): ByteArray = data
    fun unseal(data: ByteArray): ByteArray? = data

    /** Shows the system's question for a finger. Null if the user prefers the PIN or was not recognised. */
    suspend fun askFinger(cipher: Cipher): Cipher? = null

    /** Puts a photo into the gallery or the folder for pictures. */
    suspend fun savePhoto(name: String, mime: String, write: (OutputStream) -> Unit): Boolean

    /** Asks where to, or uses the folder for downloads. Null if the user changed their mind. */
    suspend fun saveFile(name: String, mime: String, write: (OutputStream) -> Unit): Boolean?

    /** Hands a readable copy to another app. It is deleted when Quietly locks or starts again. */
    suspend fun openFile(name: String, mime: String, write: (OutputStream) -> Unit): Boolean
    fun deleteOpenedFiles()

    /** A message came while nobody was looking at it. */
    fun notifyNewMessage()
    fun clearNotifications()

    /** The app was opened, locked or erased, or its connection settings changed. */
    fun connectionChanged() {}

    /** Whether there is an app that receives push messages for others (UnifiedPush). */
    fun hasPush(): Boolean = false

    /** Asks that app for an endpoint. [key] is the key of the server, which the endpoint is for. */
    fun startPush(key: String?) {}
    /** What stood behind an answer that the user sees in one short sentence. Only tests listen. */
    fun failed(e: Exception) = Unit

    fun stopPush() {}

    /** Everything was erased: notifications, services and keys outside [folder] go as well. */
    fun erased()
}

/** A photo that is ready to be sent: new pixels in a new file, with nothing of the old one. */
class NewPhoto(val jpeg: ByteArray, val width: Int, val height: Int, val thumb: ByteArray, val preview: ImageBitmap)

/** The decoders of the platform. Nothing here trusts a declared type (PROTOCOL.md §10.5). */
interface Pictures {
    /** Turned upright, at most 2048 pixels, JPEG. Null if this is no picture that can be read here. */
    fun prepare(original: ByteArray): NewPhoto?

    /** The shorter side has at least [minSide] pixels if the picture has that many. Null for anything but a JPEG, PNG or WebP of a sane size. */
    fun decode(bytes: ByteArray, minSide: Int): ImageBitmap?

    /** Row by row, `0xAARRGGBB`. */
    fun bitmap(width: Int, height: Int, argb: IntArray): ImageBitmap

    companion object {
        const val SEND_SIDE = 2048
        const val SHOW_SIDE = 4096
        const val MAX_PIXELS = 50_000_000L
        const val QUALITY = 84

        /** The type by the first bytes, and null for everything that is not decoded. */
        fun typeOf(b: ByteArray): String? {
            fun at(i: Int, text: String) = b.size >= i + text.length && text.indices.all { b[i + it].toInt() and 255 == text[it].code }
            return when {
                at(0, "\u00ff\u00d8\u00ff") -> "image/jpeg"
                at(0, "\u0089PNG\r\n\u001a\n") -> "image/png"
                at(0, "RIFF") && at(8, "WEBP") -> "image/webp"
                else -> null
            }
        }
    }
}
