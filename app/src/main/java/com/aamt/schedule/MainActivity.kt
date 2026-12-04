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

    private fun pillBtn(icon: Int, desc: String, onClick: () -> Unit): View {
        val wrap = FrameLayout(this)
        wrap.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        val image = ImageView(this)
        image.setImageResource(icon)
        image.contentDescription = desc
        image.scaleType = ImageView.ScaleType.CENTER_INSIDE
        image.setPadding(dp(12), dp(12), dp(12), dp(12))
        wrap.addView(image, FrameLayout.LayoutParams(-1, -1))
        wrap.isClickable = true
        wrap.isFocusable = true
        wrap.setOnClickListener { onClick() }
        return wrap
    }

    /** One slim bar with every in-app tool: notes, alarms, refresh (and admin on the admin build). */
    private fun toolPill(): LinearLayout {
        val pill = LinearLayout(this)
        pill.orientation = LinearLayout.VERTICAL
        val bg = GradientDrawable()
        bg.cornerRadius = dp(26).toFloat()
        bg.setColor(Color.parseColor("#E6101C38"))
        bg.setStroke(dp(1), Color.parseColor("#33507F"))
        pill.background = bg
        pill.setPadding(dp(2), dp(4), dp(2), dp(4))
        pill.elevation = dp(6).toFloat()
        pill.addView(pillBtn(R.drawable.ic_tool_notes, "Notes") { startActivity(Intent(this, NotesActivity::class.java)) })
        pill.addView(pillBtn(R.drawable.ic_tool_alarm, "Class alarms") { startActivity(Intent(this, AlarmSettingsActivity::class.java)) })
        pill.addView(pillBtn(R.drawable.ic_tool_refresh, "Refresh") {
            Toast.makeText(this, "Refreshing…", Toast.LENGTH_SHORT).show()
            web.reload()
            lastSync = 0L
            syncSoon()
        })
        if (BuildConfig.ADMIN) {
            pill.addView(pillBtn(R.drawable.ic_tool_admin, "Admin") {
                startActivity(Intent().setClassName(packageName, "com.aamt.schedule.AdminActivity"))
            })
        }
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START)
        lp.setMargins(dp(8), 0, 0, dp(64))
        pill.layoutParams = lp
        return pill
    }

    private var lastSync = 0L
    private val refreshHandler = Handler(Looper.getMainLooper())
    private val foregroundRefreshInterval = 5 * 60 * 1000L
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

    /** Pull newest data; foreground polling is every five minutes while this screen is visible. */
    private fun syncSoon(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSync < foregroundRefreshInterval) return
        lastSync = now
        val app = applicationContext
        Thread { try { SyncWorker.runNow(app) } catch (_: Exception) { } }.start()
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
        val root = FrameLayout(this)
        root.addView(web, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        root.addView(toolPill())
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
        val app = applicationContext
        Thread { try { AlarmScheduler.scheduleRefresh(app) } catch (e: Exception) { } }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
