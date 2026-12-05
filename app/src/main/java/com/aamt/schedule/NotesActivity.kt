package com.aamt.schedule

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Notes per subject, built into the schedule app.
 * Screen 0: subjects grid  ->  screen 1: that subject's notes  ->  screen 2: editor.
 * Everything autosaves to a private file, so nothing is lost when the app is closed.
 */
class NotesActivity : Activity() {

    private class Subj(val id: String, val desc: String, val color: Int, val other: Boolean)

    private val BG = Color.parseColor("#050A15")
    private val CARD = Color.parseColor("#0B1630")
    private val STROKE = Color.parseColor("#1B2A4A")
    private val MUTED = Color.parseColor("#9FB0CF")
    private val DIM = Color.parseColor("#6F82A6")
    private val INK = Color.parseColor("#0F1D38")
    private val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

    private lateinit var prefs: SharedPreferences
    private lateinit var holder: FrameLayout
    private var subjects = ArrayList<Subj>()
    private var screen = 0
    private var cur: Subj? = null
    private var curNote: JSONObject? = null
    private var query = ""
    private var editMode = false
    private val REQUEST_MODULE = 7314
    private var listBox: LinearLayout? = null
    private var saveStatus: TextView? = null
    private var counter: TextView? = null
    private var titleBox: EditText? = null
    private var bodyBox: EditText? = null
    private val handler = Handler(Looper.getMainLooper())
    private val saver = Runnable { flush() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun rounded(fill: Int, r: Int, stroke: Int = 0): GradientDrawable {
        val g = GradientDrawable()
        g.setColor(fill)
        g.cornerRadius = dp(r).toFloat()
        if (stroke != 0) g.setStroke(dp(1), stroke)
        return g
    }

    private fun tv(t: String, size: Float, color: Int, bold: Boolean = false): TextView {
        val v = TextView(this)
        v.text = t
        v.textSize = size
        v.setTextColor(color)
        if (bold) v.setTypeface(v.typeface, Typeface.BOLD)
        return v
    }

    private fun lp(w: Int, h: Int, weight: Float = 0f, l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(w, h, weight)
        p.setMargins(dp(l), dp(t), dp(r), dp(b))
        return p
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("prefs", Context.MODE_PRIVATE)
        window.statusBarColor = BG
        window.navigationBarColor = BG
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        holder = FrameLayout(this)
        holder.setBackgroundColor(BG)
        setContentView(holder)
        subjects = buildSubjects()
        handleIntent(intent, true)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        flush()
        handleIntent(intent, false)
    }

    private fun handleIntent(i: Intent?, first: Boolean) {
        if (i != null && i.action == Intent.ACTION_SEND) {
            val txt = i.getStringExtra(Intent.EXTRA_TEXT)
            if (!txt.isNullOrBlank()) {
                if (first) showGrid()
                importText(txt, null)
                return
            }
        }
        val want = i?.getStringExtra("subject") ?: ""
        val s = subjects.firstOrNull { it.id == want }
        if (s != null) openSubject(s) else showGrid()
    }

    override fun onPause() {
        flush()
        super.onPause()
    }

    override fun onStop() {
        flush()
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (screen) {
            2 -> leaveEditor()
            1 -> showGrid()
            else -> super.onBackPressed()
        }
    }

    // ------------------------------------------------------------------ data

    private fun buildSubjects(): ArrayList<Subj> {
        val map = LinkedHashMap<String, Subj>()
        val sem = prefs.getInt("sem", 2)
        val data = try { JSONObject(assets.open("schedule.json").bufferedReader().use { it.readText() }) } catch (e: Exception) { null }
        fun col(c: String?): Int = try { Color.parseColor(c) } catch (e: Exception) { Color.parseColor("#8099cc") }
        fun addSem(s: Int, other: Boolean) {
            if (data == null) return
            try {
                val cs = data.getJSONObject(s.toString()).getJSONArray("courses")
                for (i in 0 until cs.length()) {
                    val c = cs.getJSONObject(i)
                    val id = c.optString("id")
                    if (id.isNotEmpty() && !map.containsKey(id)) map[id] = Subj(id, c.optString("desc"), col(c.optString("color")), other)
                }
            } catch (e: Exception) { }
        }
        addSem(sem, false)
        try {
            val subs = ScheduleRepo.rows(this, "subjects")
            for (i in 0 until subs.length()) {
                val x = subs.getJSONObject(i)
                val id = if (x.has("courseId")) x.optString("courseId") else x.optString("id")
                if (id.isEmpty()) continue
                val old = map[id]
                val desc = if (x.optString("desc").isNotEmpty()) x.optString("desc") else (old?.desc ?: "")
                val color = if (x.optString("color").isNotEmpty()) col(x.optString("color")) else (old?.color ?: col(null))
                map[id] = Subj(id, desc, color, old?.other ?: false)
            }
        } catch (e: Exception) { }
        addSem(if (sem == 1) 2 else 1, true)
        map["GENERAL"] = Subj("GENERAL", "General notes", Color.parseColor("#f0a500"), false)
        return ArrayList(map.values)
    }

    private fun notesOf(id: String): JSONArray {
        val root = NotesStore.load(this)
        var a = root.optJSONArray(id)
        if (a == null) { a = JSONArray(); root.put(id, a) }
        return a
    }

    private fun prepend(id: String, n: JSONObject) {
        val old = notesOf(id)
        val fresh = JSONArray()
        fresh.put(n)
        for (i in 0 until old.length()) fresh.put(old.get(i))
        NotesStore.load(this).put(id, fresh)
    }

    private fun newNoteObj(title: String, body: String): JSONObject {
        val now = System.currentTimeMillis()
        return JSONObject().put("id", now.toString() + (Math.random() * 1000).toInt())
            .put("ts", now).put("created", now).put("title", title).put("body", body)
    }

    private fun titleOf(n: JSONObject): String {
        val t = n.optString("title").trim()
        if (t.isNotEmpty()) return t
        val first = n.optString("body").lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
        return first?.take(60) ?: "Untitled note"
    }

    private fun removeNote(id: String, noteId: String) {
        val a = notesOf(id)
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") == noteId) { a.remove(i); break }
    }

    private fun stamp(ms: Long): String = SimpleDateFormat("MMM d, yyyy · h:mm:ss a", Locale.getDefault()).format(Date(ms))

    private fun label(s: Subj) = s.id + (if (s.desc.isNotEmpty() && s.id != "GENERAL") " — " + s.desc else "")

    private fun flush() {
        handler.removeCallbacks(saver)
        NotesStore.save(this)
        saveStatus?.text = "Saved ✓"
    }

    private fun markDirty() {
        saveStatus?.text = "Saving…"
        handler.removeCallbacks(saver)
        handler.postDelayed(saver, 500)
    }

    // ------------------------------------------------------------------ share / import

    private val FOOT = Regex("\\s*—\\s*AAMT Schedule\\s*·\\s*(\\S+)\\s*$")
    private val SEP = "\n\n────────\n\n"

    private fun shareText(s: Subj, n: JSONObject): String {
        val sb = StringBuilder()
        sb.append(label(s)).append("\n")
        sb.append("AAMT Note: ").append(titleOf(n)).append("\n")
        sb.append("Created: ").append(stamp(n.optLong("created", n.optLong("ts")))).append("\n")
        sb.append("Updated: ").append(stamp(n.optLong("ts", n.optLong("created")))).append("\n\n")
        sb.append(n.optString("body").trim()).append("\n\n")
        sb.append("— AAMT Schedule · ").append(s.id)
        return sb.toString()
    }

    private fun send(text: String, subject: String) {
        val i = Intent(Intent.ACTION_SEND)
        i.type = "text/plain"
        i.putExtra(Intent.EXTRA_SUBJECT, subject)
        i.putExtra(Intent.EXTRA_TEXT, text)
        i.clipData = android.content.ClipData.newPlainText(subject, text)
        startActivity(Intent.createChooser(i, "Share note with classmates"))
    }

    private fun shareNote(s: Subj, n: JSONObject) {
        flush()
        if (titleOf(n) == "Untitled note" && n.optString("body").isBlank()) { toast("Nothing to share yet"); return }
        send(shareText(s, n), titleOf(n))
    }

    private fun shareAll(s: Subj) {
        flush()
        val a = notesOf(s.id)
        if (a.length() == 0) { toast("No notes to share"); return }
        val parts = ArrayList<String>()
        for (i in 0 until a.length()) parts.add(shareText(s, a.getJSONObject(i)))
        send(parts.joinToString(SEP), label(s) + " notes")
    }

    /** Returns (subjectId or "", title, body). Understands text shared from this app or any plain text. */
    private fun parseShared(chunk: String): Triple<String, String, String> {
        var t = chunk.trim()
        var sid = ""
        val m = FOOT.find(t)
        if (m != null) { sid = m.groupValues[1]; t = t.substring(0, m.range.first).trim() }
        val lines = t.lines().toMutableList()
        // Accept the legacy share header as well as the current dated format.
        if (lines.isNotEmpty() && lines[0].startsWith("📘")) lines.removeAt(0)
        if (sid.isNotEmpty() && lines.firstOrNull()?.startsWith(sid) == true) lines.removeAt(0)
        var title = ""
        if (lines.isNotEmpty() && (lines[0].startsWith("📝") || lines[0].startsWith("AAMT Note:"))) {
            title = lines.removeAt(0).removePrefix("📝").removePrefix("AAMT Note:").trim()
        }
        while (lines.firstOrNull()?.let { it.startsWith("Updated: ") || it.startsWith("Created: ") } == true) lines.removeAt(0)
        return Triple(sid, title, lines.joinToString("\n").trim())
    }

    private fun importText(raw: String, forced: Subj?) {
        val parsed = raw.split(SEP).map { it.trim() }.filter { it.isNotEmpty() }.map { parseShared(it) }
        if (parsed.isEmpty()) { toast("Nothing to import"); return }
        val sid = parsed.firstOrNull { it.first.isNotEmpty() }?.first ?: ""
        val target = forced ?: subjects.firstOrNull { it.id == sid }
        if (target != null) { doImport(target, parsed); return }
        val names = subjects.map { label(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Save shared note to…")
            .setItems(names) { _, w -> doImport(subjects[w], parsed) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun doImport(s: Subj, parsed: List<Triple<String, String, String>>) {
        for (p in parsed.reversed()) prepend(s.id, newNoteObj(p.second, p.third))
        flush()
        toast(if (parsed.size == 1) "Note added to ${s.id}" else "${parsed.size} notes added to ${s.id}")
        openSubject(s)
    }

    private fun pasteFromClipboard(s: Subj) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val txt = try { cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: "" } catch (e: Exception) { "" }
        if (txt.isBlank()) { toast("Copy a shared note first, then try again"); return }
        importText(txt, s)
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ screen 0: subjects

    private fun showGrid() {
        screen = 0
        cur = null
        curNote = null
        listBox = null; saveStatus = null; counter = null; titleBox = null; bodyBox = null
        holder.removeAllViews()
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(16), dp(18), dp(16), 0)

        val back = tv("←", 24f, Color.WHITE)
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        back.setPadding(0, 0, dp(14), 0)
        back.setOnClickListener { finish() }
        head.addView(back)
        val ttl = LinearLayout(this)
        ttl.orientation = LinearLayout.VERTICAL
        ttl.addView(tv("Notes", 26f, Color.WHITE, true))
        ttl.addView(tv("Tap a subject to open its notes", 12f, MUTED))
        head.addView(ttl)
        col.addView(head)

        val scroll = ScrollView(this)
        scroll.isVerticalScrollBarEnabled = false
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(0, dp(14), 0, dp(24))
        scroll.addView(box)
        col.addView(scroll, lp(MATCH, 0, 1f))

        val mine = subjects.filter { !it.other && it.id != "GENERAL" }
        val others = subjects.filter { it.other }
        box.addView(section("THIS SEMESTER"))
        addCards(box, mine)
        box.addView(section("GENERAL"))
        addCards(box, subjects.filter { it.id == "GENERAL" })
        if (others.isNotEmpty()) {
            box.addView(section("OTHER SEMESTER"))
            addCards(box, others)
        }
        holder.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    private fun section(t: String): TextView {
        val v = tv(t, 11f, DIM, true)
        v.letterSpacing = 0.1f
        v.setPadding(dp(2), dp(14), 0, dp(8))
        return v
    }

    private fun addCards(parent: LinearLayout, list: List<Subj>) {
        var i = 0
        while (i < list.size) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.addView(subjectCard(list[i]), lp(0, WRAP, 1f, 0, 0, 5, 10))
            if (i + 1 < list.size) row.addView(subjectCard(list[i + 1]), lp(0, WRAP, 1f, 5, 0, 0, 10))
            else row.addView(View(this), lp(0, 1, 1f, 5, 0, 0, 0))
            parent.addView(row, lp(MATCH, WRAP))
            i += 2
        }
    }

    private fun subjectCard(s: Subj): View {
        val notes = notesOf(s.id)
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = rounded(CARD, 16, STROKE)
        c.clipToOutline = true
        val bar = View(this)
        bar.setBackgroundColor(s.color)
        c.addView(bar, lp(MATCH, dp(4)))
        val body = LinearLayout(this)
        body.orientation = LinearLayout.VERTICAL
        body.setPadding(dp(12), dp(10), dp(12), dp(12))
        val code = tv(s.id, 15f, s.color, true)
        code.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        body.addView(code)
        val d = tv(s.desc, 12f, Color.WHITE)
        d.maxLines = 2
        d.minLines = 2
        d.ellipsize = TextUtils.TruncateAt.END
        body.addView(d)
        var last = 0L
        for (i in 0 until notes.length()) last = maxOf(last, notes.getJSONObject(i).optLong("ts"))
        val n = notes.length()
        val meta = if (n == 0) "No notes yet" else (if (n == 1) "1 note" else "$n notes") +
            " · " + SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(last))
        val m = tv(meta, 11f, if (n == 0) DIM else MUTED)
        m.setPadding(0, dp(6), 0, 0)
        body.addView(m)
        c.addView(body)
        c.setOnClickListener { openSubject(s) }
        return c
    }

    // ------------------------------------------------------------------ screen 1: a subject's notes

    private fun openSubject(s: Subj) {
        cur = s
        query = ""
        showSubject()
    }

    private fun showSubject() {
        screen = 1
        curNote = null
        editMode = false
        saveStatus = null; counter = null; titleBox = null; bodyBox = null
        val s = cur ?: return
        holder.removeAllViews()
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(16), dp(14), dp(16), 0)

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val back = tv("←", 24f, Color.WHITE)
        back.setPadding(0, 0, dp(14), dp(2))
        back.setOnClickListener { showGrid() }
        head.addView(back)
        val ttl = LinearLayout(this)
        ttl.orientation = LinearLayout.VERTICAL
        val code = tv(s.id, 20f, s.color, true)
        code.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        ttl.addView(code)
        if (s.desc.isNotEmpty()) {
            val d = tv(s.desc, 12f, MUTED)
            d.maxLines = 1
            d.ellipsize = TextUtils.TruncateAt.END
            ttl.addView(d)
        }
        head.addView(ttl, lp(0, WRAP, 1f))
        val more = tv("⋯", 26f, Color.WHITE)
        more.setPadding(dp(12), 0, dp(4), dp(6))
        more.setOnClickListener { subjectMenu(s) }
        head.addView(more)
        col.addView(head)

        val search = EditText(this)
        search.hint = "Search ${s.id} notes"
        search.setHintTextColor(DIM)
        search.setTextColor(Color.WHITE)
        search.textSize = 14f
        search.isSingleLine = true
        search.background = rounded(CARD, 12, STROKE)
        search.setPadding(dp(14), dp(10), dp(14), dp(10))
        search.setText(query)
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun afterTextChanged(e: Editable?) { query = e?.toString() ?: ""; rebuildList() }
        })
        col.addView(search, lp(MATCH, WRAP, 0f, 0, 12, 0, 8))
        val modules = LinearLayout(this)
        modules.orientation = LinearLayout.HORIZONTAL
        modules.gravity = Gravity.CENTER_VERTICAL
        modules.setPadding(dp(4), dp(7), dp(4), dp(7))
        val fileIcon = ImageView(this).apply {
            setImageResource(R.drawable.ic_file_module)
            contentDescription = "Subject files"
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
        }
        modules.addView(fileIcon)
        val fileLabel = tv("  ${moduleCount(s.id)} uploaded files  ·  Manage files", 11f, MUTED, true)
        modules.addView(fileLabel)
        modules.setOnClickListener { showModules(s) }
        col.addView(modules)

        val scroll = ScrollView(this)
        scroll.isVerticalScrollBarEnabled = false
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        scroll.addView(box)
        listBox = box
        col.addView(scroll, lp(MATCH, 0, 1f))
        holder.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))

        val fab = tv("＋  New note", 15f, INK, true)
        fab.gravity = Gravity.CENTER
        fab.background = rounded(s.color, 28)
        fab.setPadding(dp(22), dp(14), dp(22), dp(14))
        fab.elevation = dp(6).toFloat()
        fab.setOnClickListener { createAndOpen(s) }
        val fl = FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END)
        fl.setMargins(0, 0, dp(18), dp(20))
        holder.addView(fab, fl)
        rebuildList()
    }

    private fun subjectMenu(s: Subj) {
        AlertDialog.Builder(this)
            .setItems(arrayOf("Upload module / file", "Share all notes in ${s.id}", "Paste a shared note from clipboard", "View uploaded modules")) { _, w ->
                when (w) { 0 -> chooseModule(); 1 -> shareAll(s); 2 -> pasteFromClipboard(s); 3 -> showModules(s) }
            }.show()
    }

    private fun rebuildList() {
        val box = listBox ?: return
        val s = cur ?: return
        box.removeAllViews()
        val all = notesOf(s.id)
        val q = query.trim().lowercase()
        var shown = 0
        for (i in 0 until all.length()) {
            val n = all.getJSONObject(i)
            if (q.isNotEmpty() && !(n.optString("title").lowercase().contains(q) || n.optString("body").lowercase().contains(q))) continue
            shown++
            box.addView(noteCard(s, n), lp(MATCH, WRAP, 0f, 0, 0, 0, 8))
        }
        if (shown == 0) {
            val e = LinearLayout(this)
            e.orientation = LinearLayout.VERTICAL
            e.gravity = Gravity.CENTER
            e.setPadding(dp(20), dp(60), dp(20), 0)
            val mark = ImageView(this).apply {
                setImageResource(if (q.isEmpty()) R.drawable.ic_tool_notes else android.R.drawable.ic_menu_search)
                layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
            e.addView(mark)
            val t = tv(if (q.isEmpty()) "No notes for ${s.id} yet" else "No matching notes", 16f, Color.WHITE, true)
            t.gravity = Gravity.CENTER
            t.setPadding(0, dp(10), 0, dp(4))
            e.addView(t)
            val h = tv(if (q.isEmpty()) "Tap “New note” to start. Notes save automatically and you can share them with classmates." else "Try a different word.", 13f, MUTED)
            h.gravity = Gravity.CENTER
            e.addView(h)
            box.addView(e, lp(MATCH, WRAP))
        }
        box.addView(View(this), lp(MATCH, dp(90)))
    }

    private fun noteCard(s: Subj, n: JSONObject): View {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.background = rounded(CARD, 14, STROKE)
        card.setPadding(dp(14), dp(12), dp(8), dp(12))
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val t = tv(titleOf(n), 15f, Color.WHITE, true)
        t.maxLines = 1
        t.ellipsize = TextUtils.TruncateAt.END
        head.addView(t, lp(0, WRAP, 1f))
        val share = ImageView(this).apply {
            setImageResource(R.drawable.ic_share); contentDescription = "Share note"
            setPadding(dp(12), dp(8), dp(8), dp(8)); setColorFilter(s.color)
            setOnClickListener { shareNote(s, n) }
        }
        head.addView(share, LinearLayout.LayoutParams(dp(42), dp(42)))
        card.addView(head)
        val prev = n.optString("body").replace(Regex("\\s+"), " ").trim()
        if (prev.isNotEmpty() && prev != titleOf(n)) {
            val p = tv(prev, 13f, MUTED)
            p.maxLines = 2
            p.ellipsize = TextUtils.TruncateAt.END
            p.setPadding(0, dp(4), dp(8), 0)
            card.addView(p)
        }
        val f = tv(stamp(n.optLong("ts")), 11f, DIM)
        f.setPadding(0, dp(8), 0, 0)
        card.addView(f)
        card.setOnClickListener { curNote = n; showEditor() }
        card.setOnLongClickListener {
            AlertDialog.Builder(this).setTitle(titleOf(n))
                .setItems(arrayOf("Share", "Delete")) { _, w -> if (w == 0) shareNote(s, n) else confirmDelete(s, n) }
                .show()
            true
        }
        return card
    }

    private fun confirmDelete(s: Subj, n: JSONObject) {
        AlertDialog.Builder(this)
            .setTitle("Delete this note?")
            .setMessage(titleOf(n))
            .setPositiveButton("Delete") { _, _ ->
                removeNote(s.id, n.optString("id"))
                flush()
                if (screen == 2) { curNote = null; showSubject() } else rebuildList()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun moduleKey(subjectId: String) = "modules:$subjectId"

    private fun modulesOf(subjectId: String): JSONArray = NotesStore.load(this).optJSONArray(moduleKey(subjectId)) ?: JSONArray()
    private fun moduleCount(subjectId: String) = modulesOf(subjectId).length()

    private fun chooseModule() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        startActivityForResult(i, REQUEST_MODULE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_MODULE || resultCode != Activity.RESULT_OK || data == null) return
        val s = cur ?: return
        val uris = ArrayList<Uri>()
        data.data?.let { uris.add(it) }
        data.clipData?.let { clip -> for (i in 0 until clip.itemCount) uris.add(clip.getItemAt(i).uri) }
        val arr = modulesOf(s.id)
        for (uri in uris.distinct()) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) { }
            var name = uri.lastPathSegment ?: "Module"
            try { contentResolver.query(uri, null, null, null, null)?.use { c ->
                val ix = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (ix >= 0 && c.moveToFirst()) name = c.getString(ix) ?: name
            } } catch (_: Exception) { }
            arr.put(JSONObject().put("uri", uri.toString()).put("name", name).put("added", System.currentTimeMillis()))
        }
        NotesStore.load(this).put(moduleKey(s.id), arr)
        flush()
        showModules(s)
    }

    private fun showModules(s: Subj) {
        val arr = modulesOf(s.id)
        if (arr.length() == 0) {
            AlertDialog.Builder(this).setTitle("${s.id} files").setMessage("No modules uploaded yet.")
                .setPositiveButton("Upload") { _, _ -> chooseModule() }
                .setNegativeButton("Close", null).show()
            return
        }
        val names = Array(arr.length()) { i -> arr.optJSONObject(i)?.optString("name", "File") ?: "File" }
        AlertDialog.Builder(this).setTitle("${s.id} · uploaded files")
            .setItems(names) { _, which ->
                val item = arr.optJSONObject(which) ?: return@setItems
                val uri = Uri.parse(item.optString("uri"))
                AlertDialog.Builder(this).setTitle(item.optString("name"))
                    .setItems(arrayOf("Open", "Share", "Remove")) { _, action ->
                        when (action) {
                            0 -> try { startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, contentResolver.getType(uri) ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } catch (_: Exception) { toast("No app can open this file") }
                            1 -> { val send = Intent(Intent.ACTION_SEND).setType(contentResolver.getType(uri) ?: "*/*").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION); startActivity(Intent.createChooser(send, "Share module")) }
                            2 -> { arr.remove(which); NotesStore.load(this).put(moduleKey(s.id), arr); flush(); showModules(s) }
                        }
                    }.show()
            }.setPositiveButton("Upload more") { _, _ -> chooseModule() }
            .setNegativeButton("Close", null).show()
    }

    private fun createAndOpen(s: Subj) {
        val n = newNoteObj("", "")
        prepend(s.id, n)
        curNote = n
        editMode = true
        showEditor()
        titleBox?.requestFocus()
        titleBox?.postDelayed({
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(titleBox, InputMethodManager.SHOW_IMPLICIT)
        }, 150)
    }

    // ------------------------------------------------------------------ screen 2: editor

    private fun showEditor() {
        screen = 2
        val s = cur ?: return
        val n = curNote ?: return
        holder.removeAllViews()
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(16), dp(14), dp(12), dp(8))
        val back = tv("←", 24f, Color.WHITE)
        back.setPadding(0, 0, dp(14), dp(2))
        back.setOnClickListener { leaveEditor() }
        bar.addView(back)
        val code = tv(s.id, 16f, s.color, true)
        code.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        bar.addView(code, lp(0, WRAP, 1f))
        val st = tv("Saved ✓", 11f, DIM)
        saveStatus = st
        bar.addView(st)
        val edit = tv(if (editMode) "Done" else "Edit", 13f, s.color, true)
        edit.setPadding(dp(10), dp(8), dp(10), dp(8))
        edit.setOnClickListener {
            if (editMode) { flush(); editMode = false; showEditor() }
            else { editMode = true; showEditor(); titleBox?.requestFocus() }
        }
        bar.addView(edit)
        val sh = ImageView(this).apply {
            setImageResource(R.drawable.ic_share); contentDescription = "Share note"
            setPadding(dp(10), dp(8), dp(10), dp(8)); setColorFilter(s.color)
            setOnClickListener { flush(); shareNote(s, n) }
        }
        bar.addView(sh, LinearLayout.LayoutParams(dp(42), dp(42)))
        val del = ImageView(this).apply {
            setImageResource(R.drawable.ic_delete); contentDescription = "Delete note"
            setPadding(dp(10), dp(8), dp(10), dp(8)); setColorFilter(MUTED)
            setOnClickListener { confirmDelete(s, n) }
        }
        bar.addView(del, LinearLayout.LayoutParams(dp(42), dp(42)))
        col.addView(bar)

        val title = EditText(this)
        title.hint = "Title"
        title.setHintTextColor(DIM)
        title.setTextColor(Color.WHITE)
        title.textSize = 22f
        title.setTypeface(title.typeface, Typeface.BOLD)
        title.setBackgroundColor(Color.TRANSPARENT)
        title.setPadding(dp(18), dp(6), dp(18), dp(2))
        title.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        title.maxLines = 3
        title.setText(n.optString("title"))
        title.isEnabled = editMode
        title.isFocusable = editMode
        title.isFocusableInTouchMode = editMode
        titleBox = title
        col.addView(title, lp(MATCH, WRAP))

        val meta = tv("Edited " + stamp(n.optLong("ts")), 11f, DIM)
        meta.setPadding(dp(18), 0, dp(18), dp(8))
        col.addView(meta)
        val line = View(this)
        line.setBackgroundColor(STROKE)
        col.addView(line, lp(MATCH, 1, 0f, 18, 0, 18, 0))

        val body = EditText(this)
        body.hint = "Write your notes here…"
        body.setHintTextColor(DIM)
        body.setTextColor(Color.parseColor("#E6EEFF"))
        body.textSize = 16f
        body.setLineSpacing(dp(3).toFloat(), 1f)
        body.gravity = Gravity.TOP or Gravity.START
        body.setBackgroundColor(Color.TRANSPARENT)
        body.setPadding(dp(18), dp(12), dp(18), dp(12))
        body.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        body.setText(n.optString("body"))
        body.isEnabled = editMode
        body.isFocusable = editMode
        body.isFocusableInTouchMode = editMode
        bodyBox = body
        body.setOnTouchListener { view, event ->
            if (!editMode) return@setOnTouchListener false
            if (event.action == android.view.MotionEvent.ACTION_UP) {
                val edit = view as EditText
                val y = (event.y + edit.scrollY - edit.totalPaddingTop).toInt().coerceAtLeast(0)
                val line = edit.layout?.getLineForVertical(y) ?: -1
                if (line >= 0) {
                    val start = edit.layout.getLineStart(line)
                    val end = edit.layout.getLineEnd(line).coerceAtMost(edit.text.length)
                    val current = edit.text.substring(start, end)
                    val marker = when {
                        current.startsWith("☐ ") -> "☐ "
                        current.startsWith("☑ ") -> "☑ "
                        current.startsWith("[ ] ") -> "[ ] "
                        current.startsWith("[x] ", ignoreCase = true) -> "[x] "
                        else -> ""
                    }
                    if (marker.isNotEmpty() && event.x <= dp(52)) {
                        val replacement = when (marker) {
                            "☐ " -> "☑ "
                            "☑ " -> "☐ "
                            "[ ] " -> "[x] "
                            else -> "[ ] "
                        }
                        edit.text.replace(start, start + marker.length, replacement)
                        edit.setSelection((start + replacement.length).coerceAtMost(edit.text.length))
                        return@setOnTouchListener true
                    }
                }
            }
            false
        }
        col.addView(body, lp(MATCH, 0, 1f))

        val tools = LinearLayout(this)
        tools.orientation = LinearLayout.HORIZONTAL
        tools.visibility = if (editMode) View.VISIBLE else View.GONE
        tools.gravity = Gravity.CENTER_VERTICAL
        tools.setBackgroundColor(CARD)
        tools.setPadding(dp(10), dp(6), dp(14), dp(6))
        tools.addView(toolBtn("Checklist") { prefixLine("☐ ") })
        tools.addView(toolBtn("• Bullet") { prefixLine("• ") })
        val cnt = tv("", 11f, DIM)
        cnt.gravity = Gravity.END
        counter = cnt
        tools.addView(cnt, lp(0, WRAP, 1f))
        col.addView(tools, lp(MATCH, WRAP))
        holder.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))

        updateCounter()
        val w = object : TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun afterTextChanged(e: Editable?) {
                n.put("title", title.text.toString())
                n.put("body", body.text.toString())
                n.put("ts", System.currentTimeMillis())
                updateCounter()
                markDirty()
            }
        }
        if (editMode) {
            title.addTextChangedListener(w)
            body.addTextChangedListener(w)
        }
    }

    private fun toolBtn(t: String, onClick: () -> Unit): TextView {
        val b = tv(t, 13f, MUTED, true)
        b.setPadding(dp(10), dp(8), dp(12), dp(8))
        b.setOnClickListener { onClick() }
        return b
    }

    private fun prefixLine(prefix: String) {
        val body = bodyBox ?: return
        val txt = body.text.toString()
        val pos = body.selectionStart.coerceAtLeast(0)
        val ls = if (pos == 0) 0 else txt.lastIndexOf('\n', pos - 1) + 1
        body.text.insert(ls, prefix)
        body.requestFocus()
    }

    private fun updateCounter() {
        val words = bodyBox?.text?.toString()?.trim()?.split(Regex("\\s+"))?.count { it.isNotEmpty() } ?: 0
        counter?.text = if (words == 1) "1 word" else "$words words"
    }

    private fun leaveEditor() {
        val s = cur
        val n = curNote
        if (s != null && n != null && n.optString("title").isBlank() && n.optString("body").isBlank()) {
            removeNote(s.id, n.optString("id"))   // never keep an empty note
        }
        flush()
        showSubject()
    }
}
