package com.aamt.schedule

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.util.concurrent.Executors

/**
 * Opens a PDF or a set of pictures inside the app. You can zoom, flip pages and mark them up with a
 * pen or a highlighter; the marks are saved per page and the original file is never changed.
 *
 * extras: "subject" (String), "ids" (array of module ids), "index" (Int, start position for pictures)
 */
class ViewerActivity : Activity() {

    private val BG = Color.parseColor("#050A15")
    private val CARD = Color.parseColor("#0B1630")
    private val MUTED = Color.parseColor("#9FB0CF")
    private val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

    private lateinit var ink: InkView
    private lateinit var toolbar: InkToolbar
    private lateinit var titleView: TextView
    private lateinit var pageView: TextView
    private lateinit var busy: ProgressBar
    private lateinit var holder: FrameLayout
    private val chromeViews = ArrayList<View>()
    private lateinit var fullscreenButton: ImageView
    private var fullscreen = false

    private var subject = ""
    private var mods: List<ModulesStore.Module> = emptyList()
    private var isPdf = false
    private var renderer: PdfRenderer? = null
    private var pfd: ParcelFileDescriptor? = null
    private var pageCount = 1
    private var page = 0
    private var loadToken = 0
    private var accent = Color.parseColor("#5B8CFF")

    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, Bitmap>(3) {}
    private val saver = Runnable { saveNow() }
    private var curKey: Pair<String, Int>? = null    // module id + page the strokes on screen belong to

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = CARD
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        subject = intent.getStringExtra("subject") ?: ""
        val ids = intent.getStringArrayExtra("ids") ?: emptyArray()
        mods = ids.mapNotNull { ModulesStore.find(this, subject, it) }
        if (mods.isEmpty()) { toast("File not found"); finish(); return }
        isPdf = ModulesStore.isPdf(mods[0])
        if (isPdf) mods = listOf(mods[0])
        page = intent.getIntExtra("index", 0).coerceIn(0, mods.size - 1)
        buildUi()
        if (isPdf) openPdf() else showPage(page)
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()

    private fun iconBtn(res: Int, desc: String, onClick: () -> Unit): ImageView {
        val v = ImageView(this)
        v.setImageResource(res)
        v.setColorFilter(Color.WHITE)
        v.contentDescription = desc
        v.setPadding(dp(11), dp(11), dp(11), dp(11))
        v.setOnClickListener { onClick() }
        v.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        return v
    }

