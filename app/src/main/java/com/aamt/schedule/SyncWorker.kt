package com.aamt.schedule

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Background refresh: pulls the live schedule, alerts about new items, redraws the widget. */
class SyncWorker(ctx: Context, params: WorkerParameters) : Worker(ctx, params) {

    override fun doWork(): Result {
        runNow(applicationContext)
        return Result.success()
    }

    companion object {
        /** Fetch + notify + re-plan alarms + redraw widget. Safe to call from any background thread. */
        fun runNow(ctx: Context): Boolean {
            val p = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
            p.edit().putBoolean("syncing", true).apply()
            ScheduleWidget.requestRender(ctx)
            var ok = false
            try {
                ok = ScheduleRepo.fetchAll(ctx)
                if (ok) {
                    try { Notifier.check(ctx) } catch (e: Exception) { }
                    try { AlarmScheduler.reschedule(ctx) } catch (e: Exception) { }
                }
            } catch (e: Exception) {
            } finally {
                p.edit().putBoolean("syncing", false).apply()
                ScheduleWidget.requestRender(ctx)
            }
            return ok
        }

        /** Keeps the app and widget fresh even when the app is closed (Android's minimum is 15 min). */
        fun enqueue(ctx: Context) {
            try {
                val req = PeriodicWorkRequest.Builder(SyncWorker::class.java, 15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
                WorkManager.getInstance(ctx).enqueueUniquePeriodicWork("aamt-sync", ExistingPeriodicWorkPolicy.UPDATE, req)
            } catch (e: Exception) { }
        }
    }
}
