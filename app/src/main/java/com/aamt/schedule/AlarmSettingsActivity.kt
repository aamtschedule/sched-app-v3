package com.aamt.schedule

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView

class AlarmSettingsActivity : Activity() {
    private lateinit var p: SharedPreferences
    private lateinit var nextText: TextView
    private lateinit var soundText: TextView
    private lateinit var list: LinearLayout
    private val leads = intArrayOf(0, 5, 10, 15, 30)
    private val leadLabels = listOf("At class time", "5 min before", "10 min before", "15 min before", "30 min before")

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun label(text: String, size: Float = 14f, bold: Boolean = false, color: String = "#9FB0CF"): TextView {
        val t = TextView(this)
        t.text = text
        t.textSize = size
        t.setTextColor(Color.parseColor(color))
        if (bold) t.setTypeface(t.typeface, android.graphics.Typeface.BOLD)
        t.setPadding(0, dp(10), 0, dp(4))
        return t
    }

    private fun button(text: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.isAllCaps = false
        b.textSize = 12f
        b.minWidth = 0
        b.minimumWidth = 0
        b.setOnClickListener { onClick() }
        return b
    }

    private fun adapter(items: List<String>): ArrayAdapter<String> {
        val a = ArrayAdapter(this, android.R.layout.simple_spinner_item, items)
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        return a
    }

    private fun changed() {
        AlarmScheduler.reschedule(this)
        AlarmScheduler.scheduleRefresh(this)
        updateNext()
    }

    private fun updateNext() {
        nextText.text = when {
            !AlarmScheduler.enabled(this) -> "Alarms are off"
            else -> p.getString("alarm_next_text", null)?.let { "Next alarm: $it" } ?: "No alarm coming up in the next 2 weeks"
        }
    }

