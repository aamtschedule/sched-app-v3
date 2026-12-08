package com.aamt.schedule

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.text.style.ImageSpan
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Draws a vector icon vertically centred on the text line (used for checklist boxes). */
class IconSpan(d: Drawable, private val gap: Int) : ImageSpan(d, android.text.style.DynamicDrawableSpan.ALIGN_BOTTOM) {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
        drawable.bounds.width() + gap

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float,
                      top: Int, y: Int, bottom: Int, paint: Paint) {
        val d = drawable
        val fm = paint.fontMetricsInt
        val ty = y + (fm.ascent + fm.descent) / 2 - d.bounds.height() / 2
        canvas.save()
        canvas.translate(x, ty.toFloat())
        d.draw(canvas)
        canvas.restore()
    }
}

/** Own span types so the editor can find (and replace) exactly its highlight styling and nothing the keyboard added. */
class HlBg(c: Int) : android.text.style.BackgroundColorSpan(c)
class HlInk(c: Int) : android.text.style.ForegroundColorSpan(c)
class HlMark(c: Int) : android.text.style.ForegroundColorSpan(c)


/** H1/H2 style shared by the editor and read-only note page. */
class NoteHeadingSpan(private val factor: Float, private val color: Int) : android.text.style.MetricAffectingSpan() {
    override fun updateMeasureState(paint: android.text.TextPaint) {
        paint.textSize *= factor
        paint.isFakeBoldText = true
    }
    override fun updateDrawState(paint: android.text.TextPaint) {
        paint.textSize *= factor
        paint.isFakeBoldText = true
        paint.color = color
    }
}

/** Keeps Markdown syntax in the stored text without letting marker characters affect page layout. */
class NoteZeroWidthSpan : android.text.style.ReplacementSpan() {
    override fun getSize(paint: android.graphics.Paint, text: CharSequence, start: Int, end: Int,
                         fm: android.graphics.Paint.FontMetricsInt?): Int = 0
    override fun draw(canvas: android.graphics.Canvas, text: CharSequence, start: Int, end: Int,
                      x: Float, top: Int, y: Int, bottom: Int, paint: android.graphics.Paint) = Unit
}

/** A note as it travels between phones. */
data class SketchPack(val id: String, val png: String, val ink: String)

data class SharedNote(val uid: String, val title: String, val body: String,
                      val classDate: String, val created: Long, val edited: Long,
                      val author: String = "", val sketches: List<SketchPack> = emptyList(),
                      val canvasId: String = "")

data class SharedBundle(val subject: String, val subjectDesc: String, val notes: List<SharedNote>)

object NoteFormat {
    const val OFF = "[ ] "
    const val ON = "[x] "

    /** Older notes used the ballot-box characters. Store plain "[ ] " / "[x] " so every phone renders them the same. */
    fun normalize(body: String): String {
        if (body.isEmpty()) return body
        return body.split("\n").joinToString("\n") { l ->
            when {
                l.startsWith("\u2610 ") -> OFF + l.substring(2)
                l.startsWith("\u2611 ") -> ON + l.substring(2)
                l.startsWith("[X] ") -> ON + l.substring(4)
                else -> l
            }
        }
    }

    fun isCheck(line: String) = line.startsWith(OFF) || line.startsWith(ON)

    /** (checked, total) over the checklist lines. */
    fun progress(body: String): Pair<Int, Int> {
        var done = 0; var all = 0
        for (l in body.split("\n")) {
            if (l.startsWith(ON)) { done++; all++ } else if (l.startsWith(OFF)) all++
        }
        return Pair(done, all)
    }

    /** One-line preview text without list / heading markers. */
    fun plain(body: String): String =
        body.split("\n").joinToString(" ") { l ->
            l.removePrefix(OFF).removePrefix(ON).removePrefix("## ").removePrefix("# ").removePrefix("\u2022 ").trim()
        }.replace(HL, "$1").replace(Regex("\\s+"), " ").trim()

    /** ==highlighted text== */
    val HL = Regex("==(\\S(?:[^=\\n]*\\S)?)==")
}

object NoteDates {
    fun key(ms: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ms))
    fun today(): String = key(System.currentTimeMillis())

    fun parse(dk: String): Date? = try { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(dk) } catch (e: Exception) { null }

    /** "Friday, Dec 5, 2026" */
    fun pretty(dk: String): String = parse(dk)?.let { SimpleDateFormat("EEEE, MMM d, yyyy", Locale.getDefault()).format(it) } ?: dk

    /** "Today", "Yesterday" or "Fri, Dec 5" (year added when it is not this year). */
    fun group(dk: String): String {
        val d = parse(dk) ?: return dk
        val t = today()
        if (dk == t) return "Today"
        val y = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, -1) }.timeInMillis
        if (dk == key(y)) return "Yesterday"
        val sameYear = dk.take(4) == t.take(4)
        return SimpleDateFormat(if (sameYear) "EEE, MMM d" else "EEE, MMM d, yyyy", Locale.getDefault()).format(d)
    }
}

/** Everything about turning notes into shareable text / files and back. */
object NoteShare {
    const val MIME = "application/x-aamt-note"
    const val EXT = ".aamtnote"
    val SEP = "\n\n\u2500\u2500\u2500\u2500\u2500\u2500\u2500\u2500\n\n"

