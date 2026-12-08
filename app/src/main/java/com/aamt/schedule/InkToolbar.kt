package com.aamt.schedule

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast

/**
 * Bottom tool strip used by the PDF / image viewer and by the note sketch pad:
 * Move (zoom + pan) · Pen · Highlighter · Eraser · Undo, plus a colour row for the active tool.
 * Tapping the tool that is already selected cycles its thickness.
 */
class InkToolbar(
    private val ctx: Context,
    private val ink: InkView,
    private val accent: Int,
    private val penColors: IntArray,
    private val hlColors: IntArray,
    private val extra: List<View> = emptyList(),
    startMode: InkView.Mode = InkView.Mode.VIEW,
    private val onModeChanged: (() -> Unit)? = null,
    private val includeTextTool: Boolean = false,
    private val compact: Boolean = false
) {
    val view = LinearLayout(ctx)
    private val colorRow = LinearLayout(ctx)
    private val colorScroll = HorizontalScrollView(ctx)
    private val toolViews = HashMap<InkView.Mode, ImageView>()
    private lateinit var undoBtn: ImageView
    private lateinit var redoBtn: ImageView
    private val penSizes = floatArrayOf(0.002f, 0.0035f, 0.007f)
    private val hlSizes = floatArrayOf(0.014f, 0.022f, 0.036f)
    private var penIdx = 1
    private var hlIdx = 1

    private val MUTED = Color.parseColor("#9FB0CF")
    private val CARD = Color.parseColor("#0B1630")

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    init {
        view.orientation = LinearLayout.VERTICAL
        view.setBackgroundColor(CARD)
        colorScroll.isHorizontalScrollBarEnabled = false
        colorRow.orientation = LinearLayout.HORIZONTAL
        colorRow.gravity = Gravity.CENTER_VERTICAL
        colorRow.setPadding(dp(12), dp(6), dp(12), dp(2))
        colorScroll.addView(colorRow)
        view.addView(colorScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val tools = LinearLayout(ctx)
        tools.orientation = LinearLayout.HORIZONTAL
        tools.gravity = Gravity.CENTER_VERTICAL
        tools.setPadding(dp(8), dp(2), dp(8), dp(4))
        fun tool(mode: InkView.Mode, res: Int, desc: String) {
            val b = ImageView(ctx)
            b.setImageResource(res)
            b.contentDescription = desc
            val size = if (compact) 38 else 50
            val inset = if (compact) 7 else 11
            b.setPadding(dp(inset), dp(inset), dp(inset), dp(inset))
            b.setOnClickListener { select(mode) }
            toolViews[mode] = b
            tools.addView(b, LinearLayout.LayoutParams(dp(size), dp(size)).also { it.setMargins(dp(1), 0, dp(1), 0) })
        }
        if (includeTextTool) tool(InkView.Mode.TEXT, R.drawable.ic_note, "Edit text")
        tool(InkView.Mode.VIEW, R.drawable.ic_move, "Move and zoom")
        tool(InkView.Mode.SELECT, R.drawable.ic_select, "Select and move an annotation")
        tool(InkView.Mode.PEN, R.drawable.ic_edit, "Pen")
        tool(InkView.Mode.HIGHLIGHT, R.drawable.ic_highlight, "Highlighter")
        tool(InkView.Mode.ERASER, R.drawable.ic_eraser, "Eraser")
        val sp = View(ctx)
        tools.addView(sp, LinearLayout.LayoutParams(0, 1, 1f))
        for (x in extra) tools.addView(x)
        undoBtn = ImageView(ctx)
        undoBtn.setImageResource(R.drawable.ic_undo)
        undoBtn.contentDescription = "Undo"
        val actionSize = if (compact) 38 else 46
        val actionHeight = if (compact) 38 else 50
        val actionInset = if (compact) 8 else 12
        undoBtn.setPadding(dp(actionInset), dp(actionInset), dp(actionInset), dp(actionInset))
        undoBtn.setOnClickListener { ink.undo(); refresh() }
        tools.addView(undoBtn, LinearLayout.LayoutParams(dp(actionSize), dp(actionHeight)))
        redoBtn = ImageView(ctx)
        redoBtn.setImageResource(R.drawable.ic_redo)
        redoBtn.contentDescription = "Redo"
        redoBtn.setPadding(dp(actionInset), dp(actionInset), dp(actionInset), dp(actionInset))
        redoBtn.setOnClickListener { ink.redo(); refresh() }
        tools.addView(redoBtn, LinearLayout.LayoutParams(dp(actionSize), dp(actionHeight)))
        val toolScroll = HorizontalScrollView(ctx)
        toolScroll.isHorizontalScrollBarEnabled = false
        toolScroll.addView(tools, FrameLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        view.addView(toolScroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        ink.mode = startMode
        applySizes()
        select(startMode, false)
    }

    private fun applySizes() {
        ink.penWidth = penSizes[penIdx]
        ink.hlWidth = hlSizes[hlIdx]
    }

    fun select(mode: InkView.Mode, cycle: Boolean = true) {
        if (cycle && ink.mode == mode) {
            if (mode == InkView.Mode.PEN) { penIdx = (penIdx + 1) % penSizes.size; toast(listOf("Fine", "Medium", "Thick")[penIdx] + " pen") }
            if (mode == InkView.Mode.HIGHLIGHT) { hlIdx = (hlIdx + 1) % hlSizes.size; toast(listOf("Thin", "Medium", "Wide")[hlIdx] + " highlighter") }
            applySizes()
        }
        ink.mode = mode
        buildColors()
        refresh()
        onModeChanged?.invoke()
    }

    fun refresh() {
        for ((m, b) in toolViews) {
            val on = ink.mode == m
            b.setColorFilter(if (on) Color.parseColor("#0F1D38") else MUTED)
            val g = GradientDrawable()
            g.cornerRadius = dp(14).toFloat()
            g.setColor(if (on) accent else Color.TRANSPARENT)
            b.background = g
        }
        undoBtn.alpha = if (ink.canUndo()) 1f else 0.35f
        redoBtn.alpha = if (ink.canRedo()) 1f else 0.35f
    }

    private fun buildColors() {
        colorRow.removeAllViews()
        val list = when (ink.mode) {
            InkView.Mode.PEN -> penColors
            InkView.Mode.HIGHLIGHT -> hlColors
            else -> null
        }
        colorScroll.visibility = if (list == null) View.GONE else View.VISIBLE
        if (list == null) return
        val current = if (ink.mode == InkView.Mode.PEN) ink.penColor else ink.hlColor
        for (c in list) {
            val d = View(ctx)
            val g = GradientDrawable()
            g.shape = GradientDrawable.OVAL
            g.setColor(c)
            g.setStroke(dp(if (c == current) 3 else 1), if (c == current) Color.WHITE else Color.parseColor("#44FFFFFF"))
            d.background = g
            d.setOnClickListener {
                if (ink.mode == InkView.Mode.PEN) ink.penColor = c else ink.hlColor = c
                buildColors()
            }
            val swatch = if (compact) 22 else 30
            val margin = if (compact) 3 else 5
            colorRow.addView(d, LinearLayout.LayoutParams(dp(swatch), dp(swatch)).also { it.setMargins(dp(margin), dp(2), dp(margin), dp(2)) })
        }
    }

    private fun toast(m: String) = Toast.makeText(ctx, m, Toast.LENGTH_SHORT).show()
}
