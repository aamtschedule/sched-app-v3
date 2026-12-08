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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * Horizontal widget, two columns:
 *   left  = month calendar (classes / no-class days / exams / due dates marked)
 *   right = the class that is on right now with a live "time left" countdown,
 *           or the next class with a live "starts in" countdown.
 */
class ScheduleWideWidget : AppWidgetProvider() {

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

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: android.os.Bundle?) {
        super.onAppWidgetOptionsChanged(context, manager, id, newOptions)
        render(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_NAV) {
            val p = context.getSharedPreferences("prefs", Context.MODE_PRIVATE)
            val d = intent.getIntExtra("delta", 0)
            if (d == 0) p.edit().putInt("wideCalOff", 0).apply()
            else p.edit().putInt("wideCalOff", p.getInt("wideCalOff", 0) + d).apply()
            render(context)
        }
    }

    companion object {
        const val ACTION_NAV = "com.aamt.schedule.WIDE_CAL_NAV"

        private fun fmt12(m: Int) = TimeFmt.clock(m)

        fun render(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx)
            val ids = mgr.getAppWidgetIds(ComponentName(ctx, ScheduleWideWidget::class.java))
            if (ids.isEmpty()) return
            val prefs = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
            val sem = prefs.getInt("sem", 2)
            val now = Calendar.getInstance()
            val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
            val t = try { ScheduleRepo.today(ctx, sem, now) } catch (e: Exception) { Today(emptyList(), null) }
            val current = t.classes.firstOrNull { nowMin >= it.start && nowMin < it.end }
            val next = t.classes.firstOrNull { it.start > nowMin }
            val grey = Color.parseColor("#9FB0CF")
            val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val v = RemoteViews(ctx.packageName, R.layout.widget_wide)

            // ---------------- right column: current class / next class ----------------
            fun right(state: String, color: Int, code: String, desc: String, meta: String, targetMs: Long?) {
                v.setTextViewText(R.id.wState, state); v.setTextColor(R.id.wState, color)
                if (targetMs != null && targetMs > now.timeInMillis) TimeFmt.countdown(v, R.id.wTimer, targetMs, "%s")
                else TimeFmt.stopCountdown(v, R.id.wTimer)
                v.setTextViewText(R.id.wCode, code); v.setTextColor(R.id.wCode, color)
                v.setTextViewText(R.id.wDesc, desc)
                v.setTextViewText(R.id.wMeta, meta)
            }
            v.setViewVisibility(R.id.wProgress, View.GONE)
            v.setTextViewText(R.id.wThen, "")
            val doneTasks = HashSet<String>(prefs.getStringSet("done", emptySet<String>()) ?: emptySet<String>())
            val nextTask = try { ScheduleRepo.tasks(ctx, sem, now, doneTasks).firstOrNull { !it.isEvent } } catch (_: Exception) { null }
            val taskLine = nextTask?.let { "TASK  ${it.title} · ${it.chip}" } ?: ""
            when {
                t.closure != null -> right("NO CLASSES", grey, "Suspended", t.closure, "", null)
                current != null -> {
                    right("NOW  ·  TIME LEFT", current.color, current.id,
                        current.desc + (if (current.prof.isNotEmpty()) " · " + current.prof else ""),
                        listOf(current.room, fmt12(current.start) + " – " + fmt12(current.end)).filter { it.isNotEmpty() }.joinToString(" · "),
                        TimeFmt.atMinute(now, current.end))
                    val pct = ((nowMin - current.start) * 100 / (current.end - current.start).coerceAtLeast(1)).coerceIn(0, 100)
                    v.setViewVisibility(R.id.wProgress, View.VISIBLE)
                    v.setProgressBar(R.id.wProgress, 100, pct, false)
                    if (Build.VERSION.SDK_INT >= 31)
                        v.setColorStateList(R.id.wProgress, "setProgressTintList", ColorStateList.valueOf(current.color))
                    val classLine = if (next != null) "THEN  ${next.id} · ${fmt12(next.start)}" else ""
                    v.setTextViewText(R.id.wThen, listOf(classLine, taskLine).filter { it.isNotBlank() }.joinToString("\n"))
                }
                next != null -> right("NEXT  ·  STARTS IN", next.color, next.id,
                    next.desc + (if (next.prof.isNotEmpty()) " · " + next.prof else ""),
                    listOf(next.room, fmt12(next.start) + " – " + fmt12(next.end)).filter { it.isNotEmpty() }.joinToString(" · "),
                    TimeFmt.atMinute(now, next.start))
                else -> {
                    right("TODAY", grey, if (t.classes.isEmpty()) "No classes" else "All done", "", "", null)
                    v.setTextViewText(R.id.wThen, taskLine)
                }
            }
            if (t.closure != null || (current == null && next != null)) v.setTextViewText(R.id.wThen, taskLine)
            v.setOnClickPendingIntent(R.id.wCode, PendingIntent.getActivity(ctx, 81,
                Intent(ctx, NotesActivity::class.java).putExtra("subject", (current ?: next)?.id ?: "")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags))

            // ---------------- left column: calendar ----------------
            val calOff = prefs.getInt("wideCalOff", 0)
            val view = Calendar.getInstance()
            view.set(Calendar.DAY_OF_MONTH, 1)
            view.add(Calendar.MONTH, calOff)
            v.setTextViewText(R.id.wMonth, SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(view.time).uppercase())
            val lead = view.get(Calendar.DAY_OF_WEEK) - 1
            val cells = ArrayList<Calendar>()
            val dks = ArrayList<String>()
            for (n in 0 until 42) {
                val d = view.clone() as Calendar
                d.add(Calendar.DAY_OF_MONTH, n - lead)
                cells.add(d); dks.add(ScheduleRepo.dateKey(d))
            }
            val done = HashSet<String>(prefs.getStringSet("done", emptySet<String>()) ?: emptySet<String>())
            val marks = try { ScheduleRepo.marks(ctx, sem, done) } catch (e: Exception) { null }
            val counts = try { ScheduleRepo.dayCounts(ctx, sem, done) } catch (e: Exception) { emptyMap<String, IntArray>() }
            // one pass over the 42 days: which have classes, which have none (suspension / everything cancelled)
            val closed = HashSet<String>()
            val hasClass = HashSet<String>()
            for (n in 0 until 42) {
                val t2 = try { ScheduleRepo.today(ctx, sem, cells[n]) } catch (e: Exception) { continue }
                if (t2.closure != null || (t2.classes.isEmpty() && t2.cancelled.isNotEmpty())) closed.add(dks[n])
                else if (t2.classes.isNotEmpty()) hasClass.add(dks[n])
            }
            val todayKey = ScheduleRepo.dateKey(now)
            for (n in 0 until 42) {
                val id = ctx.resources.getIdentifier("w${n + 1}", "id", ctx.packageName)
                val d = cells[n]; val dk = dks[n]
                val inMonth = d.get(Calendar.MONTH) == view.get(Calendar.MONTH)
                val weekend = d.get(Calendar.DAY_OF_WEEK).let { it == Calendar.SATURDAY || it == Calendar.SUNDAY }
                v.setInt(id, "setBackgroundResource", when {
                    dk == todayKey -> R.drawable.cal_today_orange
                    closed.contains(dk) -> R.drawable.cal_closed
                    marks != null && marks.exams.contains(dk) -> R.drawable.cal_exam
                    marks != null && marks.items.contains(dk) -> R.drawable.cal_item
                    hasClass.contains(dk) && inMonth -> R.drawable.cal_class
                    else -> R.drawable.cal_none
                })
                val numCol = Color.parseColor(when {
                    dk == todayKey -> "#FFFFFF"
                    !inMonth -> "#3E4E70"
                    weekend -> "#8FA6D6"
                    else -> "#FFFFFF"
                })
                v.setTextColor(id, numCol)
                v.setTextViewText(id, ScheduleRepo.dayCell(d.get(Calendar.DAY_OF_MONTH), counts[dk], numCol))
            }
            v.setTextViewText(R.id.wLegend, legend())
            fun nav(code: Int, delta: Int) = PendingIntent.getBroadcast(ctx, code,
                Intent(ctx, ScheduleWideWidget::class.java).setAction(ACTION_NAV).putExtra("delta", delta), flags)
            v.setOnClickPendingIntent(R.id.wPrev, nav(82, -1))
            v.setOnClickPendingIntent(R.id.wNext, nav(83, 1))
            v.setOnClickPendingIntent(R.id.wMonth, nav(84, 0))

            v.setOnClickPendingIntent(R.id.wRoot, PendingIntent.getActivity(ctx, 80,
                Intent(ctx, MainActivity::class.java), flags))
            // the card fills about 90% of the widget's height: 5% gap above and below (every widget has its own size)
            val landscape = ctx.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            for (id in ids) {
                val o = try { mgr.getAppWidgetOptions(id) } catch (e: Exception) { null }
                val hDp = if (o == null) 0 else
                    (if (landscape) o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) else o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0))
                val gapDp = if (hDp > 0) (hDp * 0.05f).coerceIn(4f, 40f) else 8f
                val gapPx = (gapDp * ctx.resources.displayMetrics.density).toInt()
                v.setViewPadding(R.id.wOuter, 0, gapPx, 0, gapPx)
                mgr.updateAppWidget(id, v)
            }
        }

        /** "● Task  ● Event  ● Exam  ■ Class day" */
        private fun legend(): CharSequence {
            val sb = android.text.SpannableStringBuilder()
            fun item(sym: String, color: Int, label: String) {
                val a = sb.length
                sb.append(sym)
                sb.setSpan(android.text.style.ForegroundColorSpan(color), a, sb.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append(" ").append(label).append("   ")
            }
            item("\u25CF", Color.parseColor("#F2590D"), "Task")
            item("\u25CF", Color.parseColor("#5B8CFF"), "Event")
            item("\u25CF", Color.parseColor("#FF5C5C"), "Exam")
            item("\u25A0", Color.parseColor("#3A5A9A"), "Class day")
            return sb
        }
    }
}
