package org.quietly.app

import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.quietly.client.lock.DurableFiles
import java.nio.file.Path

/**
 * The little that is needed while the app is locked (CLIENT_SECURITY.md §1): how it looks and how it is woken.
 * No username, no key of the account. It lies in the same folder as everything else and is erased with it.
 */
class SmallFile(folder: Path, private val device: Device) {
    @Serializable
    data class Content(
        val english: Boolean? = null,
        val theme: Int = 0,
        val scale: Int = 0,
        val server: String? = null,
        /** 32 random bytes that only allow waiting for "something has arrived". */
        val wakeToken: ByteArray? = null,
        val push: Boolean = false,
        val pushEndpoint: String? = null,
        val pushKey: String? = null,
        val pushAuth: String? = null,
        val pushActivation: String? = null,
        val pushActive: Boolean = false,
        /** Whether the user was asked for the permission to notify. */
        val askedToNotify: Boolean = false,
    )

    private val path = folder.resolve("small")

    @Volatile
    var content = Content()
        private set

    /** [keep] is false as long as there is no account: an empty folder means a fresh installation. */
    @Synchronized
    fun load() {
        content = DurableFiles.read(path)?.let(device::unseal)?.let {
            try {
                JSON.decodeFromString(Content.serializer(), it.decodeToString())
            } catch (e: SerializationException) {
                null
            }
        } ?: Content()
    }

    @Synchronized
    fun change(write: Boolean, f: Content.() -> Content) {
        content = content.f()
        if (write) save()
    }

    @Synchronized
    fun save() = DurableFiles.write(path, device.seal(JSON.encodeToString(Content.serializer(), content).encodeToByteArray()))

    @Synchronized
    fun forget() {
        content = Content()
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
