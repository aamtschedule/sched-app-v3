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
        fun runNow(ctx: Context, checkNotifications: Boolean = true, silent: Boolean = false, forceNetwork: Boolean = false): Boolean {
            val p = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
            if (!silent) {
                p.edit().putBoolean("syncing", true).apply()
                ScheduleWidget.requestRender(ctx)
            }
            var ok = false
            var changed = false
            val oldAssignmentIds = assignmentIds(ctx)
            try {
                ok = ScheduleRepo.fetchAll(ctx, forceNetwork)
                changed = ok && ScheduleRepo.lastChanged
                if (ok && (changed || !silent)) {
                    if (checkNotifications) try { Notifier.check(ctx) } catch (_: Exception) { }
                    try { AlarmScheduler.reschedule(ctx) } catch (_: Exception) { }
                    val newAssignmentIds = assignmentIds(ctx)
                    if (oldAssignmentIds.isNotEmpty() && newAssignmentIds.any { it !in oldAssignmentIds }) {
                        ctx.sendBroadcast(android.content.Intent(MainActivity.ACTION_ASSIGNMENTS_UPDATED).setPackage(ctx.packageName))
                    }
                }
            } catch (e: Exception) {
            } finally {
                if (!silent) p.edit().putBoolean("syncing", false).apply()
                if (!silent || changed || !ok) ScheduleWidget.requestRender(ctx)
            }
            return ok
        }

        private fun assignmentIds(ctx: Context): Set<String> {
            val rows = ScheduleRepo.rows(ctx, "events")
            val ids = HashSet<String>()
            for (i in 0 until rows.length()) {
                val item = rows.optJSONObject(i) ?: continue
                if (item.optString("type") == "assignment") {
                    val id = item.optString("id")
                    if (id.isNotBlank()) ids.add(id)
                }
            }
            return ids
        }

        /** Background fallback. Android WorkManager periodic work cannot be scheduled below 15 minutes. */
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
