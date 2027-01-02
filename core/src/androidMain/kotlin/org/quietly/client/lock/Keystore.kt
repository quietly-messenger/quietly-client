package org.quietly.client.lock

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import androidx.annotation.RequiresApi
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.ProviderException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec

private const val PROVIDER = "AndroidKeyStore"

/** Loaded anew each time, because the list of aliases is not kept up to date otherwise on every phone. */
private fun keystore() = KeyStore.getInstance(PROVIDER).apply { load(null) }

private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
private fun aliases(prefix: String) = keystore().aliases().toList().filter { it.startsWith(prefix) }
    .mapNotNull { a -> a.removePrefix(prefix).takeIf { it.matches(Regex("[0-9a-f]{32}")) } }
    .distinct().map { h -> h.chunked(2).map { it.toInt(16).toByte() }.toByteArray() }

/** First in the separate security chip, if there is one, otherwise in the processor's secure area. */
private inline fun strongest(strongBox: Boolean, make: (strongBox: Boolean) -> Unit) {
    if (strongBox) {
        try {
            return make(true)
        } catch (e: GeneralSecurityException) {
            // Full, or it does not know this kind of key.
        } catch (e: ProviderException) {
            // The same, from other phones.
        }
    }
    make(false)
}

/** CLIENT_SECURITY.md §3.2: HMAC keys that the phone itself stops after one use, where it can. */
class AndroidPhoneKeys(context: Context) : PhoneKeys {
    private val packages = context.applicationContext.packageManager
    private val strongBox = Build.VERSION.SDK_INT >= 28 && packages.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

    override fun create(alias: ByteArray, key: ByteArray, once: Boolean) = strongest(strongBox) { strong ->
        val spec = KeyProtection.Builder(KeyProperties.PURPOSE_SIGN).apply {
            if (once && Build.VERSION.SDK_INT >= 31) setMaxUsageCount(1)
            if (strong && Build.VERSION.SDK_INT >= 28) setIsStrongBoxBacked(true)
        }.build()
        keystore().setEntry(name(alias, once), KeyStore.SecretKeyEntry(SecretKeySpec(key, HMAC)), spec)
    }

    override fun hmac(alias: ByteArray, data: ByteArray): ByteArray? {
        val store = keystore()
        val once = store.containsAlias(name(alias, true))
        val key = try {
            store.getKey(name(alias, once), null) as? SecretKey ?: return null
        } catch (e: GeneralSecurityException) {
            return null
        }
        return try {
            Mac.getInstance(HMAC).run {
                init(key)
                doFinal(data)
            }
        } catch (e: GeneralSecurityException) {
            null
        } catch (e: ProviderException) {
            null
        } finally {
            // Where the phone does not count, the app does.
            if (once) store.deleteEntry(name(alias, true))
        }
    }

    override fun delete(alias: ByteArray) {
        val store = keystore()
        for (once in listOf(true, false)) if (store.containsAlias(name(alias, once))) store.deleteEntry(name(alias, once))
    }

    override fun aliases() = aliases(ONCE) + aliases(ALWAYS)

    override val countedInHardware: Boolean by lazy {
        Build.VERSION.SDK_INT >= 31 && (packages.hasSystemFeature(SINGLE_USE) || packages.hasSystemFeature(LIMITED_USE)) && try {
            // The keys may be in the one or the other, so both have to count.
            listOfNotNull(false, true.takeIf { strongBox }).all(::limitInHardware)
        } catch (e: GeneralSecurityException) {
            false
        } catch (e: ProviderException) {
            false
        }
    }

