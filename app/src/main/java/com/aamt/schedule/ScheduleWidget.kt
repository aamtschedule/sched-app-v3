package com.aamt.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class ScheduleWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        renderAll(context)
        LiveSyncService.start(context)
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        SyncWorker.enqueue(context)      // keeps the widget fresh in the background
        LiveSyncService.start(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val p = context.getSharedPreferences("prefs", Context.MODE_PRIVATE)
        if (intent.action == ACTION_SYNC) {
            p.edit().putBoolean("live", true).apply()
            LiveSyncService.start(context)
        }
        when (intent.action) {
            ACTION_TOGGLE -> {
                p.edit().putInt("sem", if (p.getInt("sem", 2) == 2) 1 else 2).apply()
                renderAll(context)
            }
            ACTION_TAB -> {
                p.edit().putInt("tab", intent.getIntExtra("tab", 0)).apply()
                renderAll(context)
            }
            ACTION_CALSEL -> {
                p.edit().putString("calSel", intent.getStringExtra("dk") ?: ScheduleRepo.dateKey(Calendar.getInstance())).apply()
                renderAll(context)
            }
            ACTION_CALNAV -> {
                val d = intent.getIntExtra("delta", 0)
                if (d == 0) p.edit().putInt("calOff", 0).putString("calSel", ScheduleRepo.dateKey(Calendar.getInstance())).apply()
                else p.edit().putInt("calOff", p.getInt("calOff", 0) + d).apply()
                renderAll(context)
            }
            ACTION_DONE -> {
                val id = intent.getStringExtra("id") ?: return
                val set = HashSet<String>(p.getStringSet("done", emptySet<String>()) ?: emptySet<String>())
                set.add(id)
                p.edit().putStringSet("done", set).apply()
                renderAll(context)
            }
            ACTION_RENDER -> renderAll(context)          // redraw from saved data only
            ACTION_TICK, ACTION_REFRESH -> {
                // a class just started / ended (or the 15-minute safety tick): redraw from saved data only.
                // No network here, so it works offline and the countdowns can never run past zero.
                renderAll(context)
                try { AlarmScheduler.ensure(context) } catch (_: Exception) { }
                if (!LiveSyncService.running) LiveSyncService.start(context)
            }
            AppWidgetManager.ACTION_APPWIDGET_UPDATE,
            AppWidgetManager.ACTION_APPWIDGET_ENABLED,
            ACTION_SYNC,                                 // the refresh button
            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED -> {
                renderAll(context)                       // show cached data right away
                val pending = goAsync()
                Thread {
                    try { SyncWorker.runNow(context, forceNetwork = (intent?.action == ACTION_SYNC)) }   // fetch, notify, redraw
                    catch (e: Exception) { }
                    finally { pending.finish() }
                }.start()
            }
        }
    }

    private fun renderAll(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx)
        try { ScheduleSmallWidget.render(ctx) } catch (e: Exception) { }
        try { ScheduleWideWidget.render(ctx) } catch (e: Exception) { }
        val now = Calendar.getInstance()
        val today = try { ScheduleRepo.today(ctx, sem(ctx), now) } catch (e: Exception) { Today(emptyList(), null) }
        scheduleNext(ctx, today, now)           // small + wide widgets need the class-boundary wake-up too
        val ids = mgr.getAppWidgetIds(ComponentName(ctx, ScheduleWidget::class.java))
        if (ids.isEmpty()) return
        mgr.updateAppWidget(ids, build(ctx, today, now))
        for (lv in intArrayOf(R.id.listToday, R.id.listTasks, R.id.listExams))
            try { mgr.notifyAppWidgetViewDataChanged(ids, lv) } catch (e: Exception) { }
    }

    private fun sem(ctx: Context) = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getInt("sem", 2)

    private fun fmt12(m: Int): String = TimeFmt.clock(m)

    private fun rid(ctx: Context, name: String) = ctx.resources.getIdentifier(name, "id", ctx.packageName)

    private fun build(ctx: Context, t: Today, now: Calendar): RemoteViews {
        val prefs = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
        val sem = sem(ctx)
        val tab = prefs.getInt("tab", 0).coerceIn(0, 3)
        val v = RemoteViews(ctx.packageName, R.layout.widget_schedule)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)

        // ---- header (the clock itself is a live TextClock) ----
        v.setTextViewText(R.id.date, SimpleDateFormat("EEEE · MMM d, yyyy", Locale.getDefault()).format(now.time).uppercase())
        v.setTextViewText(R.id.sem, if (sem == 1) "1st Sem" else "2nd Sem")
        v.setTextViewText(R.id.syncLine, ScheduleRepo.syncStatus(ctx))
        v.setOnClickPendingIntent(R.id.refreshBtn, PendingIntent.getBroadcast(ctx, 5,
            Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_SYNC), flags))

        val current = t.classes.firstOrNull { nowMin >= it.start && nowMin < it.end }
        val upcoming = t.classes.filter { it.start > nowMin }
        val next = upcoming.firstOrNull()

        // ---- next class line: text + a live, per-second countdown ----
        val nowMs = now.timeInMillis
        fun nextLine(text: String, color: Int, targetMs: Long? = null, fmt: String = "%s") {
            v.setTextViewText(R.id.nextText, text)
            v.setTextColor(R.id.nextText, color)
            if (targetMs != null && targetMs > nowMs) TimeFmt.countdown(v, R.id.nextTimer, targetMs, fmt, color)
            else TimeFmt.stopCountdown(v, R.id.nextTimer)
        }
        when {
            t.closure != null -> nextLine("NO CLASSES · " + t.closure.uppercase(), Color.parseColor("#9FB0CF"))
            next != null -> nextLine("NEXT  ${next.id} · ${fmt12(next.start)} · in", next.color,
                TimeFmt.atMinute(now, next.start))
            current != null -> nextLine("LAST CLASS OF THE DAY · ends in", current.color,
                TimeFmt.atMinute(now, current.end))
            else -> nextLine(if (t.classes.isEmpty()) "NO CLASSES TODAY" else "NO MORE CLASSES TODAY", Color.parseColor("#9FB0CF"))
        }

        // ---- data for the other tabs ----
        val done = HashSet<String>(prefs.getStringSet("done", emptySet<String>()) ?: emptySet<String>())
        val tasks = try { ScheduleRepo.tasks(ctx, sem, now, done) } catch (e: Exception) { emptyList() }
        val exams = try { ScheduleRepo.exams(ctx, sem, now) } catch (e: Exception) { emptyList() }
        val pending = tasks.size

        // ---- tab bar ----
        val tabIds = intArrayOf(R.id.tabToday, R.id.tabTasks, R.id.tabExams, R.id.tabCal)
        v.setTextViewText(R.id.tabTasks, if (pending > 0) "TASKS ($pending)" else "TASKS")
        v.setTextViewText(R.id.tabExams, if (exams.isNotEmpty()) "EXAMS (${exams.size})" else "EXAMS")
        for (i in 0..3) {
            v.setInt(tabIds[i], "setBackgroundResource", if (i == tab) R.drawable.tab_on else R.drawable.tab_off)
            v.setTextColor(tabIds[i], Color.parseColor(if (i == tab) "#0F1D38" else "#9FB0CF"))
            v.setOnClickPendingIntent(tabIds[i], PendingIntent.getBroadcast(ctx, 10 + i,
                Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_TAB).putExtra("tab", i), flags))
        }
        v.setViewVisibility(R.id.paneToday, if (tab == 0) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.paneTasks, if (tab == 1) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.paneExams, if (tab == 2) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.paneCal, if (tab == 3) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.nextLine, if (tab == 3) View.GONE else View.VISIBLE)

        // ======== TODAY pane ========
        val exam = try { ScheduleRepo.nextExam(ctx, sem, now) } catch (e: Exception) { null }
        if (exam != null) {
            v.setViewVisibility(R.id.examBar, View.VISIBLE)
            v.setTextViewText(R.id.examPhase, exam.phase)
            v.setTextViewText(R.id.examName, exam.name)
            if (exam.atMs > nowMs && exam.atMs - nowMs < 48 * 3600_000L) {
                // under 48 hours: live H:MM:SS
                v.setViewVisibility(R.id.examTime, View.GONE)
                TimeFmt.countdown(v, R.id.examTimer, exam.atMs, "%s")
            } else {
                // further away than that the seconds are meaningless, so show days / hours / minutes
                TimeFmt.stopCountdown(v, R.id.examTimer)
                v.setViewVisibility(R.id.examTime, View.VISIBLE)
                v.setTextViewText(R.id.examTime, exam.remaining)
            }
        } else v.setViewVisibility(R.id.examBar, View.GONE)

        if (t.closure == null && current != null) {
            v.setViewVisibility(R.id.nowCard, View.VISIBLE)
            TimeFmt.countdown(v, R.id.nowTimer, TimeFmt.atMinute(now, current.end), "NOW · %s LEFT", current.color)
            v.setTextViewText(R.id.nowCode, current.id)
            v.setTextViewText(R.id.nowDesc, current.desc + (if (current.prof.isNotEmpty()) " · " + current.prof else ""))
            v.setTextViewText(R.id.nowTime, fmt12(current.start) + "\n– " + fmt12(current.end))
            for (id in intArrayOf(R.id.nowCode, R.id.nowDesc, R.id.nowTime)) v.setTextColor(id, current.color)
            val pct = ((nowMin - current.start) * 100 / (current.end - current.start).coerceAtLeast(1)).coerceIn(0, 100)
            v.setProgressBar(R.id.nowProgress, 100, pct, false)
            v.setOnClickPendingIntent(R.id.nowCard, notesIntent(ctx, 49, current.id))
            if (Build.VERSION.SDK_INT >= 31)
                v.setColorStateList(R.id.nowProgress, "setProgressTintList", ColorStateList.valueOf(current.color))
        } else v.setViewVisibility(R.id.nowCard, View.GONE)

        if (t.closure != null || (current == null && upcoming.isEmpty())) {
            v.setViewVisibility(R.id.notice, View.VISIBLE)
            v.setTextViewText(R.id.notice,
                if (t.closure != null) "Classes are suspended today" else if (t.classes.isEmpty()) "No classes today" else "All classes done for today")
        } else v.setViewVisibility(R.id.notice, View.GONE)

        val allDone = t.closure == null && current == null && upcoming.isEmpty() && t.classes.isNotEmpty()
        val shown = when {
            t.closure != null -> emptyList()
            allDone -> t.classes                  // keep today's classes visible, dimmed
            else -> upcoming
        }
        v.setViewVisibility(R.id.listToday, if (shown.isEmpty()) View.GONE else View.VISIBLE)
        bindList(ctx, v, R.id.listToday, "today", mutableTemplate(PendingIntent.getActivity(ctx, 48,
            Intent(ctx, NotesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), mutableFlags())))

        // ======== TASKS pane ========
        v.setViewVisibility(R.id.tasksEmpty, if (tasks.isEmpty()) View.VISIBLE else View.GONE)
        v.setTextViewText(R.id.tasksEmpty, ScheduleRepo.tasksEmptyMessage(ctx))
        v.setViewVisibility(R.id.listTasks, if (tasks.isEmpty()) View.GONE else View.VISIBLE)
        v.setViewVisibility(R.id.tasksHint, if (tasks.isEmpty()) View.GONE else View.VISIBLE)
        v.setTextViewText(R.id.tasksHint, "Tap a task to mark it done · scroll for more")
        bindList(ctx, v, R.id.listTasks, "tasks", PendingIntent.getBroadcast(ctx, 60,
            Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_DONE), mutableFlags()))

        // ======== EXAMS pane ========
        v.setViewVisibility(R.id.examsEmpty, if (exams.isEmpty()) View.VISIBLE else View.GONE)
        v.setViewVisibility(R.id.listExams, if (exams.isEmpty()) View.GONE else View.VISIBLE)
        bindList(ctx, v, R.id.listExams, "exams", null)

        // ======== CALENDAR pane ========
        if (tab == 3) {
            val calOff = prefs.getInt("calOff", 0)
            val view = Calendar.getInstance()
            view.set(Calendar.DAY_OF_MONTH, 1)
            view.add(Calendar.MONTH, calOff)
            v.setTextViewText(R.id.calTitle, SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(view.time))
            val lead = view.get(Calendar.DAY_OF_WEEK) - 1
            val cells = ArrayList<Calendar>()
            val dks = ArrayList<String>()
            for (n in 0 until 42) {
                val d = view.clone() as Calendar
                d.add(Calendar.DAY_OF_MONTH, n - lead)
                cells.add(d)
                dks.add(ScheduleRepo.dateKey(d))
            }
            val marks = ScheduleRepo.marks(ctx, sem, done)
            val counts = try { ScheduleRepo.dayCounts(ctx, sem, done) } catch (e: Exception) { emptyMap<String, IntArray>() }
            val closed = ScheduleRepo.closureMap(ctx, sem, dks)
            val todayKey = ScheduleRepo.dateKey(now)
            val selKey = prefs.getString("calSel", todayKey) ?: todayKey
            for (n in 0 until 42) {
                val id = rid(ctx, "day${n + 1}")
                val d = cells[n]
                val dk = dks[n]
                val inMonth = d.get(Calendar.MONTH) == view.get(Calendar.MONTH)
                val bg = when {
                    dk == todayKey -> R.drawable.cal_today
                    dk == selKey -> R.drawable.cal_sel
                    closed.containsKey(dk) -> R.drawable.cal_closed
                    marks.exams.contains(dk) -> R.drawable.cal_exam
                    marks.items.contains(dk) -> R.drawable.cal_item
                    else -> R.drawable.cal_none
                }
                v.setInt(id, "setBackgroundResource", bg)
                val numCol = Color.parseColor(when {
                    dk == todayKey -> "#0F1D38"
                    inMonth -> "#FFFFFF"
                    else -> "#4A5A7A"
                })
                v.setTextColor(id, numCol)
                v.setTextViewText(id, ScheduleRepo.dayCell(d.get(Calendar.DAY_OF_MONTH), counts[dk], numCol))
                v.setOnClickPendingIntent(id, PendingIntent.getBroadcast(ctx, 200 + n,
                    Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_CALSEL).putExtra("dk", dk), flags))
            }
            v.setOnClickPendingIntent(R.id.calPrev, PendingIntent.getBroadcast(ctx, 30,
                Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_CALNAV).putExtra("delta", -1), flags))
            v.setOnClickPendingIntent(R.id.calNext, PendingIntent.getBroadcast(ctx, 31,
                Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_CALNAV).putExtra("delta", 1), flags))
            v.setOnClickPendingIntent(R.id.calTitle, PendingIntent.getBroadcast(ctx, 32,
                Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_CALNAV).putExtra("delta", 0), flags))
            val sel = try { ScheduleRepo.calOf(selKey) } catch (e: Exception) { now }
            val lines = try { ScheduleRepo.dayLines(ctx, sem, sel, done) } catch (e: Exception) { listOf("Nothing scheduled") }
            v.setTextViewText(R.id.calDetail,
                SimpleDateFormat("EEEE, MMM d", Locale.getDefault()).format(sel.time).uppercase() + "\n" + lines.joinToString("\n"))
        }

        // notes button: opens the notes screen on the current (or next) class's subject
        v.setOnClickPendingIntent(R.id.notesBtn, notesIntent(ctx, 3, (current ?: next)?.id ?: ""))

        v.setOnClickPendingIntent(R.id.nextLine, PendingIntent.getActivity(ctx, 4,
            Intent(ctx, AlarmSettingsActivity::class.java), flags))
        v.setOnClickPendingIntent(R.id.root,
            PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), flags))
        v.setOnClickPendingIntent(R.id.sem,
            PendingIntent.getBroadcast(ctx, 1,
                Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_TOGGLE), flags))
        return v
    }

    private fun mutableFlags(): Int =
        PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)

    private fun mutableTemplate(p: PendingIntent) = p

    private fun bindList(ctx: Context, v: RemoteViews, viewId: Int, kind: String, template: PendingIntent?) {
        val i = Intent(ctx, ScheduleListService::class.java).putExtra("kind", kind)
        i.data = Uri.parse("aamt://list/$kind")
        v.setRemoteAdapter(viewId, i)
        if (template != null) v.setPendingIntentTemplate(viewId, template)
    }

    private fun notesIntent(ctx: Context, code: Int, subject: String): PendingIntent =
        PendingIntent.getActivity(ctx, code,
            Intent(ctx, NotesActivity::class.java).putExtra("subject", subject).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun scheduleNext(ctx: Context, t: Today, now: Calendar) = scheduleBoundary(ctx)

    companion object {
        const val ACTION_TOGGLE = "com.aamt.schedule.TOGGLE_SEM"
        const val ACTION_REFRESH = "com.aamt.schedule.REFRESH"
        const val ACTION_SYNC = "com.aamt.schedule.SYNC_NOW"
        const val ACTION_RENDER = "com.aamt.schedule.RENDER"
        const val ACTION_TICK = "com.aamt.schedule.TICK"

        /**
         * Wakes the widgets at the exact second a class starts or ends (or at midnight / in 15 minutes at the latest),
         * even when the app is closed and there is no internet. Every widget calls this, so the chain never breaks.
         * Without it a countdown keeps running past zero (negative) until something else happens to redraw it.
         */
        fun scheduleBoundary(ctx: Context) {
            try {
                val prefs = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
                val sem = prefs.getInt("sem", 2)
                val now = Calendar.getInstance()
                val nowMs = now.timeInMillis
                val midnight = (now.clone() as Calendar).apply {
                    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                }.timeInMillis
                var next = midnight + 24 * 3600_000L + 500L                      // tomorrow, just after midnight
                if (nowMs + 15 * 60_000L < next) next = nowMs + 15 * 60_000L      // safety tick
                val t = try { ScheduleRepo.today(ctx, sem, now) } catch (e: Exception) { null }
                if (t != null && t.closure == null) for (c in t.classes) for (b in intArrayOf(c.start, c.end)) {
                    val at = midnight + b * 60_000L + 300L
                    if (at > nowMs && at < next) next = at
                }
                val pi = PendingIntent.getBroadcast(ctx, 2,
                    Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_TICK),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val exact = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()
                try {
                    if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
                    else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
                } catch (e: SecurityException) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
                }
            } catch (e: Exception) { }
        }

        /** Ask the widget to redraw from the saved data (works from any thread / worker). */
        fun requestRender(ctx: Context) {
            try { ctx.sendBroadcast(Intent(ctx, ScheduleWidget::class.java).setAction(ACTION_RENDER)) } catch (e: Exception) { }
        }
        const val ACTION_TAB = "com.aamt.schedule.TAB"
        const val ACTION_DONE = "com.aamt.schedule.DONE"
        const val ACTION_CALSEL = "com.aamt.schedule.CALSEL"
        const val ACTION_CALNAV = "com.aamt.schedule.CALNAV"
    }
}
