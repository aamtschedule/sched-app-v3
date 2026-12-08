package com.aamt.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle

class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.action) {
            ACTION_FIRE -> {
                startRing(ctx, intent)
                AlarmScheduler.reschedule(ctx, intent.getLongExtra("at", System.currentTimeMillis()) + 1000L)
            }
            ACTION_SNOOZE_FIRE, ACTION_TEST -> startRing(ctx, intent)
            ACTION_STOP -> {
                ctx.stopService(Intent(ctx, AlarmService::class.java))
                try { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancel(AlarmService.DONE_NOTIF_ID) } catch (_: Exception) { }
            }
            ACTION_SNOOZE -> {
                ctx.stopService(Intent(ctx, AlarmService::class.java))
                try { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancel(AlarmService.DONE_NOTIF_ID) } catch (_: Exception) { }
                val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                val pi = PendingIntent.getBroadcast(ctx, AlarmScheduler.REQ_SNOOZE,
                    Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_SNOOZE_FIRE)
                        .putExtras(intent.extras ?: Bundle()), flags)
                val show = PendingIntent.getActivity(ctx, 0, Intent(ctx, AlarmSettingsActivity::class.java), flags)
                (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).setAlarmClock(
                    AlarmManager.AlarmClockInfo(System.currentTimeMillis() + 5 * 60 * 1000L, show), pi)
            }
            ACTION_REFRESH_DATA -> {
                val pending = goAsync()
                Thread {
                    try { SyncWorker.runNow(ctx) }
                    catch (_: Exception) { }
                    finally {
                        // offline fetches fail, so also re-plan the alarm and widget timers from the saved schedule
                        try { AlarmScheduler.reschedule(ctx) } catch (_: Exception) { }
                        ScheduleWidget.scheduleBoundary(ctx)
                        AlarmScheduler.scheduleRefresh(ctx); LiveSyncService.start(ctx); pending.finish()
                    }
                }.start()
            }
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                AlarmScheduler.reschedule(ctx)
                AlarmScheduler.scheduleRefresh(ctx)
                ScheduleWidget.scheduleBoundary(ctx)
                ScheduleWidget.requestRender(ctx)
                LiveSyncService.start(ctx)
            }
        }
    }

    private fun startRing(ctx: Context, intent: Intent) {
        try {
            val i = Intent(ctx, AlarmService::class.java).putExtras(intent.extras ?: Bundle())
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        } catch (e: Exception) {
            AlarmService.postFallback(ctx, intent.extras ?: Bundle())
        }
    }

    companion object {
        const val ACTION_FIRE = "com.aamt.schedule.ALARM_FIRE"
        const val ACTION_SNOOZE_FIRE = "com.aamt.schedule.ALARM_SNOOZE_FIRE"
        const val ACTION_TEST = "com.aamt.schedule.ALARM_TEST"
        const val ACTION_STOP = "com.aamt.schedule.ALARM_STOP"
        const val ACTION_SNOOZE = "com.aamt.schedule.ALARM_SNOOZE"
        const val ACTION_REFRESH_DATA = "com.aamt.schedule.ALARM_REFRESH_DATA"
    }
}
