package org.quietly.phonecheck

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.KeyProtection
import android.util.Base64
import androidx.annotation.RequiresApi
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.SecretKeySpec

/** CLIENT_SECURITY.md §3.2: ten imported HMAC keys, each usable once. */
class KeystoreChecks(private val context: Context, private val out: Results) {
    private val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val random = SecureRandom()
    private val message = "quietly phone check".toByteArray()

    fun run() {
        cleanUp()
        val pm = context.packageManager
        val single = pm.hasSystemFeature("android.hardware.keystore.single_use_key")
        val limited = pm.hasSystemFeature("android.hardware.keystore.limited_use_key")
        val strongBox = Build.VERSION.SDK_INT >= 28 && pm.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        out.put("20features", Mark.INFO, "Заявлено: одноразові ${yes(single)}, з лімітом ${yes(limited)}, StrongBox ${yes(strongBox)}")
        if (Build.VERSION.SDK_INT < 31) {
            out.put("21tee", Mark.BAD, "Android старіший за 12, апаратного ліку спроб немає")
            return
        }
        place("21tee", "TEE", strongBox = false)
        if (strongBox) place("22strongbox", "StrongBox", strongBox = true)
    }

    private fun yes(b: Boolean) = if (b) "так" else "ні"

    @RequiresApi(31)
    private fun place(key: String, name: String, strongBox: Boolean) {
        val who = try {
            enforcer(strongBox)
        } catch (e: Exception) {
            null.also { out.put("${key}1", Mark.BAD, "$name: атестація не вдалась, ${describe(e)}") }
        }
        if (who != null) {
            out.put(
                "${key}1",
                if (who == Attestation.Enforcer.HARDWARE) Mark.OK else Mark.BAD,
                "$name: ліміт рахує " + when (who) {
                    Attestation.Enforcer.HARDWARE -> "залізо"
                    Attestation.Enforcer.SOFTWARE -> "лише програма"
                    Attestation.Enforcer.NOBODY -> "ніхто"
                },
            )
        }
        try {
            ten("${key}2", name, strongBox)
        } catch (e: Exception) {
            out.put("${key}2", Mark.BAD, "$name: 10 ключів не вийшло, ${describe(e)}")
        }
        try {
            prepareRestart(strongBox)
        } catch (e: Exception) {
            out.put("${key}3", Mark.BAD, "$name: ключі для перезапуску не створились, ${describe(e)}")
        }
    }

    /** Only a generated key can be attested, so this asks about the same limit on a key made for the purpose. */
    @RequiresApi(31)
    private fun enforcer(strongBox: Boolean): Attestation.Enforcer? {
        val alias = "attest/$strongBox"
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setAttestationChallenge(ByteArray(16).also(random::nextBytes))
            .setMaxUsageCount(1)
            .setIsStrongBoxBacked(strongBox)
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply { initialize(spec) }.generateKeyPair()
        val cert = store.getCertificateChain(alias).first() as X509Certificate
        store.deleteEntry(alias)
        return Attestation.usageLimitEnforcer(cert)
    }

    @RequiresApi(31)
    private fun ten(key: String, name: String, strongBox: Boolean) {
        val raw = List(10) { ByteArray(32).also(random::nextBytes) }
        val aliases = List(10) { "attempt/$strongBox/$it" }
        val t0 = now()
        for (i in 0..9) importOnce(aliases[i], raw[i], strongBox)
        val imported = now() - t0

        val problems = mutableListOf<String>()
        var level = ""
        // Nine are used now and must work exactly once. The tenth stays, to see that its neighbours did not disturb it.
        val t1 = now()
        for (i in 0..8) {
            val k = store.getKey(aliases[i], null) as SecretKey
            if (i == 0) level = levelOf(k)
            if (!hmac(k).contentEquals(hmac(SecretKeySpec(raw[i], HMAC)))) problems += "ключ $i рахує не те"
            if (worksAgain(aliases[i])) problems += "ключ $i спрацював двічі"
        }
        val used = (now() - t1) / 9
        if (!hmac(store.getKey(aliases[9], null) as SecretKey).contentEquals(hmac(SecretKeySpec(raw[9], HMAC)))) problems += "останній ключ рахує не те"

        for (i in 0..9) importOnce(aliases[i], raw[i], strongBox)
        val t2 = now()
        for (a in aliases) store.deleteEntry(a)
        val deleted = now() - t2
        if (aliases.any { store.containsAlias(it) }) problems += "ключі не видалились"
        if (problems.isEmpty()) {
            out.put(key, Mark.OK, "$name: 10 ключів, кожен рівно раз ($level); створити $imported мс, спроба $used мс, стерти $deleted мс")
        } else {
            out.put(key, Mark.BAD, "$name: ${problems.take(3).joinToString()}")
        }
    }

