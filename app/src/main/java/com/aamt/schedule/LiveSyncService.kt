package com.aamt.schedule

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import java.util.Calendar
import androidx.core.app.ServiceCompat

/**
 * Keeps the widget live: while the screen is on it pulls fresh data every FETCH_MS and
 * redraws the widget the moment anything changes (and at every minute change so the
 * "in 5m" countdowns stay exact). Pauses while the screen is off to save battery.
 */
class LiveSyncService : Service() {
    @Volatile private var alive = false
    private var worker: Thread? = null
    private var screenReceiver: android.content.BroadcastReceiver? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("live", false).apply()
            stopSelf()
            return START_NOT_STICKY
        }
        startInForeground()
        if (screenReceiver == null) {
            screenReceiver = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: Context, i: Intent) {
                    // the moment the screen turns on, redraw the widgets so no countdown is stale or negative
                    ScheduleWidget.requestRender(applicationContext)
                }
            }
            try {
                registerReceiver(screenReceiver, android.content.IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT)
                })
            } catch (_: Exception) { screenReceiver = null }
        }
        if (!alive) {
            alive = true
            running = true
            worker = Thread { loop() }.also { it.isDaemon = true; it.start() }
        }
        return START_STICKY
    }

    private fun statusText(): String = try {
        val sem = getSharedPreferences("prefs", MODE_PRIVATE).getInt("sem", 2)
        val now = Calendar.getInstance()
        val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val t = ScheduleRepo.today(this, sem, now)
        val cur = t.classes.firstOrNull { nowMin >= it.start && nowMin < it.end }
        val nxt = t.classes.firstOrNull { it.start > nowMin }
        when {
            t.closure != null -> "No classes · " + t.closure
            cur != null -> "${cur.id} ends at ${TimeFmt.clock(cur.end)}" +
                (if (nxt != null) " · next ${nxt.id}" else "")
            nxt != null -> "Next ${nxt.id} at ${TimeFmt.clock(nxt.start)}" +
                (if (nxt.room.isNotEmpty()) " · ${nxt.room}" else "")
            t.classes.isEmpty() -> "No classes today"
            else -> "All classes done for today"
        }
    } catch (e: Exception) { "Widget updates automatically" }

    /** Moment the live countdown counts down to: end of the current class, or start of the next one. */
    private fun targetMillis(): Long? = try {
        val sem = getSharedPreferences("prefs", MODE_PRIVATE).getInt("sem", 2)
        val now = Calendar.getInstance()
        val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        val t = ScheduleRepo.today(this, sem, now)
        val cur = t.classes.firstOrNull { nowMin >= it.start && nowMin < it.end }
        val nxt = t.classes.firstOrNull { it.start > nowMin }
        val min = if (t.closure != null) null else if (cur != null) cur.end else nxt?.start
        if (min == null) null else (now.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, min / 60); set(Calendar.MINUTE, min % 60)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    } catch (e: Exception) { null }

    private fun buildNotif(text: String): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, LiveSyncService::class.java).setAction(ACTION_STOP), flags)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
        return b.setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("AAMT Schedule · live")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_STATUS)
            .apply {
                val target = targetMillis()
                if (target != null && target > System.currentTimeMillis()) {
                    setWhen(target)
                    setShowWhen(true)
                    setUsesChronometer(true)
                    if (Build.VERSION.SDK_INT >= 24) setChronometerCountDown(true)
                }
            }
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
    }

    private fun startInForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            try { nm.deleteNotificationChannel(OLD_CHANNEL) } catch (_: Exception) { }
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Live schedule (lock screen)",
                NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setSound(null, null)
                enableVibration(false)
            })
        }
        val n = buildNotif(statusText())
        if (Build.VERSION.SDK_INT >= 34)
            ServiceCompat.startForeground(this, NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIF_ID, n)
    }

    private fun loop() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        var lastMinute = -1L
        var fails = 0
        while (alive) {
            val began = System.currentTimeMillis()
            try {
                if (pm.isInteractive) {
                    // no internet: back off (3s, 6s ... 30s) instead of hammering a dead connection every 1.5s
                    if (SyncWorker.runNow(applicationContext, true, true)) fails = 0 else fails++   // redraws widgets only if data changed
                    val minute = System.currentTimeMillis() / 60000L
                    if (minute != lastMinute) {
                        lastMinute = minute
                        ScheduleWidget.requestRender(applicationContext)  // keeps countdowns exact
                        try { nm.notify(NOTIF_ID, buildNotif(statusText())) } catch (_: Exception) { }
                    }
                } else lastMinute = -1L   // refresh everything the moment the screen turns on
                val period = if (fails > 0) (3000L * fails).coerceAtMost(30_000L) else FETCH_MS
                val wait = if (pm.isInteractive) period - (System.currentTimeMillis() - began) else 1500L
                Thread.sleep(wait.coerceAtLeast(100L))
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                try { Thread.sleep(1000L) } catch (_: InterruptedException) { break }
            }
        }
    }

    override fun onDestroy() {
        try { screenReceiver?.let { unregisterReceiver(it) } } catch (_: Exception) { }
        screenReceiver = null
        alive = false
        running = false
        worker?.interrupt()
        super.onDestroy()
    }

    companion object {
        /** How often fresh data is pulled while the screen is on. Lower = faster, but more Firestore reads. */
        const val FETCH_MS = 1500L
        const val ACTION_STOP = "com.aamt.schedule.LIVE_STOP"
        private const val CHANNEL = "aamt_live_v2"
        private const val OLD_CHANNEL = "aamt_live"
        private const val NOTIF_ID = 4242
        @Volatile var running = false

        fun start(ctx: Context) {
            try {
                if (!ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getBoolean("live", true)) return
                val i = Intent(ctx, LiveSyncService::class.java)
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            } catch (e: Exception) { }
        }
    }
}
