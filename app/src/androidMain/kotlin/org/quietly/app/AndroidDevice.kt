package org.quietly.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.Environment
import android.provider.MediaStore
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.quietly.app.ui.AppUi
import org.quietly.app.ui.Strings
import org.quietly.client.api.HttpEngines
import org.quietly.client.api.ServerUrl
import org.quietly.client.db.AndroidDatabase
import org.quietly.client.lock.AndroidBiometricKeys
import org.quietly.client.lock.AndroidLockClock
import org.quietly.client.lock.AndroidPhoneKeys
import org.unifiedpush.android.connector.UnifiedPush
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.coroutines.resume

class AndroidDevice(private val app: Context) : Device {
    /** The screen that is there now. Questions to the user belong to it. */
    @Volatile
    var activity: MainActivity? = null

    /** Set by the lock: three fingers were not recognised. */
    var fingerRefused: () -> Unit = {}
    var strings: () -> Strings = { if (speaksUkrainian()) AppUi.ukrainian else AppUi.english }

    // Out of every backup, whatever the manifest says.
    override val folder = app.noBackupFilesDir.toPath().resolve("quietly")
    override val databases = AndroidDatabase
    override val phone = true
    override val name: String get() = Build.MODEL.orEmpty()
    override val phoneKeys = AndroidPhoneKeys(app)
    override val biometricKeys = AndroidBiometricKeys(app)
    override val clock = AndroidLockClock(app)
    override val pictures = AndroidPictures
    override val addressRule = BuildVariant.addressRule
    override val defaultServer = BuildVariant.defaultServer
    override fun httpEngine(server: ServerUrl) = HttpEngines.create(server)

    // ---- the small file ----

