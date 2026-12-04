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
import android.view.Gravity
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var web: WebView

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun pillBtn(label: String, desc: String, color: Int, onClick: () -> Unit): TextView {
        val tv = TextView(this)
        tv.text = label
        tv.textSize = 19f
        tv.setTextColor(color)
        tv.gravity = Gravity.CENTER
        tv.contentDescription = desc
        tv.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        tv.setOnClickListener { onClick() }
        return tv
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
        val white = Color.WHITE
        pill.addView(pillBtn("📝", "Notes", white) { startActivity(Intent(this, NotesActivity::class.java)) })
        pill.addView(pillBtn("⏰", "Class alarms", white) { startActivity(Intent(this, AlarmSettingsActivity::class.java)) })
        pill.addView(pillBtn("↻", "Refresh", white) {
            Toast.makeText(this, "Refreshing…", Toast.LENGTH_SHORT).show()
            web.reload()
            lastSync = 0L
            syncSoon()
        })
        if (BuildConfig.ADMIN) {
            pill.addView(pillBtn("⚙", "Admin", Color.parseColor("#F0A500")) {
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

    /** Pull the newest data (throttled), so the widget, alarms and notifications stay current. */
    private fun syncSoon() {
        val now = System.currentTimeMillis()
        if (now - lastSync < 60000L) return
        lastSync = now
        val app = applicationContext
        Thread { try { SyncWorker.runNow(app) } catch (e: Exception) { } }.start()
    }

    override fun onStart() {
        super.onStart()
        syncSoon()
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

        // notifications for new tasks / no-class days (Android 13+ asks once)
        Notifier.ensureChannel(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 11)
        }

        // background refresh every ~15 min + alarms in step with the latest schedule
        SyncWorker.enqueue(applicationContext)
        val app = applicationContext
        Thread { try { AlarmScheduler.scheduleRefresh(app) } catch (e: Exception) { } }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