    private const val OLD_NOTE = "\uD83D\uDCDD"    // legacy header characters from very old shares
    private const val OLD_BOOK = "\uD83D\uDCD8"
    private val FOOT = Regex("\\s*\u2014\\s*AAMT Schedule\\s*\u00B7\\s*([^\\s\u00B7]+)" +
        "(?:\\s*\u00B7\\s*(\\d{4}-\\d{2}-\\d{2}))?(?:\\s*\u00B7\\s*#(\\S+))?\\s*$")

    // ---------------- file (.aamtnote) ----------------

    fun toJson(subject: String, desc: String, notes: List<SharedNote>): String {
        val arr = JSONArray()
        for (n in notes) {
            val o = JSONObject().put("uid", n.uid).put("title", n.title).put("body", n.body)
                .put("classDate", n.classDate).put("created", n.created).put("edited", n.edited).put("author", n.author)
            if (n.canvasId.isNotEmpty()) o.put("canvasId", n.canvasId)
            if (n.sketches.isNotEmpty()) {
                val sk = JSONArray()
                for (k in n.sketches) sk.put(JSONObject().put("id", k.id).put("png", k.png).put("ink", k.ink))
                o.put("sketches", sk)
            }
            arr.put(o)
        }
        return JSONObject().put("aamt", 2).put("kind", "notes").put("subject", subject)
            .put("subjectDesc", desc).put("sharedAt", System.currentTimeMillis()).put("notes", arr).toString()
    }

    fun fromJson(text: String): SharedBundle? {
        return try {
            val o = JSONObject(text.trim())
            if (o.optInt("aamt", 0) < 1) return null
            val a = o.optJSONArray("notes") ?: return null
            val out = ArrayList<SharedNote>()
            for (i in 0 until a.length()) {
                val x = a.getJSONObject(i)
                val edited = x.optLong("edited", System.currentTimeMillis())
                val created = x.optLong("created", edited)
                val packs = ArrayList<SketchPack>()
                val sk = x.optJSONArray("sketches")
                if (sk != null) for (k in 0 until sk.length()) {
                    val q = sk.optJSONObject(k) ?: continue
                    if (q.optString("id").isNotEmpty() && q.optString("png").isNotEmpty()) packs.add(SketchPack(q.optString("id"), q.optString("png"), q.optString("ink")))
                }
                out.add(SharedNote(x.optString("uid"), x.optString("title"), NoteFormat.normalize(x.optString("body")),
                    x.optString("classDate").ifEmpty { NoteDates.key(created) }, created, edited,
                    x.optString("author"), packs, x.optString("canvasId")))
            }
            SharedBundle(o.optString("subject"), o.optString("subjectDesc"), out)
        } catch (e: Exception) { null }
    }

    // ---------------- readable text ----------------

    fun toText(label: String, n: SharedNote, subjectId: String): String {
        val sb = StringBuilder()
        sb.append("AAMT Note: ").append(n.title.ifBlank { "Untitled note" }).append("\n")
        sb.append(label).append("\n")
        if (n.author.isNotBlank()) sb.append("From: ").append(n.author.trim()).append("\n")
        sb.append("Class date: ").append(NoteDates.pretty(n.classDate)).append("\n")
        sb.append("Last edited: ").append(TimeFmt.stamp(n.edited)).append("\n\n")
        sb.append(n.body.trim()).append("\n\n")
        sb.append("\u2014 AAMT Schedule \u00B7 ").append(subjectId).append(" \u00B7 ").append(n.classDate)
            .append(" \u00B7 #").append(n.uid)
        return sb.toString()
    }

    fun fromText(raw: String): SharedBundle {
        var subject = ""
        val notes = ArrayList<SharedNote>()
        for (chunk in raw.split(SEP).map { it.trim() }.filter { it.isNotEmpty() }) {
            var t = chunk
            var date = ""; var uid = ""; var author = ""
            val m = FOOT.find(t)
            if (m != null) {
                if (subject.isEmpty()) subject = m.groupValues[1]
                date = m.groupValues[2]; uid = m.groupValues[3]
                t = t.substring(0, m.range.first).trim()
            }
            var lines = t.lines().toMutableList()
            var title = ""
            val head = lines.take(4).indexOfFirst { it.startsWith("AAMT Note:") || it.startsWith(OLD_NOTE) }
            if (head >= 0) {
                title = lines[head].removePrefix("AAMT Note:").removePrefix(OLD_NOTE).trim()
                lines = lines.drop(head + 1).toMutableList()
            } else if (lines.isNotEmpty() && lines[0].startsWith(OLD_BOOK)) lines.removeAt(0)
            lines.take(5).firstOrNull { it.startsWith("From:") }?.let { author = it.removePrefix("From:").trim() }
            // header lines written by newer versions
            while (lines.isNotEmpty() && (lines[0].startsWith("From:") || lines[0].startsWith("Class date:") || lines[0].startsWith("Last edited:") ||
                        (subject.isNotEmpty() && (lines[0] == subject || lines[0].startsWith(subject + " \u2014 ")) && lines.size > 1))) lines.removeAt(0)
            val body = NoteFormat.normalize(lines.dropWhile { it.startsWith("From:") || it.startsWith("Class date:") || it.startsWith("Last edited:") || it.isBlank() }.joinToString("\n").trim())
            val now = System.currentTimeMillis()
            notes.add(SharedNote(uid, title, body, date.ifEmpty { NoteDates.key(now) }, now, now, author))
        }
        return SharedBundle(subject, "", notes)
    }

    /** Accepts a .aamtnote file's text or a text share. */
    fun parseAny(raw: String): SharedBundle = fromJson(raw) ?: fromText(raw)

    fun safeName(s: String): String = s.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().replace(Regex("\\s+"), "_").take(40)
}