    @RequiresApi(31)
    private fun importOnce(alias: String, raw: ByteArray, strongBox: Boolean) {
        store.setEntry(
            alias,
            KeyStore.SecretKeyEntry(SecretKeySpec(raw, HMAC)),
            KeyProtection.Builder(KeyProperties.PURPOSE_SIGN).setMaxUsageCount(1).setIsStrongBoxBacked(strongBox).build(),
        )
    }

    private fun hmac(k: SecretKey): ByteArray = Mac.getInstance(HMAC).run { init(k); doFinal(message) }

    private fun worksAgain(alias: String): Boolean = try {
        val k = store.getKey(alias, null) as SecretKey?
        k != null && hmac(k).isNotEmpty()
    } catch (e: Exception) {
        false
    }

    @RequiresApi(31)
    private fun levelOf(k: SecretKey): String {
        val info = SecretKeyFactory.getInstance(k.algorithm, "AndroidKeyStore").getKeySpec(k, KeyInfo::class.java) as KeyInfo
        return when (info.securityLevel) {
            KeyProperties.SECURITY_LEVEL_STRONGBOX -> "StrongBox"
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> "TEE"
            KeyProperties.SECURITY_LEVEL_SOFTWARE -> "програмний"
            KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE -> "захищений"
            else -> "невідомо"
        }
    }

    /** One key stays fresh, one is used up. After a restart the first must work and the second must not. */
    @RequiresApi(31)
    private fun prepareRestart(strongBox: Boolean) {
        val raw = ByteArray(32).also(random::nextBytes)
        importOnce("restart/$strongBox/fresh", raw, strongBox)
        importOnce("restart/$strongBox/used", raw, strongBox)
        hmac(store.getKey("restart/$strongBox/used", null) as SecretKey)
        out.prefs.edit().putString("expect.$strongBox", Base64.encodeToString(hmac(SecretKeySpec(raw, HMAC)), Base64.NO_WRAP)).commit()
    }

    fun afterRestart() {
        for (strongBox in listOf(false, true)) {
            val expected = out.prefs.getString("expect.$strongBox", null) ?: continue
            val name = if (strongBox) "StrongBox" else "TEE"
            val fresh = try {
                val k = store.getKey("restart/$strongBox/fresh", null) as SecretKey?
                k != null && Base64.encodeToString(hmac(k), Base64.NO_WRAP) == expected
            } catch (e: Exception) {
                false
            }
            val again = worksAgain("restart/$strongBox/used")
            out.put(
                if (strongBox) "22strongbox3" else "21tee3",
                if (fresh && !again) Mark.OK else Mark.BAD,
                "$name після перезапуску: новий ключ ${if (fresh) "працює" else "зник"}, використаний ${if (again) "ожив" else "мертвий"}",
            )
        }
        cleanUp()
    }

    private fun cleanUp() {
        for (a in store.aliases().toList()) store.deleteEntry(a)
    }

    private fun now() = android.os.SystemClock.elapsedRealtime()

    companion object {
        private const val HMAC = "HmacSHA256"

        fun describe(e: Throwable): String {
            val c = e.cause
            return e.javaClass.simpleName + (if (c != null) "/" + c.javaClass.simpleName + ": " + (c.message ?: "") else ": " + (e.message ?: "")).take(90)
        }
    }
}
