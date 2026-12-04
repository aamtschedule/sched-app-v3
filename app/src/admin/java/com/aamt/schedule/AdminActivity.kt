package com.aamt.schedule

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

/** Admin edition only: opens the schedule admin page inside the app. */
class AdminActivity : Activity() {
    private lateinit var web: WebView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0f1d38")
        web = WebView(this)
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        web.webChromeClient = WebChromeClient()   // lets alert()/confirm() dialogs work
        web.webViewClient = WebViewClient()
        web.loadUrl("https://aamtschedule.github.io/AAMT_1-3/admin.html")
    }

    override fun onStop() {
        super.onStop()
        val app = applicationContext
        Thread { try { SyncWorker.runNow(app) } catch (e: Exception) { } }.start()   // widget picks up admin edits
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }
}
