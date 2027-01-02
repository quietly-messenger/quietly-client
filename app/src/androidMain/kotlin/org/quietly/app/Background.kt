package org.quietly.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.TrafficStats
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.quietly.app.core.Stage
import org.quietly.client.engine.WakeSocket
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/** Alarms of this app itself, and "Lock now" in the notification. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.quietly
        when (intent.action) {
            LOCK -> app.autoLock.check()
            LOCK_NOW -> app.core.lock.lockNow()
            CHECK -> ConnectionService.check()
        }
    }

    companion object {
        const val LOCK = "lock"
        const val LOCK_NOW = "lock-now"
        const val CHECK = "check"
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) ConnectionService.update(context)
    }
}

/**
 * Keeps this process running, so that it hears of new messages: over the connection of the open account, and while that
 * is locked, over the wake socket, which can do nothing but wake (CLIENT_SECURITY.md §5).
 */
class ConnectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var socket: WakeSocket? = null
    private var received = -1L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = this
        val open = quietly.core.stage.value is Stage.Open
        val n = quietly.device.connectionNotification(open)
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(AndroidDevice.WAITING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(AndroidDevice.WAITING, n)
        } catch (e: IllegalStateException) {
            return stopSelf() // not allowed right now. It starts when the app is opened the next time.
        }
        scope.launch {
            quietly.core.stage.map { if (it == Stage.Starting) null else it is Stage.Open }.distinctUntilChanged().collectLatest { isOpen ->
                if (isOpen == null) return@collectLatest
                getSystemService(android.app.NotificationManager::class.java).notify(AndroidDevice.WAITING, quietly.device.connectionNotification(isOpen))
                if (isOpen) return@collectLatest
                val s = quietly.core.waking.socket() ?: return@collectLatest
                socket = s
                try {
                    s.run()
                } finally {
                    socket = null
                }
            }
        }
        plan()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!quietly.core.waking.ownConnection) stopSelf()
        return START_STICKY
    }

    private val checks by lazy { PendingIntent.getBroadcast(this, 0, Intent(this, AlarmReceiver::class.java).setAction(AlarmReceiver.CHECK), PendingIntent.FLAG_IMMUTABLE) }

    private fun plan() = getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + CHECK_MS, checks)

    /** The server pings every four minutes. If nothing at all has come in a quarter of an hour, the connection is dead. */
    private fun checkConnection() {
        plan()
        val bytes = TrafficStats.getUidRxBytes(Process.myUid())
        if (bytes == received || bytes < 0) {
            socket?.reconnect()
            quietly.core.networkChanged()
        }
        received = bytes
    }

    override fun onDestroy() {
        running = null
        scope.cancel()
        getSystemService(AlarmManager::class.java).cancel(checks)
        super.onDestroy()
    }

    companion object {
        private const val CHECK_MS = 15 * 60_000L

        @Volatile
        private var running: ConnectionService? = null

        /** Starts or stops the service as the account and the settings want it. */
        fun update(context: Context) {
            val app = context.quietly
            val intent = Intent(app, ConnectionService::class.java)
            if (!app.core.waking.ownConnection) {
                app.stopService(intent)
                return
            }
            if (running != null) return
            try {
                app.startForegroundService(intent)
            } catch (e: IllegalStateException) {
                // Android does not allow it from the background. The next time the app is opened, it does.
            }
        }

        fun reconnect() {
            running?.socket?.reconnect()
        }

        fun check() {
            running?.checkConnection()
        }
    }
}

/** What the app that receives push messages tells this one. Messages arrive here decrypted. */
class PushReceiver : PushService() {
    private val waking get() = quietly.core.waking

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        val keys = endpoint.pubKeySet ?: return
        waking.endpoint(endpoint.url, keys.pubKey, keys.auth)
    }

    override fun onMessage(message: PushMessage, instance: String) {
        if (message.decrypted) waking.message(message.content)
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) = waking.endpointLost(retry = false)
    override fun onUnregistered(instance: String) = waking.endpointLost(retry = true)

    companion object {
        const val INSTANCE = "quietly"
    }
}
