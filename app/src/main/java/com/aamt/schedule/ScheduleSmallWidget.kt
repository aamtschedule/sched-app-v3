package com.aamt.schedule

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import java.util.Calendar
import java.util.Locale

/** Compact 2x2 widget: what is on right now / what is next, with a live countdown. */
class ScheduleSmallWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context)
        LiveSyncService.start(context)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        SyncWorker.enqueue(context)
        LiveSyncService.start(context)
    }

    companion object {
        private fun fmt12(m: Int): String {
            val h = m / 60
            val h12 = if (h % 12 == 0) 12 else h % 12
            return String.format(Locale.US, "%d:%02d:00 %s", h12, m % 60, if (h >= 12) "PM" else "AM")
        }

        fun words(t: Int): String {
            val h = t / 60
            val m = t % 60
            return when {
                h > 0 && m > 0 -> "${h}h ${m}m 00s"
                h > 0 -> "${h}h 00m 00s"
                m > 0 -> "${m}m 00s"
                else -> "00m 00s"
            }
        }

        fun render(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, ScheduleSmallWidget::class.java))
            if (ids.isEmpty()) return
            val sem = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getInt("sem", 2)
            val now = Calendar.getInstance()
            val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
            val t = try { ScheduleRepo.today(ctx, sem, now) } catch (e: Exception) { Today(emptyList(), null) }
            val current = t.classes.firstOrNull { nowMin >= it.start && nowMin < it.end }
            val next = t.classes.firstOrNull { it.start > nowMin }
            val grey = Color.parseColor("#9FB0CF")

            val v = RemoteViews(ctx.packageName, R.layout.widget_small)
            v.setViewVisibility(R.id.sProgress, View.GONE)
            v.setViewVisibility(R.id.sNext, View.GONE)
            v.setViewVisibility(R.id.sCountdown, View.GONE)
            fun show(label: String, code: String, desc: String, meta: String, color: Int) {
                v.setTextViewText(R.id.sLabel, label); v.setTextColor(R.id.sLabel, color)
                v.setTextViewText(R.id.sCode, code); v.setTextColor(R.id.sCode, color)
                v.setTextViewText(R.id.sDesc, desc)
                v.setTextViewText(R.id.sMeta, meta)
            }
            when {
                t.closure != null -> show("NO CLASSES", "Suspended", t.closure, "", grey)
                current != null -> {
                    show("CURRENT CLASS · TIME LEFT", current.id, current.desc,
                        listOf(current.room, fmt12(current.start) + " – " + fmt12(current.end)).filter { it.isNotEmpty() }.joinToString(" · "),
                        current.color)
                    val endAt = (now.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, current.end / 60); set(Calendar.MINUTE, current.end % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                    v.setChronometer(R.id.sCountdown, SystemClock.elapsedRealtime() + (endAt - System.currentTimeMillis()).coerceAtLeast(0), "%s remaining", true)
                    if (Build.VERSION.SDK_INT >= 24) v.setChronometerCountDown(R.id.sCountdown, true)
                    v.setViewVisibility(R.id.sCountdown, View.VISIBLE)
                    val pct = ((nowMin - current.start) * 100 / (current.end - current.start).coerceAtLeast(1)).coerceIn(0, 100)
                    v.setViewVisibility(R.id.sProgress, View.VISIBLE)
                    v.setProgressBar(R.id.sProgress, 100, pct, false)
                    if (Build.VERSION.SDK_INT >= 31)
                        v.setColorStateList(R.id.sProgress, "setProgressTintList", ColorStateList.valueOf(current.color))
                    if (next != null) {
                        v.setViewVisibility(R.id.sNext, View.VISIBLE)
                        v.setTextViewText(R.id.sNext, "THEN  ${next.id} · ${fmt12(next.start)}")
                    }
                }
                next != null -> {
                    show("UPCOMING CLASS", next.id, next.desc,
                        listOf(next.room, fmt12(next.start) + " – " + fmt12(next.end)).filter { it.isNotEmpty() }.joinToString(" · "), next.color)
                    val startAt = (now.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, next.start / 60); set(Calendar.MINUTE, next.start % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                    v.setChronometer(R.id.sCountdown, SystemClock.elapsedRealtime() + (startAt - System.currentTimeMillis()).coerceAtLeast(0), "Starts in %s", true)
                    if (Build.VERSION.SDK_INT >= 24) v.setChronometerCountDown(R.id.sCountdown, true)
                    v.setViewVisibility(R.id.sCountdown, View.VISIBLE)
                }
                else -> show("TODAY", if (t.classes.isEmpty()) "No classes" else "All done", "", "", grey)
            }
            v.setOnClickPendingIntent(R.id.sRoot, PendingIntent.getActivity(ctx, 70,
                Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            mgr.updateAppWidget(ids, v)
        }
    }
}
