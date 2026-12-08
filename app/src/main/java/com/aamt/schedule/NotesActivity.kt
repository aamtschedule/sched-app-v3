package com.aamt.schedule

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextUtils
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.util.Linkify
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.Locale

/**
 * Notes + class modules per subject.
 *   screen 0  subjects
 *   screen 1  one subject: tab "Notes" / tab "Modules" (uploaded files)
 *   screen 2  one note: READ-ONLY by default, tap Edit to change it
 * Everything autosaves to private files, so nothing is lost when the app closes.
 */
class NotesActivity : Activity() {

    private class Subj(val id: String, val desc: String, val color: Int, val other: Boolean)
    private class SheetItem(val icon: Int, val title: String, val sub: String?, val tint: Int, val action: () -> Unit)

    private val BG = Color.parseColor("#050A15")
    private val CARD = Color.parseColor("#0B1630")
    private val CARD2 = Color.parseColor("#102043")
    private val STROKE = Color.parseColor("#1B2A4A")
    private val MUTED = Color.parseColor("#9FB0CF")
    private val DIM = Color.parseColor("#6F82A6")
    private val INK = Color.parseColor("#0F1D38")
    private val BODY = Color.parseColor("#E6EEFF")
    private val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT
    private val REQ_UPLOAD = 21
    private val REQ_IMPORT = 22
    private val REQ_BACKUP = 23
    private val REQ_RESTORE = 24
    private val REQ_SKETCH = 25
    private val REQ_UPLOAD_IMG = 26
    private val HL_BG = Color.parseColor("#FFD54A")

    private lateinit var prefs: SharedPreferences
    private lateinit var holder: FrameLayout
    private var subjects = ArrayList<Subj>()
    private var screen = 0
    private var cur: Subj? = null
    private var curNote: JSONObject? = null
    private var tab = 0                       // 0 notes, 1 modules, 2 images
    private var noteFilter = 0                // 0 all, 1 mine, 2 shared with me
    private val thumbs = android.util.LruCache<String, Bitmap>(60)
    private var editing = false
    private var query = ""
    private var listBox: LinearLayout? = null
    private var saveText: TextView? = null
    private var saveIcon: ImageView? = null
    private var counter: TextView? = null
    private var titleBox: EditText? = null
    private var bodyBox: EditText? = null
    private var readBody: TextView? = null
    private var busyEdit = false
    private var newlineAt = -1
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

    private fun ripple(v: View) {
        v.foreground = RippleDrawable(ColorStateList.valueOf(Color.parseColor("#22FFFFFF")), null, ColorDrawable(Color.WHITE))
    }

    /** Vector icon button/image. [size] is the glyph size; the touch target is size + 2 * pad. */
    private fun icon(res: Int, tint: Int, size: Int = 22, pad: Int = 9, desc: String = "", onClick: (() -> Unit)? = null): ImageView {
        val v = ImageView(this)
        v.setImageResource(res)
        v.setColorFilter(tint)
        v.contentDescription = desc
        v.scaleType = ImageView.ScaleType.FIT_CENTER
        v.setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
        v.layoutParams = LinearLayout.LayoutParams(dp(size + pad * 2), dp(size + pad * 2))
        if (onClick != null) { v.isClickable = true; v.setOnClickListener { onClick() }; ripple(v) }
        return v
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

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
        if (!prefs.getBoolean("backup_prompted", false) && !BackupStore.isSet(this)) {
            prefs.edit().putBoolean("backup_prompted", true).apply()
            handler.post { firstRunBackupPrompt() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        flush()
        handleIntent(intent, false)
    }

    private fun handleIntent(i: Intent?, first: Boolean) {
        if (i != null && (i.action == Intent.ACTION_SEND || i.action == Intent.ACTION_VIEW)) {
            val stream: Uri? = if (i.action == Intent.ACTION_VIEW) i.data else
                (if (android.os.Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                else @Suppress("DEPRECATION") i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            val txt = if (stream != null) readText(stream) else i.getStringExtra(Intent.EXTRA_TEXT)
            if (!txt.isNullOrBlank()) {
                if (first) showGrid()
                importRaw(txt, null)
                return
            }
            if (stream != null) { if (first) showGrid(); toast("That file is not an AAMT note"); return }
        }
        val want = i?.getStringExtra("subject") ?: ""
        val s = subjects.firstOrNull { it.id == want }
        if (s != null) openSubject(s) else showGrid()
    }

    private fun readText(uri: Uri): String? = try {
        contentResolver.openInputStream(uri)?.use { it.readBytes().take(8 * 1024 * 1024).toByteArray().toString(Charsets.UTF_8) }
    } catch (e: Exception) { null }

    override fun onPause() { flush(); super.onPause() }
    override fun onStop() {
        flush()
        if (BackupStore.isSet(this)) { val app = applicationContext; Thread { BackupStore.mirrorNow(app) }.start() }
        super.onStop()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (screen) {
            2 -> if (editing) leaveEditor() else { flush(); showSubject() }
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

    private fun newId(): String = System.currentTimeMillis().toString() + (Math.random() * 1000).toInt()

    private fun newNoteObj(title: String, body: String, classDate: String = NoteDates.today()): JSONObject {
        val now = System.currentTimeMillis()
        val id = newId()
        return JSONObject().put("id", id).put("uid", id).put("ts", now).put("created", now)
            .put("classDate", classDate).put("title", title).put("body", body)
    }

    private fun uidOf(n: JSONObject): String = n.optString("uid").ifEmpty { n.optString("id") }

    private fun classDateOf(n: JSONObject): String =
        n.optString("classDate").ifEmpty { NoteDates.key(n.optLong("created", n.optLong("ts"))) }

    private fun titleOf(n: JSONObject): String {
        val t = n.optString("title").trim()
        if (t.isNotEmpty()) return t
        val first = n.optString("body").lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }
        return first?.removePrefix("# ")?.removePrefix("## ")?.take(60) ?: "Untitled note"
    }

    private fun removeNote(id: String, noteId: String) {
        val a = notesOf(id)
        for (i in 0 until a.length()) if (a.getJSONObject(i).optString("id") == noteId) {
            val sk = a.getJSONObject(i).optJSONArray("sketches")
            if (sk != null) for (k in 0 until sk.length()) SketchStore.delete(this, sk.optString(k))
            a.remove(i); break
        }
    }

    private fun sketchIds(n: JSONObject): List<String> {
        val a = n.optJSONArray("sketches") ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until a.length()) { val id = a.optString(i); if (id.isNotEmpty() && SketchStore.exists(this, id)) out.add(id) }
        return out
    }

    private fun addSketchId(n: JSONObject, id: String) {
        val a = n.optJSONArray("sketches") ?: JSONArray().also { n.put("sketches", it) }
        for (i in 0 until a.length()) if (a.optString(i) == id) return
        a.put(id)
        n.put("ts", System.currentTimeMillis())
    }

    private fun dropSketchId(n: JSONObject, id: String) {
        val a = n.optJSONArray("sketches") ?: return
        val keep = JSONArray()
        for (i in 0 until a.length()) if (a.optString(i) != id) keep.put(a.optString(i))
        n.put("sketches", keep)
        n.put("ts", System.currentTimeMillis())
    }

    private fun isShared(n: JSONObject) = n.optBoolean("shared", false)

    private fun myName(): String = prefs.getString("my_name", "") ?: ""

    /** Asks once for the name classmates will see on notes you share. */
    private fun ensureName(then: () -> Unit) {
        if (prefs.contains("my_name")) { then(); return }
        val e = EditText(this)
        e.hint = "Your name"
        e.setSingleLine(true)
        e.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        AlertDialog.Builder(this).setTitle("Who should classmates see?")
            .setMessage("Your name is attached to the notes you share, so they know who wrote them.")
            .setView(e)
            .setPositiveButton("Save") { _, _ -> prefs.edit().putString("my_name", e.text.toString().trim()).apply(); then() }
            .setNegativeButton("Stay anonymous") { _, _ -> prefs.edit().putString("my_name", "").apply(); then() }
            .show()
    }

    private fun label(s: Subj) = s.id + (if (s.desc.isNotEmpty() && s.id != "GENERAL") " \u2014 " + s.desc else "")

    private fun flush() {
        handler.removeCallbacks(saver)
        NotesStore.save(this)
        setSaveState(false)
    }

    private fun markDirty() {
        setSaveState(true)
        handler.removeCallbacks(saver)
        handler.postDelayed(saver, 500)
    }

    private fun setSaveState(saving: Boolean) {
        saveText?.text = if (saving) "Saving\u2026" else "Saved"
        saveIcon?.visibility = if (saving) View.GONE else View.VISIBLE
    }

    // ------------------------------------------------------------------ bottom sheet + dialogs

    private fun sheet(title: String, items: List<SheetItem>) {
        val d = Dialog(this)
        d.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(10), dp(10), dp(10), dp(20))
        val g = GradientDrawable()
        g.setColor(CARD)
        val r = dp(22).toFloat()
        g.cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        g.setStroke(dp(1), STROKE)
        col.background = g
        val grip = View(this)
        grip.background = rounded(STROKE, 3)
        col.addView(grip, LinearLayout.LayoutParams(dp(38), dp(4)).also { it.gravity = Gravity.CENTER_HORIZONTAL; it.bottomMargin = dp(10) })
        if (title.isNotEmpty()) {
            val t = tv(title, 13f, MUTED, true)
            t.maxLines = 1
            t.ellipsize = TextUtils.TruncateAt.END
            t.setPadding(dp(10), 0, dp(10), dp(8))
            col.addView(t)
        }
        for (item in items) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.setPadding(dp(8), dp(10), dp(8), dp(10))
            ripple(row)
            val box = FrameLayout(this)
            box.background = rounded((item.tint and 0x00FFFFFF) or (0x26 shl 24), 12)
            val ic = ImageView(this)
            ic.setImageResource(item.icon)
            ic.setColorFilter(item.tint)
            box.addView(ic, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
            row.addView(box, LinearLayout.LayoutParams(dp(42), dp(42)))
            val txt = LinearLayout(this)
            txt.orientation = LinearLayout.VERTICAL
            txt.addView(tv(item.title, 15f, Color.WHITE, true))
            if (item.sub != null) txt.addView(tv(item.sub, 12f, MUTED))
            row.addView(txt, lp(0, WRAP, 1f, 12))
            val act = item.action
            row.setOnClickListener { d.dismiss(); act() }
            col.addView(row)
        }
        d.setContentView(col)
        d.window?.let { w ->
            w.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            w.setGravity(Gravity.BOTTOM)
        }
        d.show()
    }

    private fun confirm(title: String, msg: String, yes: String, onYes: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg)
            .setPositiveButton(yes) { _, _ -> onYes() }
            .setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ share / import

    private fun sharedOf(n: JSONObject, withSketches: Boolean = false): SharedNote {
        val packs = ArrayList<SketchPack>()
        if (withSketches) for (id in sketchIds(n)) SketchStore.pack(this, id)?.let { packs.add(SketchPack(id, it.first, it.second)) }
        return SharedNote(uidOf(n), n.optString("title").ifBlank { titleOf(n) }, n.optString("body"),
            classDateOf(n), n.optLong("created", n.optLong("ts")), n.optLong("ts"),
            n.optString("author").ifBlank { myName() }, packs, n.optString("canvasId"))
    }

    private fun send(text: String, subject: String) {
        val i = Intent(Intent.ACTION_SEND)
        i.type = "text/plain"
        i.putExtra(Intent.EXTRA_SUBJECT, subject)
        i.putExtra(Intent.EXTRA_TEXT, text)
        i.clipData = ClipData.newPlainText(subject, text)
        startActivity(Intent.createChooser(i, "Share"))
    }

    private fun noteText(s: Subj, n: JSONObject): String = NoteShare.toText(label(s), sharedOf(n), s.id)

    private fun shareNoteText(s: Subj, n: JSONObject) {
        if (!prefs.contains("my_name")) { ensureName { shareNoteText(s, n) }; return }
        flush()
        if (n.optString("title").isBlank() && n.optString("body").isBlank()) { toast("Nothing to share yet"); return }
        send(noteText(s, n), titleOf(n))
    }

    private fun shareFile(s: Subj, notes: List<JSONObject>) {
        if (!prefs.contains("my_name")) { ensureName { shareFile(s, notes) }; return }
        flush()
        if (notes.isEmpty()) { toast("No notes to share"); return }
        try {
            val dir = File(cacheDir, "share").apply { mkdirs() }
            dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3600_000L) it.delete() }
            val first = notes[0]
            val base = if (notes.size == 1) NoteShare.safeName(titleOf(first)).ifEmpty { "note" } else "${notes.size}_notes"
            val name = "${s.id}_${classDateOf(first)}_$base${NoteShare.EXT}"
            val f = File(dir, name)
            f.writeText(NoteShare.toJson(s.id, s.desc, notes.map { sharedOf(it, true) }))
            val uri = FileProvider.getUriForFile(this, packageName + ".files", f)
            val i = Intent(Intent.ACTION_SEND)
            i.type = NoteShare.MIME
            i.putExtra(Intent.EXTRA_STREAM, uri)
            i.putExtra(Intent.EXTRA_SUBJECT, if (notes.size == 1) titleOf(first) else "${s.id} notes")
            i.clipData = ClipData.newRawUri(name, uri)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Share note file"))
        } catch (e: Exception) { toast("Could not create the file") }
    }

    private fun copyText(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("AAMT note", text))
        toast("Copied")
    }

