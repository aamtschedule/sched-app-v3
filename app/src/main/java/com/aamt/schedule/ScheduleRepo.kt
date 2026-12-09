package com.aamt.schedule

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.Calendar
import java.util.Locale

data class Cls(
    val key: String, val id: String, val desc: String, val color: Int,
    val room: String, val prof: String, val start: Int, val end: Int
)
data class Today(val classes: List<Cls>, val closure: String?, val cancelled: List<Cls> = emptyList())
data class ExamInfo(val phase: String, val name: String, val remaining: String, val atMs: Long = 0L)
data class TaskItem(val id: String, val title: String, val sub: String, val chip: String,
                    val chipColor: Int, val color: Int, val isEvent: Boolean)
data class ExamRow(val title: String, val sub: String, val remaining: String, val color: Int, val atMs: Long = 0L)

object ScheduleRepo {
    private const val PROJECT = "schedule-3f07b"
    private const val KEY = "AIzaSyDk3u5hfhqe-X76lbWqDX-HIJVvrCHW0"
    private const val SITE = "https://aamtschedule.github.io/AAMT_1-3/"
    private val fetchLock = Any()
    private val arrCache = ConcurrentHashMap<String, Pair<String, JSONArray>>()
    @Volatile private var schedCache: JSONObject? = null
    // Tasks are the highest-priority collection, so fetch them before the timetable metadata.
    private val COLS = listOf("events", "sessions", "subjects", "sessionCancellations", "dayClosures", "examDates")
    private val LAB = Regex("lab|hangar|workshop|fabrication|simulation", RegexOption.IGNORE_CASE)
    private val DAYS = arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")

    private fun JSONObject.s(k: String): String = if (has(k)) optString(k, "") else ""
    private fun firstNonEmpty(vararg v: String?): String = v.firstOrNull { !it.isNullOrEmpty() } ?: ""
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    private fun arr(ctx: Context, col: String): JSONArray {
        val raw = prefs(ctx).getString("c_$col", "[]") ?: "[]"
        val hit = arrCache[col]
        if (hit != null && hit.first == raw) return hit.second
        val a = try { JSONArray(raw) } catch (e: Exception) { JSONArray() }
        arrCache[col] = Pair(raw, a)
        return a
    }

    /** Saved copy of one Firestore collection (events, dayClosures, ...). */
    fun rows(ctx: Context, col: String): JSONArray = arr(ctx, col)

    /** The bundled timetable, parsed once. */
    private fun sched(ctx: Context): JSONObject {
        val c = schedCache
        if (c != null) return c
        val o = JSONObject(ctx.assets.open("schedule.json").bufferedReader().use { it.readText() })
        schedCache = o
        return o
    }

    // ---------- Firestore REST ----------
    private fun fv(v: JSONObject): Any? = when {
        v.has("stringValue") -> v.getString("stringValue")
        v.has("integerValue") -> v.getString("integerValue").toLong()
        v.has("doubleValue") -> v.getDouble("doubleValue")
        v.has("booleanValue") -> v.getBoolean("booleanValue")
        v.has("timestampValue") -> v.getString("timestampValue")
        v.has("mapValue") -> {
            val o = JSONObject()
            val f = v.getJSONObject("mapValue").optJSONObject("fields")
            if (f != null) for (k in f.keys()) { val x = fv(f.getJSONObject(k)); if (x != null) o.put(k, x) }
            o
        }
        v.has("arrayValue") -> {
            val a = JSONArray()
            val items = v.getJSONObject("arrayValue").optJSONArray("values")
            if (items != null) for (i in 0 until items.length()) { val x = fv(items.getJSONObject(i)); if (x != null) a.put(x) }
            a
        }
        else -> null
    }

    private class Res(val docs: JSONArray?, val code: Int, val retryAfterMs: Long = 0L, val detail: String = "")
    private data class HttpResult(val code: Int, val body: String, val retryAfterMs: Long = 0L)

