package com.aamt.schedule

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Vibrator
import androidx.core.app.NotificationCompat

/** Plays the chosen alarm sound (system tone or the user's own music) until dismissed. */
class AlarmService : Service() {
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var extras = Bundle()
    private val handler = Handler(Looper.getMainLooper())
    private val autoStop = Runnable { endAlarm() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        extras = intent?.extras ?: Bundle()
        ensureChannel()
        val n = build(extras, true)
        try {
            if (Build.VERSION.SDK_INT >= 29)
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(NOTIF_ID, n)
        } catch (e: Exception) {
            // Android refused to make this a foreground service: still show the alarm, sound and vibrate below.
            try { (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, n) } catch (_: Exception) { }
        }
        stopSound()
        startSound()
        startVibration()
        handler.removeCallbacks(autoStop)
        handler.postDelayed(autoStop, 60_000L)
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val ch = NotificationChannel(CHANNEL_ID, "Class alarms", NotificationManager.IMPORTANCE_HIGH)
                ch.setSound(null, null)          // the service plays the sound itself
                ch.enableVibration(false)
                ch.description = "Reminders before your classes"
                nm.createNotificationChannel(ch)
            }
        }
    }

    private fun build(ex: Bundle, ongoing: Boolean): Notification {
        val code = ex.getString("code") ?: "Class"
        val desc = ex.getString("desc") ?: ""
        val room = ex.getString("room") ?: ""
        val startText = ex.getString("startText") ?: ""
        val lead = ex.getInt("lead", 0)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), flags)
        val title = when {
            code == "TEST" -> "Test alarm"
            lead == 0 -> "$code starts now"
            else -> "$code starts in $lead min"
        }
        val text = listOf(desc, room, startText).filter { it.isNotEmpty() }.joinToString(" · ")
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setContentIntent(open)
        if (ongoing) {
            val stop = PendingIntent.getBroadcast(this, 20,
                Intent(this, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_STOP), flags)
            val snooze = PendingIntent.getBroadcast(this, 21,
                Intent(this, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_SNOOZE).putExtras(ex), flags)
            b.addAction(0, "Dismiss", stop)
            b.addAction(0, "Snooze 5 min", snooze)
            // on a locked / sleeping phone this opens the ring screen instead of only a quiet notification
            val ring = PendingIntent.getActivity(this, 22,
                Intent(this, AlarmRingActivity::class.java).putExtras(ex).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags)
            b.setFullScreenIntent(ring, true)
        }
        return b.build()
    }

    private fun defaultUri(): Uri =
        RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)

    private fun startSound() {
        val p = getSharedPreferences("prefs", Context.MODE_PRIVATE)
        val mode = p.getString("alarm_sound_mode", "vibration") ?: "vibration"
        if (mode == "vibration") return
        val s = p.getString("alarm_sound_uri", "") ?: ""
        val uri = if ((mode == "ringtone" || mode == "custom") && s.isNotEmpty()) Uri.parse(s) else defaultUri()
        try { play(uri) } catch (e: Exception) {
            try { play(defaultUri()) } catch (e2: Exception) { }
        }
    }

    private fun play(uri: Uri) {
        val mp = MediaPlayer()
        try {
            mp.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
            mp.setDataSource(this, uri)
            mp.isLooping = true
            mp.prepare()
            mp.start()
            player = mp
        } catch (e: Exception) {
            mp.release()
            throw e
        }
    }

    private fun startVibration() {
        if (!getSharedPreferences("prefs", Context.MODE_PRIVATE).getBoolean("alarm_vibrate", true)) return
        try {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            vib.vibrate(longArrayOf(0, 700, 600), 0)
            vibrator = vib
        } catch (e: Exception) { }
    }

    private fun stopSound() {
        try { player?.stop() } catch (e: Exception) { }
        try { player?.release() } catch (e: Exception) { }
        player = null
        try { vibrator?.cancel() } catch (e: Exception) { }
        vibrator = null
    }

    /** Rang for a minute without being dismissed: leave a normal notification behind. */
    private fun endAlarm() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(DONE_NOTIF_ID, build(extras, false))
        } catch (e: Exception) { }
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(autoStop)
        stopSound()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "class_alarm"
        // must differ from the live-schedule notification (4242), which used to overwrite the ringing alarm
        const val NOTIF_ID = 4243
        const val DONE_NOTIF_ID = 4244

        /** Last-resort alarm when a foreground service cannot be started: a loud, vibrating high-priority notification. */
        fun postFallback(ctx: Context, ex: Bundle) {
            try {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel("class_alarm_fallback") == null) {
                    val ch = NotificationChannel("class_alarm_fallback", "Class alarms (backup)", NotificationManager.IMPORTANCE_HIGH)
                    ch.enableVibration(true)
                    ch.vibrationPattern = longArrayOf(0, 700, 600, 700, 600, 700)
                    ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
                    nm.createNotificationChannel(ch)
                }
                val code = ex.getString("code") ?: "Class"
                val lead = ex.getInt("lead", 0)
                val text = listOf(ex.getString("desc") ?: "", ex.getString("room") ?: "", ex.getString("startText") ?: "")
                    .filter { it.isNotEmpty() }.joinToString(" · ")
                val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val n = NotificationCompat.Builder(ctx, "class_alarm_fallback")
                    .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                    .setContentTitle(if (lead == 0) "$code starts now" else "$code starts in $lead min")
                    .setContentText(text)
                    .setCategory(NotificationCompat.CATEGORY_ALARM)
                    .setPriority(NotificationCompat.PRIORITY_MAX)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setDefaults(NotificationCompat.DEFAULT_ALL)
                    .setAutoCancel(true)
                    .setContentIntent(open)
                    .build()
                nm.notify(DONE_NOTIF_ID, n)
            } catch (_: Exception) { }
        }
    }
}
