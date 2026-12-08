package com.aamt.schedule

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * One pen / highlighter stroke. Points are stored as x,y pairs NORMALISED to the page
 * (0..1 of its width / height) so a drawing stays on the same spot whatever the zoom or screen size.
 * [width] is a fraction of the page width.
 */
class Stroke(val color: Int, val width: Float, val hl: Boolean, val pts: ArrayList<Float> = ArrayList()) {
    @Transient var path: Path? = null
}

object Ink {
    fun toJson(list: List<Stroke>): JSONArray {
        val a = JSONArray()
        for (s in list) {
            val pts = JSONArray()
            for (v in s.pts) pts.put(Math.round(v * 10000f) / 10000.0)
            a.put(JSONObject().put("c", s.color).put("w", s.width.toDouble()).put("h", s.hl).put("p", pts))
        }
        return a
    }

    fun fromJson(a: JSONArray?): ArrayList<Stroke> {
        val out = ArrayList<Stroke>()
        if (a == null) return out
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val p = o.optJSONArray("p") ?: continue
            val pts = ArrayList<Float>(p.length())
            for (k in 0 until p.length()) pts.add(p.optDouble(k).toFloat())
            if (pts.size >= 2) out.add(Stroke(o.optInt("c", Color.RED), o.optDouble("w", 0.004).toFloat(), o.optBoolean("h", false), pts))
        }
        return out
    }

    private fun buildPath(s: Stroke, cw: Float, ch: Float): Path {
        val p = Path()
        val n = s.pts.size / 2
        if (n == 0) return p
        var px = s.pts[0] * cw
        var py = s.pts[1] * ch
        p.moveTo(px, py)
        if (n == 1) { p.lineTo(px + 0.01f, py + 0.01f); return p }
        for (i in 1 until n) {
            val x = s.pts[i * 2] * cw
            val y = s.pts[i * 2 + 1] * ch
            p.quadTo(px, py, (px + x) / 2f, (py + y) / 2f)
            px = x; py = y
        }
        p.lineTo(px, py)
        return p
    }

    fun pathOf(s: Stroke, cw: Float, ch: Float): Path {
        s.path?.let { return it }
        val p = buildPath(s, cw, ch)
        s.path = p
        return p
    }

    /** Draws every stroke onto [c], which is already scaled so the page is cw x ch units. */
    fun drawStrokes(c: Canvas, list: List<Stroke>, cw: Float, ch: Float, paint: Paint) {
        for (s in list) {
            paint.style = Paint.Style.STROKE
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeCap = if (s.hl) Paint.Cap.SQUARE else Paint.Cap.ROUND
            paint.strokeWidth = s.width * cw
            paint.color = if (s.hl) (s.color and 0x00FFFFFF) or (0x78 shl 24) else s.color
            c.drawPath(pathOf(s, cw, ch), paint)
        }
    }

    /** Renders page + drawings into a new bitmap [outW] pixels wide. */
    fun render(page: Bitmap?, paper: Int, cw: Float, ch: Float, list: List<Stroke>, outW: Int): Bitmap {
        val scale = outW / cw
        val out = Bitmap.createBitmap(outW, max(1, (ch * scale).toInt()), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(paper)
        if (page != null) c.drawBitmap(page, null, RectF(0f, 0f, out.width.toFloat(), out.height.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        c.scale(scale, scale)
        // paths cache is built at cw x ch units, which is the same coordinate system used here
        drawStrokes(c, list, cw, ch, Paint(Paint.ANTI_ALIAS_FLAG))
        return out
    }
}

/**
 * A page (bitmap or blank paper) you can pinch-zoom / pan, and draw on with a pen, a highlighter or an eraser.
 * One finger draws when a drawing tool is selected; two fingers always zoom and pan.
 */
class InkView(ctx: Context) : View(ctx) {
    enum class Mode { TEXT, VIEW, SELECT, PEN, HIGHLIGHT, ERASER }

    var mode = Mode.VIEW
    var penColor = Color.parseColor("#FF3B30")
    var hlColor = Color.parseColor("#FFE600")
    var penWidth = 0.0035f           // fraction of page width
    var hlWidth = 0.022f
    var onChange: (() -> Unit)? = null

    var strokes: ArrayList<Stroke> = ArrayList()
        private set

    private class Act(val added: Stroke?, val removed: List<Pair<Int, Stroke>>)

    private val undoStack = ArrayList<Act>()
    private val redoStack = ArrayList<Act>()
    private var page: Bitmap? = null
    private var paper = Color.WHITE
    var overlayOnly: Boolean = false
        private set
    private var cw = 1000f
    private var ch = 1400f
    private val m = Matrix()
    private val inv = Matrix()
    private var fit = 1f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bgPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val edge = Paint().apply { color = Color.parseColor("#33000000"); style = Paint.Style.STROKE }
    private val vals = FloatArray(9)

    private var cur: Stroke? = null
    private var selectedStroke: Stroke? = null
    private var movingSelection = false
    private var selectionOld: Stroke? = null
    private var selectionIndex = -1
    private var selectionLastX = 0f
    private var selectionLastY = 0f
    private var selectionMoved = false
    private var erasing = false
    private var erased = ArrayList<Pair<Int, Stroke>>()
    private var lastCx = 0f
    private var lastCy = 0f
    private var lastCount = -1

    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val s = scale()
            val target = (s * d.scaleFactor).coerceIn(fit * 0.9f, fit * 8f)
            val f = target / s
            m.postScale(f, f, d.focusX, d.focusY)
            clamp()
            invalidate()
            return true
        }
    })

    /** Show a bitmap page. Strokes are the drawings that belong to it. */
    fun setPage(bmp: Bitmap, list: List<Stroke>) {
        overlayOnly = false
        page = bmp
        paper = Color.WHITE
        cw = bmp.width.toFloat(); ch = bmp.height.toFloat()
        load(list)
    }

    /** Show blank paper of a fixed size (for standalone sketches). */
    fun setPaper(w: Int, h: Int, color: Int, list: List<Stroke>) {
        overlayOnly = false
        page = null
        paper = color
        cw = w.toFloat(); ch = h.toFloat()
        load(list)
    }

    /** Transparent drawing layer that shares the exact bounds of the note text beneath it. */
    fun setOverlay(list: List<Stroke>, pageWidth: Int = 1200, pageHeight: Int = 2000) {
        overlayOnly = true
        page = null
        paper = Color.TRANSPARENT
        cw = pageWidth.coerceAtLeast(1).toFloat()
        ch = pageHeight.coerceAtLeast(1).toFloat()
        load(list)
    }

    fun setPaperColor(color: Int) { paper = color; invalidate() }

    private fun load(list: List<Stroke>) {
        strokes = ArrayList(list)
        for (s in strokes) s.path = null
        undoStack.clear()
        redoStack.clear()
        cur = null
        selectedStroke = null
        fitToView()
        invalidate()
    }

    val pageWidth get() = cw
    val pageHeight get() = ch
    val pageBitmap get() = page
    val paperColor get() = paper

    fun canUndo() = undoStack.isNotEmpty()
    fun canRedo() = redoStack.isNotEmpty()
    fun hasSelection() = selectedStroke != null

    private fun copyStroke(s: Stroke): Stroke = Stroke(s.color, s.width, s.hl, ArrayList(s.pts))

    fun resizeSelected(factor: Float) = transformSelected(factor, 0f)
    fun rotateSelected(degrees: Float) = transformSelected(1f, degrees)

    fun deleteSelected() {
        val selected = selectedStroke ?: return
        val index = strokes.indexOf(selected)
        if (index < 0) return
        val removed = copyStroke(selected)
        strokes.removeAt(index)
        selectedStroke = null
        record(Act(null, listOf(Pair(index, removed))))
        invalidate()
        onChange?.invoke()
    }

    private fun transformSelected(factor: Float, degrees: Float) {
        val old = selectedStroke ?: return
        val index = strokes.indexOf(old)
        if (index < 0) return
        val before = copyStroke(old)
        val after = copyStroke(old)
        var cx = 0f; var cy = 0f
        val count = after.pts.size / 2
        for (i in 0 until count) { cx += after.pts[i * 2]; cy += after.pts[i * 2 + 1] }
        if (count == 0) return
        cx /= count; cy /= count
        val rad = Math.toRadians(degrees.toDouble())
        val cs = kotlin.math.cos(rad).toFloat(); val sn = kotlin.math.sin(rad).toFloat()
        for (i in 0 until count) {
            val x = (after.pts[i * 2] - cx) * factor
            val y = (after.pts[i * 2 + 1] - cy) * factor
            after.pts[i * 2] = (cx + x * cs - y * sn).coerceIn(0f, 1f)
            after.pts[i * 2 + 1] = (cy + x * sn + y * cs).coerceIn(0f, 1f)
        }
        after.path = null
        strokes[index] = after
        selectedStroke = after
        record(Act(after, listOf(Pair(index, before))))
        invalidate(); onChange?.invoke()
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val a = undoStack.removeAt(undoStack.size - 1)
        if (a.added != null) strokes.remove(a.added)
        for ((i, stroke) in a.removed.sortedBy { it.first }) strokes.add(i.coerceAtMost(strokes.size), stroke)
        if (selectedStroke === a.added) selectedStroke = a.removed.firstOrNull()?.second
        redoStack.add(a)
        invalidate()
        onChange?.invoke()
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val a = redoStack.removeAt(redoStack.size - 1)
        if (a.removed.isNotEmpty()) {
            val removed = a.removed.map { it.second }.toSet()
            strokes.removeAll { it in removed }
        }
        if (a.added != null) { strokes.add(a.added); selectedStroke = a.added }
        undoStack.add(a)
        invalidate()
        onChange?.invoke()
    }

    private fun record(action: Act) {
        undoStack.add(action)
        redoStack.clear()
    }

    fun clearAll() {
        if (strokes.isEmpty()) return
        record(Act(null, strokes.mapIndexed { i, s -> Pair(i, s) }))
        strokes.clear()
        invalidate()
        onChange?.invoke()
    }

    fun resetZoom() { fitToView(); invalidate() }

    private fun scale(): Float { m.getValues(vals); return vals[Matrix.MSCALE_X] }

    private fun fitToView() {
        if (width == 0 || height == 0) return
        fit = min(width / cw, height / ch)
        m.reset()
        m.postScale(fit, fit)
        m.postTranslate((width - cw * fit) / 2f, (height - ch * fit) / 2f)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (overlayOnly && w > 0 && h > 0) {
            val oldHeight = ch
            val newHeight = h.toFloat()
            // The note grows as text is added. Preserve each stroke's absolute Y position
            // instead of stretching its normalized coordinate over the new page height.
            if (oldHeight > 0f && oldHeight != newHeight) {
                val factor = oldHeight / newHeight
                for (stroke in strokes) {
                    for (i in 1 until stroke.pts.size step 2) stroke.pts[i] *= factor
                    stroke.path = null
                }
                selectedStroke?.path = null
            }
            cw = w.toFloat()
            ch = newHeight
        }
        fitToView()
    }

    /** Keeps the page from being dragged completely out of view. */
    private fun clamp() {
        m.getValues(vals)
        val s = vals[Matrix.MSCALE_X]
        val w = cw * s
        val h = ch * s
        var tx = vals[Matrix.MTRANS_X]
        var ty = vals[Matrix.MTRANS_Y]
        tx = if (w <= width) (width - w) / 2f else tx.coerceIn(width - w, 0f)
        ty = if (h <= height) (height - h) / 2f else ty.coerceIn(height - h, 0f)
        m.postTranslate(tx - vals[Matrix.MTRANS_X], ty - vals[Matrix.MTRANS_Y])
    }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.concat(m)
        val r = RectF(0f, 0f, cw, ch)
        if (!overlayOnly) {
            paint.style = Paint.Style.FILL
            paint.color = paper
            canvas.drawRect(r, paint)
            page?.let { canvas.drawBitmap(it, null, r, bgPaint) }
        }
        canvas.clipRect(r)
        Ink.drawStrokes(canvas, strokes, cw, ch, paint)
        cur?.let { Ink.drawStrokes(canvas, listOf(it), cw, ch, paint) }
        selectedStroke?.let { selected ->
            val bounds = RectF()
            Ink.pathOf(selected, cw, ch).computeBounds(bounds, true)
            val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#5B8CFF"); style = Paint.Style.STROKE
                strokeWidth = 2f / max(scale(), 0.01f)
                pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f, 5f), 0f)
            }
            canvas.drawRect(bounds, outline)
            val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
            canvas.drawCircle(bounds.right, bounds.bottom, 7f / max(scale(), 0.01f), handle)
        }
        canvas.restore()
    }

    private fun toPage(x: Float, y: Float): FloatArray {
        m.invert(inv)
        val p = floatArrayOf(x, y)
        inv.mapPoints(p)
        return p
    }

    private fun drawing() = mode == Mode.PEN || mode == Mode.HIGHLIGHT

    override fun onTouchEvent(e: MotionEvent): Boolean {
        // In text mode this layer is transparent to touch, allowing the EditText/TextView below it to work.
        if (mode == Mode.TEXT) return false
        scaler.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastCount = 1; lastCx = e.x; lastCy = e.y
                parent?.requestDisallowInterceptTouchEvent(true)
                if (drawing()) beginStroke(e.x, e.y)
                else if (mode == Mode.SELECT) {
                    val p = toPage(e.x, e.y)
                    val radius = 28f / max(scale(), 0.01f)
                    val hit = selectedStroke?.takeIf { hits(it, p[0], p[1], radius) }
                        ?: strokes.asReversed().firstOrNull { hits(it, p[0], p[1], radius) }
                    selectedStroke = hit
                    selectionIndex = hit?.let { strokes.indexOf(it) } ?: -1
                    movingSelection = hit != null && selectedStroke === hit && hits(hit, p[0], p[1], radius)
                    selectionOld = if (movingSelection) copyStroke(hit!!) else null
                    selectionLastX = p[0]; selectionLastY = p[1]; selectionMoved = false
                    invalidate()
                } else if (mode == Mode.ERASER) { erasing = true; erased = ArrayList(); eraseAt(e.x, e.y) }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelStroke()
                lastCount = -1
            }
            MotionEvent.ACTION_POINTER_UP -> lastCount = -1
            MotionEvent.ACTION_MOVE -> {
                if (mode == Mode.SELECT && e.pointerCount == 1 && movingSelection && selectedStroke != null) {
                    val p = toPage(e.x, e.y)
                    val dx = (p[0] - selectionLastX) / cw
                    val dy = (p[1] - selectionLastY) / ch
                    val selected = selectedStroke!!
                    for (i in selected.pts.indices step 2) {
                        selected.pts[i] = (selected.pts[i] + dx).coerceIn(0f, 1f)
                        selected.pts[i + 1] = (selected.pts[i + 1] + dy).coerceIn(0f, 1f)
                    }
                    selected.path = null
                    selectionLastX = p[0]; selectionLastY = p[1]
                    selectionMoved = true
                    invalidate()
                } else if (e.pointerCount > 1 || mode == Mode.VIEW) {
                    var cx = 0f; var cy = 0f
                    for (i in 0 until e.pointerCount) { cx += e.getX(i); cy += e.getY(i) }
                    cx /= e.pointerCount; cy /= e.pointerCount
                    if (lastCount == e.pointerCount && !scaler.isInProgress) {
                        m.postTranslate(cx - lastCx, cy - lastCy)
                        clamp(); invalidate()
                    } else if (scaler.isInProgress) invalidate()
                    lastCx = cx; lastCy = cy; lastCount = e.pointerCount
                } else if (cur != null) {
                    for (h in 0 until e.historySize) addPoint(e.getHistoricalX(h), e.getHistoricalY(h))
                    addPoint(e.x, e.y)
                    invalidate()
                } else if (erasing) eraseAt(e.x, e.y)
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                finishStroke()
                if (mode == Mode.SELECT && movingSelection) {
                    val old = selectionOld
                    val current = selectedStroke
                    if (selectionMoved && old != null && current != null && selectionIndex >= 0) {
                        val replacement = copyStroke(current)
                        strokes[selectionIndex] = replacement
                        selectedStroke = replacement
                        record(Act(replacement, listOf(Pair(selectionIndex, old))))
                        onChange?.invoke()
                    }
                    movingSelection = false; selectionOld = null; selectionIndex = -1
                }
                if (erasing) {
                    erasing = false
                    if (erased.isNotEmpty()) { record(Act(null, erased)); onChange?.invoke() }
                    erased = ArrayList()
                }
                lastCount = -1
            }
            MotionEvent.ACTION_CANCEL -> { cancelStroke(); erasing = false; movingSelection = false; selectionOld = null; lastCount = -1 }
        }
        return true
    }

    private fun beginStroke(x: Float, y: Float) {
        val hl = mode == Mode.HIGHLIGHT
        val s = Stroke(if (hl) hlColor else penColor, if (hl) hlWidth else penWidth, hl)
        cur = s
        addPoint(x, y)
        invalidate()
    }

    private fun addPoint(x: Float, y: Float) {
        val s = cur ?: return
        val p = toPage(x, y)
        val nx = (p[0] / cw).coerceIn(0f, 1f)
        val ny = (p[1] / ch).coerceIn(0f, 1f)
        val n = s.pts.size
        if (n >= 2) {
            val dx = (nx - s.pts[n - 2]) * cw
            val dy = (ny - s.pts[n - 1]) * ch
            if (hypot(dx, dy) < 1.2f / max(scale(), 0.01f) * 0.5f) return   // skip jitter
        }
        s.pts.add(nx); s.pts.add(ny)
        s.path = null
    }

    private fun finishStroke() {
        val s = cur ?: return
        cur = null
        if (s.pts.size >= 2) {
            strokes.add(s)
            record(Act(s, emptyList()))
            onChange?.invoke()
        }
        invalidate()
    }

    private fun cancelStroke() { cur = null; invalidate() }

    private fun eraseAt(x: Float, y: Float) {
        val p = toPage(x, y)
        val rad = 16f * resources.displayMetrics.density / max(scale(), 0.01f)
        var idx = 0
        var any = false
        val keep = ArrayList<Stroke>()
        for (s in strokes) {
            if (hits(s, p[0], p[1], rad)) { erased.add(Pair(idx, s)); any = true } else keep.add(s)
            idx++
        }
        if (any) { strokes.clear(); strokes.addAll(keep); invalidate() }
    }

    private fun hits(s: Stroke, x: Float, y: Float, rad: Float): Boolean {
        val n = s.pts.size / 2
        val r = rad + s.width * cw / 2f
        for (i in 0 until n) {
            val ax = s.pts[i * 2] * cw
            val ay = s.pts[i * 2 + 1] * ch
            if (n == 1 || i == n - 1) { if (hypot(ax - x, ay - y) <= r) return true; continue }
            val bx = s.pts[i * 2 + 2] * cw
            val by = s.pts[i * 2 + 3] * ch
            if (distToSeg(x, y, ax, ay, bx, by) <= r) return true
        }
        return false
    }

    private fun distToSeg(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val l2 = dx * dx + dy * dy
        if (l2 == 0f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }
}
