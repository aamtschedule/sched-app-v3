package com.aamt.schedule

import android.app.AlarmManager
import android.os.Build
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Works out the next class alarm from the live schedule and registers it with Android. */
object AlarmScheduler {
    const val REQ_FIRE = 7
    const val REQ_SNOOZE = 8
    const val REQ_REFRESH = 9

    data class Fire(val at: Long, val cls: Cls, val lead: Int)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("alarm_enabled", false)
    fun defaultLead(ctx: Context) = prefs(ctx).getInt("alarm_lead", 10)

    private fun subjJson(ctx: Context): JSONObject =
        try { JSONObject(prefs(ctx).getString("alarm_subj", "{}")) } catch (e: Exception) { JSONObject() }

    /** (on, leadMinutes) for a subject. Unset subjects are on with the default lead. */
    fun subjState(ctx: Context, id: String): Pair<Boolean, Int> {
        val o = subjJson(ctx)
        if (!o.has(id)) return Pair(true, defaultLead(ctx))
        val s = o.getJSONObject(id)
        return Pair(s.optBoolean("on", true), s.optInt("lead", defaultLead(ctx)))
    }

    fun setSubject(ctx: Context, id: String, on: Boolean, lead: Int) {
        val o = subjJson(ctx)
        o.put(id, JSONObject().put("on", on).put("lead", lead))
        prefs(ctx).edit().putString("alarm_subj", o.toString()).apply()
    }

    /** Subjects of the current semester (plus extra ones added from the admin page). */
    fun subjects(ctx: Context): List<Pair<String, String>> {
        val map = LinkedHashMap<String, String>()
        try {
            val data = JSONObject(ctx.assets.open("schedule.json").bufferedReader().use { it.readText() })
            val cs = data.getJSONObject(prefs(ctx).getInt("sem", 2).toString()).getJSONArray("courses")
            for (i in 0 until cs.length()) {
                val c = cs.getJSONObject(i)
                val id = c.optString("id")
                if (id.isNotEmpty() && !map.containsKey(id)) map[id] = id + " — " + c.optString("desc")
            }
        } catch (e: Exception) { }
        try {
            val subs = JSONArray(prefs(ctx).getString("c_subjects", "[]"))
            for (i in 0 until subs.length()) {
                val x = subs.getJSONObject(i)
                val id = if (x.has("courseId")) x.optString("courseId") else x.optString("id")
                if (id.isNotEmpty() && !map.containsKey(id))
                    map[id] = id + (if (x.has("desc")) " — " + x.optString("desc") else "")
            }
        } catch (e: Exception) { }
        return map.entries.map { Pair(it.key, it.value) }
    }

    fun nextFire(ctx: Context, after: Long): Fire? {
        if (!enabled(ctx)) return null
        val sem = prefs(ctx).getInt("sem", 2)
        val base = Calendar.getInstance()
        for (d in 0..13) {
            val day = base.clone() as Calendar
            day.add(Calendar.DAY_OF_MONTH, d)
            val t = try { ScheduleRepo.today(ctx, sem, day) } catch (e: Exception) { continue }
            if (t.closure != null) continue
            val mid = (day.clone() as Calendar).apply {
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            var best: Fire? = null
            for (c in t.classes) {
                val st = subjState(ctx, c.id)
                if (!st.first) continue
                val at = mid + (c.start - st.second) * 60000L
                val b = best
                if (at > after && (b == null || at < b.at)) best = Fire(at, c, st.second)
            }
            if (best != null) return best
        }
        return null
    }

    private fun fmt12(m: Int): String = TimeFmt.clock(m)

    fun reschedule(ctx: Context, after: Long = System.currentTimeMillis()) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val f = try { nextFire(ctx, after) } catch (e: Exception) { null }
        val p = prefs(ctx)
        if (f == null) {
            PendingIntent.getBroadcast(ctx, REQ_FIRE,
                Intent(ctx, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_FIRE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)?.let { am.cancel(it); it.cancel() }
            p.edit().remove("alarm_next_text").apply()
            return
        }
        val extras = Bundle().apply {
            putString("code", f.cls.id)
            putString("desc", f.cls.desc)
            putString("room", f.cls.room)
            putString("startText", "at " + fmt12(f.cls.start))
            putInt("lead", f.lead)
            putLong("at", f.at)
        }
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val pi = PendingIntent.getBroadcast(ctx, REQ_FIRE,
            Intent(ctx, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_FIRE).putExtras(extras), flags)
        val show = PendingIntent.getActivity(ctx, 0, Intent(ctx, AlarmSettingsActivity::class.java), flags)
        // setAlarmClock is exact and survives Doze / a closed app. If exact alarms are not allowed we still
        // schedule an approximate one instead of silently having NO alarm at all.
        var exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        try {
            if (exact) am.setAlarmClock(AlarmManager.AlarmClockInfo(f.at, show), pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, f.at, pi)
        } catch (_: SecurityException) {
            exact = false
            try { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, f.at, pi) }
            catch (_: Exception) {
                p.edit().putString("alarm_next_text", "Unable to schedule the next alarm").apply()
                return
            }
        } catch (_: Exception) {
            p.edit().putString("alarm_next_text", "Unable to schedule the next alarm").apply()
            return
        }
        val whenText = TimeFmt.dayClock(f.at)
        p.edit().putString("alarm_next_text",
            "${f.cls.id} · class at ${fmt12(f.cls.start)} · rings $whenText" +
                (if (exact) "" else " (approximate - allow exact alarms for on-time reminders)")).apply()
        lastEnsure = System.currentTimeMillis()
    }

    @Volatile private var lastEnsure = 0L

    /**
     * Safety net: re-registers the next alarm if it was lost (phone cleaned by a battery manager, data cleared,
     * time change ...). Called whenever the widgets tick and from every background wake-up, so it works with the app closed.
     */
    fun ensure(ctx: Context) {
        if (!enabled(ctx)) return
        if (System.currentTimeMillis() - lastEnsure < 30_000L) return
        reschedule(ctx)
    }

    /** Requests a five-minute background refresh; Android may defer it during Doze/battery saving. */
    fun scheduleRefresh(ctx: Context) {
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val pi = PendingIntent.getBroadcast(ctx, REQ_REFRESH,
                Intent(ctx, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_REFRESH_DATA),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 5 * 60 * 1000L, pi)
        } catch (e: Exception) { }
    }
}
