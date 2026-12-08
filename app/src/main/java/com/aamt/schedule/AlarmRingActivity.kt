package com.aamt.schedule

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/** Shown over the lock screen when a class alarm goes off: class, room, time, Dismiss and Snooze. */
class AlarmRingActivity : Activity() {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.statusBarColor = Color.parseColor("#050A15")
        window.navigationBarColor = Color.parseColor("#050A15")

        val ex = intent.extras ?: Bundle()
        val code = ex.getString("code") ?: "Class"
        val lead = ex.getInt("lead", 0)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER
        col.setBackgroundColor(Color.parseColor("#050A15"))
        col.setPadding(dp(28), dp(28), dp(28), dp(28))

        fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).also {
            it.text = t; it.textSize = size; it.setTextColor(color); it.gravity = Gravity.CENTER
            if (bold) it.setTypeface(it.typeface, Typeface.BOLD)
        }
        col.addView(text("CLASS ALARM", 12f, Color.parseColor("#F2590D"), true))
        col.addView(text(code, 40f, Color.WHITE, true).also { it.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) },
            LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(10) })
        col.addView(text(if (lead == 0) "starts now" else "starts in $lead min", 20f, Color.parseColor("#9FB0CF")))
        val info = listOf(ex.getString("desc") ?: "", ex.getString("room") ?: "", ex.getString("startText") ?: "")
            .filter { it.isNotEmpty() }.joinToString("\n")
        if (info.isNotEmpty()) col.addView(text(info, 15f, Color.WHITE), LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(18) })

        fun btn(label: String, fill: Int, ink: Int, onClick: () -> Unit) = TextView(this).also {
            it.text = label; it.textSize = 17f; it.gravity = Gravity.CENTER; it.setTextColor(ink)
            it.setTypeface(it.typeface, Typeface.BOLD)
            it.background = GradientDrawable().also { g -> g.setColor(fill); g.cornerRadius = dp(16).toFloat() }
            it.setPadding(dp(20), dp(16), dp(20), dp(16))
            it.setOnClickListener { onClick() }
        }
        col.addView(btn("Dismiss", Color.parseColor("#F2590D"), Color.WHITE) {
            sendBroadcast(Intent(this, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_STOP).setPackage(packageName))
            finish()
        }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(40) })
        col.addView(btn("Snooze 5 min", Color.parseColor("#16284D"), Color.WHITE) {
            sendBroadcast(Intent(this, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_SNOOZE).putExtras(ex).setPackage(packageName))
            finish()
        }, LinearLayout.LayoutParams(-1, -2).also { it.topMargin = dp(12) })
        setContentView(col)
    }
}
