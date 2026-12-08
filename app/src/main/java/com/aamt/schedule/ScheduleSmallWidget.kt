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
import android.view.View
import android.widget.RemoteViews
import java.util.Calendar
import java.util.Locale

/** Compact 2x2 widget: what is on right now / what is next, with a live countdown. */
class ScheduleSmallWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context)
        ScheduleWidget.scheduleBoundary(context)
        LiveSyncService.start(context)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        SyncWorker.enqueue(context)
        LiveSyncService.start(context)
    }

    companion object {
        private fun fmt12(m: Int): String = TimeFmt.clock(m)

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
            // label = static text; when [targetMs] is given the label becomes a live per-second countdown
            fun show(label: String, code: String, desc: String, meta: String, color: Int,
                     targetMs: Long? = null, fmt: String = "%s") {
                if (targetMs != null && targetMs > now.timeInMillis) {
                    v.setViewVisibility(R.id.sLabel, View.GONE)
                    TimeFmt.countdown(v, R.id.sTimer, targetMs, fmt, color)
                } else {
                    TimeFmt.stopCountdown(v, R.id.sTimer)
                    v.setViewVisibility(R.id.sLabel, View.VISIBLE)
                    v.setTextViewText(R.id.sLabel, label); v.setTextColor(R.id.sLabel, color)
                }
                v.setTextViewText(R.id.sCode, code); v.setTextColor(R.id.sCode, color)
                v.setTextViewText(R.id.sDesc, desc)
                v.setTextViewText(R.id.sMeta, meta)
            }
            when {
                t.closure != null -> show("NO CLASSES", "Suspended", t.closure, "", grey)
                current != null -> {
                    show("NOW", current.id, current.desc,
                        listOf(current.room, fmt12(current.start) + " – " + fmt12(current.end)).filter { it.isNotEmpty() }.joinToString(" · "),
                        current.color, TimeFmt.atMinute(now, current.end), "NOW · %s LEFT")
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
                next != null -> show("NEXT", next.id, next.desc,
                    listOf(next.room, fmt12(next.start) + " – " + fmt12(next.end)).filter { it.isNotEmpty() }.joinToString(" · "),
                    next.color, TimeFmt.atMinute(now, next.start), "NEXT · IN %s")
                else -> show("TODAY", if (t.classes.isEmpty()) "No classes" else "All done", "", "", grey)
            }
            val done = HashSet<String>(ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
                .getStringSet("done", emptySet<String>()) ?: emptySet<String>())
            val task = try { ScheduleRepo.tasks(ctx, sem, now, done).firstOrNull { !it.isEvent } } catch (_: Exception) { null }
            val classLine = if (current != null && next != null) "THEN  ${next.id} · ${fmt12(next.start)}" else ""
            val taskLine = task?.let { "TASK  ${it.title} · ${it.chip}" } ?: ""
            val lines = listOf(classLine, taskLine).filter { it.isNotBlank() }
            v.setViewVisibility(R.id.sNext, if (lines.isEmpty()) View.GONE else View.VISIBLE)
            v.setTextViewText(R.id.sNext, lines.joinToString("\n"))
            v.setOnClickPendingIntent(R.id.sRoot, PendingIntent.getActivity(ctx, 70,
                Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            mgr.updateAppWidget(ids, v)
        }
    }
}