    private fun buildUi() {
        holder = FrameLayout(this)
        holder.setBackgroundColor(Color.parseColor("#1A2236"))
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(BG)
        bar.setPadding(dp(6), dp(4), dp(6), dp(4))
        bar.addView(iconBtn(R.drawable.ic_back, "Back") { finish() })
        titleView = TextView(this)
        titleView.setTextColor(Color.WHITE)
        titleView.textSize = 15f
        titleView.setTypeface(titleView.typeface, android.graphics.Typeface.BOLD)
        titleView.maxLines = 1
        titleView.ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        bar.addView(titleView, LinearLayout.LayoutParams(0, WRAP, 1f).also { it.leftMargin = dp(4) })
        bar.addView(iconBtn(R.drawable.ic_share, "Share this page with marks") { sharePage() })
        bar.addView(iconBtn(R.drawable.ic_more, "Open in another app") { openExternal() })
        col.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))
        chromeViews.add(bar)

        ink = InkView(this)
        val frame = FrameLayout(this)
        frame.addView(ink, FrameLayout.LayoutParams(MATCH, MATCH))
        busy = ProgressBar(this)
        busy.visibility = View.GONE
        frame.addView(busy, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER))
        col.addView(frame, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // page navigation
        val nav = LinearLayout(this)
        nav.orientation = LinearLayout.HORIZONTAL
        nav.gravity = Gravity.CENTER
        nav.setBackgroundColor(CARD)
        nav.setPadding(dp(8), dp(2), dp(8), 0)
        val total = if (isPdf) 0 else mods.size
        if (isPdf || total > 1) {
            nav.addView(iconBtn(R.drawable.ic_chevron_left, "Previous page") { go(page - 1) })
            pageView = TextView(this)
            pageView.setTextColor(Color.WHITE)
            pageView.textSize = 14f
            pageView.gravity = Gravity.CENTER
            pageView.setPadding(dp(18), dp(8), dp(18), dp(8))
            pageView.setOnClickListener { jumpDialog() }
            nav.addView(pageView)
            nav.addView(iconBtn(R.drawable.ic_chevron_right, "Next page") { go(page + 1) })
        } else {
            pageView = TextView(this)
        }
        if (nav.childCount > 0) { col.addView(nav, LinearLayout.LayoutParams(MATCH, WRAP)); chromeViews.add(nav) }

        val fit = iconBtn(R.drawable.ic_search, "Reset zoom") { ink.resetZoom() }
        fit.setColorFilter(MUTED)
        toolbar = InkToolbar(this, ink, accent,
            intArrayOf(Color.parseColor("#FF3B30"), Color.parseColor("#1E6BFF"), Color.parseColor("#111111"),
                Color.parseColor("#00A86B"), Color.parseColor("#FF9500")),
            intArrayOf(Color.parseColor("#FFE600"), Color.parseColor("#7CFF6B"), Color.parseColor("#FF7ADF"),
                Color.parseColor("#5CE1FF"), Color.parseColor("#FFA94D")),
            listOf(fit))
        ink.onChange = { toolbar.refresh(); scheduleSave() }
        col.addView(toolbar.view, LinearLayout.LayoutParams(MATCH, WRAP))
        chromeViews.add(toolbar.view)
        holder.addView(col, FrameLayout.LayoutParams(MATCH, MATCH))

        // Kept above the page even in immersive mode, so the user always has an exit control.
        fullscreenButton = iconBtn(R.drawable.ic_fullscreen, "Enter fullscreen") { setFullscreen(!fullscreen) }
        fullscreenButton.setBackgroundColor(Color.parseColor("#990B1630"))
        val fullLp = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END)
        fullLp.setMargins(0, dp(8), dp(8), 0)
        holder.addView(fullscreenButton, fullLp)
        fullscreenButton.setOnClickListener { setFullscreen(!fullscreen) }
        setContentView(holder)
    }


    private fun setFullscreen(enabled: Boolean) {
        fullscreen = enabled
        chromeViews.forEach { it.visibility = if (enabled) View.GONE else View.VISIBLE }
        fullscreenButton.setImageResource(if (enabled) R.drawable.ic_exit_fullscreen else R.drawable.ic_fullscreen)
        fullscreenButton.contentDescription = if (enabled) "Exit fullscreen" else "Enter fullscreen"
        window.decorView.systemUiVisibility = if (enabled) (
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        ) else View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    // ---------------------------------------------------------------- loading pages

    private fun openPdf() {
        try {
            val f = ModulesStore.fileOf(this, mods[0])
            val d = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd = d
            val r = PdfRenderer(d)
            renderer = r
            pageCount = r.pageCount
            page = page.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
            val last = getSharedPreferences("prefs", MODE_PRIVATE).getInt("pdfpage_" + mods[0].id, 0)
            if (intent.getIntExtra("index", 0) == 0 && last in 0 until pageCount) page = last
            showPage(page)
        } catch (e: Exception) {
            toast("This PDF could not be opened here")
            openExternal()
            finish()
        }
    }

    private fun total() = if (isPdf) pageCount else mods.size

    private fun go(p: Int) {
        if (p < 0 || p >= total()) return
        saveNow()
        showPage(p)
    }

    private fun jumpDialog() {
        val e = EditText(this)
        e.inputType = InputType.TYPE_CLASS_NUMBER
        e.setText((page + 1).toString())
        e.setSelection(e.text.length)
        AlertDialog.Builder(this).setTitle("Go to page (1-${total()})").setView(e)
            .setPositiveButton("Go") { _, _ ->
                val n = e.text.toString().toIntOrNull() ?: return@setPositiveButton
                go((n - 1).coerceIn(0, total() - 1))
            }.setNegativeButton("Cancel", null).show()
    }

    private fun showPage(p: Int) {
        page = p
        val m = if (isPdf) mods[0] else mods[p]
        titleView.text = m.name
        if (isPdf || total() > 1) pageView.text = "${p + 1} / ${total()}"
        if (isPdf) getSharedPreferences("prefs", MODE_PRIVATE).edit().putInt("pdfpage_" + m.id, p).apply()
        val token = ++loadToken
        val key = m.id + "#" + p
        val hit = cache.get(key)
        if (hit != null) { attach(m, hit, token); return }
        busy.visibility = View.VISIBLE
        worker.execute {
            val bmp = try { if (isPdf) renderPdf(p) else decodeImage(m) } catch (e: Throwable) { null }
            ui.post {
                if (isFinishing) return@post
                if (bmp == null) { busy.visibility = View.GONE; if (token == loadToken) toast("Could not load this page"); return@post }
                cache.put(key, bmp)
                if (token == loadToken) attach(m, bmp, token)
            }
        }
        // warm the next PDF page so flipping feels instant
        if (isPdf && p + 1 < pageCount && cache.get(m.id + "#" + (p + 1)) == null) {
            worker.execute {
                val nb = try { renderPdf(p + 1) } catch (e: Throwable) { null }
                if (nb != null) ui.post { cache.put(m.id + "#" + (p + 1), nb) }
            }
        }
    }

    private fun attach(m: ModulesStore.Module, bmp: Bitmap, token: Int) {
        if (token != loadToken) return
        busy.visibility = View.GONE
        val pg = if (isPdf) page else 0
        curKey = Pair(m.id, pg)
        ink.setPage(bmp, AnnotStore.get(this, m.id, pg))
        toolbar.refresh()
    }

    @Synchronized
    private fun renderPdf(p: Int): Bitmap? {
        val r = renderer ?: return null
        val pg = r.openPage(p)
        try {
            val targetW = 2000
            val ratio = pg.height.toFloat() / pg.width.toFloat()
            val bmp = Bitmap.createBitmap(targetW, (targetW * ratio).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.WHITE)
            pg.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            return bmp
        } finally { pg.close() }
    }

    private fun decodeImage(m: ModulesStore.Module): Bitmap? {
        val f = ModulesStore.fileOf(this, m)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 3000 || bounds.outHeight / sample > 3000) sample *= 2
        val opt = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = BitmapFactory.decodeFile(f.absolutePath, opt) ?: return null
        val rot = try {
            when (ExifInterface(f.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (e: Exception) { 0f }
        if (rot == 0f) return raw
        val mx = Matrix().apply { postRotate(rot) }
        return Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, mx, true)
    }

    // ---------------------------------------------------------------- saving marks

    private fun scheduleSave() {
        ui.removeCallbacks(saver)
        ui.postDelayed(saver, 600)
    }

    private fun saveNow() {
        ui.removeCallbacks(saver)
        val k = curKey ?: return
        AnnotStore.set(this, k.first, k.second, ink.strokes)
        AnnotStore.save(this)
    }

    override fun onPause() { saveNow(); super.onPause() }

    override fun onDestroy() {
        saveNow()
        worker.shutdown()
        try { renderer?.close() } catch (e: Exception) { }
        try { pfd?.close() } catch (e: Exception) { }
        super.onDestroy()
    }

    // ---------------------------------------------------------------- share / open elsewhere

    private fun sharePage() {
        val bmp = ink.pageBitmap ?: return
        saveNow()
        try {
            val out = Ink.render(bmp, Color.WHITE, ink.pageWidth, ink.pageHeight, ink.strokes, bmp.width.coerceAtMost(2000))
            val dir = File(cacheDir, "share").apply { mkdirs() }
            dir.listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 3600_000L) it.delete() }
            val base = (if (isPdf) mods[0] else mods[page]).name.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_-]"), "_")
            val f = File(dir, base + "_p" + (page + 1) + ".png")
            f.outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val uri = FileProvider.getUriForFile(this, packageName + ".files", f)
            val i = Intent(Intent.ACTION_SEND)
            i.type = "image/png"
            i.putExtra(Intent.EXTRA_STREAM, uri)
            i.clipData = ClipData.newRawUri(f.name, uri)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Share this page"))
        } catch (e: Exception) { toast("Could not share this page") }
    }

    private fun openExternal() {
        try {
            val m = if (isPdf) mods[0] else mods[page]
            val uri = ModulesStore.uriOf(this, m)
            val i = Intent(Intent.ACTION_VIEW)
            i.setDataAndType(uri, m.mime.ifEmpty { "*/*" })
            i.clipData = ClipData.newRawUri(m.name, uri)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, m.name))
        } catch (e: Exception) { toast("No app can open this file") }
    }
}
