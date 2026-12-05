package com.aamt.schedule

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import java.util.Calendar
import java.util.Locale

/** Feeds the scrollable Today / Tasks / Exams lists of the big widget. */
class ScheduleListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        Factory(applicationContext, intent.getStringExtra("kind") ?: "today")

    class Factory(private val ctx: Context, private val kind: String) : RemoteViewsFactory {
        private var classes: List<Cls> = emptyList()
        private var allDone = false
        private var tasks: List<TaskItem> = emptyList()
        private var exams: List<ExamRow> = emptyList()

        override fun onCreate() {}
        override fun onDestroy() {}

        override fun onDataSetChanged() {
            val p = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
            val sem = p.getInt("sem", 2)
            val now = Calendar.getInstance()
            try {
                when (kind) {
                    "today" -> {
                        val t = ScheduleRepo.today(ctx, sem, now)
                        val nowMin = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
                        val current = t.classes.firstOrNull { nowMin >= it.start && nowMin < it.end }
                        val upcoming = t.classes.filter { it.start > nowMin }
                        allDone = t.closure == null && current == null && upcoming.isEmpty() && t.classes.isNotEmpty()
                        classes = when {
                            t.closure != null -> emptyList()
                            allDone -> t.classes
                            else -> upcoming
                        }
                    }
                    "tasks" -> {
                        val done = HashSet<String>(p.getStringSet("done", emptySet<String>()) ?: emptySet<String>())
                        tasks = ScheduleRepo.tasks(ctx, sem, now, done)
                    }
                    "exams" -> exams = ScheduleRepo.exams(ctx, sem, now)
                }
            } catch (e: Exception) { }
        }

        override fun getCount() = when (kind) { "today" -> classes.size; "tasks" -> tasks.size; else -> exams.size }

        private fun fmt12(m: Int): String = TimeFmt.clock(m)

        override fun getViewAt(position: Int): RemoteViews {
            return try {
                when (kind) {
                    "today" -> {
                        val c = classes[position]
                        val col = if (allDone) ((c.color and 0x00FFFFFF) or (0x80 shl 24)) else c.color
                        RemoteViews(ctx.packageName, R.layout.item_class).apply {
                            setInt(R.id.cBar, "setBackgroundColor", col)
                            setTextViewText(R.id.cCode, c.id)
                            setViewVisibility(R.id.cDone, if (allDone) android.view.View.VISIBLE else android.view.View.GONE)
                            if (allDone) setInt(R.id.cDone, "setColorFilter", col)
                            setTextColor(R.id.cCode, col)
                            setTextViewText(R.id.cDesc, c.desc)
                            setTextColor(R.id.cDesc, if (allDone) Color.parseColor("#8FA0C0") else Color.WHITE)
                            setTextViewText(R.id.cMeta, listOf(c.room, c.prof).filter { it.isNotEmpty() }.joinToString(" · "))
                            setTextViewText(R.id.cTime, fmt12(c.start) + "\n– " + fmt12(c.end))
                            setOnClickFillInIntent(R.id.cRoot, Intent().putExtra("subject", c.id))
                        }
                    }
                    "tasks" -> {
                        val x = tasks[position]
                        RemoteViews(ctx.packageName, R.layout.item_task).apply {
                            setInt(R.id.kBar, "setBackgroundColor", x.color)
                            setTextViewText(R.id.kTitle, x.title)
                            setTextViewText(R.id.kSub, x.sub)
                            setTextViewText(R.id.kChip, x.chip)
                            setTextColor(R.id.kChip, x.chipColor)
                            if (!x.isEvent) setOnClickFillInIntent(R.id.kRoot, Intent().putExtra("id", x.id))
                        }
                    }
                    else -> {
                        val x = exams[position]
                        RemoteViews(ctx.packageName, R.layout.item_exam).apply {
                            setInt(R.id.xBar, "setBackgroundColor", x.color)
                            setTextViewText(R.id.xTitle, x.title)
                            setTextViewText(R.id.xSub, x.sub)
                            val left = x.atMs - System.currentTimeMillis()
                            if (x.atMs > 0 && left in 1 until 48 * 3600_000L) {
                                setViewVisibility(R.id.xTime, android.view.View.GONE)
                                TimeFmt.countdown(this, R.id.xTimer, x.atMs, "%s")
                            } else {
                                TimeFmt.stopCountdown(this, R.id.xTimer)
                                setViewVisibility(R.id.xTime, android.view.View.VISIBLE)
                                setTextViewText(R.id.xTime, x.remaining)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                RemoteViews(ctx.packageName, R.layout.item_task)
            }
        }

        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount() = 3
        override fun getItemId(position: Int) = position.toLong()
        override fun hasStableIds() = false
    }
}
