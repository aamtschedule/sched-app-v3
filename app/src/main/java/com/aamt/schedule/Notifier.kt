package com.aamt.schedule

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject

/** Posts a notification when the live schedule gains something new (task, event, exam, no-class). */
object Notifier {
    private const val CHANNEL = "updates"

    fun enabled(ctx: Context) = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getBoolean("notif_on", true)

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            val ch = NotificationChannel(CHANNEL, "Schedule updates", NotificationManager.IMPORTANCE_DEFAULT)
            ch.description = "New tasks, events, exams and class cancellations"
            nm.createNotificationChannel(ch)
        }
    }

    private fun s(o: JSONObject, k: String): String = if (o.has(k)) o.optString(k, "") else ""

    /** key -> message, for everything upcoming that is currently in the saved data. */
    private fun collect(ctx: Context): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        val today = ScheduleRepo.dateKey(java.util.Calendar.getInstance())
        val events = ScheduleRepo.rows(ctx, "events")
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            val type = s(e, "type")
            val date = if (type == "event") s(e, "eventDate") else s(e, "deadline")
            if (date.isNotEmpty() && date < today) continue
            val sid = s(e, "subjectId")
            val name = s(e, "name").ifEmpty { "Untitled" }
            val label = when (type) { "assignment" -> "New assignment"; "reminder" -> "New reminder"; "event" -> "New event"; else -> "New task" }
            val line = label + " · " + (if (sid.isNotEmpty()) "$sid: " else "") + name +
                (if (date.isNotEmpty()) " (" + ScheduleRepo.shortDate(date) + ")" else "")
            out["ev:" + s(e, "id")] = line
        }
        val closures = ScheduleRepo.rows(ctx, "dayClosures")
        for (i in 0 until closures.length()) {
            val c = closures.getJSONObject(i)
            val date = s(c, "date")
            val end = s(c, "endDate")
            if (date.isEmpty() || (if (end.isNotEmpty()) end else date) < today) continue
            val reason = s(c, "reason")
            out["cl:" + s(c, "id")] = "No classes · " + ScheduleRepo.shortDate(date) +
                (if (end.isNotEmpty() && end != date) " – " + ScheduleRepo.shortDate(end) else "") +
                (if (reason.isNotEmpty()) " · $reason" else "")
        }
        val cancels = ScheduleRepo.rows(ctx, "sessionCancellations")
        for (i in 0 until cancels.length()) {
            val c = cancels.getJSONObject(i)
            val date = s(c, "date")
            if (date.isEmpty() || date < today) continue
            out["cx:" + s(c, "id")] = "Class cancelled · " + ScheduleRepo.shortDate(date) + " · " + s(c, "sessionKey")
        }
        val exams = ScheduleRepo.rows(ctx, "examDates")
        for (i in 0 until exams.length()) {
            val x = exams.getJSONObject(i)
            val date = s(x, "date")
            if (date.isEmpty() || date < today) continue
            out["ex:" + s(x, "id")] = "Exam · " + s(x, "name").ifEmpty { s(x, "examType").ifEmpty { "Exam" } } +
                " (" + ScheduleRepo.shortDate(date) + ")"
        }
        return out
    }

    /** Compares with what was already known; the very first run just records a baseline. */
    @Synchronized
    fun check(ctx: Context) {
        val p = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
        val now = collect(ctx)
        val before = p.getString("seen_updates", null)
        val snap = JSONObject()
        for ((k, v) in now) snap.put(k, v)
        p.edit().putString("seen_updates", snap.toString()).apply()
        if (before == null || !enabled(ctx)) return
        val seen = try { JSONObject(before) } catch (e: Exception) { return }
        val fresh = now.filter { !seen.has(it.key) }.values.toList()
        if (fresh.isEmpty()) return
        post(ctx, fresh)
    }

    fun postPush(ctx: Context, title: String, body: String) {
        if (!enabled(ctx)) return
        post(ctx, listOf(if (body.isBlank()) title else "$title · $body"))
    }

    private fun post(ctx: Context, lines: List<String>) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        ensureChannel(ctx)
        val open = PendingIntent.getActivity(ctx, 77, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setColor(0xFF3A7BD5.toInt())
        if (lines.size == 1) {
            b.setContentTitle("AAMT Schedule").setContentText(lines[0])
                .setStyle(NotificationCompat.BigTextStyle().bigText(lines[0]))
        } else {
            val st = NotificationCompat.InboxStyle()
            for (l in lines.take(6)) st.addLine(l)
            if (lines.size > 6) st.setSummaryText("+${lines.size - 6} more")
            b.setContentTitle("AAMT Schedule · ${lines.size} new updates").setContentText(lines[0]).setStyle(st)
        }
        // own id range: 4242 belongs to the "AAMT Schedule - live" notification, which this must never replace
        try { NotificationManagerCompat.from(ctx).notify(5000 + (System.currentTimeMillis() % 100000).toInt(), b.setGroup("aamt_updates").build()) } catch (e: SecurityException) { }
    }
}