    /** Only a generated key can be attested, so this asks about the same limit on a key made for the purpose. */
    @RequiresApi(31)
    private fun limitInHardware(strong: Boolean): Boolean {
        val name = "probe/$strong"
        val spec = KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(Sealing.bytes(16))
            .setMaxUsageCount(1)
            .setIsStrongBoxBacked(strong)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER).apply { initialize(spec) }.generateKeyPair()
        val store = keystore()
        val cert = store.getCertificateChain(name).first() as X509Certificate
        store.deleteEntry(name)
        return try {
            Attestation.usageLimitEnforcer(cert) == Attestation.Enforcer.HARDWARE
        } catch (e: RuntimeException) {
            false
        }
    }

    private fun name(alias: ByteArray, once: Boolean) = (if (once) ONCE else ALWAYS) + hex(alias)

    private companion object {
        const val HMAC = "HmacSHA256"
        const val ONCE = "attempt/"
        const val ALWAYS = "attempt-unlimited/"
        const val SINGLE_USE = "android.hardware.keystore.single_use_key"
        const val LIMITED_USE = "android.hardware.keystore.limited_use_key"
    }
}

/**
 * CLIENT_SECURITY.md §3.3. Two keys: the database key goes under an RSA key that needs a finger for every use, so that
 * it can be wrapped again after a PIN without asking for the finger, and the result under an AES key that stays in the
 * phone too. So a copy of the storage is worth nothing to somebody who can break RSA one day.
 */
class AndroidBiometricKeys(context: Context) : BiometricKeys {
    private val app = context.applicationContext

    override val possible: Boolean
        get() = Build.VERSION.SDK_INT >= 30 &&
            app.getSystemService(BiometricManager::class.java)?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

    override fun wrap(alias: ByteArray, dek: ByteArray): ByteArray {
        if (Build.VERSION.SDK_INT < 30) throw GeneralSecurityException("not on this version of Android")
        try {
            val spec = KeyGenParameterSpec.Builder(FINGER + hex(alias), KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(2048)
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                .setUserAuthenticationRequired(true)
                .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
                .setInvalidatedByBiometricEnrollment(true)
                .build()
            val pair = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, PROVIDER).apply { initialize(spec) }.generateKeyPair()
            // A copy of the public key outside the Keystore, which would ask for a finger even to encrypt.
            val public = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(pair.public.encoded))
            val inner = Cipher.getInstance(RSA).run {
                init(Cipher.ENCRYPT_MODE, public, OAEP)
                doFinal(dek)
            }
            val outer = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
                init(
                    KeyGenParameterSpec.Builder(STORE + hex(alias), KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build(),
                )
                generateKey()
            }
            return Cipher.getInstance(AES).run {
                init(Cipher.ENCRYPT_MODE, outer)
                iv + doFinal(inner)
            }
        } catch (e: ProviderException) {
            throw GeneralSecurityException(e)
        }
    }

    override fun cipher(alias: ByteArray): Cipher? = try {
        val key = keystore().getKey(FINGER + hex(alias), null) as? PrivateKey
        key?.let { Cipher.getInstance(RSA).apply { init(Cipher.DECRYPT_MODE, it, OAEP) } }
    } catch (e: KeyPermanentlyInvalidatedException) {
        null
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: ProviderException) {
        null
    }

    override fun unwrap(alias: ByteArray, cipher: Cipher, wrapped: ByteArray): ByteArray? = try {
        val inner = Cipher.getInstance(AES).run {
            init(Cipher.DECRYPT_MODE, keystore().getKey(STORE + hex(alias), null), GCMParameterSpec(128, wrapped, 0, IV))
            doFinal(wrapped, IV, wrapped.size - IV)
        }
        cipher.doFinal(inner)
    } catch (e: GeneralSecurityException) {
        null
    } catch (e: ProviderException) {
        null
    }

    override fun delete(alias: ByteArray) {
        val store = keystore()
        for (n in listOf(FINGER + hex(alias), STORE + hex(alias))) if (store.containsAlias(n)) store.deleteEntry(n)
    }

    override fun aliases() = (aliases(FINGER) + aliases(STORE)).distinctBy(::hex)

    private companion object {
        const val FINGER = "bio/"
        const val STORE = "bio-store/"
        const val RSA = "RSA/ECB/OAEPPadding"
        const val AES = "AES/GCM/NoPadding"
        const val IV = 12
        val OAEP = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    }
}

class AndroidLockClock(context: Context) : LockClock {
    private val resolver = context.applicationContext.contentResolver
    override fun boot() = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, 0)
    override fun elapsed() = SystemClock.elapsedRealtime()
}
