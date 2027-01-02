package org.quietly.app

import android.app.Activity
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.quietly.app.core.Stage
import org.quietly.app.ui.AppUi
import org.quietly.client.crypto.JnaLibrary

val Context.quietly get() = applicationContext as QuietlyApplication

/** What lives as long as the process: the account behind the lock, and the clock that closes it. */
class QuietlyApplication : Application() {
    lateinit var device: AndroidDevice
        private set
    lateinit var core: RealCore
        private set
    lateinit var autoLock: AutoLock
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        device = AndroidDevice(this)
        core = RealCore(device, JnaLibrary.load())
        device.fingerRefused = core.lock::dropFinger
        device.strings = { if (core.look().english) AppUi.english else AppUi.ukrainian }
        autoLock = AutoLock(this, core)
        scope.launch { core.stage.collect { if (it !is Stage.Open) autoLock.closing.value = false } }
        registerActivityLifecycleCallbacks(autoLock)
        core.start()
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                core.networkChanged()
                ConnectionService.reconnect()
            }
        })
    }
}

/**
 * Locks some time after the app has left the screen (CLIENT_SECURITY.md §3.5). Android freezes background apps, so a
 * system alarm does it, and the time is checked again whenever the app comes back.
 */
class AutoLock(private val app: QuietlyApplication, private val core: RealCore) : Application.ActivityLifecycleCallbacks {
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private var started = 0

    /** When the app left the screen, on the clock that no setting changes. 0 while it is there. */
    private var left = 0L

    /** Waiting for a picker, the camera or another app that the user has just opened from here. */
    private var away = false

    /** The user goes to another app that Quietly itself opens, and will be back soon. */
    fun expectReturn() {
        away = true
    }

    /** True from the moment in which the time has run out until the account is closed. The screens stay covered. */
    val closing = MutableStateFlow(false)

    private val limit: Long get() = core.lock.autoLockMs.let { if (it == 0L && away) PICKING else it }
    private val expired: Boolean get() = left > 0 && SystemClock.elapsedRealtime() - left >= limit

    private val alarm = PendingIntent.getBroadcast(app, 0, Intent(app, AlarmReceiver::class.java).setAction(AlarmReceiver.LOCK), PendingIntent.FLAG_IMMUTABLE)

    override fun onActivityStarted(activity: Activity) {
        if (started++ > 0) return
        check()
        left = 0
        away = false
        alarms.cancel(alarm)
        core.visible = true
    }

    override fun onActivityStopped(activity: Activity) {
        if (--started > 0 || activity.isChangingConfigurations) return
        core.visible = false
        left = SystemClock.elapsedRealtime()
        if (core.stage.value !is Stage.Open) return
        if (limit == 0L) check() else alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, left + limit, alarm)
    }

    fun check() {
        if (!expired || core.stage.value !is Stage.Open) return
        closing.value = true
        core.lock.lockQuietly()
    }

    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    private companion object {
        const val PICKING = 2 * 60_000L
    }
}
