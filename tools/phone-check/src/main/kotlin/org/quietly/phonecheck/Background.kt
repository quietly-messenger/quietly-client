package org.quietly.phonecheck

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import kotlin.concurrent.thread

/** CLIENT_SECURITY.md §3.5: does a system alarm come on time while the phone is locked and the app is frozen? */
object LockTimer {
    val minutes = listOf(1, 5, 10)

    fun start(context: Context, out: Results) {
        val am = context.getSystemService(AlarmManager::class.java)
        val now = SystemClock.elapsedRealtime()
        out.setLong("alarm.start", now)
        for (m in minutes) {
            out.setLong("alarm.$m", 0)
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, now + m * 60_000L, intent(context, m))
        }
    }

    private fun intent(context: Context, m: Int) = PendingIntent.getBroadcast(
        context, m, Intent(context, AlarmReceiver::class.java).putExtra("m", m),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun finished(out: Results) = minutes.all { out.long("alarm.$it") > 0 } || SystemClock.elapsedRealtime() - out.long("alarm.start") > 25 * 60_000L

    fun report(out: Results) {
        val start = out.long("alarm.start")
        val late = minutes.map { m -> out.long("alarm.$m").let { if (it == 0L) null else (it - start) / 1000 - m * 60 } }
        val worst = late.maxOf { it ?: Long.MAX_VALUE }
        out.put(
            "40alarm",
            if (worst <= 120) Mark.OK else Mark.BAD,
            "Автоблокування: запізнення " + minutes.zip(late).joinToString { (m, l) -> "$m хв +${l?.toString() ?: "не спрацював"}${if (l != null) " с" else ""}" },
        )
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val out = Results(context)
        val m = intent.getIntExtra("m", 0)
        if (out.long("alarm.$m") == 0L) out.setLong("alarm.$m", SystemClock.elapsedRealtime())
    }
}

/** Notes how long a thread of this app stands still: that is what Android's freezer does to timers. */
class Ticker(private val out: Results, private val key: String) {
    @Volatile private var running = true

    init {
        out.setLong("$key.gap", 0)
        out.setLong("$key.ticks", 0)
        thread(isDaemon = true, name = key) {
            var last = SystemClock.elapsedRealtime()
            var gap = 0L
            var ticks = 0L
            while (running) {
                Thread.sleep(2_000)
                val now = SystemClock.elapsedRealtime()
                if (now - last > gap) {
                    gap = now - last
                    out.setLong("$key.gap", gap)
                }
                last = now
                if (++ticks % 5 == 0L) out.setLong("$key.ticks", ticks)
            }
        }
    }

    fun stop() {
        running = false
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val out = Results(context)
        if (out.stage != Results.Stage.RESTART_PHONE) return
        out.stage = Results.Stage.AFTER_RESTART
        out.setLong("boot.at", SystemClock.elapsedRealtime())
        try {
            context.startForegroundService(Intent(context, KeepAliveService::class.java))
        } catch (e: Exception) {
            out.put("41service", Mark.BAD, "Служба після перезапуску: ${KeystoreChecks.describe(e)}")
        }
    }
}

/** CLIENT_SECURITY.md §5: a foreground service of type specialUse, started at boot. */
class KeepAliveService : Service() {
    private var ticker: Ticker? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val out = Results(this)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("keep", "Перевірка", NotificationManager.IMPORTANCE_MIN))
        val n = Notification.Builder(this, "keep").setSmallIcon(android.R.drawable.stat_notify_sync_noanim).setContentTitle("Перевірка триває").build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(1, n)
            out.setLong("service.at", SystemClock.elapsedRealtime())
            if (ticker == null) ticker = Ticker(out, "service")
        } catch (e: Exception) {
            out.put("41service", Mark.BAD, "Служба після перезапуску: ${KeystoreChecks.describe(e)}")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        ticker?.stop()
        super.onDestroy()
    }

    companion object {
        fun report(context: Context, out: Results) {
            if (out.long("service.at") > 0) {
                val gap = out.long("service.gap") / 1000
                out.put("41service", if (gap <= 30) Mark.OK else Mark.BAD, "Служба після перезапуску: працює, найдовша пауза $gap с")
            } else if (out.lines().none { it.key == "41service" }) {
                out.put("41service", Mark.BAD, "Служба після перезапуску: не стартувала")
            }
            context.stopService(Intent(context, KeepAliveService::class.java))
        }
    }
}