    private fun shareNoteSheet(s: Subj, n: JSONObject) {
        flush()
        if (n.optString("title").isBlank() && n.optString("body").isBlank()) { toast("Nothing to share yet"); return }
        sheet("Share \u201C${titleOf(n)}\u201D", listOf(
            SheetItem(R.drawable.ic_share, "Share as message", "Readable text with the class date, any chat app", s.color) { shareNoteText(s, n) },
            SheetItem(R.drawable.ic_file, "Share as note file", (if (sketchIds(n).isNotEmpty()) "Includes your drawings \u00B7 " else "") + "opens straight into AAMT Schedule", s.color) { shareFile(s, listOf(n)) },
            SheetItem(R.drawable.ic_copy, "Copy to clipboard", "Paste it anywhere", MUTED) { copyText(noteText(s, n)) }
        ))
    }

    private fun shareAllSheet(s: Subj) {
        flush()
        val all = (0 until notesOf(s.id).length()).map { notesOf(s.id).getJSONObject(it) }
        if (all.isEmpty()) { toast("No notes to share"); return }
        sheet("Share all ${s.id} notes", listOf(
            SheetItem(R.drawable.ic_share, "Share as message", "${all.size} notes as text", s.color) {
                send(all.joinToString(NoteShare.SEP) { noteText(s, it) }, label(s) + " notes") },
            SheetItem(R.drawable.ic_file, "Share as note file", "One file with all ${all.size} notes", s.color) { shareFile(s, all) }
        ))
    }

    private fun importSheet(s: Subj?) {
        sheet("Import notes", listOf(
            SheetItem(R.drawable.ic_download, "From a note file", "Pick a .aamtnote file you received", Color.parseColor("#5B8CFF")) { pickImportFile(s) },
            SheetItem(R.drawable.ic_copy, "From clipboard", "Paste a note a classmate sent as a message", Color.parseColor("#5B8CFF")) { importClipboard(s) }
        ))
    }

