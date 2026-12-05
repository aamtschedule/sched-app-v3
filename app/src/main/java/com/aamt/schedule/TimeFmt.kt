package com.aamt.schedule

import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** One place for every time format in the app. Every clock time shows seconds. */
object TimeFmt {
    /** Minutes after midnight -> "9:00:00 AM". */
    fun clock(minutes: Int): String {
        val h = minutes / 60
        val h12 = if (h % 12 == 0) 12 else h % 12
        return String.format(Locale.US, "%d:%02d:00 %s", h12, minutes % 60, if (h >= 12) "PM" else "AM")
    }

    /** "3:42:10 PM" */
    fun clock(ms: Long): String = SimpleDateFormat("h:mm:ss a", Locale.getDefault()).format(Date(ms))

    /** "Dec 5 · 3:42:10 PM" */
    fun stamp(ms: Long): String = SimpleDateFormat("MMM d · h:mm:ss a", Locale.getDefault()).format(Date(ms))

    /** "Dec 5, 3:42:10 PM" */
    fun stampComma(ms: Long): String = SimpleDateFormat("MMM d, h:mm:ss a", Locale.getDefault()).format(Date(ms))

    /** "Fri 3:42:10 PM" */
    fun dayClock(ms: Long): String = SimpleDateFormat("EEE h:mm:ss a", Locale.getDefault()).format(Date(ms))

    /** "08:00" / "8:30" from the schedule data -> "8:00:00 AM". */
    fun clockFromHm(hm: String): String {
        val p = hm.split(":")
        val h = p.getOrNull(0)?.trim()?.toIntOrNull() ?: return hm
        val m = p.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        return clock(h * 60 + m)
    }

    /** Milliseconds since epoch of "minutes after midnight" on the day of [now]. */
    fun atMinute(now: Calendar, minutes: Int): Long = (now.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, minutes / 60); set(Calendar.MINUTE, minutes % 60)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** Base value for a Chronometer that counts DOWN to [targetMs] (needs setChronometerCountDown(true)). */
    fun chronoBase(targetMs: Long): Long = SystemClock.elapsedRealtime() + (targetMs - System.currentTimeMillis())

    /** Static "2h 05m 09s" text for places that cannot tick (notifications text, status lines). */
    fun words(totalSeconds: Long): String {
        val s = totalSeconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return when {
            h > 0 -> String.format(Locale.US, "%dh %02dm %02ds", h, m, sec)
            m > 0 -> String.format(Locale.US, "%dm %02ds", m, sec)
            else -> String.format(Locale.US, "%ds", sec)
        }
    }

    /** "20d 04h 12m 05s" */
    fun wordsDays(totalSeconds: Long): String {
        val s = totalSeconds.coerceAtLeast(0)
        val d = s / 86400
        return if (d > 0) String.format(Locale.US, "%dd %02dh %02dm %02ds", d, (s % 86400) / 3600, (s % 3600) / 60, s % 60)
        else words(s)
    }

    /**
     * Puts a live, per-second countdown into a Chronometer of a RemoteViews.
     * [format] must contain one %s, e.g. "NOW · %s LEFT".
     */
    fun countdown(v: RemoteViews, viewId: Int, targetMs: Long, format: String, color: Int? = null) {
        v.setViewVisibility(viewId, View.VISIBLE)
        v.setChronometerCountDown(viewId, true)
        v.setChronometer(viewId, chronoBase(targetMs), format, true)
        if (color != null) v.setTextColor(viewId, color)
    }

    fun stopCountdown(v: RemoteViews, viewId: Int) {
        v.setChronometer(viewId, SystemClock.elapsedRealtime(), "%s", false)
        v.setViewVisibility(viewId, View.GONE)
    }
}
