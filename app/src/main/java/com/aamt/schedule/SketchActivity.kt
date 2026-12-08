package com.aamt.schedule

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Sketch pad for a note: draw an illustration, diagram or doodle that sits beside the note text.
 *
 * extras in : "id" (existing sketch to edit, or empty for a new one), "accent" (Int colour)
 * result    : RESULT_OK + "id"   -> saved
 *             RESULT_FIRST_USER + "id" -> deleted
 */
class SketchActivity : Activity() {
    private val BG = Color.parseColor("#050A15")
    private val CARD = Color.parseColor("#0B1630")
    private val MATCH = LinearLayout.LayoutParams.MATCH_PARENT
    private val WRAP = LinearLayout.LayoutParams.WRAP_CONTENT

    private lateinit var ink: InkView
    private lateinit var toolbar: InkToolbar
    private var id = ""
    private var isNew = true
    private var light = false
    private var dirty = false
    private var accent = Color.parseColor("#5B8CFF")

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = BG
        window.navigationBarColor = CARD
        accent = intent.getIntExtra("accent", accent)
        val given = intent.getStringExtra("id") ?: ""
        isNew = given.isEmpty() || !SketchStore.exists(this, given)
        id = if (given.isEmpty()) System.currentTimeMillis().toString() + (Math.random() * 1000).toInt() else given
        val loaded = if (isNew) null else SketchStore.load(this, id)
        light = loaded?.light ?: false

        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(Color.parseColor("#1A2236"))

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setBackgroundColor(BG)
        bar.setPadding(dp(6), dp(4), dp(10), dp(4))
        bar.addView(btn(R.drawable.ic_back, "Back") { finishSaving() })
        val t = TextView(this)
        t.text = "Sketch"
        t.setTextColor(Color.WHITE)
        t.textSize = 16f
        t.setTypeface(t.typeface, Typeface.BOLD)
        bar.addView(t, LinearLayout.LayoutParams(0, WRAP, 1f).also { it.leftMargin = dp(4) })
        bar.addView(btn(R.drawable.ic_trash, "Delete sketch") { confirmDelete() }.also { it.setColorFilter(Color.parseColor("#FF6B6B")) })
        bar.addView(btn(R.drawable.ic_image, "Paper: dark / light") { togglePaper() })
        val done = LinearLayout(this)
        done.orientation = LinearLayout.HORIZONTAL
        done.gravity = Gravity.CENTER_VERTICAL
        done.background = GradientDrawable().also { it.setColor(accent); it.cornerRadius = dp(18).toFloat() }
        done.setPadding(dp(12), dp(7), dp(14), dp(7))
        val dc = ImageView(this)
        dc.setImageResource(R.drawable.ic_check)
        dc.setColorFilter(Color.parseColor("#0F1D38"))
        done.addView(dc, LinearLayout.LayoutParams(dp(16), dp(16)))
        val dt = TextView(this)
        dt.text = "Done"
        dt.setTextColor(Color.parseColor("#0F1D38"))
        dt.textSize = 13f
        dt.setTypeface(dt.typeface, Typeface.BOLD)
        done.addView(dt, LinearLayout.LayoutParams(WRAP, WRAP).also { it.leftMargin = dp(6) })
        done.setOnClickListener { finishSaving() }
        bar.addView(done)
        col.addView(bar, LinearLayout.LayoutParams(MATCH, WRAP))

        ink = InkView(this)
        ink.setPaper(SketchStore.W, SketchStore.H, if (light) SketchStore.LIGHT else SketchStore.DARK, loaded?.strokes ?: emptyList())
        ink.penColor = if (light) Color.parseColor("#111111") else Color.WHITE
        col.addView(ink, LinearLayout.LayoutParams(MATCH, 0, 1f))

        val clear = btn(R.drawable.ic_delete, "Clear all") { clearAll() }
        clear.setColorFilter(Color.parseColor("#9FB0CF"))
        toolbar = InkToolbar(this, ink, accent,
            intArrayOf(Color.WHITE, Color.parseColor("#111111"), Color.parseColor("#FF5C5C"), Color.parseColor("#FF9F43"),
                Color.parseColor("#FFE600"), Color.parseColor("#3DDC97"), Color.parseColor("#5CE1FF"),
                Color.parseColor("#5B8CFF"), Color.parseColor("#C084FC")),
            intArrayOf(Color.parseColor("#FFE600"), Color.parseColor("#7CFF6B"), Color.parseColor("#FF7ADF"),
                Color.parseColor("#5CE1FF"), Color.parseColor("#FFA94D")),
            listOf(clear), InkView.Mode.PEN)
        ink.onChange = { dirty = true; toolbar.refresh() }
        col.addView(toolbar.view, LinearLayout.LayoutParams(MATCH, WRAP))
        setContentView(col)
    }

    private fun btn(res: Int, desc: String, onClick: () -> Unit): ImageView {
        val v = ImageView(this)
        v.setImageResource(res)
        v.setColorFilter(Color.WHITE)
        v.contentDescription = desc
        v.setPadding(dp(11), dp(11), dp(11), dp(11))
        v.setOnClickListener { onClick() }
        v.layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
        return v
    }

    private fun togglePaper() {
        light = !light
        ink.setPaperColor(if (light) SketchStore.LIGHT else SketchStore.DARK)
        ink.penColor = if (light) Color.parseColor("#111111") else Color.WHITE
        dirty = true
        toolbar.select(ink.mode, false)
    }

    private fun clearAll() {
        if (ink.strokes.isEmpty()) return
        AlertDialog.Builder(this).setTitle("Clear the whole sketch?").setMessage("You can still undo it.")
            .setPositiveButton("Clear") { _, _ -> ink.clearAll() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun confirmDelete() {
        if (isNew && ink.strokes.isEmpty()) { setResult(RESULT_CANCELED); finish(); return }
        AlertDialog.Builder(this).setTitle("Delete this sketch?").setMessage("It will be removed from the note.")
            .setPositiveButton("Delete") { _, _ ->
                SketchStore.delete(this, id)
                setResult(RESULT_FIRST_USER, Intent().putExtra("id", id))
                finish()
            }.setNegativeButton("Cancel", null).show()
    }

    private fun finishSaving() {
        if (ink.strokes.isEmpty()) {
            // an empty page is not worth keeping
            if (isNew) { setResult(RESULT_CANCELED); finish(); return }
            SketchStore.delete(this, id)
            setResult(RESULT_FIRST_USER, Intent().putExtra("id", id))
            finish()
            return
        }
        if (dirty || isNew) {
            if (!SketchStore.save(this, id, ink.strokes, light)) { Toast.makeText(this, "Could not save the sketch", Toast.LENGTH_SHORT).show(); return }
        }
        setResult(RESULT_OK, Intent().putExtra("id", id))
        finish()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { finishSaving() }

    /** Leaving the app mid-drawing keeps the work. */
    override fun onPause() {
        if (dirty && ink.strokes.isNotEmpty()) { SketchStore.save(this, id, ink.strokes, light); isNew = false; dirty = false }
        super.onPause()
    }
}
