package com.aamt.schedule

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.SystemClock
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** Wide 2-column widget: month calendar on the left, live class countdown on the right. */
class ScheduleHorizontalWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = render(context)
    override fun onEnabled(context: Context) { SyncWorker.enqueue(context); LiveSyncService.start(context) }

    companion object {
        fun render(ctx: Context) {
            val manager = AppWidgetManager.getInstance(ctx)
            val ids = manager.getAppWidgetIds(ComponentName(ctx, ScheduleHorizontalWidget::class.java))
            if (ids.isEmpty()) return
            val now = Calendar.getInstance()
            val sem = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getInt("sem", 2)
            val today = try { ScheduleRepo.today(ctx, sem, now) } catch (_: Exception) { Today(emptyList(), null) }
            val minute = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
            val current = today.classes.firstOrNull { minute >= it.start && minute < it.end }
            val next = today.classes.firstOrNull { it.start > minute }
            val v = RemoteViews(ctx.packageName, R.layout.widget_horizontal)
            val month = now.clone() as Calendar
            month.set(Calendar.DAY_OF_MONTH, 1)
            v.setTextViewText(R.id.hMonth, SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(month.time))
            v.setTextViewText(R.id.hDate, SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(now.time))
            val first = month.get(Calendar.DAY_OF_WEEK) - 1
            val days = month.getActualMaximum(Calendar.DAY_OF_MONTH)
            // Compact text calendar is reliable across launchers and widget sizes.
            val lines = StringBuilder("S  M  T  W  T  F  S\n")
            for (i in 0 until 42) {
                val day = i - first + 1
                val value = if (day in 1..days) day.toString().padStart(2, ' ') else "  "
                lines.append(if (day == now.get(Calendar.DAY_OF_MONTH)) "[${day}]" else value).append(if (i % 7 == 6) "\n" else " ")
            }
            v.setTextViewText(R.id.hWeek, lines.toString())
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val click = PendingIntent.getActivity(ctx, 770, Intent(ctx, MainActivity::class.java), flags)
            v.setOnClickPendingIntent(R.id.hRoot, click)
            fun clock(label: String, code: String, desc: String, targetMs: Long, color: Int, meta: String, nextText: String) {
                v.setTextViewText(R.id.hStatus, label)
                v.setTextViewText(R.id.hCode, code)
                v.setTextColor(R.id.hCode, color)
                v.setTextViewText(R.id.hDesc, desc)
                v.setTextViewText(R.id.hMeta, meta)
                v.setTextViewText(R.id.hNext, nextText)
                val remaining = (targetMs - System.currentTimeMillis()).coerceAtLeast(0L)
                v.setChronometer(R.id.hCountdown, SystemClock.elapsedRealtime() + remaining, "%s", true)
                if (android.os.Build.VERSION.SDK_INT >= 24) v.setChronometerCountDown(R.id.hCountdown, true)
                v.setViewVisibility(R.id.hCountdown, android.view.View.VISIBLE)
            }
            val nextText = next?.let { "UP NEXT  ${it.id} · ${String.format(Locale.US, "%02d:%02d", it.start / 60, it.start % 60)}" } ?: ""
            val done = HashSet<String>(ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
                .getStringSet("done", emptySet<String>()) ?: emptySet<String>())
            val task = try { ScheduleRepo.tasks(ctx, sem, now, done).firstOrNull { !it.isEvent } } catch (_: Exception) { null }
            val taskText = task?.let { "TASK  ${it.title} · ${it.chip}" } ?: ""
            val combinedNext = listOf(nextText, taskText).filter { it.isNotBlank() }.joinToString("\n")
            when {
                today.closure != null -> {
                    v.setTextViewText(R.id.hStatus, "NO CLASSES")
                    v.setTextViewText(R.id.hCode, "Schedule closed")
                    v.setTextViewText(R.id.hDesc, today.closure)
                    v.setViewVisibility(R.id.hCountdown, android.view.View.GONE)
                    v.setTextViewText(R.id.hMeta, "Enjoy the day")
                    v.setTextViewText(R.id.hNext, taskText)
                }
                current != null -> {
                    val target = (now.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, current.end / 60); set(Calendar.MINUTE, current.end % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                    clock("CURRENT CLASS · TIME LEFT", current.id, current.desc, target, current.color,
                        "Ends ${String.format(Locale.US, "%02d:%02d:%02d", current.end / 60, current.end % 60, 0)}", combinedNext)
                }
                next != null -> {
                    val target = (now.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, next.start / 60); set(Calendar.MINUTE, next.start % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                    clock("UPCOMING CLASS · STARTS IN", next.id, next.desc, target, next.color,
                        "Starts ${String.format(Locale.US, "%02d:%02d:%02d", next.start / 60, next.start % 60, 0)}", combinedNext)
                }
                else -> {
                    v.setTextViewText(R.id.hStatus, "TODAY")
                    v.setTextViewText(R.id.hCode, if (today.classes.isEmpty()) "No classes" else "All classes done")
                    v.setTextViewText(R.id.hDesc, "Nothing else scheduled today")
                    v.setTextViewText(R.id.hMeta, "")
                    v.setTextViewText(R.id.hNext, taskText)
                    v.setViewVisibility(R.id.hCountdown, android.view.View.GONE)
                }
            }
            manager.updateAppWidget(ids, v)
        }
    }
}