    private fun treeIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)

    private fun pickBackupFolder() {
        try { startActivityForResult(treeIntent(), REQ_BACKUP) } catch (e: Exception) { toast("No folder picker found") }
    }

    private fun pickRestoreFolder() {
        try { startActivityForResult(treeIntent(), REQ_RESTORE) } catch (e: Exception) { toast("No folder picker found") }
    }

    private fun backupSheet() {
        val blue = Color.parseColor("#5B8CFF")
        val items = ArrayList<SheetItem>()
        items.add(SheetItem(R.drawable.ic_backup, if (BackupStore.isSet(this)) "Change backup folder" else "Keep notes after uninstall",
            BackupStore.statusText(this), blue) { pickBackupFolder() })
        items.add(SheetItem(R.drawable.ic_download, "Restore from backup folder", "After reinstalling, pick the same folder", blue) { pickRestoreFolder() })
        if (BackupStore.isSet(this)) items.add(SheetItem(R.drawable.ic_upload, "Back up now", null, blue) {
            val app = applicationContext
            Thread { val ok = BackupStore.mirrorNow(app); runOnUiThread { toast(if (ok) "Backed up" else "Backup failed") } }.start()
        })
        sheet("Backup & restore", items)
    }

    private fun firstRunBackupPrompt() {
        AlertDialog.Builder(this)
            .setTitle("Keep your notes if you reinstall?")
            .setMessage("Android deletes an app's notes and files when it is uninstalled. Pick a folder (for example in Documents) and AAMT Schedule keeps a copy of your notes and modules there. After reinstalling, choose the same folder to get them back.")
            .setPositiveButton("Choose folder") { _, _ -> pickBackupFolder() }
            .setNeutralButton("Restore a backup") { _, _ -> pickRestoreFolder() }
            .setNegativeButton("Not now", null)
            .show()
    }

    private var importTarget: Subj? = null
    private fun pickImportFile(s: Subj?) {
        importTarget = s
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        startActivityForResult(i, REQ_IMPORT)
    }

    private fun importClipboard(s: Subj?) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val txt = try { cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString() ?: "" } catch (e: Exception) { "" }
        if (txt.isBlank()) { toast("Copy a shared note first, then try again"); return }
        importRaw(txt, s)
    }

    private fun importRaw(raw: String, forced: Subj?) {
        val b = NoteShare.parseAny(raw)
        if (b.notes.isEmpty() || b.notes.all { it.body.isBlank() && it.title.isBlank() }) { toast("Nothing to import"); return }
        val target = forced ?: subjects.firstOrNull { it.id == b.subject }
        if (target != null) { addShared(target, b.notes); return }
        val names = subjects.map { label(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Save shared note to\u2026")
            .setItems(names) { _, w -> addShared(subjects[w], b.notes) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun findByUid(subject: String, uid: String): JSONObject? {
        if (uid.isEmpty()) return null
        val a = notesOf(subject)
        for (i in 0 until a.length()) { val n = a.getJSONObject(i); if (uidOf(n) == uid) return n }
        return null
    }

    private fun addShared(s: Subj, notes: List<SharedNote>) {
        val dup = notes.count { findByUid(s.id, it.uid) != null }
        if (dup == 0) { doAdd(s, notes, false); return }
        AlertDialog.Builder(this)
            .setTitle(if (dup == 1) "You already have this note" else "$dup of ${notes.size} notes are already here")
            .setMessage("Replace your copy with the shared version, or keep both?")
            .setPositiveButton("Replace") { _, _ -> doAdd(s, notes, true) }
            .setNeutralButton("Keep both") { _, _ -> doAdd(s, notes, false) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Writes the drawings that came with a shared note onto this phone; returns their (possibly new) ids. */
    private fun unpackSketches(n: SharedNote): Pair<JSONArray, String> {
        val ids = JSONArray()
        var canvasId = ""
        for (k in n.sketches) {
            val id = if (SketchStore.exists(this, k.id)) newId() else k.id   // never share files between two notes
            if (SketchStore.unpack(this, id, k.png, k.ink)) {
                ids.put(id)
                if (k.id == n.canvasId) canvasId = id
            }
        }
        return Pair(ids, canvasId)
    }

    private fun doAdd(s: Subj, notes: List<SharedNote>, replace: Boolean) {
        for (n in notes.reversed()) {
            val ex = findByUid(s.id, n.uid)
            if (ex != null && replace) {
                ex.put("title", n.title).put("body", n.body).put("classDate", n.classDate).put("ts", n.edited)
                if (n.author.isNotBlank()) ex.put("author", n.author).put("shared", true)
                if (n.sketches.isNotEmpty()) {
                    for (old in sketchIds(ex)) SketchStore.delete(this, old)
                    val unpacked = unpackSketches(n)
                    ex.put("sketches", unpacked.first)
                    if (unpacked.second.isNotEmpty()) ex.put("canvasId", unpacked.second) else ex.remove("canvasId")
                }
            } else {
                val o = newNoteObj(n.title, n.body, n.classDate)
                o.put("created", n.created).put("ts", n.edited)
                if (n.uid.isNotEmpty() && ex == null) o.put("uid", n.uid)
                o.put("shared", true)
                if (n.author.isNotBlank()) o.put("author", n.author)
                if (n.sketches.isNotEmpty()) {
                    val unpacked = unpackSketches(n)
                    o.put("sketches", unpacked.first)
                    if (unpacked.second.isNotEmpty()) o.put("canvasId", unpacked.second)
                }
                prepend(s.id, o)
            }
        }
        flush()
        toast(if (notes.size == 1) "Note added to ${s.id}" else "${notes.size} notes added to ${s.id}")
        tab = 0
        openSubject(s)
    }

    // ------------------------------------------------------------------ modules (file upload)

    private fun pickModules(s: Subj) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "*/*"
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try { startActivityForResult(i, REQ_UPLOAD) } catch (e: ActivityNotFoundException) { toast("No file picker found") }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SKETCH) {
            val n = curNote ?: return
            val id = data?.getStringExtra("id") ?: return
            when (resultCode) {
                RESULT_OK -> addSketchId(n, id)
                RESULT_FIRST_USER -> dropSketchId(n, id)
                else -> return
            }
            flush()
            showNote()
            return
        }
        if (resultCode != RESULT_OK || data == null) return
        when (requestCode) {
            REQ_UPLOAD -> {
                val s = cur ?: return
                val uris = ArrayList<Uri>()
                data.data?.let { uris.add(it) }
                data.clipData?.let { cd -> for (k in 0 until cd.itemCount) cd.getItemAt(k).uri?.let { u -> if (!uris.contains(u)) uris.add(u) } }
                if (uris.isEmpty()) return
                val dlg = AlertDialog.Builder(this).setMessage(if (uris.size == 1) "Adding file\u2026" else "Adding ${uris.size} files\u2026")
                    .setCancelable(false).show()
                val app = applicationContext
                Thread {
                    var ok = 0
                    for (u in uris) if (ModulesStore.add(app, s.id, u) != null) ok++
                    runOnUiThread {
                        try { dlg.dismiss() } catch (e: Exception) { }
                        toast(when {
                            ok == uris.size && ok == 1 -> "Module added to ${s.id}"
                            ok == uris.size -> "$ok modules added to ${s.id}"
                            ok == 0 -> "Could not add the file (max ${ModulesStore.MAX_BYTES / 1048576} MB)"
                            else -> "$ok of ${uris.size} added (others too large or unreadable)"
                        })
                        tab = 1
                        if (screen == 1 && cur?.id == s.id) showSubject()
                    }
                }.start()
            }
            REQ_UPLOAD_IMG -> {
                val s = cur ?: return
                val uris = ArrayList<Uri>()
                data.data?.let { uris.add(it) }
                data.clipData?.let { cd -> for (k in 0 until cd.itemCount) cd.getItemAt(k).uri?.let { u -> if (!uris.contains(u)) uris.add(u) } }
                if (uris.isEmpty()) return
                val dlg = AlertDialog.Builder(this).setMessage(if (uris.size == 1) "Adding image\u2026" else "Adding ${uris.size} images\u2026")
                    .setCancelable(false).show()
                val app = applicationContext
                Thread {
                    var ok = 0
                    for (u in uris) if (ModulesStore.add(app, s.id, u) != null) ok++
                    runOnUiThread {
                        try { dlg.dismiss() } catch (e: Exception) { }
                        toast(if (ok == uris.size) "$ok image" + (if (ok == 1) "" else "s") + " added to ${s.id}" else "$ok of ${uris.size} added")
                        tab = 2
                        if (screen == 1 && cur?.id == s.id) showSubject()
                    }
                }.start()
            }
            REQ_BACKUP, REQ_RESTORE -> {
                val u = data.data ?: return
                try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: Exception) { }
                BackupStore.setTree(this, u)
                val app = applicationContext
                val restoring = requestCode == REQ_RESTORE
                val dlg = AlertDialog.Builder(this).setMessage(if (restoring) "Restoring\u2026" else "Backing up\u2026").setCancelable(false).show()
                Thread {
                    val r = if (restoring) BackupStore.restore(app, u) else null
                    val ok = BackupStore.mirrorNow(app)
                    runOnUiThread {
                        try { dlg.dismiss() } catch (e: Exception) { }
                        toast(when {
                            restoring && r == null -> "No AAMT backup found in that folder"
                            restoring -> "Restored ${r!!.first} notes and ${r.second} modules"
                            ok -> "Backup folder set. Your notes are saved there."
                            else -> "Could not write to that folder - pick another one"
                        })
                        if (screen == 0) showGrid()
                    }
                }.start()
            }
            REQ_IMPORT -> {
                val u = data.data ?: return
                val txt = readText(u)
                if (txt.isNullOrBlank()) { toast("Could not read that file"); return }
                importRaw(txt, importTarget)
            }
        }
    }

    private class Kind(val icon: Int, val label: String, val tint: Int)

    private fun kindOf(m: ModulesStore.Module): Kind {
        val ext = m.name.substringAfterLast('.', "").lowercase(Locale.US)
        return when {
            ext == "pdf" || m.mime == "application/pdf" -> Kind(R.drawable.ic_pdf, "PDF", Color.parseColor("#FF6B6B"))
            ext in listOf("doc", "docx", "odt", "rtf", "txt", "md") -> Kind(R.drawable.ic_doc, ext.uppercase(Locale.US), Color.parseColor("#5B8CFF"))
            ext in listOf("xls", "xlsx", "csv", "ods") -> Kind(R.drawable.ic_sheet, ext.uppercase(Locale.US), Color.parseColor("#3DDC97"))
            ext in listOf("ppt", "pptx", "odp", "key") -> Kind(R.drawable.ic_slides, ext.uppercase(Locale.US), Color.parseColor("#FF9F43"))
            m.mime.startsWith("image/") -> Kind(R.drawable.ic_image, ext.uppercase(Locale.US).ifEmpty { "IMG" }, Color.parseColor("#C084FC"))
            else -> Kind(R.drawable.ic_file, ext.uppercase(Locale.US).ifEmpty { "FILE" }, MUTED)
        }
    }

    private fun openModule(m: ModulesStore.Module) {
        val s = cur
        if (s != null && (ModulesStore.isPdf(m) || ModulesStore.isImage(m))) {
            val ids = if (ModulesStore.isImage(m)) ModulesStore.list(this, s.id).filter { ModulesStore.isImage(it) }.map { it.id } else listOf(m.id)
            startActivity(Intent(this, ViewerActivity::class.java).putExtra("subject", s.id)
                .putExtra("ids", ids.toTypedArray()).putExtra("index", ids.indexOf(m.id).coerceAtLeast(0)))
            return
        }
        openModuleExternal(m)
    }

    private fun openModuleExternal(m: ModulesStore.Module) {
        try {
            val uri = ModulesStore.uriOf(this, m)
            val i = Intent(Intent.ACTION_VIEW)
            i.setDataAndType(uri, m.mime.ifEmpty { "*/*" })
            i.clipData = ClipData.newRawUri(m.name, uri)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, m.name))
        } catch (e: Exception) { toast("No app can open this file") }
    }

    private fun shareModule(m: ModulesStore.Module) {
        try {
            val uri = ModulesStore.uriOf(this, m)
            val i = Intent(Intent.ACTION_SEND)
            i.type = m.mime.ifEmpty { "*/*" }
            i.putExtra(Intent.EXTRA_STREAM, uri)
            i.putExtra(Intent.EXTRA_SUBJECT, m.name)
            i.clipData = ClipData.newRawUri(m.name, uri)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Share ${m.name}"))
        } catch (e: Exception) { toast("Could not share this file") }
    }

    private fun moduleMenu(s: Subj, m: ModulesStore.Module) {
        sheet(m.name, listOf(
            SheetItem(R.drawable.ic_file, "Open", kindOf(m).label + " \u00B7 " + ModulesStore.sizeText(m.size) +
                (if (ModulesStore.isPdf(m)) " \u00B7 highlight & draw inside the app" else ""), s.color) { openModule(m) },
            SheetItem(R.drawable.ic_link, "Open in another app", null, MUTED) { openModuleExternal(m) },
            SheetItem(R.drawable.ic_share, "Share file", "Send it to a classmate", s.color) { shareModule(m) },
            SheetItem(R.drawable.ic_edit, "Rename", null, MUTED) { renameModule(s, m) },
            SheetItem(R.drawable.ic_trash, "Delete", "Removes it from this phone", Color.parseColor("#FF6B6B")) {
                confirm("Delete this module?", m.name, "Delete") { ModulesStore.remove(this, s.id, m.id); showSubject() } }
        ))
    }

    private fun renameModule(s: Subj, m: ModulesStore.Module) {
        val e = EditText(this)
        e.setText(m.name)
        e.setSingleLine(true)
        e.setSelection(0, m.name.length)
        AlertDialog.Builder(this).setTitle("Rename module").setView(e)
            .setPositiveButton("Save") { _, _ ->
                val n = e.text.toString().trim()
                if (n.isNotEmpty()) { ModulesStore.rename(this, s.id, m.id, n); showSubject() }
            }.setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ screen 0: subjects

    private fun showGrid() {
        screen = 0
        cur = null
        curNote = null
        editing = false
        listBox = null; saveText = null; saveIcon = null; counter = null; titleBox = null; bodyBox = null; readBody = null
        holder.removeAllViews()
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(16), dp(12), dp(16), 0)

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(icon(R.drawable.ic_back, Color.WHITE, 24, 8, "Back") { finish() })
        val ttl = LinearLayout(this)
        ttl.orientation = LinearLayout.VERTICAL
        ttl.addView(tv("Notes & modules", 24f, Color.WHITE, true))
        ttl.addView(tv("Pick a subject", 12f, MUTED))
        head.addView(ttl, lp(0, WRAP, 1f, 4))
        head.addView(icon(R.drawable.ic_backup, Color.WHITE, 22, 9, "Backup") { backupSheet() })
        head.addView(icon(R.drawable.ic_download, Color.WHITE, 22, 9, "Import notes") { importSheet(null) })
        col.addView(head)

        val scroll = ScrollView(this)
        scroll.isVerticalScrollBarEnabled = false
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(0, dp(8), 0, dp(24))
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

    private fun countChip(res: Int, n: Int, tint: Int): View {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        val c = if (n == 0) DIM else tint
        r.addView(icon(res, c, 13, 0), LinearLayout.LayoutParams(dp(13), dp(13)))
        r.addView(tv(n.toString(), 12f, if (n == 0) DIM else MUTED, true), lp(WRAP, WRAP, 0f, 4, 0, 12, 0))
        return r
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
        val meta = LinearLayout(this)
        meta.orientation = LinearLayout.HORIZONTAL
        meta.setPadding(0, dp(8), 0, 0)
        meta.addView(countChip(R.drawable.ic_note, notes.length(), s.color))
        meta.addView(countChip(R.drawable.ic_folder, ModulesStore.count(this, s.id), s.color))
        body.addView(meta)
        c.addView(body)
        ripple(c)
        c.setOnClickListener { tab = 0; openSubject(s) }
        return c
    }

    // ------------------------------------------------------------------ screen 1: a subject (notes / modules)

    private fun openSubject(s: Subj) {
        cur = s
        query = ""
        showSubject()
    }

    private fun showSubject() {
        screen = 1
        curNote = null
        editing = false
        saveText = null; saveIcon = null; counter = null; titleBox = null; bodyBox = null; readBody = null
        val s = cur ?: return
        holder.removeAllViews()
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(16), dp(10), dp(16), 0)

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.addView(icon(R.drawable.ic_back, Color.WHITE, 24, 8, "Back") { showGrid() })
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
        head.addView(ttl, lp(0, WRAP, 1f, 4))
        head.addView(icon(R.drawable.ic_more, Color.WHITE, 22, 9, "More") { subjectMenu(s) })
        col.addView(head)

        // segmented tabs
        val nNotes = notesOf(s.id).length()
        val allMods = ModulesStore.list(this, s.id)
        val nImgs = allMods.count { ModulesStore.isImage(it) }
        val nMods = allMods.size - nImgs
        val seg = LinearLayout(this)
        seg.orientation = LinearLayout.HORIZONTAL
        seg.background = rounded(CARD, 14, STROKE)
        seg.setPadding(dp(4), dp(4), dp(4), dp(4))
        fun segBtn(i: Int, res: Int, text: String) {
            val on = tab == i
            val b = LinearLayout(this)
            b.orientation = LinearLayout.HORIZONTAL
            b.gravity = Gravity.CENTER
            b.setPadding(dp(6), dp(9), dp(6), dp(9))
            if (on) b.background = rounded(s.color, 11)
            val c = if (on) INK else MUTED
            b.addView(icon(res, c, 16, 0), LinearLayout.LayoutParams(dp(16), dp(16)))
            b.addView(tv(text, 12f, c, true).also { it.maxLines = 1 }, lp(WRAP, WRAP, 0f, 5, 0, 0, 0))
            b.setOnClickListener { if (tab != i) { tab = i; query = ""; showSubject() } }
            seg.addView(b, lp(0, WRAP, 1f))
        }
        segBtn(0, R.drawable.ic_note, "Notes ($nNotes)")
        segBtn(1, R.drawable.ic_folder, "Modules ($nMods)")
        segBtn(2, R.drawable.ic_image, "Images ($nImgs)")
        col.addView(seg, lp(MATCH, WRAP, 0f, 0, 10, 0, 0))

        if (tab == 0) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.background = rounded(CARD, 12, STROKE)
            row.setPadding(dp(10), 0, dp(12), 0)
            row.addView(icon(R.drawable.ic_search, DIM, 18, 0), LinearLayout.LayoutParams(dp(18), dp(18)))
            val search = EditText(this)
            search.hint = "Search ${s.id} notes"
            search.setHintTextColor(DIM)
            search.setTextColor(Color.WHITE)
            search.textSize = 14f
            search.isSingleLine = true
            search.setBackgroundColor(Color.TRANSPARENT)
            search.setPadding(dp(10), dp(10), 0, dp(10))
            search.setText(query)
            search.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
                override fun afterTextChanged(e: Editable?) { query = e?.toString() ?: ""; rebuildList() }
            })
            row.addView(search, lp(0, WRAP, 1f))
            col.addView(row, lp(MATCH, WRAP, 0f, 0, 10, 0, 6))
        } else {
            col.addView(View(this), lp(MATCH, dp(10)))
        }

        val scroll = ScrollView(this)
        scroll.isVerticalScrollBarEnabled = false
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        scroll.addView(box)
        listBox = box
        col.addView(scroll, lp(MATCH, 0, 1f))
        holder.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))

        val fab = LinearLayout(this)
        fab.orientation = LinearLayout.HORIZONTAL
        fab.gravity = Gravity.CENTER_VERTICAL
        fab.background = rounded(s.color, 28)
        fab.setPadding(dp(18), dp(13), dp(22), dp(13))
        fab.elevation = dp(6).toFloat()
        fab.addView(icon(if (tab == 0) R.drawable.ic_add else R.drawable.ic_upload, INK, 20, 0), LinearLayout.LayoutParams(dp(20), dp(20)))
        fab.addView(tv(when (tab) { 0 -> "New note"; 1 -> "Upload module"; else -> "Add images" }, 15f, INK, true), lp(WRAP, WRAP, 0f, 8, 0, 0, 0))
        fab.setOnClickListener { when (tab) { 0 -> createAndOpen(s); 1 -> pickModules(s); else -> pickImages(s) } }
        val fl = FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END)
        fl.setMargins(0, 0, dp(18), dp(20))
        holder.addView(fab, fl)
        rebuildList()
    }

    private fun subjectMenu(s: Subj) {
        sheet(s.id, listOf(
            SheetItem(R.drawable.ic_share, "Share all notes", "As a message or one note file", s.color) { shareAllSheet(s) },
            SheetItem(R.drawable.ic_download, "Import notes", "From a note file or the clipboard", s.color) { importSheet(s) },
            SheetItem(R.drawable.ic_upload, "Upload a module", "PDF, slides, docs\u2026", s.color) { pickModules(s) },
            SheetItem(R.drawable.ic_image, "Add images", "Photos of the board, handouts, slides", s.color) { pickImages(s) }
        ))
    }

    private fun emptyState(res: Int, title: String, hint: String): View {
        val e = LinearLayout(this)
        e.orientation = LinearLayout.VERTICAL
        e.gravity = Gravity.CENTER
        e.setPadding(dp(24), dp(56), dp(24), 0)
        e.addView(icon(res, DIM, 40, 0), LinearLayout.LayoutParams(dp(40), dp(40)))
        val t = tv(title, 16f, Color.WHITE, true)
        t.gravity = Gravity.CENTER
        t.setPadding(0, dp(12), 0, dp(4))
        e.addView(t)
        val h = tv(hint, 13f, MUTED)
        h.gravity = Gravity.CENTER
        e.addView(h)
        return e
    }

    private fun rebuildList() {
        val box = listBox ?: return
        val s = cur ?: return
        box.removeAllViews()
        when (tab) { 1 -> rebuildModules(box, s); 2 -> rebuildImages(box, s); else -> rebuildNotes(box, s) }
        box.addView(View(this), lp(MATCH, dp(96)))
    }

    private fun rebuildNotes(box: LinearLayout, s: Subj) {
        val all = notesOf(s.id)
        val q = query.trim().lowercase()
        val list = ArrayList<JSONObject>()
        var sharedCount = 0
        for (i in 0 until all.length()) if (isShared(all.getJSONObject(i))) sharedCount++
        if (sharedCount == 0) noteFilter = 0
        if (sharedCount > 0) {
            val chips = LinearLayout(this)
            chips.orientation = LinearLayout.HORIZONTAL
            fun chip(i: Int, text: String) {
                val on = noteFilter == i
                val c = tv(text, 12f, if (on) INK else MUTED, true)
                c.setPadding(dp(14), dp(7), dp(14), dp(7))
                c.background = rounded(if (on) s.color else CARD, 16, if (on) s.color else STROKE)
                c.setOnClickListener { noteFilter = i; rebuildList() }
                chips.addView(c, lp(WRAP, WRAP, 0f, 0, 0, 8, 0))
            }
            chip(0, "All"); chip(1, "My notes"); chip(2, "From classmates ($sharedCount)")
            val hs = android.widget.HorizontalScrollView(this)
            hs.isHorizontalScrollBarEnabled = false
            hs.addView(chips)
            box.addView(hs, lp(MATCH, WRAP, 0f, 0, 2, 0, 4))
        }
        for (i in 0 until all.length()) {
            val n = all.getJSONObject(i)
            if (noteFilter == 1 && isShared(n)) continue
            if (noteFilter == 2 && !isShared(n)) continue
            if (q.isNotEmpty() && !(n.optString("title").lowercase().contains(q) || n.optString("body").lowercase().contains(q))) continue
            list.add(n)
        }
        list.sortWith(compareByDescending<JSONObject> { classDateOf(it) }.thenByDescending { it.optLong("ts") })
        if (list.isEmpty()) {
            box.addView(if (q.isEmpty()) emptyState(R.drawable.ic_note, "No notes for ${s.id} yet",
                "Tap \u201CNew note\u201D to start. Notes save automatically and can be shared with the class date.")
            else emptyState(R.drawable.ic_search, "No matching notes", "Try a different word."), lp(MATCH, WRAP))
            return
        }
        var lastDate = ""
        for (n in list) {
            val d = classDateOf(n)
            if (d != lastDate) {
                lastDate = d
                val h = tv(NoteDates.group(d).uppercase(), 11f, DIM, true)
                h.letterSpacing = 0.08f
                h.setPadding(dp(2), dp(10), 0, dp(6))
                box.addView(h)
            }
            box.addView(noteCard(s, n), lp(MATCH, WRAP, 0f, 0, 0, 0, 8))
        }
    }

    private fun noteCard(s: Subj, n: JSONObject): View {
        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.background = rounded(CARD, 14, STROKE)
        card.setPadding(dp(14), dp(12), dp(4), dp(12))
        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val t = tv(titleOf(n), 15f, Color.WHITE, true)
        t.maxLines = 1
        t.ellipsize = TextUtils.TruncateAt.END
        head.addView(t, lp(0, WRAP, 1f))
        head.addView(icon(R.drawable.ic_share, s.color, 18, 9, "Share note") { shareNoteSheet(s, n) })
        card.addView(head)
        val prev = NoteFormat.plain(n.optString("body"))
        if (prev.isNotEmpty() && prev != titleOf(n)) {
            val p = tv(prev, 13f, MUTED)
            p.maxLines = 2
            p.ellipsize = TextUtils.TruncateAt.END
            p.setPadding(0, dp(2), dp(10), 0)
            card.addView(p)
        }
        val foot = LinearLayout(this)
        foot.orientation = LinearLayout.HORIZONTAL
        foot.gravity = Gravity.CENTER_VERTICAL
        foot.setPadding(0, dp(8), 0, 0)
        if (isShared(n)) {
            foot.addView(icon(R.drawable.ic_person, s.color, 12, 0), LinearLayout.LayoutParams(dp(12), dp(12)))
            val who = n.optString("author").ifBlank { "classmate" }
            foot.addView(tv(who, 11f, s.color, true).also { it.maxLines = 1; it.ellipsize = TextUtils.TruncateAt.END; it.maxWidth = dp(110) }, lp(WRAP, WRAP, 0f, 4, 0, 12, 0))
        }
        val nSk = sketchIds(n).size
        if (nSk > 0) {
            foot.addView(icon(R.drawable.ic_brush, DIM, 12, 0), LinearLayout.LayoutParams(dp(12), dp(12)))
            foot.addView(tv("$nSk", 11f, DIM, true), lp(WRAP, WRAP, 0f, 4, 0, 12, 0))
        }
        foot.addView(icon(R.drawable.ic_clock, DIM, 12, 0), LinearLayout.LayoutParams(dp(12), dp(12)))
        foot.addView(tv(TimeFmt.stamp(n.optLong("ts")), 11f, DIM), lp(WRAP, WRAP, 0f, 5, 0, 0, 0))
        val pr = NoteFormat.progress(n.optString("body"))
        if (pr.second > 0) {
            foot.addView(icon(R.drawable.ic_check, if (pr.first == pr.second) s.color else DIM, 12, 0), lp(dp(12), dp(12), 0f, 12, 0, 0, 0))
            foot.addView(tv("${pr.first}/${pr.second}", 11f, if (pr.first == pr.second) s.color else DIM, true), lp(WRAP, WRAP, 0f, 4, 0, 0, 0))
        }
        card.addView(foot)
        ripple(card)
        card.setOnClickListener { curNote = n; editing = false; showNote() }
        card.setOnLongClickListener { noteMenu(s, n); true }
        return card
    }

    private fun noteMenu(s: Subj, n: JSONObject) {
        sheet(titleOf(n), listOf(
            SheetItem(R.drawable.ic_share, "Share", "With the class date", s.color) { shareNoteSheet(s, n) },
            SheetItem(R.drawable.ic_edit, "Edit", null, s.color) { curNote = n; editing = true; showNote() },
            SheetItem(R.drawable.ic_trash, "Delete", null, Color.parseColor("#FF6B6B")) { confirmDelete(s, n) }
        ))
    }

    private fun confirmDelete(s: Subj, n: JSONObject) {
        confirm("Delete this note?", titleOf(n), "Delete") {
            removeNote(s.id, n.optString("id"))
            flush()
            if (screen == 2) { curNote = null; showSubject() } else rebuildList()
        }
    }

    private fun rebuildModules(box: LinearLayout, s: Subj) {
        val mods = ModulesStore.list(this, s.id).filter { !ModulesStore.isImage(it) }
        if (mods.isEmpty()) {
            box.addView(emptyState(R.drawable.ic_folder, "No modules for ${s.id} yet",
                "Upload the PDFs, slides or documents for this subject. PDFs open inside the app, where you can highlight and draw on them."), lp(MATCH, WRAP))
            return
        }
        for (m in mods) {
            val k = kindOf(m)
            val row = LinearLayout(this)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER_VERTICAL
            row.background = rounded(CARD, 14, STROKE)
            row.setPadding(dp(12), dp(10), dp(2), dp(10))
            val box2 = FrameLayout(this)
            box2.background = rounded((k.tint and 0x00FFFFFF) or (0x26 shl 24), 12)
            val ic = ImageView(this)
            ic.setImageResource(k.icon)
            ic.setColorFilter(k.tint)
            box2.addView(ic, FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
            row.addView(box2, LinearLayout.LayoutParams(dp(44), dp(44)))
            val txt = LinearLayout(this)
            txt.orientation = LinearLayout.VERTICAL
            val nm = tv(m.name, 14f, Color.WHITE, true)
            nm.maxLines = 2
            nm.ellipsize = TextUtils.TruncateAt.MIDDLE
            txt.addView(nm)
            txt.addView(tv(k.label + " \u00B7 " + ModulesStore.sizeText(m.size), 12f, MUTED))
            val marked = if (ModulesStore.isPdf(m)) AnnotStore.count(this, m.id) else 0
            txt.addView(tv("Added " + TimeFmt.stamp(m.ts) + (if (marked > 0) " \u00B7 $marked marked page" + (if (marked == 1) "" else "s") else ""), 11f, DIM))
            row.addView(txt, lp(0, WRAP, 1f, 12))
            row.addView(icon(R.drawable.ic_more, MUTED, 20, 10, "Module options") { moduleMenu(s, m) })
            ripple(row)
            row.setOnClickListener { openModule(m) }
            row.setOnLongClickListener { moduleMenu(s, m); true }
            box.addView(row, lp(MATCH, WRAP, 0f, 0, 0, 0, 8))
        }
    }

    private fun pickImages(s: Subj) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE)
        i.type = "image/*"
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try { startActivityForResult(i, REQ_UPLOAD_IMG) } catch (e: ActivityNotFoundException) { toast("No file picker found") }
    }

    private fun thumbOf(m: ModulesStore.Module, px: Int): Bitmap? {
        thumbs.get(m.id)?.let { return it }
        return try {
            val f = ModulesStore.fileOf(this, m)
            val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.absolutePath, b)
            var sample = 1
            while (b.outWidth / (sample * 2) >= px && b.outHeight / (sample * 2) >= px) sample *= 2
            val bmp = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            if (bmp != null) thumbs.put(m.id, bmp)
            bmp
        } catch (e: Throwable) { null }
    }

    private fun rebuildImages(box: LinearLayout, s: Subj) {
        val imgs = ModulesStore.list(this, s.id).filter { ModulesStore.isImage(it) }
        if (imgs.isEmpty()) {
            box.addView(emptyState(R.drawable.ic_image, "No images for ${s.id} yet",
                "Upload photos of the board, slides or handouts. Tap one to view it, zoom in and highlight or draw on it."), lp(MATCH, WRAP))
            return
        }
        val cols = if (resources.configuration.screenWidthDp >= 600) 4 else 3
        val gap = dp(6)
        val side = (resources.displayMetrics.widthPixels - dp(32) - gap * (cols - 1)) / cols
        var row: LinearLayout? = null
        for ((i, m) in imgs.withIndex()) {
            if (i % cols == 0) {
                row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                box.addView(row, lp(MATCH, WRAP, 0f, 0, 0, 0, 6))
            }
            val cell = FrameLayout(this)
            cell.background = rounded(CARD, 10, STROKE)
            val iv = ImageView(this)
            iv.scaleType = ImageView.ScaleType.CENTER_CROP
            cell.addView(iv, FrameLayout.LayoutParams(MATCH, MATCH))
            val cached = thumbs.get(m.id)
            if (cached != null) iv.setImageBitmap(cached)
            else Thread {
                val b = thumbOf(m, side)
                if (b != null) runOnUiThread { if (screen == 1 && tab == 2) iv.setImageBitmap(b) }
            }.start()
            if (AnnotStore.count(this, m.id) > 0) {
                val dot = ImageView(this)
                dot.setImageResource(R.drawable.ic_highlight)
                dot.setColorFilter(HL_BG)
                dot.background = rounded(Color.parseColor("#AA050A15"), 10)
                dot.setPadding(dp(4), dp(4), dp(4), dp(4))
                cell.addView(dot, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END).also { it.setMargins(0, dp(4), dp(4), 0) })
            }
            ripple(cell)
            cell.setOnClickListener { openModule(m) }
            cell.setOnLongClickListener { moduleMenu(s, m); true }
            row!!.addView(cell, LinearLayout.LayoutParams(side, side).also { it.rightMargin = if (i % cols == cols - 1) 0 else gap })
        }
    }

    private fun createAndOpen(s: Subj) {
        val n = newNoteObj("", "")
        prepend(s.id, n)
        curNote = n
        editing = true
        showNote()
        titleBox?.requestFocus()
        titleBox?.postDelayed({
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                .showSoftInput(titleBox, InputMethodManager.SHOW_IMPLICIT)
        }, 150)
    }

    // ------------------------------------------------------------------ screen 2: a note (read-only / edit)

    private fun metaChip(res: Int, text: String, tint: Int, onClick: (() -> Unit)? = null): View {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        r.background = rounded(CARD, 10, STROKE)
        r.setPadding(dp(9), dp(5), dp(10), dp(5))
        r.addView(icon(res, tint, 14, 0), LinearLayout.LayoutParams(dp(14), dp(14)))
        r.addView(tv(text, 12f, MUTED), lp(WRAP, WRAP, 0f, 6, 0, 0, 0))
        if (onClick != null) { ripple(r); r.setOnClickListener { onClick() } }
        return r
    }

    private fun showNote() {
        screen = 2
        val s = cur ?: return
        val n = curNote ?: return
        n.put("body", NoteFormat.normalize(n.optString("body")))
        if (!n.has("classDate")) n.put("classDate", classDateOf(n))
        if (!n.has("uid")) n.put("uid", uidOf(n))
        holder.removeAllViews()
        titleBox = null; bodyBox = null; readBody = null; counter = null; saveText = null; saveIcon = null
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        // ---- top bar
        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(dp(10), dp(10), dp(6), dp(4))
        bar.addView(icon(R.drawable.ic_back, Color.WHITE, 24, 8, "Back") { if (editing) leaveEditor() else { flush(); showSubject() } })
        val code = tv(s.id, 16f, s.color, true)
        code.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        bar.addView(code, lp(0, WRAP, 1f, 2))
        if (editing) {
            val st = LinearLayout(this)
            st.orientation = LinearLayout.HORIZONTAL
            st.gravity = Gravity.CENTER_VERTICAL
            val si = icon(R.drawable.ic_check, DIM, 12, 0)
            saveIcon = si
            st.addView(si, LinearLayout.LayoutParams(dp(12), dp(12)))
            val stt = tv("Saved", 11f, DIM)
            saveText = stt
            st.addView(stt, lp(WRAP, WRAP, 0f, 4, 0, 8, 0))
            bar.addView(st)
            val done = LinearLayout(this)
            done.orientation = LinearLayout.HORIZONTAL
            done.gravity = Gravity.CENTER_VERTICAL
            done.background = rounded(s.color, 18)
            done.setPadding(dp(12), dp(7), dp(14), dp(7))
            done.addView(icon(R.drawable.ic_check, INK, 16, 0), LinearLayout.LayoutParams(dp(16), dp(16)))
            done.addView(tv("Done", 13f, INK, true), lp(WRAP, WRAP, 0f, 6, 0, 0, 0))
            done.setOnClickListener { leaveEditor() }
            bar.addView(done, lp(WRAP, WRAP, 0f, 0, 0, 6, 0))
        } else {
            bar.addView(icon(R.drawable.ic_share, Color.WHITE, 20, 9, "Share note") { shareNoteSheet(s, n) })
            bar.addView(icon(R.drawable.ic_more, Color.WHITE, 20, 9, "More") { noteMore(s, n) })
        }
        col.addView(bar)
        if (editing) buildEditor(col, s, n) else buildReader(col, s, n)
        holder.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))

        if (!editing) {
            val fab = LinearLayout(this)
            fab.orientation = LinearLayout.HORIZONTAL
            fab.gravity = Gravity.CENTER_VERTICAL
            fab.background = rounded(s.color, 28)
            fab.setPadding(dp(18), dp(13), dp(22), dp(13))
            fab.elevation = dp(6).toFloat()
            fab.addView(icon(R.drawable.ic_edit, INK, 20, 0), LinearLayout.LayoutParams(dp(20), dp(20)))
            fab.addView(tv("Edit", 15f, INK, true), lp(WRAP, WRAP, 0f, 8, 0, 0, 0))
            fab.setOnClickListener { editing = true; showNote() }
            val fl = FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END)
            fl.setMargins(0, 0, dp(18), dp(20))
            holder.addView(fab, fl)
        }
    }

    private fun noteMore(s: Subj, n: JSONObject) {
        sheet(titleOf(n), listOf(
            SheetItem(R.drawable.ic_copy, "Copy text", null, MUTED) { copyText(noteText(s, n)) },
            SheetItem(R.drawable.ic_trash, "Delete note", null, Color.parseColor("#FF6B6B")) { confirmDelete(s, n) }
        ))
    }

    // ---------------- read-only view ----------------

    private fun buildReader(col: LinearLayout, s: Subj, n: JSONObject) {
        val scroll = ScrollView(this)
        scroll.isVerticalScrollBarEnabled = false
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(6), dp(20), dp(110))

        val title = tv(titleOf(n), 25f, if (n.optString("title").isBlank() && n.optString("body").isBlank()) DIM else Color.WHITE, true)
        box.addView(title)

        val chips = LinearLayout(this)
        chips.orientation = LinearLayout.HORIZONTAL
        chips.setPadding(0, dp(10), 0, 0)
        chips.addView(metaChip(R.drawable.ic_calendar, NoteDates.group(classDateOf(n)).let { g ->
            if (g == "Today" || g == "Yesterday") g + " \u00B7 " + NoteDates.pretty(classDateOf(n)).substringAfter(", ") else NoteDates.pretty(classDateOf(n)) }, s.color))
        val pr = NoteFormat.progress(n.optString("body"))
        if (pr.second > 0) chips.addView(metaChip(R.drawable.ic_check, "${pr.first}/${pr.second} done", if (pr.first == pr.second) s.color else DIM), lp(WRAP, WRAP, 0f, 8, 0, 0, 0))
        if (isShared(n)) chips.addView(metaChip(R.drawable.ic_person, "From " + n.optString("author").ifBlank { "a classmate" }, s.color), lp(WRAP, WRAP, 0f, 8, 0, 0, 0))
        chips.addView(metaChip(R.drawable.ic_brush, "Draw / annotate", s.color) { editing = true; showNote() }, lp(WRAP, WRAP, 0f, 8, 0, 0, 0))
        val sc = android.widget.HorizontalScrollView(this)
        sc.isHorizontalScrollBarEnabled = false
        sc.addView(chips)
        box.addView(sc)
        box.addView(tv("Edited " + TimeFmt.stamp(n.optLong("ts")), 11f, DIM), lp(WRAP, WRAP, 0f, 2, 8, 0, 0))

        val line = View(this)
        line.setBackgroundColor(STROKE)
        box.addView(line, lp(MATCH, 1, 0f, 0, 14, 0, 14))

        val body = TextView(this)
        body.textSize = 16f
        body.setTextColor(BODY)
        body.setLineSpacing(dp(3).toFloat(), 1f)
        body.setLinkTextColor(s.color)
        readBody = body
        if (n.optString("body").isBlank()) {
            body.text = "This note is empty. Tap Edit to start writing."
            body.setTextColor(DIM)
        } else {
            body.text = renderBody(n.optString("body"), s.color)
            Linkify.addLinks(body, Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES)
            body.movementMethod = LinkMovementMethod.getInstance()
            body.setOnTouchListener { view, ev ->
                if (ev.action == MotionEvent.ACTION_UP) toggleAt(view as TextView, ev, n)
                else false
            }
        }
        val canvasId = n.optString("canvasId")
        val canvasData = if (canvasId.isNotBlank() && SketchStore.exists(this, canvasId)) SketchStore.load(this, canvasId) else null
        if (canvasData != null) {
            // Read mode shows the same note page: typed content with its ink annotations layered over it.
            body.minHeight = dp(420)
            body.setPadding(dp(18), dp(16), dp(18), dp(18))
            val page = FrameLayout(this)
            page.background = rounded(CARD2, 10, STROKE)
            page.addView(body, FrameLayout.LayoutParams(MATCH, WRAP))
            val ink = InkView(this)
            ink.setOverlay(canvasData.strokes, canvasData.width, canvasData.height)
            ink.mode = InkView.Mode.TEXT
            page.addView(ink, FrameLayout.LayoutParams(MATCH, MATCH))
            box.addView(page, lp(MATCH, WRAP, 0f, 0, 0, 0, 14))
        } else {
            val wide = resources.configuration.screenWidthDp >= 600
            val sketches = sketchStrip(n, s, wide)
            if (sketches != null && wide) {
                val row = LinearLayout(this)
                row.orientation = LinearLayout.HORIZONTAL
                row.addView(body, lp(0, WRAP, 1f))
                row.addView(sketches, lp(dp(200), WRAP, 0f, 16, 0, 0, 0))
                box.addView(row)
            } else {
                if (sketches != null) box.addView(sketches, lp(MATCH, WRAP, 0f, 0, 0, 0, 14))
                box.addView(body)
            }
        }
        scroll.addView(box)
        col.addView(scroll, lp(MATCH, 0, 1f))
    }

    private fun openSketch(id: String, s: Subj) {
        flush()
        startActivityForResult(Intent(this, SketchActivity::class.java).putExtra("id", id).putExtra("accent", s.color), REQ_SKETCH)
    }

    /** The drawings attached to a note: a column at the side (wide screens) or a strip above the text. */
    private fun sketchStrip(n: JSONObject, s: Subj, vertical: Boolean): View? {
        val ids = sketchIds(n)
        if (ids.isEmpty()) return null
        val tw = if (vertical) 200 else 150
        val th = tw * 3 / 4
        val box = LinearLayout(this)
        box.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for (id in ids) {
            val iv = ImageView(this)
            iv.scaleType = ImageView.ScaleType.CENTER_CROP
            iv.background = rounded(CARD, 12, STROKE)
            iv.clipToOutline = true
            iv.outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, dp(12).toFloat()) }
            }
            val key = "sk:" + id + SketchStore.png(this, id).lastModified()
            val bmp = thumbs.get(key) ?: SketchStore.thumb(this, id, dp(tw)).also { if (it != null) thumbs.put(key, it) }
            if (bmp != null) iv.setImageBitmap(bmp)
            iv.setOnClickListener { editing = true; showNote() }
            ripple(iv)
            box.addView(iv, lp(dp(tw), dp(th), 0f, 0, 0, if (vertical) 0 else 8, if (vertical) 8 else 0))
        }
        if (vertical) return box
        val hs = android.widget.HorizontalScrollView(this)
        hs.isHorizontalScrollBarEnabled = false
        hs.addView(box)
        return hs
    }

    private fun checkDrawable(on: Boolean, color: Int, sizePx: Int): android.graphics.drawable.Drawable {
        val d = resources.getDrawable(if (on) R.drawable.ic_check_on else R.drawable.ic_check_off, theme).mutate()
        d.setTint(if (on) color else MUTED)
        d.setBounds(0, 0, sizePx, sizePx)
        return d
    }

    /** Display text keeps one display line per stored line, so a tap can be mapped back to the stored line. */
    private fun renderBody(raw: String, accent: Int): SpannableStringBuilder {
        val sb = SpannableStringBuilder()
        val lines = raw.split("\n")
        val size = (16f * resources.displayMetrics.scaledDensity * 1.2f).toInt()
        for ((idx, l) in lines.withIndex()) {
            val start = sb.length
            when {
                l.startsWith(NoteFormat.OFF) || l.startsWith(NoteFormat.ON) -> {
                    val on = l.startsWith(NoteFormat.ON)
                    sb.append("\uFFFC")
                    sb.setSpan(IconSpan(checkDrawable(on, accent, size), dp(8)), start, start + 1, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    val textStart = sb.length
                    sb.append(l.substring(4))
                    if (on) {
                        sb.setSpan(StrikethroughSpan(), textStart, sb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(ForegroundColorSpan(DIM), textStart, sb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                l.startsWith("## ") -> {
                    sb.append(l.substring(3))
                    sb.setSpan(NoteHeadingSpan(1.15f, Color.WHITE), start, sb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                l.startsWith("# ") -> {
                    sb.append(l.substring(2))
                    sb.setSpan(NoteHeadingSpan(1.35f, accent), start, sb.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                else -> sb.append(l)
            }
            if (idx < lines.size - 1) sb.append("\n")
        }
        applyHighlights(sb)
        return sb
    }

    /** ==text== becomes yellow-highlighted text with the markers removed (one display line per stored line is kept). */
    private fun applyHighlights(sb: SpannableStringBuilder) {
        val hits = NoteFormat.HL.findAll(sb.toString()).toList().asReversed()
        for (m in hits) {
            val st = m.range.first
            val en = m.range.last + 1
            sb.setSpan(BackgroundColorSpan(HL_BG), st + 2, en - 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(ForegroundColorSpan(INK), st + 2, en - 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.delete(en - 2, en)
            sb.delete(st, st + 2)
        }
    }

    /** Read mode is read-only, but ticking a checklist box stays possible. */
    private fun toggleAt(view: TextView, ev: MotionEvent, n: JSONObject): Boolean {
        val layout = view.layout ?: return false
        val x = ev.x - view.totalPaddingLeft + view.scrollX
        val y = (ev.y - view.totalPaddingTop + view.scrollY).toInt()
        if (x < 0 || x > dp(44)) return false
        val vline = layout.getLineForVertical(y)
        val offset = layout.getLineStart(vline)
        val shown = view.text.toString()
        if (offset > 0 && shown[offset - 1] != '\n') return false      // wrapped continuation line
        var logical = 0
        for (i in 0 until offset.coerceAtMost(shown.length)) if (shown[i] == '\n') logical++
        val lines = n.optString("body").split("\n").toMutableList()
        if (logical !in lines.indices) return false
        val l = lines[logical]
        val swapped = when {
            l.startsWith(NoteFormat.OFF) -> NoteFormat.ON + l.substring(4)
            l.startsWith(NoteFormat.ON) -> NoteFormat.OFF + l.substring(4)
            else -> return false
        }
        lines[logical] = swapped
        n.put("body", lines.joinToString("\n"))
        n.put("ts", System.currentTimeMillis())
        NotesStore.save(this)
        view.text = renderBody(n.optString("body"), cur?.color ?: MUTED)
        Linkify.addLinks(view, Linkify.WEB_URLS or Linkify.EMAIL_ADDRESSES)
        return true
    }

    // ---------------- editor ----------------

    private fun buildEditor(col: LinearLayout, s: Subj, n: JSONObject) {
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
        titleBox = title
        col.addView(title, lp(MATCH, WRAP))

        val metaRow = LinearLayout(this)
        metaRow.orientation = LinearLayout.HORIZONTAL
        metaRow.gravity = Gravity.CENTER_VERTICAL
        metaRow.setPadding(dp(18), dp(4), dp(18), dp(8))
        val dateChip = metaChip(R.drawable.ic_calendar, NoteDates.pretty(classDateOf(n)), s.color) { pickClassDate(s, n) }
        metaRow.addView(dateChip)
        metaRow.addView(tv("Tap the date to change it", 11f, DIM), lp(WRAP, WRAP, 0f, 8, 0, 0, 0))
        col.addView(metaRow)
        val line = View(this)
        line.setBackgroundColor(STROKE)
        col.addView(line, lp(MATCH, 1, 0f, 18, 0, 18, 0))
        val body = EditText(this)
        body.hint = "Write your notes here…"
        body.setHintTextColor(DIM)
        body.setTextColor(BODY)
        body.textSize = 16f
        body.setLineSpacing(dp(3).toFloat(), 1f)
        body.gravity = Gravity.TOP or Gravity.START
        body.setBackgroundColor(Color.TRANSPARENT)
        body.setPadding(dp(18), dp(16), dp(18), dp(18))
        body.minHeight = dp(420)
        body.isVerticalScrollBarEnabled = false
        body.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        body.setText(n.optString("body"))
        bodyBox = body
        applyMarkers(body, s.color)
        body.setOnTouchListener { view, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                val edit = view as EditText
                val y = (event.y + edit.scrollY - edit.totalPaddingTop).toInt().coerceAtLeast(0)
                val ln = edit.layout?.getLineForVertical(y) ?: -1
                if (ln >= 0) {
                    val st = edit.layout.getLineStart(ln)
                    val en = edit.layout.getLineEnd(ln).coerceAtMost(edit.text.length)
                    val current = edit.text.substring(st, en)
                    if (NoteFormat.isCheck(current) && event.x <= dp(52)) {
                        val repl = if (current.startsWith(NoteFormat.ON)) NoteFormat.OFF else NoteFormat.ON
                        edit.text.replace(st, st + 4, repl)
                        edit.setSelection((st + 4).coerceAtMost(edit.text.length))
                        return@setOnTouchListener true
                    }
                }
            }
            false
        }

        // One page, one coordinate space: text is the base layer and ink is drawn directly over it.
        val canvasId = n.optString("canvasId").ifBlank { "note_canvas_" + uidOf(n) }
        val savedCanvas = if (SketchStore.exists(this, canvasId)) SketchStore.load(this, canvasId) else null
        val ink = InkView(this)
        ink.setOverlay(savedCanvas?.strokes ?: emptyList(), savedCanvas?.width ?: 1200, savedCanvas?.height ?: 2000)
        ink.mode = InkView.Mode.TEXT
        val canvasFrame = FrameLayout(this)
        canvasFrame.background = rounded(CARD2, 10, STROKE)
        canvasFrame.addView(body, FrameLayout.LayoutParams(MATCH, WRAP))
        canvasFrame.addView(ink, FrameLayout.LayoutParams(MATCH, MATCH))
        val canvasScroll = ScrollView(this)
        canvasScroll.isFillViewport = false
        canvasScroll.isVerticalScrollBarEnabled = false
        canvasScroll.addView(canvasFrame, FrameLayout.LayoutParams(MATCH, WRAP))
        col.addView(canvasScroll, lp(MATCH, 0, 1f, 18, 8, 18, 0))

        val inkTools = InkToolbar(this, ink, s.color,
            intArrayOf(Color.WHITE, Color.parseColor("#111111"), Color.parseColor("#FF5C5C"),
                Color.parseColor("#FF9F43"), Color.parseColor("#3DDC97"), Color.parseColor("#5B8CFF")),
            intArrayOf(Color.parseColor("#FFE600"), Color.parseColor("#7CFF6B"),
                Color.parseColor("#FF7ADF"), Color.parseColor("#5CE1FF")),
            listOf(
                icon(R.drawable.ic_scale_up, MUTED, 20, 8, "Enlarge selected drawing") { ink.resizeSelected(1.15f) },
                icon(R.drawable.ic_scale_down, MUTED, 20, 8, "Shrink selected drawing") { ink.resizeSelected(0.87f) },
                icon(R.drawable.ic_rotate, MUTED, 20, 8, "Rotate selected drawing") { ink.rotateSelected(15f) },
                icon(R.drawable.ic_trash, Color.parseColor("#FF6B6B"), 18, 6, "Delete selected annotation") { ink.deleteSelected() }
            ), InkView.Mode.TEXT,
            onModeChanged = {
                if (ink.mode == InkView.Mode.TEXT) {
                    body.requestFocus()
                    (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                        .showSoftInput(body, InputMethodManager.SHOW_IMPLICIT)
                }
            }, includeTextTool = true, compact = true)
        ink.onChange = {
            inkTools.refresh()
            if (SketchStore.save(this, canvasId, ink.strokes, false,
                    ink.pageWidth.toInt().coerceAtLeast(1), ink.pageHeight.toInt().coerceAtLeast(1))) {
                n.put("canvasId", canvasId)
                addSketchId(n, canvasId)
                n.put("ts", System.currentTimeMillis())
                markDirty()
            }
        }
        n.put("canvasId", canvasId)
        addSketchId(n, canvasId)
        col.addView(inkTools.view, lp(MATCH, WRAP))

        val tools = LinearLayout(this)
        tools.orientation = LinearLayout.HORIZONTAL
        tools.gravity = Gravity.CENTER_VERTICAL
        tools.setBackgroundColor(CARD)
        tools.setPadding(dp(4), dp(1), dp(8), dp(1))
        tools.addView(icon(R.drawable.ic_checklist, MUTED, 18, 6, "Checklist") { togglePrefix(NoteFormat.OFF) })
        tools.addView(icon(R.drawable.ic_bullet, MUTED, 18, 6, "Bullet list") { togglePrefix("\u2022 ") })
        tools.addView(icon(R.drawable.ic_heading, MUTED, 18, 6, "Heading") { cycleHeading() })
        tools.addView(icon(R.drawable.ic_highlight, MUTED, 18, 6, "Text highlight formatting") { toggleHighlight() })
        val cnt = tv("", 11f, DIM)
        cnt.gravity = Gravity.END
        counter = cnt
        tools.addView(cnt, lp(0, WRAP, 1f))
        col.addView(tools, lp(MATCH, WRAP))

        updateCounter()
        val w = object : TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, st: Int, before: Int, count: Int) {
                newlineAt = if (!busyEdit && before == 0 && count == 1 && a != null && a[st] == '\n') st else -1
            }
            override fun afterTextChanged(e: Editable?) {
                if (busyEdit) return
                if (newlineAt >= 0 && e != null) continueList(e, newlineAt)
                applyMarkers(body, s.color)
                n.put("title", title.text.toString())
                n.put("body", body.text.toString())
                n.put("ts", System.currentTimeMillis())
                updateCounter()
                markDirty()
            }
        }
        title.addTextChangedListener(w)
        body.addTextChangedListener(w)
    }

    /** Live preview: heading sizes and highlights are identical to the saved/read page. */
    private fun applyMarkers(body: EditText, accent: Int) {
        val e = body.text
        for (sp in e.getSpans(0, e.length, IconSpan::class.java)) e.removeSpan(sp)
        for (sp in e.getSpans(0, e.length, HlBg::class.java)) e.removeSpan(sp)
        for (sp in e.getSpans(0, e.length, HlInk::class.java)) e.removeSpan(sp)
        for (sp in e.getSpans(0, e.length, NoteHeadingSpan::class.java)) e.removeSpan(sp)
        for (sp in e.getSpans(0, e.length, NoteZeroWidthSpan::class.java)) e.removeSpan(sp)

        val size = (body.textSize * 1.2f).toInt()
        var pos = 0
        for (line in e.toString().split("\n")) {
            when {
                NoteFormat.isCheck(line) -> {
                    val on = line.startsWith(NoteFormat.ON)
                    if (line.length >= 4) e.setSpan(
                        IconSpan(checkDrawable(on, accent, size), dp(8)),
                        pos, pos + 4, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                line.startsWith("## ") -> {
                    e.setSpan(NoteZeroWidthSpan(), pos, pos + 3, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (line.length > 3) e.setSpan(NoteHeadingSpan(1.15f, Color.WHITE), pos + 3, pos + line.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                line.startsWith("# ") -> {
                    e.setSpan(NoteZeroWidthSpan(), pos, pos + 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    if (line.length > 2) e.setSpan(NoteHeadingSpan(1.35f, accent), pos + 2, pos + line.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            pos += line.length + 1
        }

        // Markdown highlight delimiters are stored, but occupy no layout width while editing.
        for (m in NoteFormat.HL.findAll(e.toString()).toList().asReversed()) {
            val st = m.range.first
            val en = m.range.last + 1
            e.setSpan(NoteZeroWidthSpan(), st, st + 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            e.setSpan(NoteZeroWidthSpan(), en - 2, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            e.setSpan(HlBg(HL_BG), st + 2, en - 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            e.setSpan(HlInk(INK), st + 2, en - 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /** Wraps the selected text (or the current line) in ==markers==; tap again on the same text to remove it. */
    private fun toggleHighlight() {
        val body = bodyBox ?: return
        val e = body.text
        val txt = e.toString()
        var a = body.selectionStart
        var b = body.selectionEnd
        if (a < 0) return
        if (a > b) { val t = a; a = b; b = t }
        if (a == b) {
            val ls = if (a == 0) 0 else txt.lastIndexOf('\n', a - 1) + 1
            val le = txt.indexOf('\n', ls).let { if (it < 0) txt.length else it }
            var st = ls
            for (p in listOf(NoteFormat.OFF, NoteFormat.ON, "\u2022 ", "## ", "# ")) if (txt.startsWith(p, ls)) { st = ls + p.length; break }
            // inside an existing highlight on this line: remove it
            for (m in NoteFormat.HL.findAll(txt.substring(ls, le))) {
                val ms = ls + m.range.first
                val me = ls + m.range.last + 1
                if (a in ms..me) { e.delete(me - 2, me); e.delete(ms, ms + 2); return }
            }
            a = st; b = le
        }
        while (a < b && txt[a].isWhitespace()) a++
        while (b > a && txt[b - 1].isWhitespace()) b--
        if (a >= b) { toast("Select some text to highlight"); return }
        val seg = txt.substring(a, b)
        if (seg.contains('\n')) { toast("Highlight one line at a time"); return }
        if (a >= 2 && b + 2 <= txt.length && txt.startsWith("==", a - 2) && txt.startsWith("==", b)) {
            e.delete(b, b + 2); e.delete(a - 2, a)
            body.setSelection(a - 2, b - 2)
            return
        }
        if (seg.contains('=')) { toast("Can't highlight text that contains \"=\""); return }
        e.insert(b, "==")
        e.insert(a, "==")
        body.setSelection(a + 2, b + 2)
    }

    /** Pressing Enter on a list line starts the next item; Enter on an empty item ends the list. */
    private fun continueList(e: Editable, nlPos: Int) {
        if (nlPos < 0 || nlPos >= e.length) return
        val ls = if (nlPos == 0) 0 else e.toString().lastIndexOf('\n', nlPos - 1) + 1
        val prev = e.substring(ls, nlPos)
        val prefix = when {
            prev.startsWith(NoteFormat.OFF) || prev.startsWith(NoteFormat.ON) -> NoteFormat.OFF
            prev.startsWith("\u2022 ") -> "\u2022 "
            else -> return
        }
        busyEdit = true
        try {
            if (prev.length <= prefix.length) {                                // empty item: stop the list
                e.delete(ls, nlPos + 1)
                android.text.Selection.setSelection(e, ls)
            } else {
                e.insert(nlPos + 1, prefix)
                android.text.Selection.setSelection(e, nlPos + 1 + prefix.length)
            }
        } finally { busyEdit = false }
    }

    private fun togglePrefix(prefix: String) {
        val body = bodyBox ?: return
        val txt = body.text.toString()
        val pos = body.selectionStart.coerceAtLeast(0)
        val ls = if (pos == 0) 0 else txt.lastIndexOf('\n', pos - 1) + 1
        val le = txt.indexOf('\n', ls).let { if (it < 0) txt.length else it }
        val line = txt.substring(ls, le)
        val known = listOf(NoteFormat.OFF, NoteFormat.ON, "\u2022 ", "## ", "# ")
        val have = known.firstOrNull { line.startsWith(it) }
        val same = have != null && (have == prefix || (NoteFormat.isCheck(have) && NoteFormat.isCheck(prefix)))
        if (have != null) body.text.delete(ls, ls + have.length)
        if (!same) body.text.insert(ls, prefix)
        body.requestFocus()
    }

    private fun cycleHeading() {
        val body = bodyBox ?: return
        val txt = body.text.toString()
        val pos = body.selectionStart.coerceAtLeast(0)
        val ls = if (pos == 0) 0 else txt.lastIndexOf('\n', pos - 1) + 1
        val line = txt.substring(ls, txt.indexOf('\n', ls).let { if (it < 0) txt.length else it })
        when {
            line.startsWith("## ") -> body.text.delete(ls, ls + 3)
            line.startsWith("# ") -> body.text.insert(ls + 1, "#")
            else -> togglePrefix("# ")
        }
        body.requestFocus()
    }

    private fun pickClassDate(s: Subj, n: JSONObject) {
        val c = Calendar.getInstance()
        NoteDates.parse(classDateOf(n))?.let { c.time = it }
        DatePickerDialog(this, { _, y, m, d ->
            val dk = String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, d)
            n.put("classDate", dk)
            n.put("ts", System.currentTimeMillis())
            markDirty()
            flush()
            showNote()
        }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun updateCounter() {
        val words = bodyBox?.text?.toString()?.trim()?.split(Regex("\\s+"))?.count { it.isNotEmpty() } ?: 0
        counter?.text = if (words == 1) "1 word" else "$words words"
    }

    private fun leaveEditor() {
        val s = cur
        val n = curNote
        hideKeyboard()
        if (s != null && n != null && n.optString("title").isBlank() && n.optString("body").isBlank()) {
            removeNote(s.id, n.optString("id"))   // never keep an empty note
            flush()
            showSubject()
            return
        }
        flush()
        editing = false
        showNote()
    }

    private fun hideKeyboard() {
        try {
            val v = currentFocus ?: return
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
        } catch (e: Exception) { }
    }
}
