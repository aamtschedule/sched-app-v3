package com.aamt.schedule

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Notes per subject, saved on the phone. Opens on the current class's subject. */
class NotesActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var subjectSpinner: Spinner
    private lateinit var noteSpinner: Spinner
    private lateinit var editor: EditText
    private var subjects = ArrayList<Pair<String, String>>()
    private var notes = JSONObject()
    private var subject = ""
    private var idx = -1
    private var loading = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("prefs", Context.MODE_PRIVATE)
        window.statusBarColor = Color.parseColor("#0f1d38")
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        notes = try { JSONObject(prefs.getString("notes_v1", "{}")) } catch (e: Exception) { JSONObject() }
        subjects = buildSubjects()

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.parseColor("#050A15"))
        root.setPadding(dp(14), dp(12), dp(14), dp(12))

        val title = TextView(this)
        title.text = "Notes"
        title.textSize = 22f
        title.setTextColor(Color.WHITE)
        title.setTypeface(title.typeface, android.graphics.Typeface.BOLD)
        root.addView(title)

        subjectSpinner = Spinner(this)
        root.addView(subjectSpinner)

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        noteSpinner = Spinner(this)
        row.addView(noteSpinner, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(button("+ New") { newNote() })
        row.addView(button("Share") { shareNote() })
        row.addView(button("Delete") { deleteNote() })
        root.addView(row)

        editor = EditText(this)
        editor.hint = "Start typing your notes for this subject…"
        editor.setHintTextColor(Color.parseColor("#6F82A6"))
        editor.setTextColor(Color.WHITE)
        editor.textSize = 16f
        editor.gravity = Gravity.TOP or Gravity.START
        editor.setBackgroundColor(Color.parseColor("#0B1630"))
        editor.setPadding(dp(12), dp(12), dp(12), dp(12))
        editor.inputType = android.text.InputType.TYPE_CLASS_TEXT or
            android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        lp.topMargin = dp(8)
        root.addView(editor, lp)
        setContentView(root)

        subjectSpinner.adapter = adapter(subjects.map { it.second })
        val want = intent.getStringExtra("subject") ?: ""
        var start = subjects.indexOfFirst { it.first == want }
        if (start < 0) start = 0
        subject = subjects[start].first
        subjectSpinner.setSelection(start, false)
        subjectSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (subjects[pos].first == subject) return
                subject = subjects[pos].first
                refreshNotes(0)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        noteSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (list().length() == 0 || pos == idx) return
                showNote(pos)
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        editor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (loading) return
                val text = s?.toString() ?: ""
                if (idx < 0) {
                    if (text.isEmpty()) return
                    createNote()
                    noteSpinner.post { setNoteLabels(idx) }
                }
                list().getJSONObject(idx).put("body", text)
                persist()
            }
        })
        refreshNotes(0)
    }

    private fun button(label: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = label
        b.isAllCaps = false
        b.textSize = 12f
        b.setOnClickListener { onClick() }
        b.minWidth = 0
        b.minimumWidth = 0
        return b
    }

    private fun adapter(items: List<String>): ArrayAdapter<String> {
        val a = ArrayAdapter(this, android.R.layout.simple_spinner_item, items)
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        return a
    }

    private fun buildSubjects(): ArrayList<Pair<String, String>> {
        val map = LinkedHashMap<String, String>()
        try {
            val data = JSONObject(assets.open("schedule.json").bufferedReader().use { it.readText() })
            val sem = prefs.getInt("sem", 2)
            for (s in intArrayOf(sem, if (sem == 1) 2 else 1)) {
                val cs = data.getJSONObject(s.toString()).getJSONArray("courses")
                for (i in 0 until cs.length()) {
                    val c = cs.getJSONObject(i)
                    val id = c.optString("id")
                    if (id.isNotEmpty() && !map.containsKey(id)) map[id] = id + " — " + c.optString("desc")
                }
            }
        } catch (e: Exception) { }
        try {
            val subs = JSONArray(prefs.getString("c_subjects", "[]"))
            for (i in 0 until subs.length()) {
                val x = subs.getJSONObject(i)
                val id = if (x.has("courseId")) x.optString("courseId") else x.optString("id")
                if (id.isNotEmpty() && !map.containsKey(id)) map[id] = id + (if (x.has("desc")) " — " + x.optString("desc") else "")
            }
        } catch (e: Exception) { }
        val out = ArrayList<Pair<String, String>>()
        for ((k, v) in map) out.add(Pair(k, v))
        out.add(Pair("GENERAL", "General notes"))
        return out
    }

    private fun list(): JSONArray {
        var a = notes.optJSONArray(subject)
        if (a == null) { a = JSONArray(); notes.put(subject, a) }
        return a
    }

    private fun persist() { prefs.edit().putString("notes_v1", notes.toString()).apply() }

    private fun createNote() {
        val n = JSONObject()
        n.put("id", System.currentTimeMillis().toString())
        n.put("ts", System.currentTimeMillis())
        n.put("body", "")
        val old = list()
        val fresh = JSONArray()
        fresh.put(n)
        for (i in 0 until old.length()) fresh.put(old.get(i))
        notes.put(subject, fresh)
        idx = 0
        persist()
    }

    private fun labels(): List<String> {
        val a = list()
        val out = ArrayList<String>()
        val f = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
        for (i in 0 until a.length()) {
            val n = a.getJSONObject(i)
            val first = n.optString("body").lineSequence().firstOrNull()?.trim()?.take(22) ?: ""
            out.add(f.format(Date(n.optLong("ts"))) + (if (first.isNotEmpty()) " · $first" else ""))
        }
        return out
    }

    private fun setNoteLabels(sel: Int) {
        val l = labels()
        noteSpinner.adapter = adapter(if (l.isEmpty()) listOf("No notes yet") else l)
        if (l.isNotEmpty()) noteSpinner.setSelection(sel.coerceIn(0, l.size - 1), false)
    }

    private fun refreshNotes(sel: Int) {
        val a = list()
        loading = true
        if (a.length() > 0) {
            idx = sel.coerceIn(0, a.length() - 1)
            editor.setText(a.getJSONObject(idx).optString("body"))
            editor.setSelection(editor.text.length)
        } else {
            idx = -1
            editor.setText("")
        }
        loading = false
        setNoteLabels(if (idx < 0) 0 else idx)
    }

    private fun showNote(pos: Int) {
        idx = pos
        loading = true
        editor.setText(list().getJSONObject(pos).optString("body"))
        editor.setSelection(editor.text.length)
        loading = false
    }

    private fun newNote() {
        createNote()
        refreshNotes(0)
        editor.requestFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun deleteNote() {
        if (idx < 0) return
        AlertDialog.Builder(this)
            .setTitle("Delete this note?")
            .setPositiveButton("Delete") { _, _ ->
                list().remove(idx)
                persist()
                refreshNotes(0)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun shareNote() {
        val body = editor.text.toString()
        if (body.isBlank()) return
        val label = subjects.firstOrNull { it.first == subject }?.second ?: subject
        val send = Intent(Intent.ACTION_SEND)
        send.type = "text/plain"
        send.putExtra(Intent.EXTRA_TEXT, label + "\n\n" + body)
        startActivity(Intent.createChooser(send, "Share note"))
    }

    override fun onPause() {
        persist()
        super.onPause()
    }
}
