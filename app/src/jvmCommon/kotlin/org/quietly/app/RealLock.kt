package org.quietly.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.quietly.app.core.Lock
import org.quietly.app.core.LockState
import org.quietly.app.core.PinAnswer
import org.quietly.app.core.PinKind
import org.quietly.app.core.SecurityState
import org.quietly.client.lock.AppLock

/** PIN, passphrase and auto-lock for the screens. Every call waits for the one before it. */
class RealLock internal constructor(private val core: RealCore) : Lock {
    private val app get() = core.appLock
    private val scope = CoroutineScope(core.lockThread)
    override val state = MutableStateFlow(LockState())
    private var afterThree = false

    override fun now() = core.device.clock.elapsed()

    /** On the thread of the lock. */
    internal fun publish() {
        state.value = LockState(app.wrongTries, app.waitUntil, app.fingerNow, afterThree)
        if (app.state == AppLock.State.LOCKED) core.security.value = core.security.value.copy(pinKind = kind(), wipeAfterTen = app.eraseAfterTen)
    }

    private fun kind() = if (app.textPin) PinKind.TEXT else PinKind.DIGITS

    internal fun security(s: Session) = SecurityState(
        pinKind = kind(), fingerprint = app.fingerOn, fingerprintPossible = app.fingerPossible, autoLock = autoLock(s), wipeAfterTen = app.eraseAfterTen,
        hideContents = s.store.setting(HIDE) != "0", duress = app.hasErasePin, countedInHardware = app.countedInHardware,
        codeSaved = s.engine.recoveryCode == null || s.engine.recoverySaved,
        codeSinceMs = s.engine.recoveryAt,
    )

    private fun autoLock(s: Session) = s.store.setting(AUTO)?.toIntOrNull()?.takeIf { it in MINUTES.indices } ?: DEFAULT

    /** How long the app stays open after nobody uses it any more. */
    val autoLockMs: Long get() = MINUTES[core.security.value.autoLock] * 60_000L

    private suspend fun ask(need: AppLock.State, f: () -> AppLock.Answer): PinAnswer = withContext(core.lockThread) {
        if (app.state != need) return@withContext PinAnswer.LOCKED
        val answer = try {
            when (f()) {
                AppLock.Answer.OK -> PinAnswer.OK
                AppLock.Answer.WRONG -> PinAnswer.WRONG
                AppLock.Answer.WAIT -> PinAnswer.WAIT
                AppLock.Answer.LOCKED -> PinAnswer.LOCKED
                AppLock.Answer.ERASED -> PinAnswer.ERASED
            }
        } catch (e: Exception) {
            System.err.println("the lock: ${e::class.simpleName}")
            PinAnswer.FAILED
        }
        afterThree = need == AppLock.State.OPEN && app.state == AppLock.State.LOCKED
        if (app.state == AppLock.State.OPEN) publish() else core.showLock()
        answer
    }

    /** Opens the account once the lock is open. If that fails, the lock closes again. */
    private suspend fun open(need: AppLock.State, f: () -> AppLock.Answer) = ask(need) {
        val answer = f()
        if (answer == AppLock.Answer.OK) {
            try {
                core.openSession()
            } catch (e: Exception) {
                app.lock()
                throw e
            }
        }
        answer
    }

    override suspend fun unlock(pin: String) = open(AppLock.State.LOCKED) { app.unlock(pin) }
    override suspend fun openWithPassphrase(phrase: String) = open(AppLock.State.NEEDS_PASSPHRASE) { app.openWithPassphrase(phrase) }

    override suspend fun unlockWithFingerprint(): PinAnswer {
        val cipher = withContext(core.lockThread) { app.fingerCipher() } ?: return PinAnswer.WRONG.also { withContext(core.lockThread) { publish() } }
        val used = core.device.askFinger(cipher)
        if (used == null) {
            withContext(core.lockThread) { publish() }
            return PinAnswer.WRONG
        }
        return open(AppLock.State.LOCKED) { app.unlockWithFinger(used) }
    }

    /** After three fingers that were not recognised, only the PIN counts. */
    fun dropFinger() {
        scope.launch {
            app.dropFinger()
            publish()
        }
    }

    override suspend fun confirmPin(pin: String) = ask(AppLock.State.OPEN) { app.confirm(pin) }
    override suspend fun confirmPassphrase(phrase: String) = ask(AppLock.State.OPEN) { app.confirmPassphrase(phrase) }
    override suspend fun isPassphrase(phrase: String) = withContext(core.lockThread) { app.isPassphrase(phrase) }

    private suspend fun <T> change(otherwise: T, f: () -> T): T = withContext(core.lockThread) {
        try {
            f().also { core.showSecurity() }
        } catch (e: Exception) {
            core.report(e)
            otherwise
        }
    }

    override suspend fun setPin(pin: String, kind: PinKind) = change(false) { app.setPin(pin, kind == PinKind.TEXT) }
    override suspend fun setPassphrase(phrase: String) = change(false) { app.setPassphrase(phrase) }
    override suspend fun setDuress(pin: String, phrase: String?) = change(Unit) { app.setErase(pin, phrase) }
    override suspend fun clearDuress() = change(Unit) { app.clearErase() }
    override suspend fun setFingerprint(on: Boolean) = change(false) { app.setFinger(on) }
    override suspend fun setWipeAfterTen(on: Boolean) = change(Unit) { app.setEraseAfterTen(on) }

    private fun set(key: String, value: String) {
        scope.launch { change(Unit) { core.session?.store?.setSetting(key, value) } }
    }

    override fun setAutoLock(index: Int) = set(AUTO, index.toString())
    override fun setHideContents(on: Boolean) = set(HIDE, if (on) "1" else "0")
    override fun suggestPassphrase(english: Boolean) = Words.passphrase(english, core.random)

    override fun lockNow() = close(now = true)

    /** After a time without use. Unlike "Lock now", a fingerprint may open the app again. */
    fun lockQuietly() = close(now = false)

    private fun close(now: Boolean) {
        scope.launch {
            if (app.state != AppLock.State.OPEN) return@launch
            afterThree = false
            app.lock(now)
            core.showLock()
        }
    }

    private companion object {
        const val AUTO = "auto_lock"
        const val HIDE = "hide"
        const val DEFAULT = 2
        val MINUTES = intArrayOf(0, 1, 5, 15, 60)
    }
}
