package com.aamt.schedule

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*

/** Native alarm controls styled to match the AAMT schedule site. */
class AlarmSettingsActivity : Activity() {
    private lateinit var p: SharedPreferences
    private lateinit var nextText: TextView
    private lateinit var soundText: TextView
    private lateinit var list: LinearLayout
    private lateinit var master: Switch
    private val leads = intArrayOf(0, 5, 10, 15, 30)
    private val leadLabels = listOf("At class time", "5 minutes before", "10 minutes before", "15 minutes before", "30 minutes before")
    private val bg = Color.rgb(5, 10, 21)
    private val panel = Color.rgb(11, 22, 43)
    private val border = Color.rgb(30, 48, 79)
    private val orange = Color.rgb(240, 165, 0)
    private val white = Color.rgb(245, 247, 252)
    private val muted = Color.rgb(157, 174, 204)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun shape(color: Int, radius: Int = 18, stroke: Int = border): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat(); setStroke(dp(1), stroke) }

    private fun text(value: String, size: Float, color: Int = white, bold: Boolean = false): TextView = TextView(this).apply {
        text = value; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        includeFontPadding = true
    }

    private fun card(parent: LinearLayout, title: String, subtitle: String? = null): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = shape(panel); setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        box.addView(text(title, 15f, white, true))
        if (subtitle != null) {
            val sub = text(subtitle, 12f, muted)
            val lp = LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(5); box.addView(sub, lp)
        }
        val lp = LinearLayout.LayoutParams(-1, -2); lp.bottomMargin = dp(12); parent.addView(box, lp)
        return box
    }

    private fun action(label: String, primary: Boolean = false, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label; textSize = 12f; gravity = Gravity.CENTER; setTextColor(if (primary) Color.rgb(20, 25, 34) else white)
        setPadding(dp(13), dp(11), dp(13), dp(11)); background = shape(if (primary) orange else Color.rgb(19, 34, 60), 12, if (primary) orange else border)
        isClickable = true; isFocusable = true; setOnClickListener { onClick() }
    }

    private fun adapter(items: List<String>): ArrayAdapter<String> = ArrayAdapter(this, android.R.layout.simple_spinner_item, items).also {
        it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
    }

    private fun changed() {
        try { AlarmScheduler.reschedule(this); AlarmScheduler.scheduleRefresh(this) } catch (_: Exception) { }
        updateNext()
    }

    private fun updateNext() {
        nextText.text = when {
            !AlarmScheduler.enabled(this) -> "Alarms are turned off"
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !(getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager).canScheduleExactAlarms() -> "Exact alarm access is needed for reliable reminders"
            else -> p.getString("alarm_next_text", null)?.let { it } ?: "No upcoming class alarm found"
        }
    }

    private fun requestAlarmAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) { changed(); return }
        val am = getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
        if (am.canScheduleExactAlarms()) { changed(); return }
        AlertDialog.Builder(this).setTitle("Allow exact alarms")
            .setMessage("Android needs permission to schedule class reminders at the correct time, including when the app is closed. Enable Alarms & reminders for AAMT Schedule on the next screen.")
            .setNegativeButton("Not now") { _, _ ->
                master.isChecked = false
                p.edit().putBoolean("alarm_enabled", false).apply()
                changed()
            }
            .setPositiveButton("Open settings") { _, _ ->
                try { startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))) }
                catch (_: Exception) { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
            }.show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        p = getSharedPreferences("prefs", Context.MODE_PRIVATE)
        window.statusBarColor = bg; window.navigationBarColor = bg
        val scroll = ScrollView(this).apply { setBackgroundColor(bg); clipToPadding = false }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(18), dp(18), dp(30)) }
        scroll.addView(root)
        root.addView(text("CLASS ALARMS", 11f, orange, true))
        val heading = text("Stay on schedule", 27f, white, true)
        root.addView(heading)
        val intro = text("Set local reminders for your classes. Alarms are scheduled on this device and can ring while the app is closed.", 13f, muted)
        val introLp = LinearLayout.LayoutParams(-1, -2); introLp.topMargin = dp(5); introLp.bottomMargin = dp(18); root.addView(intro, introLp)

        val status = card(root, "ALARM STATUS", "Your next scheduled class reminder")
        val statusRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; orientation = LinearLayout.HORIZONTAL }
        master = Switch(this).apply { text = "Enable class alarms"; textSize = 14f; setTextColor(white); isChecked = AlarmScheduler.enabled(this@AlarmSettingsActivity) }
        statusRow.addView(master, LinearLayout.LayoutParams(0, -2, 1f))
        status.addView(statusRow)
        nextText = text("", 12f, orange, true)
        val nextLp = LinearLayout.LayoutParams(-1, -2); nextLp.topMargin = dp(8); status.addView(nextText, nextLp)
        master.setOnCheckedChangeListener { _, on ->
            p.edit().putBoolean("alarm_enabled", on).apply()
            if (on) {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
                requestAlarmAccess()
            } else changed()
        }

        val timing = card(root, "DEFAULT REMINDER", "Choose how early every class should alert you")
        val leadSpin = Spinner(this).apply { adapter = adapter(leadLabels); setSelection(leads.indexOf(AlarmScheduler.defaultLead(this@AlarmSettingsActivity)).coerceAtLeast(0), false) }
        timing.addView(leadSpin)
        val apply = action("Apply to all classes", true) {
            val lead = AlarmScheduler.defaultLead(this)
            for ((id, _) in AlarmScheduler.subjects(this)) AlarmScheduler.setSubject(this, id, AlarmScheduler.subjState(this, id).first, lead)
            buildList(); changed()
        }
        val applyLp = LinearLayout.LayoutParams(-1, -2); applyLp.topMargin = dp(10); timing.addView(apply, applyLp)
        leadSpin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, id: Long) { p.edit().putInt("alarm_lead", leads[pos]).apply() }
            override fun onNothingSelected(a: AdapterView<*>?) {}
        }

        val sound = card(root, "SOUND & VIBRATION", "Choose how your class reminders alert you")
        soundText = text(soundLabel(), 12f, muted)
        sound.addView(soundText)
        val soundRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val sys = action("System sounds") { pickRingtone() }
        val music = action("Choose audio") { pickMusic() }
        val vibrationOnly = action("Vibration only", true) {
            p.edit().putString("alarm_sound_mode", "vibration").remove("alarm_sound_uri").remove("alarm_sound_name")
                .putBoolean("alarm_vibrate", true).apply()
            soundText.text = soundLabel()
        }
        val default = action("Default tone") { p.edit().putString("alarm_sound_mode", "default").remove("alarm_sound_uri").remove("alarm_sound_name").apply(); soundText.text = soundLabel() }
        for (v in listOf(sys, music, vibrationOnly, default)) { val lp = LinearLayout.LayoutParams(0, -2, 1f); lp.marginEnd = dp(5); soundRow.addView(v, lp) }
        val soundLp = LinearLayout.LayoutParams(-1, -2); soundLp.topMargin = dp(10); sound.addView(soundRow, soundLp)
        val testRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val test = action("Test alarm", true) {
            sendBroadcast(Intent(this@AlarmSettingsActivity, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_TEST)
                .putExtra("code", "TEST").putExtra("desc", "Alarm sound test").putExtra("lead", 0))
        }
        val stop = action("Stop sound") { stopService(Intent(this, AlarmService::class.java)) }
        for (v in listOf(test, stop)) { val lp = LinearLayout.LayoutParams(0, -2, 1f); lp.marginEnd = dp(6); lp.topMargin = dp(10); testRow.addView(v, lp) }
        sound.addView(testRow)
        val vib = Switch(this).apply { text = "Vibrate with alarm"; textSize = 13f; setTextColor(white); isChecked = p.getBoolean("alarm_vibrate", true) }
        vib.setOnCheckedChangeListener { _, on -> p.edit().putBoolean("alarm_vibrate", on).apply() }
        sound.addView(vib)

        val classes = card(root, "CLASS-BY-CLASS SETTINGS", "Turn individual reminders on or off and set a different lead time")
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        controls.addView(action("Enable all") { setAll(true) }, LinearLayout.LayoutParams(0, -2, 1f))
        val offLp = LinearLayout.LayoutParams(0, -2, 1f); offLp.marginStart = dp(8)
        controls.addView(action("Disable all") { setAll(false) }, offLp)
        classes.addView(controls)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val listLp = LinearLayout.LayoutParams(-1, -2); listLp.topMargin = dp(10); classes.addView(list, listLp)
        buildList()

        val battery = card(root, "BATTERY SETTINGS", "Some Android phones restrict background alarms. Allow unrestricted battery use if reminders are delayed.")
        battery.addView(action("Allow unrestricted battery (recommended)", true) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
                if (pm.isIgnoringBatteryOptimizations(packageName)) android.widget.Toast.makeText(this, "Already allowed", Toast.LENGTH_SHORT).show()
                else startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            } catch (_: Exception) { try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { } }
        })
        battery.addView(action("Open battery settings") {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        })
        setContentView(scroll)
        updateNext()
    }

    override fun onResume() {
        super.onResume()
        if (::nextText.isInitialized) {
            if (AlarmScheduler.enabled(this)) changed() else updateNext()
        }
    }

    private fun setAll(on: Boolean) {
        for ((id, _) in AlarmScheduler.subjects(this)) AlarmScheduler.setSubject(this, id, on, AlarmScheduler.subjState(this, id).second)
        buildList(); changed()
    }

    private fun buildList() {
        list.removeAllViews()
        for ((id, name) in AlarmScheduler.subjects(this)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
            val state = AlarmScheduler.subjState(this, id)
            val cb = CheckBox(this).apply { text = name; textSize = 12f; setTextColor(white); isChecked = state.first; buttonTintList = android.content.res.ColorStateList.valueOf(orange) }
            row.addView(cb, LinearLayout.LayoutParams(0, -2, 1f))
            val spin = Spinner(this).apply { adapter = adapter(leadLabels); setSelection(leads.indexOf(state.second).coerceAtLeast(0), false) }
            row.addView(spin, LinearLayout.LayoutParams(dp(142), -2))
            cb.setOnCheckedChangeListener { _, on -> AlarmScheduler.setSubject(this, id, on, leads[spin.selectedItemPosition]); changed() }
            spin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(a: AdapterView<*>?, v: View?, pos: Int, rid: Long) {
                    if (leads[pos] != AlarmScheduler.subjState(this@AlarmSettingsActivity, id).second) {
                        AlarmScheduler.setSubject(this@AlarmSettingsActivity, id, cb.isChecked, leads[pos]); changed()
                    }
                }
                override fun onNothingSelected(a: AdapterView<*>?) {}
            }
            list.addView(row)
            val line = View(this).apply { setBackgroundColor(border) }
            list.addView(line, LinearLayout.LayoutParams(-1, dp(1)))
        }
    }

    private fun soundLabel(): String {
        val mode = p.getString("alarm_sound_mode", "vibration")
        val name = p.getString("alarm_sound_name", "") ?: ""
        return when (mode) {
            "vibration" -> "Vibration only · no alarm sound"
            "ringtone" -> "System sound: ${name.ifEmpty { "Selected" }}"
            "custom" -> "Audio file: ${name.ifEmpty { "Selected file" }}"
            else -> "System default alarm tone"
        }
    }
    private fun pickRingtone() {
        val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Alarm sound").putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
        p.getString("alarm_sound_uri", "")?.takeIf { it.isNotEmpty() }?.let { i.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(it)) }
        startActivityForResult(i, REQ_RINGTONE)
    }
    private fun pickMusic() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        startActivityForResult(i, REQ_MUSIC)
    }
    private fun displayName(uri: Uri): String = try {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (i >= 0 && c.moveToFirst()) c.getString(i) else "Custom audio"
        } ?: "Custom audio"
    } catch (_: Exception) { "Custom audio" }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) return
        if (requestCode == REQ_RINGTONE) {
            @Suppress("DEPRECATION")
            val uri = data.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI) ?: return
            val name = try { RingtoneManager.getRingtone(this, uri)?.getTitle(this) ?: "System sound" } catch (_: Exception) { "System sound" }
            p.edit().putString("alarm_sound_mode", "ringtone").putString("alarm_sound_uri", uri.toString()).putString("alarm_sound_name", name).apply()
        } else if (requestCode == REQ_MUSIC) {
            val uri = data.data ?: return
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) { }
            p.edit().putString("alarm_sound_mode", "custom").putString("alarm_sound_uri", uri.toString()).putString("alarm_sound_name", displayName(uri)).apply()
        }
        soundText.text = soundLabel()
    }

    companion object { const val REQ_RINGTONE = 1; const val REQ_MUSIC = 2 }
}
