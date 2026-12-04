package com.aamt.schedule

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.widget.RemoteViews
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class ScheduleWidget : AppWidgetProvider() {

    private data class Cls(val id: String, val room: String, val color: Int, val start: Int, val end: Int)

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { render(context, manager, it) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        when (intent.action) {
            ACTION_TOGGLE -> {
                val p = context.getSharedPreferences("prefs", Context.MODE_PRIVATE)
                p.edit().putInt("sem", if (p.getInt("sem", 2) == 2) 1 else 2).apply()
                refreshAll(context)
            }
            Intent.ACTION_DATE_CHANGED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED ->
                refreshAll(context)
        }
    }

    private fun refreshAll(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx)
        val ids = mgr.getAppWidgetIds(ComponentName(ctx, ScheduleWidget::class.java))
        ids.forEach { render(ctx, mgr, it) }
    }

    private fun loadClasses(ctx: Context, sem: Int, dayKey: String): List<Cls> {
        val text = ctx.assets.open("schedule.json").bufferedReader().use { it.readText() }
        val courses = JSONObject(text).getJSONObject(sem.toString()).getJSONArray("courses")
        val out = ArrayList<Cls>()
        for (i in 0 until courses.length()) {
            val c = courses.getJSONObject(i)
            val days = c.getJSONArray("days")
            var today = false
            for (d in 0 until days.length()) if (days.getString(d) == dayKey) today = true
            if (!today) continue
            val color = try { Color.parseColor(c.optString("color", "#2563eb")) } catch (e: Exception) { Color.parseColor("#2563eb") }
            out.add(Cls(c.optString("id"), c.optString("room"), color,
                c.getInt("startH") * 60 + c.getInt("startM"), c.getInt("endH") * 60 + c.getInt("endM")))
        }
        return out.sortedBy { it.start }
    }

    private fun range(s: Int, e: Int): String {
        fun hm(m: Int): String {
            val h = m / 60
            val h12 = if (h % 12 == 0) 12 else h % 12
            return String.format(Locale.US, "%d:%02d", h12, m % 60)
        }
        fun ap(m: Int) = if (m / 60 >= 12) "PM" else "AM"
        return if (ap(s) == ap(e)) "${hm(s)}–${hm(e)} ${ap(e)}" else "${hm(s)} ${ap(s)}–${hm(e)} ${ap(e)}"
    }

    private fun render(ctx: Context, mgr: AppWidgetManager, widgetId: Int) {
        val sem = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getInt("sem", 2)
        val views = RemoteViews(ctx.packageName, R.layout.widget_schedule)
        val now = Calendar.getInstance()
        val dayKey = DAYS[now.get(Calendar.DAY_OF_WEEK) - 1]
        val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)

        views.setTextViewText(R.id.title, SimpleDateFormat("EEE, d MMM", Locale.getDefault()).format(now.time))
        views.setTextViewText(R.id.sem, "Sem $sem")

        val all = try { loadClasses(ctx, sem, dayKey) } catch (e: Exception) { emptyList() }
        val upcoming = all.filter { it.end > nowMin }.take(ROWS.size)

        for (i in ROWS.indices) {
            if (i < upcoming.size) {
                val c = upcoming[i]
                val live = nowMin >= c.start
                views.setViewVisibility(ROWS[i], View.VISIBLE)
                views.setInt(BARS[i], "setBackgroundColor", c.color)
                views.setTextViewText(TEXTS[i],
                    (if (live) "NOW  " else "") + range(c.start, c.end) + "  " + c.id +
                        (if (c.room.isNotEmpty()) " · " + c.room else ""))
            } else {
                views.setViewVisibility(ROWS[i], View.GONE)
            }
        }
        if (upcoming.isEmpty()) {
            views.setViewVisibility(R.id.empty, View.VISIBLE)
            views.setTextViewText(R.id.empty, if (all.isEmpty()) "No classes today" else "All classes done for today")
        } else {
            views.setViewVisibility(R.id.empty, View.GONE)
        }

        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        views.setOnClickPendingIntent(R.id.root,
            PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), flags))
        views.setOnClickPendingIntent(R.id.sem,
            PendingIntent.getBroadcast(ctx, 1,
                Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_TOGGLE), flags))

        mgr.updateAppWidget(widgetId, views)
    }

    companion object {
        const val ACTION_TOGGLE = "com.aamt.schedule.TOGGLE_SEM"
        private val DAYS = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
        private val ROWS = intArrayOf(R.id.row1, R.id.row2, R.id.row3, R.id.row4, R.id.row5, R.id.row6)
        private val BARS = intArrayOf(R.id.bar1, R.id.bar2, R.id.bar3, R.id.bar4, R.id.bar5, R.id.bar6)
        private val TEXTS = intArrayOf(R.id.txt1, R.id.txt2, R.id.txt3, R.id.txt4, R.id.txt5, R.id.txt6)
    }
}
