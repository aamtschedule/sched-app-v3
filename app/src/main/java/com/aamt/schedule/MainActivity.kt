package com.aamt.schedule

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.widget.LinearLayout
import android.widget.Toast
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.view.Gravity
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var web: WebView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private lateinit var bar: LinearLayout
    private lateinit var handle: LinearLayout
    private lateinit var handleIcon: ImageView
    private lateinit var handleText: TextView

    private fun toolBtn(icon: Int, label: String, onClick: () -> Unit): View {
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.gravity = Gravity.CENTER
        col.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        val image = ImageView(this)
        image.setImageResource(icon)
        image.contentDescription = label
        col.addView(image, LinearLayout.LayoutParams(dp(20), dp(20)))
        val t = TextView(this)
        t.text = label
        t.setTextColor(Color.parseColor("#9FB0CF"))
        t.textSize = 10f
        t.gravity = Gravity.CENTER
        col.addView(t, LinearLayout.LayoutParams(-2, -2))
        col.isClickable = true
        col.isFocusable = true
        val tv = android.util.TypedValue()
        if (theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) col.setBackgroundResource(tv.resourceId)
        col.setOnClickListener { onClick() }
        return col
    }

    /** Docked tool bar under the website (never floats over the schedule). Can be collapsed to a thin handle. */
    private fun buildToolArea(): LinearLayout {
        val area = LinearLayout(this)
        area.orientation = LinearLayout.VERTICAL
        area.setBackgroundColor(Color.parseColor("#0F1D38"))

        handle = LinearLayout(this)
        handle.orientation = LinearLayout.HORIZONTAL
        handle.gravity = Gravity.CENTER
        handleIcon = ImageView(this)
        handleIcon.setColorFilter(Color.parseColor("#6F82A6"))
        handle.addView(handleIcon, LinearLayout.LayoutParams(dp(14), dp(14)))
        handleText = TextView(this)
        handleText.setTextColor(Color.parseColor("#6F82A6"))
        handleText.textSize = 10f
        handleText.text = "  tools"
        handle.addView(handleText, LinearLayout.LayoutParams(-2, -2))
        handle.setOnClickListener { setBarCollapsed(bar.visibility == View.VISIBLE) }
        area.addView(handle, LinearLayout.LayoutParams(-1, dp(18)))

        bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.addView(toolBtn(R.drawable.ic_tool_notes, "Notes") { startActivity(Intent(this, NotesActivity::class.java)) })
        bar.addView(toolBtn(R.drawable.ic_tool_alarm, "Alarms") { startActivity(Intent(this, AlarmSettingsActivity::class.java)) })
        bar.addView(toolBtn(R.drawable.ic_tool_refresh, "Refresh") {
            Toast.makeText(this, "Refreshing…", Toast.LENGTH_SHORT).show()
            web.reload()
            getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("live", true).apply()
            LiveSyncService.start(applicationContext)
            lastSync = 0L
            syncSoon(true)
        })
        if (BuildConfig.ADMIN) {
            bar.addView(toolBtn(R.drawable.ic_tool_admin, "Admin") {
                startActivity(Intent().setClassName(packageName, "com.aamt.schedule.AdminActivity"))
            })
        }
        area.addView(bar, LinearLayout.LayoutParams(-1, dp(46)))
        setBarCollapsed(getSharedPreferences("prefs", MODE_PRIVATE).getBoolean("barCollapsed", false))
        return area
    }

    private fun setBarCollapsed(c: Boolean) {
        bar.visibility = if (c) View.GONE else View.VISIBLE
        handleIcon.setImageResource(if (c) R.drawable.ic_chevron_up else R.drawable.ic_chevron_down)
        handleText.visibility = if (c) View.VISIBLE else View.GONE
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("barCollapsed", c).apply()
    }

    private var lastSync = 0L
    private val refreshHandler = Handler(Looper.getMainLooper())
    private val foregroundRefreshInterval = LiveSyncService.FETCH_MS
    private val assignmentReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ACTION_ASSIGNMENTS_UPDATED && ::web.isInitialized) {
                // A new assignment arrived: reload the website view so its task list is current.
                web.reload()
            }
        }
    }
    private var receiverRegistered = false
    private val foregroundRefresh = object : Runnable {
        override fun run() {
            syncSoon()
            refreshHandler.postDelayed(this, foregroundRefreshInterval)
        }
    }

    /** Request a refresh while visible; ScheduleRepo throttles actual network reads and shares its cache. */
    private fun syncSoon(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && LiveSyncService.running) return   // the live service is already keeping data fresh
        if (!force && now - lastSync < foregroundRefreshInterval) return
        lastSync = now
        val app = applicationContext
        Thread { try { SyncWorker.runNow(app, true, !force, forceNetwork = force) } catch (_: Exception) { } }.start()
    }

    override fun onStart() {
        super.onStart()
        syncSoon()
    }

    override fun onResume() {
        super.onResume()
        if (!receiverRegistered) {
            val filter = IntentFilter(ACTION_ASSIGNMENTS_UPDATED)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(assignmentReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(assignmentReceiver, filter)
            receiverRegistered = true
        }
        refreshHandler.removeCallbacks(foregroundRefresh)
        refreshHandler.postDelayed(foregroundRefresh, foregroundRefreshInterval)
    }

    override fun onPause() {
        refreshHandler.removeCallbacks(foregroundRefresh)
        if (receiverRegistered) {
            try { unregisterReceiver(assignmentReceiver) } catch (_: Exception) { }
            receiverRegistered = false
        }
        super.onPause()
    }

    companion object {
        const val ACTION_ASSIGNMENTS_UPDATED = "com.aamt.schedule.ASSIGNMENTS_UPDATED"
    }

    inner class Bridge {
        @JavascriptInterface
        fun openAlarms() {
            runOnUiThread { startActivity(Intent(this@MainActivity, AlarmSettingsActivity::class.java)) }
        }
    }

    // Sends taps on the website's own "Alarms" button to the native alarm screen.
    private val hook = """
        (function(){ if(window.__aamtHook) return; window.__aamtHook=true;
          document.addEventListener('click', function(e){
            var t = e.target && e.target.closest ? e.target.closest('#openAlarmSettings') : null;
            if(t){ e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation(); AAMTApp.openAlarms(); }
          }, true);
        })();
    """.trimIndent()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0f1d38")
        web = WebView(this)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(buildToolArea(), LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        web.addJavascriptInterface(Bridge(), "AAMTApp")
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == "aamtschedule.github.io") return false
                startActivity(Intent(Intent.ACTION_VIEW, request.url))
                return true
            }
            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                if (url != null && url.startsWith("https://aamtschedule.github.io/")) view.evaluateJavascript(hook, null)
            }
        }
        web.loadUrl("https://aamtschedule.github.io/AAMT_1-3/index.html")

        // FCM topic subscription is immediate once google-services.json is configured.
        AssignmentMessagingService.subscribeToAssignmentTopic()

        // notifications for new tasks / no-class days (Android 13+ asks once)
        Notifier.ensureChannel(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 11)
        }

        // Background fallback (15-minute Android WorkManager minimum) plus a five-minute inexact refresh alarm.
        SyncWorker.enqueue(applicationContext)
        getSharedPreferences("prefs", MODE_PRIVATE).edit().putBoolean("live", true).apply()
        LiveSyncService.start(applicationContext)
        val app = applicationContext
        Thread { try { AlarmScheduler.scheduleRefresh(app) } catch (e: Exception) { } }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