    private fun httpDetailed(method: String, url: String, body: String?, bearer: String?,
                             type: String = "application/json"): HttpResult {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.setRequestProperty("Referer", SITE + "index.html")
            if (bearer != null) conn.setRequestProperty("Authorization", "Bearer $bearer")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", type)
                conn.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = conn.responseCode
            val st = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = st?.bufferedReader()?.use { it.readText() } ?: ""
            val retryHeader = conn.getHeaderField("Retry-After")
            val retryMs = retryHeader?.let { header ->
                header.toLongOrNull()?.times(1000L) ?: try {
                    (SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US).parse(header)?.time
                        ?: System.currentTimeMillis()) - System.currentTimeMillis()
                } catch (_: Exception) { 0L }
            }?.coerceAtLeast(0L) ?: 0L
            return HttpResult(code, text, retryMs)
        } finally { conn.disconnect() }
    }

    private fun http(method: String, url: String, body: String?, bearer: String?,
                     type: String = "application/json"): Pair<Int, String> {
        val r = httpDetailed(method, url, body, bearer, type)
        return Pair(r.code, r.body)
    }

    /** Reads one collection, following Firestore's page tokens so nothing is cut off. */
    private fun fetchCol(project: String, key: String, col: String, bearer: String?): Res {
        val out = JSONArray()
        var page = ""
        var guard = 0
        while (guard++ < 40) {
            var u = "https://firestore.googleapis.com/v1/projects/$project/databases/(default)/documents/$col?pageSize=300&key=$key"
            if (page.isNotEmpty()) u += "&pageToken=" + URLEncoder.encode(page, "UTF-8")
            val response = httpDetailed("GET", u, null, bearer)
            val code = response.code
            if (code != 200) return Res(null, code, response.retryAfterMs, response.body.take(1600))
            val root = JSONObject(response.body)
            val docs = root.optJSONArray("documents")
            if (docs != null) for (i in 0 until docs.length()) {
                val d = docs.getJSONObject(i)
                val o = JSONObject()
                val f = d.optJSONObject("fields")
                if (f != null) for (k in f.keys()) { val x = fv(f.getJSONObject(k)); if (x != null) o.put(k, x) }
                o.put("id", d.getString("name").substringAfterLast('/'))
                out.put(o)
            }
            page = root.optString("nextPageToken", "")
            if (page.isEmpty()) break
        }
        return Res(out, 200)
    }

    private fun errorSummary(body: String): String {
        if (body.isBlank()) return "No error details returned"
        return try {
            val root = JSONObject(body)
            val error = root.optJSONObject("error")
            val status = error?.optString("status", "") ?: ""
            val message = error?.optString("message", "") ?: ""
            listOf(status, message).filter { it.isNotBlank() }.joinToString(": ").ifBlank { body }
                .replace('\n', ' ').take(260)
        } catch (_: Exception) {
            body.replace('\n', ' ').replace('\r', ' ').take(260)
        }
    }

    /** Anonymous Firebase sign-in, only used when the database refuses key-only reads. */
    private fun anonToken(ctx: Context, key: String): String? {
        val p = prefs(ctx)
        val tok = p.getString("fb_tok", null)
        if (tok != null && System.currentTimeMillis() < p.getLong("fb_tok_exp", 0L) - 60000L) return tok
        fun save(id: String, rt: String, secs: Long) {
            p.edit().putString("fb_tok", id).putString("fb_rt", rt)
                .putLong("fb_tok_exp", System.currentTimeMillis() + secs * 1000L).apply()
        }
        try {
            val rt = p.getString("fb_rt", null)
            if (rt != null) {
                val r = http("POST", "https://securetoken.googleapis.com/v1/token?key=$key",
                    "grant_type=refresh_token&refresh_token=" + URLEncoder.encode(rt, "UTF-8"), null,
                    "application/x-www-form-urlencoded")
                if (r.first == 200) {
                    val o = JSONObject(r.second)
                    save(o.getString("id_token"), o.getString("refresh_token"), o.getString("expires_in").toLong())
                    return o.getString("id_token")
                }
            }
            val r2 = http("POST", "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$key",
                "{\"returnSecureToken\":true}", null)
            if (r2.first == 200) {
                val o = JSONObject(r2.second)
                save(o.getString("idToken"), o.getString("refreshToken"), o.getString("expiresIn").toLong())
                return o.getString("idToken")
            }
        } catch (e: Exception) { }
        return null
    }

    /** If the built-in Firebase key is rejected, read the current one from the live website. */
    private fun discoverConfig(): Pair<String, String>? {
        try {
            val html = http("GET", SITE + "index.html", null, null).second
            val sources = ArrayList<String>()
            sources.add(html)
            val re = Regex("<script[^>]+src=[\"']([^\"']+)[\"']")
            var n = 0
            for (m in re.findAll(html)) {
                if (n >= 8) break
                var src = m.groupValues[1]
                if (src.startsWith("//")) src = "https:$src"
                if (!src.startsWith("http")) src = SITE + src.removePrefix("./").removePrefix("/")
                else if (!src.contains("aamtschedule.github.io")) continue
                try { sources.add(http("GET", src, null, null).second); n++ } catch (e: Exception) { }
            }
            val keyRe = Regex("apiKey[\"']?\\s*[:=]\\s*[\"'](AIza[0-9A-Za-z_\\-]{20,})[\"']")
            val projRe = Regex("projectId[\"']?\\s*[:=]\\s*[\"']([A-Za-z0-9_\\-]+)[\"']")
            for (src in sources) {
                val k = keyRe.find(src)?.groupValues?.get(1)
                if (k != null) return Pair(k, projRe.find(src)?.groupValues?.get(1) ?: PROJECT)
            }
        } catch (e: Exception) { }
        return null
    }

    /** Downloads live schedule data. Network refreshes are throttled because widgets share this cache. */
    @Volatile var lastChanged = false
    // All app surfaces share this single cache. Pulling six full collections every
    // ten minutes multiplied reads across every installed device and exhausted the
    // project's free daily Firestore quota. Normal sync is now every 30 minutes;
    // explicit user refreshes may run once every 5 minutes.
    private const val MIN_FETCH_INTERVAL_MS = 30 * 60 * 1000L
    private const val MIN_FORCE_FETCH_INTERVAL_MS = 5 * 60 * 1000L
    private const val BASE_429_BACKOFF_MS = 15 * 60 * 1000L
    private const val MAX_429_BACKOFF_MS = 60 * 60 * 1000L

    fun fetchAll(ctx: Context, force: Boolean = false): Boolean {
        return synchronized(fetchLock) {
            val p = prefs(ctx)
            val now = System.currentTimeMillis()
            val cachedTaskSync = p.getBoolean("events_sync_ok", false)
            val retryAt = p.getLong("sync_retry_after", 0L)
            val lastAttempt = p.getLong("sync_attempt", 0L)

            // A manual refresh can bypass the normal 10-minute cache interval, but never a server 429 cooldown.
            if (now < retryAt) {
                lastChanged = false
                return@synchronized cachedTaskSync || p.getLong("sync_ok_time", 0L) > 0L
            }
            val minimumGap = if (force) MIN_FORCE_FETCH_INTERVAL_MS else MIN_FETCH_INTERVAL_MS
            if (lastAttempt > 0L && now - lastAttempt < minimumGap) {
                lastChanged = false
                return@synchronized cachedTaskSync || p.getLong("sync_ok_time", 0L) > 0L
            }
            p.edit().putLong("sync_attempt", now).apply()

            var key = p.getString("fb_key", null) ?: KEY
            var project = p.getString("fb_project", null) ?: PROJECT
            var useAuth = p.getBoolean("fb_auth", false)
            var discovered = false
            var okCount = 0
            var changed = false
            var lastErr = ""
            var lastErrorDetail = ""
            var got429 = false
            var retryAfterMs = 0L
            var eventsOk = false

            // Keep these reads sequential. The old parallel burst, repeated every 1.5 seconds,
            // could issue hundreds of Firestore requests per minute and trigger HTTP 429.
            for (col in COLS) {
                try {
                    var token: String? = if (useAuth) anonToken(ctx, key) else null
                    var r = fetchCol(project, key, col, token)
                    if ((r.code == 401 || r.code == 403) && token == null) {
                        token = anonToken(ctx, key)
                        if (token != null) {
                            r = fetchCol(project, key, col, token)
                            if (r.docs != null) {
                                useAuth = true
                                p.edit().putBoolean("fb_auth", true).apply()
                            }
                        }
                    }
                    if (r.docs == null && (r.code == 400 || r.code == 403 || r.code == 404) && !discovered) {
                        discovered = true
                        val cfg = discoverConfig()
                        if (cfg != null && (cfg.first != key || cfg.second != project)) {
                            key = cfg.first
                            project = cfg.second
                            p.edit().putString("fb_key", key).putString("fb_project", project).apply()
                            r = fetchCol(project, key, col, token)
                        }
                    }
                    val docs = r.docs
                    if (docs != null) {
                        val txt = docs.toString()
                        if (txt != p.getString("c_$col", null)) {
                            p.edit().putString("c_$col", txt).apply()
                            changed = true
                        }
                        okCount++
                        if (col == "events") eventsOk = true
                    } else {
                        lastErr = if (r.code == 429) "Server rate limit (429)" else "Sync failed (${r.code})"
                        lastErrorDetail = "$col: ${errorSummary(r.detail)}"
                        if (r.code == 429) {
                            got429 = true
                            retryAfterMs = maxOf(retryAfterMs, r.retryAfterMs)
                        }
                        if (col == "events") p.edit().putString("events_sync_msg", lastErr).apply()
                        // Stop immediately on a 429 instead of sending five more requests into the same limit.
                        if (r.code == 429) break
                    }
                } catch (e: Exception) {
                    lastErr = "Network error"
                    lastErrorDetail = "$col: ${e.javaClass.simpleName}: ${e.message ?: "No details"}".take(320)
                    if (col == "events") p.edit().putString("events_sync_msg", lastErr).apply()
                }
            }

            val completedAt = System.currentTimeMillis()
            val ed = p.edit()
                .putLong("sync_time", completedAt)
                .putBoolean("sync_ok", okCount == COLS.size)
                .putString("sync_msg", if (okCount in 1 until COLS.size) "Partly updated" else lastErr)
                .putString("sync_error_detail", lastErrorDetail)
            if (eventsOk) {
                ed.putBoolean("events_sync_ok", true)
                    .putLong("events_sync_ok_time", completedAt)
                    .putString("events_sync_msg", "")
            }
            if (okCount > 0) ed.putLong("sync_ok_time", completedAt)

            if (got429) {
                val failures = (p.getInt("sync_429_count", 0) + 1).coerceAtMost(4)
                val exponential = when (failures) {
                    1 -> BASE_429_BACKOFF_MS
                    2 -> BASE_429_BACKOFF_MS * 2L
                    else -> MAX_429_BACKOFF_MS
                }
                val delay = maxOf(exponential, retryAfterMs)
                ed.putInt("sync_429_count", failures)
                    .putLong("sync_retry_after", completedAt + delay)
                    .putString("sync_msg", "Server rate limit (429)")
                if (!eventsOk) ed.putString("events_sync_msg", "Server rate limit (429)")
            } else if (lastErr.isEmpty()) {
                ed.putInt("sync_429_count", 0).putLong("sync_retry_after", 0L)
            }
            ed.apply()
            lastChanged = changed
            // A failed refresh must not make previously downloaded task data disappear.
            okCount > 0 || p.getBoolean("events_sync_ok", false)
        }
    }

    /** One short line for the widget: when it last updated, or why it could not. */
    fun syncStatus(ctx: Context): String {
        val p = prefs(ctx)
        if (p.getBoolean("syncing", false)) return "Updating…"
        val f = SimpleDateFormat("MMM d, h:mm:ss a", Locale.getDefault())
        val okT = p.getLong("sync_ok_time", 0L)
        if (p.getLong("sync_time", 0L) == 0L) return "Not synced yet · use Refresh"
        if (p.getBoolean("sync_ok", false)) return "Updated " + f.format(Date(okT))
        val msg = p.getString("sync_msg", "") ?: ""
        val why = if (msg.isEmpty()) "Offline" else msg
        return if (okT == 0L) "$why · no saved data" else "$why · data from " + f.format(Date(okT))
    }

    // ---------- today's classes (mirrors getEffectiveCourses on the site) ----------
    fun dateKey(c: Calendar) = String.format(Locale.US, "%04d-%02d-%02d",
        c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))

    private fun dayOf(dk: String): Int {
        val p = dk.split("-")
        val c = Calendar.getInstance()
        c.set(p[0].toInt(), p[1].toInt() - 1, p[2].toInt())
        return c.get(Calendar.DAY_OF_WEEK)
    }

    private fun closureApplies(x: JSONObject, dk: String): Boolean {
        val date = x.s("date")
        if (date.isEmpty()) return false
        val rep = x.s("repeat")
        val end = x.s("endDate")
        if (rep == "range" && end.isNotEmpty()) return dk >= date && dk <= end
        if (date == dk) return true
        if (rep == "weekly" && dk >= date) {
            val until = x.s("repeatUntil")
            if (until.isEmpty() || dk <= until) return try { dayOf(date) == dayOf(dk) } catch (e: Exception) { false }
        }
        return false
    }

    fun today(ctx: Context, sem: Int, now: Calendar): Today {
        val data = sched(ctx)
        val base = data.getJSONObject(sem.toString()).getJSONArray("courses")
        val otherIds = HashSet<String>()
        val oc = data.getJSONObject(if (sem == 1) "2" else "1").getJSONArray("courses")
        for (i in 0 until oc.length()) otherIds.add(oc.getJSONObject(i).getString("id"))

        val dk = dateKey(now)
        val dayKey = DAYS[now.get(Calendar.DAY_OF_WEEK) - 1]
        val subjects = arr(ctx, "subjects")
        val sessions = arr(ctx, "sessions")

        // closure for today?
        val closures = arr(ctx, "dayClosures")
        for (i in 0 until closures.length()) {
            val x = closures.getJSONObject(i)
            if (closureApplies(x, dk)) return Today(emptyList(), firstNonEmpty(x.s("reason"), "No classes"))
        }

        fun meta(id: String): JSONObject? {
            for (i in 0 until subjects.length()) {
                val s = subjects.getJSONObject(i)
                if (firstNonEmpty(s.s("courseId"), s.s("id")) == id) return s
            }
            return null
        }
        fun baseCourse(id: String): JSONObject? {
            for (i in 0 until base.length()) { val c = base.getJSONObject(i); if (c.s("id") == id) return c }
            return null
        }
        fun make(key: String, id: String, room: String, sType: String, sH: Int, sM: Int, eH: Int, eM: Int): Cls? {
            val m = meta(id)
            if (m != null && m.optBoolean("noMoreClasses", false)) return null
            val b = baseCourse(id)
            val desc = firstNonEmpty(m?.s("desc"), b?.s("desc"), id)
            val color = try { Color.parseColor(firstNonEmpty(m?.s("color"), b?.s("color"), "#8099cc")) }
                        catch (e: Exception) { Color.parseColor("#8099cc") }
            val type = if (sType.isNotEmpty()) sType else if (LAB.containsMatchIn(room)) "lab" else "lecture"
            val mode = firstNonEmpty(m?.s("classMode"), "legacy")
            val instr = firstNonEmpty(m?.s("instructor"))
            val lec = firstNonEmpty(m?.s("instructorLecture"), m?.s("lectureInstructor"), instr)
            val lab = firstNonEmpty(m?.s("instructorLab"), m?.s("labInstructor"))
            val prof = if (mode == "standard" || type == "regular") instr else if (type == "lab") lab else lec
            return Cls(key, id, desc, color, room, prof, sH * 60 + sM, eH * 60 + eM)
        }

        val out = ArrayList<Cls>()

        // built-in timetable + overrides
        for (i in 0 until base.length()) {
            val c = base.getJSONObject(i)
            val slot = c.s("slotId")
            val o = if (slot.isEmpty()) null else
                (0 until sessions.length()).map { sessions.getJSONObject(it) }.firstOrNull { it.s("slotId") == slot }
            try {
                if (o == null) {
                    val days = c.getJSONArray("days")
                    var hit = false
                    for (d in 0 until days.length()) if (days.getString(d) == dayKey) hit = true
                    if (!hit) continue
                    make(slot, c.getString("id"), c.s("room"), "", c.getInt("startH"), c.getInt("startM"),
                        c.getInt("endH"), c.getInt("endM"))?.let { out.add(it) }
                } else {
                    if (o.optBoolean("hidden", false)) continue
                    val day = firstNonEmpty(o.s("day"), c.getJSONArray("days").getString(0))
                    if (day != dayKey) continue
                    val room = firstNonEmpty(o.s("room"), c.s("room"))
                    fun n(k: String, def: Int) = if (o.has(k)) o.getInt(k) else def
                    make(slot, c.getString("id"), room, o.s("sessionType"),
                        n("startH", c.getInt("startH")), n("startM", c.getInt("startM")),
                        n("endH", c.getInt("endH")), n("endM", c.getInt("endM")))?.let { out.add(it) }
                }
            } catch (e: Exception) { /* TBA or malformed */ }
        }

        // extra sessions added from the admin page
        for (j in 0 until sessions.length()) {
            val o = sessions.getJSONObject(j)
            if (o.s("slotId").isNotEmpty()) continue
            val cid = o.s("courseId")
            if (cid.isEmpty() || otherIds.contains(cid)) continue
            if (o.s("day") != dayKey) continue
            try {
                make(o.s("id"), cid, firstNonEmpty(o.s("room"), "TBA"), o.s("sessionType"),
                    o.getInt("startH"), o.getInt("startM"), o.getInt("endH"), o.getInt("endM"))?.let { out.add(it) }
            } catch (e: Exception) { }
        }

        // cancellations for today
        val cancels = arr(ctx, "sessionCancellations")
        val cancelled = HashSet<String>()
        for (i in 0 until cancels.length()) {
            val x = cancels.getJSONObject(i)
            if (x.s("date") == dk) cancelled.add(x.s("sessionKey"))
        }
        return Today(out.filter { it.key !in cancelled }.sortedBy { it.start }, null,
            out.filter { it.key in cancelled }.sortedBy { it.start })
    }

    // ---------- exam countdown (Prelim etc.) ----------
    fun nextExam(ctx: Context, sem: Int, now: Calendar): ExamInfo? {
        val ex = arr(ctx, "examDates")
        val list = ArrayList<Pair<Long, JSONObject>>()
        for (i in 0 until ex.length()) {
            val e = ex.getJSONObject(i)
            val date = e.s("date")
            if (date.isEmpty()) continue
            val semV = e.s("semester")
            if (semV.isNotEmpty() && semV.toIntOrNull() != sem) continue
            try {
                val dp = date.split("-")
                val tp = firstNonEmpty(e.s("time"), "08:00").split(":")
                val c = Calendar.getInstance()
                c.set(dp[0].toInt(), dp[1].toInt() - 1, dp[2].toInt(), tp[0].toInt(), tp.getOrElse(1) { "0" }.toInt(), 0)
                c.set(Calendar.MILLISECOND, 0)
                if (c.timeInMillis > now.timeInMillis) list.add(Pair(c.timeInMillis, e))
            } catch (e2: Exception) { }
        }
        if (list.isEmpty()) return null
        list.sortBy { it.first }
        val first = list[0]
        val phase = firstNonEmpty(first.second.s("examType"), "Exam")
        val same = list.count { firstNonEmpty(it.second.s("examType"), "Exam") == phase }
        val name = firstNonEmpty(first.second.s("name"), "$phase Examination") + (if (same > 1) " +${same - 1}" else "")
        val mins = ((first.first - now.timeInMillis) / 60000).toInt()
        val d = mins / 1440
        val h = (mins % 1440) / 60
        val m = mins % 60
        val rem = if (d > 0) String.format(Locale.US, "%dd %02dh %02dm", d, h, m)
                  else String.format(Locale.US, "%02dh %02dm", h, m)
        return ExamInfo(phase.uppercase(Locale.US), name, rem, first.first)
    }

    // ---------- tasks tab (assignments, bring/review, events) ----------
    val MONTHS = arrayOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    private fun dayNum(dk: String): Long {
        val p = dk.split("-")
        val c = Calendar.getInstance()
        c.set(p[0].toInt(), p[1].toInt() - 1, p[2].toInt(), 12, 0, 0)
        c.set(Calendar.MILLISECOND, 0)
        return Math.round(c.timeInMillis / 86400000.0)
    }

    fun shortDate(dk: String): String =
        try { val p = dk.split("-"); MONTHS[p[1].toInt() - 1] + " " + p[2].toInt() } catch (e: Exception) { dk }

    private fun taskDate(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) return ""
        // Firestore timestampValue / ISO dates may include a time and timezone.
        Regex("^(\\d{4}-\\d{2}-\\d{2})").find(value)?.let { return it.groupValues[1] }
        // Some older records store dates as epoch milliseconds or seconds.
        val number = value.toLongOrNull()
        if (number != null && number > 1000000000L) {
            val millis = if (number < 100000000000L) number * 1000L else number
            return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))
        }
        val patterns = listOf("M/d/yyyy", "MM/dd/yyyy", "d/M/yyyy", "dd/MM/yyyy")
        for (pattern in patterns) try {
            val f = SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
            val d = f.parse(value) ?: continue
            return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(d)
        } catch (_: Exception) { }
        return ""
    }

    fun tasks(ctx: Context, sem: Int, now: Calendar, done: Set<String>): List<TaskItem> {
        val data = sched(ctx)
        val base = data.getJSONObject(sem.toString()).getJSONArray("courses")
        val otherIds = HashSet<String>()
        val oc = data.getJSONObject(if (sem == 1) "2" else "1").getJSONArray("courses")
        for (i in 0 until oc.length()) otherIds.add(oc.getJSONObject(i).getString("id"))
        val subjects = arr(ctx, "subjects")
        val events = arr(ctx, "events")
        val today = dayNum(dateKey(now))

        fun colorOf(id: String): Int {
            var m: JSONObject? = null
            for (i in 0 until subjects.length()) {
                val x = subjects.getJSONObject(i)
                if (firstNonEmpty(x.s("courseId"), x.s("subjectId"), x.s("id")) == id) { m = x; break }
            }
            var b: JSONObject? = null
            for (i in 0 until base.length()) { val x = base.getJSONObject(i); if (x.s("id") == id) { b = x; break } }
            return try { Color.parseColor(firstNonEmpty(m?.s("color"), b?.s("color"), "#f0a500")) }
                   catch (e: Exception) { Color.parseColor("#f0a500") }
        }

        val tasks = ArrayList<Pair<Long, TaskItem>>()
        val evs = ArrayList<Pair<Long, TaskItem>>()
        for (i in 0 until events.length()) {
            val e = events.optJSONObject(i) ?: continue
            try {
                val sid = firstNonEmpty(e.s("subjectId"), e.s("courseId"), e.s("subject"), e.s("course"))
                // Only hide a record when its course is positively identified as belonging to the other semester.
                if (sid.isNotEmpty() && otherIds.contains(sid)) continue
                val type = firstNonEmpty(e.s("type"), e.s("taskType"), e.s("category"))
                    .trim().lowercase(Locale.US)
                val id = firstNonEmpty(e.s("id"), e.s("eventId"), "event_$i")
                val name = firstNonEmpty(e.s("name"), e.s("title"), e.s("taskName"), e.s("task"), e.s("description"), "Untitled task")
                val col = if (sid.isNotEmpty()) colorOf(sid) else Color.parseColor("#f0a500")
                val isEvent = type in setOf("event", "school event", "activity event")
                val typeName = when (type) {
                    "assignment", "homework", "quiz", "project" -> "Assignment"
                    "reminder", "bring", "review", "bring/review", "bring-review", "things to bring" -> "Bring / Review"
                    "event", "school event", "activity event" -> "Event"
                    "", "task", "todo", "to-do", "requirement", "activity" -> "Task"
                    else -> type.replaceFirstChar { it.uppercase() }
                }
                val rawDate = if (isEvent) firstNonEmpty(e.s("eventDate"), e.s("date"), e.s("startDate"))
                              else firstNonEmpty(e.s("deadline"), e.s("dueDate"), e.s("dateDue"), e.s("due"), e.s("date"))
                val date = taskDate(rawDate)
                val delta = if (date.isNotEmpty()) try { dayNum(date) - today } catch (_: Exception) { Long.MAX_VALUE } else Long.MAX_VALUE
                val description = firstNonEmpty(e.s("description"), e.s("details"))
                val sub = listOfNotNull(
                    sid.takeIf { it.isNotBlank() },
                    typeName,
                    if (date.isNotEmpty()) shortDate(date) else "No due date",
                    description.takeIf { it.isNotBlank() && it != name }
                ).joinToString(" · ")
                if (isEvent) {
                    if (date.isNotEmpty() && delta < 0) continue
                    val chip = if (date.isEmpty()) "No date" else if (delta == 0L) "Today" else if (delta == 1L) "Tomorrow" else if (delta == Long.MAX_VALUE) "No date" else "${delta}d"
                    evs.add(Pair(if (date.isEmpty()) Long.MAX_VALUE else delta,
                        TaskItem(id, name, sub, chip, Color.parseColor("#4cc38a"), col, true)))
                } else {
                    val status = e.s("status").trim().lowercase(Locale.US)
                    if (done.contains(id) || e.optBoolean("completed", false) || e.optBoolean("isCompleted", false) ||
                        status in setOf("completed", "complete", "done", "finished")) continue
                    val chip = when {
                        date.isEmpty() -> "No date"
                        delta < 0 -> "Overdue"
                        delta == 0L -> "Today"
                        delta == 1L -> "Tomorrow"
                        else -> "${delta}d"
                    }
                    val cc = Color.parseColor(when { delta < 0 -> "#ff5a5f"; delta == 0L -> "#f0a500"; else -> "#9fb0cf" })
                    tasks.add(Pair(if (date.isEmpty()) Long.MAX_VALUE else delta, TaskItem(id, name, sub, chip, cc, col, false)))
                }
            } catch (_: Exception) { }
        }
        tasks.sortBy { it.first }
        evs.sortBy { it.first }
        return tasks.map { it.second } + evs.map { it.second }
    }

    fun tasksEmptyMessage(ctx: Context): String {
        val p = prefs(ctx)
        if (p.getBoolean("events_sync_ok", false) || arr(ctx, "events").length() > 0) return "No pending tasks or events"
        val detail = p.getString("events_sync_msg", p.getString("sync_msg", "")) ?: ""
        val diagnostic = p.getString("sync_error_detail", "")?.takeIf { it.isNotBlank() }
        return when {
            detail.contains("429") -> "Server rate limit (429) · " + (diagnostic ?: "retrying automatically")
            detail.isNotBlank() -> detail + (diagnostic?.let { " · $it" } ?: " · retrying automatically")
            p.getLong("sync_attempt", 0L) > 0L -> "Task sync is pending · retrying automatically"
            else -> "Task data has not synced yet · tap Refresh"
        }
    }

    // ---------- exams tab ----------
    fun exams(ctx: Context, sem: Int, now: Calendar): List<ExamRow> {
        val ex = arr(ctx, "examDates")
        val list = ArrayList<Pair<Long, JSONObject>>()
        for (i in 0 until ex.length()) {
            val e = ex.getJSONObject(i)
            val date = e.s("date")
            if (date.isEmpty()) continue
            val semV = e.s("semester")
            if (semV.isNotEmpty() && semV.toIntOrNull() != sem) continue
            try {
                val dp = date.split("-")
                val tp = firstNonEmpty(e.s("time"), "08:00").split(":")
                val c = Calendar.getInstance()
                c.set(dp[0].toInt(), dp[1].toInt() - 1, dp[2].toInt(), tp[0].toInt(), tp.getOrElse(1) { "0" }.toInt(), 0)
                c.set(Calendar.MILLISECOND, 0)
                if (c.timeInMillis > now.timeInMillis) list.add(Pair(c.timeInMillis, e))
            } catch (e2: Exception) { }
        }
        list.sortBy { it.first }
        return list.map { (ms, e) ->
            val phase = firstNonEmpty(e.s("examType"), "Exam")
            val c = Calendar.getInstance(); c.timeInMillis = ms
            val h = c.get(Calendar.HOUR_OF_DAY)
            val h12 = if (h % 12 == 0) 12 else h % 12
            val whenText = MONTHS[c.get(Calendar.MONTH)] + " " + c.get(Calendar.DAY_OF_MONTH) + " · " +
                String.format(Locale.US, "%d:%02d:%02d %s", h12, c.get(Calendar.MINUTE), c.get(Calendar.SECOND), if (h >= 12) "PM" else "AM")
            val mins = ((ms - now.timeInMillis) / 60000).toInt()
            val rem = if (mins / 1440 > 0) String.format(Locale.US, "%dd %02dh", mins / 1440, (mins % 1440) / 60)
                      else String.format(Locale.US, "%02dh %02dm", mins / 60, mins % 60)
            val col = try { Color.parseColor(firstNonEmpty(e.s("color"), "#f0a500")) } catch (x: Exception) { Color.parseColor("#f0a500") }
            ExamRow(firstNonEmpty(e.s("name"), "$phase Examination"), phase.uppercase(Locale.US) + " · " + whenText, rem, col, ms)
        }
    }

    // ---------- calendar tab ----------
    class Marks(val items: Set<String>, val exams: Set<String>)

    fun calOf(dk: String): Calendar {
        val p = dk.split("-")
        val c = Calendar.getInstance()
        c.set(p[0].toInt(), p[1].toInt() - 1, p[2].toInt(), 12, 0, 0)
        return c
    }

    private fun clock12(m: Int): String = TimeFmt.clock(m)

    private fun otherSemIds(ctx: Context, sem: Int): Set<String> {
        val out = HashSet<String>()
        try {
            val data = sched(ctx)
            val oc = data.getJSONObject(if (sem == 1) "2" else "1").getJSONArray("courses")
            for (i in 0 until oc.length()) out.add(oc.getJSONObject(i).getString("id"))
        } catch (e: Exception) { }
        return out
    }

    fun marks(ctx: Context, sem: Int, done: Set<String>): Marks {
        val other = otherSemIds(ctx, sem)
        val items = HashSet<String>()
        val exams = HashSet<String>()
        val events = arr(ctx, "events")
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            val sid = firstNonEmpty(e.s("subjectId"), e.s("courseId"), e.s("subject"), e.s("course"))
            if (sid.isNotEmpty() && other.contains(sid)) continue
            val type = firstNonEmpty(e.s("type"), e.s("taskType")).trim().lowercase(Locale.US)
            val date = if (type == "event") taskDate(firstNonEmpty(e.s("eventDate"), e.s("date"), e.s("startDate")))
                       else taskDate(firstNonEmpty(e.s("deadline"), e.s("dueDate"), e.s("dateDue"), e.s("due"), e.s("date")))
            if (date.isNotEmpty() && (type == "event" || !done.contains(e.s("id")))) items.add(date)
        }
        val ex = arr(ctx, "examDates")
        for (i in 0 until ex.length()) {
            val e = ex.getJSONObject(i)
            val semV = e.s("semester")
            if (semV.isNotEmpty() && semV.toIntOrNull() != sem) continue
            if (e.s("date").isNotEmpty()) exams.add(e.s("date"))
        }
        return Marks(items, exams)
    }

    /** Per date: [tasks/assignments due, events, exams]. Done tasks are not counted. */
    fun dayCounts(ctx: Context, sem: Int, done: Set<String>): Map<String, IntArray> {
        val other = otherSemIds(ctx, sem)
        val out = HashMap<String, IntArray>()
        fun bump(dk: String, i: Int) { if (dk.isNotEmpty()) out.getOrPut(dk) { IntArray(3) }[i]++ }
        val events = arr(ctx, "events")
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            val sid = firstNonEmpty(e.s("subjectId"), e.s("courseId"), e.s("subject"), e.s("course"))
            if (sid.isNotEmpty() && other.contains(sid)) continue
            val type = firstNonEmpty(e.s("type"), e.s("taskType")).trim().lowercase(Locale.US)
            if (type == "event") bump(taskDate(firstNonEmpty(e.s("eventDate"), e.s("date"), e.s("startDate"))), 1)
            else if (!done.contains(e.s("id"))) bump(taskDate(firstNonEmpty(e.s("deadline"), e.s("dueDate"), e.s("dateDue"), e.s("due"), e.s("date"))), 0)
        }
        val ex = arr(ctx, "examDates")
        for (i in 0 until ex.length()) {
            val e = ex.getJSONObject(i)
            val semV = e.s("semester")
            if (semV.isNotEmpty() && semV.toIntOrNull() != sem) continue
            bump(e.s("date"), 2)
        }
        return out
    }

    /** Day number with one coloured dot per task (orange), event (blue) and exam (red) underneath. */
    fun dayCell(day: Int, counts: IntArray?, numColor: Int): CharSequence {
        val sb = android.text.SpannableStringBuilder(day.toString())
        sb.setSpan(android.text.style.ForegroundColorSpan(numColor), 0, sb.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append("\n")
        val from = sb.length
        val cols = intArrayOf(Color.parseColor("#F2590D"), Color.parseColor("#5B8CFF"), Color.parseColor("#FF5C5C"))
        var shown = 0
        if (counts != null) for (k in 0..2) for (n in 0 until counts[k]) {
            if (shown >= 4) break
            val a = sb.length
            sb.append("\u25CF")
            sb.setSpan(android.text.style.ForegroundColorSpan(cols[k]), a, sb.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            shown++
        }
        val total = counts?.sum() ?: 0
        if (total > 4) {
            val a = sb.length
            sb.append("+")
            sb.setSpan(android.text.style.ForegroundColorSpan(Color.parseColor("#9FB0CF")), a, sb.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (shown == 0) sb.append(" ")
        sb.setSpan(android.text.style.RelativeSizeSpan(0.55f), from, sb.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    /** Dates that have no classes (suspension, or every class of the day cancelled) -> reason. */
    fun closureMap(ctx: Context, sem: Int, dks: List<String>): Map<String, String> {
        val out = HashMap<String, String>()
        for (dk in dks) {
            val t = try { today(ctx, sem, calOf(dk)) } catch (e: Exception) { continue }
            if (t.closure != null) out[dk] = t.closure
            else if (t.classes.isEmpty() && t.cancelled.isNotEmpty()) out[dk] = "Classes cancelled"
        }
        return out
    }

    /** Everything happening on one date: classes, due tasks, events, exams. */
    fun dayLines(ctx: Context, sem: Int, cal: Calendar, done: Set<String>): List<String> {
        val out = ArrayList<String>()
        val dk = dateKey(cal)
        val t = today(ctx, sem, cal)
        if (t.closure != null) out.add("No classes · " + t.closure)
        else {
            for (c in t.classes) out.add(clock12(c.start) + "  " + c.id + (if (c.room.isNotEmpty()) " · " + c.room else ""))
            for (c in t.cancelled) out.add("Cancelled · " + clock12(c.start) + "  " + c.id)
        }
        val other = otherSemIds(ctx, sem)
        val events = arr(ctx, "events")
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            val sid = firstNonEmpty(e.s("subjectId"), e.s("courseId"), e.s("subject"), e.s("course"))
            if (sid.isNotEmpty() && other.contains(sid)) continue
            val type = firstNonEmpty(e.s("type"), e.s("taskType")).trim().lowercase(Locale.US)
            val name = firstNonEmpty(e.s("name"), e.s("title"), e.s("taskName"), e.s("task"), "Untitled")
            val date = if (type == "event") taskDate(firstNonEmpty(e.s("eventDate"), e.s("date"), e.s("startDate")))
                       else taskDate(firstNonEmpty(e.s("deadline"), e.s("dueDate"), e.s("dateDue"), e.s("due"), e.s("date")))
            if (type == "event") { if (date == dk) out.add("Event: $name") }
            else if (date == dk && !done.contains(e.s("id")))
                out.add("Due: $name" + (if (sid.isNotEmpty()) " ($sid)" else ""))
        }
        val ex = arr(ctx, "examDates")
        for (i in 0 until ex.length()) {
            val e = ex.getJSONObject(i)
            if (e.s("date") != dk) continue
            val semV = e.s("semester")
            if (semV.isNotEmpty() && semV.toIntOrNull() != sem) continue
            out.add("Exam: " + firstNonEmpty(e.s("name"), firstNonEmpty(e.s("examType"), "Exam")) + " · " + TimeFmt.clockFromHm(firstNonEmpty(e.s("time"), "08:00")))
        }
        if (out.isEmpty()) out.add("Nothing scheduled")
        return out
    }
}