    private fun key(make: Boolean): SecretKey? {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(SMALL, null) as? SecretKey)?.let { return it }
        if (!make) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(
                KeyGenParameterSpec.Builder(SMALL, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
            )
            generateKey()
        }
    }

    override fun seal(data: ByteArray): ByteArray = Cipher.getInstance(AES).run {
        init(Cipher.ENCRYPT_MODE, key(make = true))
        iv + doFinal(data)
    }

    override fun unseal(data: ByteArray): ByteArray? = try {
        if (data.size < IV) null else Cipher.getInstance(AES).run {
            init(Cipher.DECRYPT_MODE, key(make = false), GCMParameterSpec(128, data, 0, IV))
            doFinal(data, IV, data.size - IV)
        }
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: ProviderException) {
        null
    }

    // ---- questions to the user ----

    override suspend fun askFinger(cipher: Cipher): Cipher? = withContext(Dispatchers.Main) {
        val a = activity
        if (Build.VERSION.SDK_INT < 30 || a == null) return@withContext null
        suspendCancellableCoroutine { c ->
            val stop = CancellationSignal()
            var wrong = 0
            fun answer(used: Cipher?) {
                if (c.isActive) c.resume(used)
            }
            BiometricPrompt.Builder(a)
                .setTitle(strings().fingerTitle)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setConfirmationRequired(false)
                .setNegativeButton("PIN", a.mainExecutor) { _, _ -> answer(null) }
                .build()
                .authenticate(
                    BiometricPrompt.CryptoObject(cipher), stop, a.mainExecutor,
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = answer(result.cryptoObject?.cipher)
                        override fun onAuthenticationError(code: Int, text: CharSequence) {
                            if (code == BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT || code == BiometricPrompt.BIOMETRIC_ERROR_LOCKOUT_PERMANENT) fingerRefused()
                            answer(null)
                        }

                        override fun onAuthenticationFailed() {
                            if (++wrong < 3) return
                            fingerRefused()
                            answer(null)
                            stop.cancel()
                        }
                    },
                )
            c.invokeOnCancellation { stop.cancel() }
        }
    }

    // ---- files ----

    private val opened = File(app.cacheDir, "opened")
    val camera = File(app.cacheDir, "camera")

    fun share(file: File): Uri = FileProvider.getUriForFile(app, "${app.packageName}.files", file)

    override suspend fun savePhoto(name: String, mime: String, write: (OutputStream) -> Unit): Boolean {
        // Before Android 10 this needs a permission for all files, so the user chooses the place instead.
        if (Build.VERSION.SDK_INT < 29) return saveFile(name, mime, write) ?: false
        val resolver = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Quietly")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return false
        return try {
            (resolver.openOutputStream(uri) ?: throw IOException("no stream")).use(write)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            true
        } catch (e: IOException) {
            resolver.delete(uri, null, null)
            false
        }
    }

    override suspend fun saveFile(name: String, mime: String, write: (OutputStream) -> Unit): Boolean? {
        val uri = withContext(Dispatchers.Main) { activity?.askWhereTo(name, mime) } ?: return null
        return try {
            (app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("no stream")).use(write)
            true
        } catch (e: IOException) {
            try {
                android.provider.DocumentsContract.deleteDocument(app.contentResolver, uri)
            } catch (e: Exception) {
                // Half a file remains, and the user hears that saving failed.
            }
            false
        }
    }

    override suspend fun openFile(name: String, mime: String, write: (OutputStream) -> Unit): Boolean {
        // A folder of its own, so that the name stays as it is.
        val folder = File(opened, System.nanoTime().toString(36)).apply { mkdirs() }
        val file = File(folder, name)
        try {
            file.outputStream().use(write)
        } catch (e: IOException) {
            file.delete()
            return false
        }
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase()) ?: mime
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(share(file), type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return withContext(Dispatchers.Main) {
            val a = activity ?: return@withContext false
            try {
                a.leaveFor { a.startActivity(intent) }
                true
            } catch (e: ActivityNotFoundException) {
                false
            }
        }
    }

    override fun deleteOpenedFiles() {
        opened.deleteRecursively()
        camera.deleteRecursively()
    }

    // ---- notifications ----

    private val notifications = app.getSystemService(NotificationManager::class.java)

    /** Also after a change of the language. */
    private fun channels() {
        val s = strings()
        notifications.createNotificationChannel(
            NotificationChannel(MESSAGES, s.messagesChannel, NotificationManager.IMPORTANCE_HIGH).apply { setShowBadge(true) },
        )
        notifications.createNotificationChannel(
            NotificationChannel(CONNECTION, s.connectionChannel, NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
        )
    }

    private fun opening() = PendingIntent.getActivity(
        app, 0, Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** One notification that is replaced, without a name, a text or a number. Only the first of several makes a sound. */
    override fun notifyNewMessage() {
        channels()
        notifications.notify(
            NEW_MESSAGE,
            Notification.Builder(app, MESSAGES).setSmallIcon(R.drawable.ic_notification).setColor(app.getColor(R.color.tile))
                .setContentTitle(strings().newMessage).setContentIntent(opening()).setAutoCancel(true).setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_MESSAGE).build(),
        )
    }

    override fun clearNotifications() = notifications.cancel(NEW_MESSAGE)

    /** Android shows it as long as the connection is kept. */
    fun connectionNotification(open: Boolean): Notification {
        channels()
        val s = strings()
        return Notification.Builder(app, CONNECTION).setSmallIcon(R.drawable.ic_notification).setColor(app.getColor(R.color.tile))
            .setContentTitle(s.waiting).setContentIntent(opening()).setOngoing(true).setShowWhen(false)
            .apply {
                if (open) {
                    val lock = PendingIntent.getBroadcast(app, 1, Intent(app, AlarmReceiver::class.java).setAction(AlarmReceiver.LOCK_NOW), PendingIntent.FLAG_IMMUTABLE)
                    addAction(Notification.Action.Builder(null, s.lockNow, lock).build())
                }
            }.build()
    }

    override fun connectionChanged() = ConnectionService.update(app)

    // ---- UnifiedPush ----

    override fun hasPush() = UnifiedPush.getDistributors(app).isNotEmpty()

    /** With several such apps the first is used, unless the user has set a default one. */
    override fun startPush(key: String?) {
        val distributor = UnifiedPush.getSavedDistributor(app) ?: UnifiedPush.getDistributors(app).firstOrNull() ?: return
        UnifiedPush.saveDistributor(app, distributor)
        try {
            UnifiedPush.register(app, PushReceiver.INSTANCE, null, key)
        } catch (e: UnifiedPush.VapidNotValidException) {
            // The own connection goes on.
        }
    }

    override fun stopPush() {
        if (UnifiedPush.getSavedDistributor(app) != null) UnifiedPush.unregister(app, PushReceiver.INSTANCE)
    }

    override fun erased() {
        stopPush()
        notifications.cancelAll()
        try {
            KeyStore.getInstance(PROVIDER).apply { load(null) }.deleteEntry(SMALL)
        } catch (e: GeneralSecurityException) {
            // It protects a file that is gone.
        }
        deleteOpenedFiles()
    }

    companion object {
        private const val PROVIDER = "AndroidKeyStore"
        private const val AES = "AES/GCM/NoPadding"
        private const val SMALL = "small"
        private const val IV = 12
        private const val MESSAGES = "messages"
        private const val CONNECTION = "connection"
        private const val NEW_MESSAGE = 1
        const val WAITING = 2
    }
}