    private fun soundLabel(): String {
        val mode = p.getString("alarm_sound_mode", "default")
        val name = p.getString("alarm_sound_name", "") ?: ""
        return when (mode) {
            "ringtone" -> "System sound: " + (if (name.isEmpty()) "selected" else name)
            "custom" -> "My music: " + (if (name.isEmpty()) "selected file" else name)
            else -> "System default alarm"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = getSharedPreferences("prefs", Context.MODE_PRIVATE)
        window.statusBarColor = Color.parseColor("#0f1d38")

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(Color.parseColor("#050A15"))
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(14), dp(16), dp(24))
        scroll.addView(root)

        root.addView(label("Class alarms", 22f, true, "#FFFFFF"))
        root.addView(label("Get a notification and sound before your classes start, even when the app is closed.", 13f))

        val master = Switch(this)
        master.text = "Alarms on"
        master.setTextColor(Color.WHITE)
        master.isChecked = AlarmScheduler.enabled(this)
        master.setOnCheckedChangeListener { _, on ->
            p.edit().putBoolean("alarm_enabled", on).apply()
            if (on && Build.VERSION.SDK_INT >= 33)
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            changed()
        }
        root.addView(master)

        nextText = label("", 12f, false, "#F0B84B")
        root.addView(nextText)

        // ----- default lead + apply to all -----
        root.addView(label("Remind me", 14f, true, "#FFFFFF"))
        val leadRow = LinearLayout(this)
        leadRow.orientation = LinearLayout.HORIZONTAL
        leadRow.gravity = Gravity.CENTER_VERTICAL
        val leadSpin = Spinner(this)
        leadSpin.adapter = adapter(leadLabels)
        leadSpin.setSelection(leads.indexOf(AlarmScheduler.defaultLead(this)).coerceAtLeast(0), false)
        leadSpin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                p.edit().putInt("alarm_lead", leads[pos]).apply()
            }
            override fun onNothingSelected(a: AdapterView<*>?) {}
        }
        leadRow.addView(leadSpin, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        leadRow.addView(button("Apply to all") {
            val lead = AlarmScheduler.defaultLead(this)
            for ((id, _) in AlarmScheduler.subjects(this)) AlarmScheduler.setSubject(this, id, AlarmScheduler.subjState(this, id).first, lead)
            buildList(); changed()
        })
        root.addView(leadRow)

        // ----- sound -----
        root.addView(label("Alarm sound", 14f, true, "#FFFFFF"))
        soundText = label(soundLabel(), 13f, false, "#DCE6FF")
        root.addView(soundText)
        val soundRow = LinearLayout(this)
        soundRow.orientation = LinearLayout.HORIZONTAL
        soundRow.addView(button("System sounds") {
            val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
            i.putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            i.putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Alarm sound")
            i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
            if (p.getString("alarm_sound_mode", "") == "ringtone") {
                val cur = p.getString("alarm_sound_uri", "") ?: ""
                if (cur.isNotEmpty()) i.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(cur))
            }
            startActivityForResult(i, REQ_RINGTONE)
        })
        soundRow.addView(button("My music") {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "audio/*"
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            startActivityForResult(i, REQ_MUSIC)
        })
        soundRow.addView(button("Default") {
            p.edit().putString("alarm_sound_mode", "default").remove("alarm_sound_uri").remove("alarm_sound_name").apply()
            soundText.text = soundLabel()
        })
        root.addView(soundRow)

        val testRow = LinearLayout(this)
        testRow.orientation = LinearLayout.HORIZONTAL
        testRow.addView(button("Test sound") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            sendBroadcast(Intent(this, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_TEST)
                .putExtra("code", "TEST").putExtra("desc", "Alarm sound test").putExtra("lead", 0))
        })
        testRow.addView(button("Stop") { stopService(Intent(this, AlarmService::class.java)) })
        root.addView(testRow)

        val vib = Switch(this)
        vib.text = "Vibrate"
        vib.setTextColor(Color.WHITE)
        vib.isChecked = p.getBoolean("alarm_vibrate", true)
        vib.setOnCheckedChangeListener { _, on -> p.edit().putBoolean("alarm_vibrate", on).apply() }
        root.addView(vib)

        root.addView(label("If alarms arrive late on your phone, set this app to \"Unrestricted\" battery use.", 12f))
        root.addView(button("Open battery settings") {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            catch (e: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        })

        // ----- subjects -----
        root.addView(label("Classes that ring", 14f, true, "#FFFFFF"))
        val allRow = LinearLayout(this)
        allRow.orientation = LinearLayout.HORIZONTAL
        allRow.addView(button("All on") { setAll(true) })
        allRow.addView(button("All off") { setAll(false) })
        root.addView(allRow)
        list = LinearLayout(this)
        list.orientation = LinearLayout.VERTICAL
        root.addView(list)
        buildList()

        setContentView(scroll)
        updateNext()
    }

    private fun setAll(on: Boolean) {
        for ((id, _) in AlarmScheduler.subjects(this))
            AlarmScheduler.setSubject(this, id, on, AlarmScheduler.subjState(this, id).second)
        buildList(); changed()
    }

    private fun buildList() {
        list.removeAllViews()
        for ((id, name) in AlarmScheduler.subjects(this)) {
            val row = LinearLayout(this)
            row.orientation = LinearLayout.VERTICAL
            row.setPadding(0, dp(4), 0, dp(4))
            val st = AlarmScheduler.subjState(this, id)
            val cb = CheckBox(this)
            cb.text = name
            cb.setTextColor(Color.WHITE)
            cb.textSize = 13f
            cb.isChecked = st.first
            val sp = Spinner(this)
            sp.adapter = adapter(leadLabels)
            sp.setSelection(leads.indexOf(st.second).coerceAtLeast(0), false)
            cb.setOnCheckedChangeListener { _, on ->
                AlarmScheduler.setSubject(this, id, on, leads[sp.selectedItemPosition]); changed()
            }
            sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, rid: Long) {
                    if (leads[pos] != AlarmScheduler.subjState(this@AlarmSettingsActivity, id).second) {
                        AlarmScheduler.setSubject(this@AlarmSettingsActivity, id, cb.isChecked, leads[pos]); changed()
                    }
                }
                override fun onNothingSelected(a: AdapterView<*>?) {}
            }
            row.addView(cb)
            row.addView(sp)
            list.addView(row)
        }
    }

    private fun displayName(uri: Uri): String {
        try {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0 && c.moveToFirst()) return c.getString(i)
            }
        } catch (e: Exception) { }
        return "Custom sound"
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == REQ_RINGTONE) {
            @Suppress("DEPRECATION")
            val uri = data.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI) ?: return
            val name = try { RingtoneManager.getRingtone(this, uri)?.getTitle(this) ?: "Ringtone" } catch (e: Exception) { "Ringtone" }
            p.edit().putString("alarm_sound_mode", "ringtone").putString("alarm_sound_uri", uri.toString())
                .putString("alarm_sound_name", name).apply()
        } else if (requestCode == REQ_MUSIC) {
            val uri = data.data ?: return
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Exception) { }
            p.edit().putString("alarm_sound_mode", "custom").putString("alarm_sound_uri", uri.toString())
                .putString("alarm_sound_name", displayName(uri)).apply()
        }
        soundText.text = soundLabel()
    }

    companion object {
        const val REQ_RINGTONE = 1
        const val REQ_MUSIC = 2
    }
}
