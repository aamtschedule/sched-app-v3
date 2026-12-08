package com.aamt.schedule

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Highlights and pen marks drawn on PDF pages / pictures.
 * One file (annots.json) maps "moduleId#page" to a list of strokes. Original files are never modified.
 */
object AnnotStore {
    private const val FILE = "annots.json"
    private var cache: JSONObject? = null

    @Synchronized
    private fun root(ctx: Context): JSONObject {
        cache?.let { return it }
        val f = File(ctx.filesDir, FILE)
        val o = try { if (f.exists()) JSONObject(f.readText()) else JSONObject() } catch (e: Exception) { JSONObject() }
        cache = o
        return o
    }

    @Synchronized
    fun get(ctx: Context, moduleId: String, page: Int): ArrayList<Stroke> =
        Ink.fromJson(root(ctx).optJSONArray("$moduleId#$page"))

    @Synchronized
    fun set(ctx: Context, moduleId: String, page: Int, list: List<Stroke>) {
        val o = root(ctx)
        if (list.isEmpty()) o.remove("$moduleId#$page") else o.put("$moduleId#$page", Ink.toJson(list))
    }

    @Synchronized
    fun count(ctx: Context, moduleId: String): Int {
        var n = 0
        val o = root(ctx)
        for (k in o.keys()) if (k.startsWith("$moduleId#")) n++
        return n
    }

    @Synchronized
    fun removeFor(ctx: Context, moduleId: String) {
        val o = root(ctx)
        val dead = ArrayList<String>()
        for (k in o.keys()) if (k.startsWith("$moduleId#")) dead.add(k)
        for (k in dead) o.remove(k)
        save(ctx)
    }

    @Synchronized
    fun save(ctx: Context) {
        val o = cache ?: return
        try {
            val tmp = File(ctx.filesDir, "$FILE.tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(File(ctx.filesDir, FILE))) File(ctx.filesDir, FILE).writeText(o.toString())
        } catch (e: Exception) { }
        BackupStore.requestMirror(ctx)
    }

    /** Adds pages from a backup that this phone does not have yet. */
    @Synchronized
    fun mergeFrom(ctx: Context, incoming: JSONObject): Int {
        val o = root(ctx)
        var added = 0
        for (k in incoming.keys()) if (!o.has(k)) { o.put(k, incoming.get(k)); added++ }
        if (added > 0) save(ctx)
        return added
    }
}

/**
 * Drawings that belong to a note. Each sketch is two files in /files/sketches:
 *   <id>.json  the editable strokes  (+ paper colour)
 *   <id>.png   the picture shown inside the note
 */
object SketchStore {
    const val W = 1200
    const val H = 900
    val DARK = android.graphics.Color.parseColor("#0E1A33")
    val LIGHT = android.graphics.Color.parseColor("#FAFAF5")

    fun dir(ctx: Context): File = File(ctx.filesDir, "sketches").apply { mkdirs() }
    fun png(ctx: Context, id: String) = File(dir(ctx), "$id.png")
    fun json(ctx: Context, id: String) = File(dir(ctx), "$id.json")
    fun exists(ctx: Context, id: String) = png(ctx, id).exists()

    class Loaded(val strokes: ArrayList<Stroke>, val light: Boolean,
                 val width: Int = W, val height: Int = H)

    fun load(ctx: Context, id: String): Loaded? = try {
        val o = JSONObject(json(ctx, id).readText())
        Loaded(Ink.fromJson(o.optJSONArray("s")), o.optString("paper") == "light",
            o.optInt("w", W).coerceAtLeast(1), o.optInt("h", H).coerceAtLeast(1))
    } catch (e: Exception) { null }

    fun save(ctx: Context, id: String, strokes: List<Stroke>, light: Boolean,
             width: Int = W, height: Int = H): Boolean {
        return try {
            val w = width.coerceAtLeast(1)
            val h = height.coerceAtLeast(1)
            val paper = if (light) LIGHT else DARK
            val bmp = Ink.render(null, paper, w.toFloat(), h.toFloat(), strokes, w)
            png(ctx, id).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            val o = JSONObject().put("paper", if (light) "light" else "dark")
                .put("w", w).put("h", h).put("s", Ink.toJson(strokes))
            json(ctx, id).writeText(o.toString())
            BackupStore.requestMirror(ctx)
            true
        } catch (e: Exception) { false }
    }

    fun delete(ctx: Context, id: String) {
        try { png(ctx, id).delete(); json(ctx, id).delete() } catch (e: Exception) { }
        BackupStore.requestMirror(ctx)
    }

    /** Small picture for lists. */
    fun thumb(ctx: Context, id: String, targetW: Int): Bitmap? = try {
        val opt = BitmapFactory.Options().apply { inSampleSize = (W / targetW.coerceAtLeast(1)).coerceAtLeast(1) }
        BitmapFactory.decodeFile(png(ctx, id).absolutePath, opt)
    } catch (e: Exception) { null }

    // ---- travelling with a shared note file ----

    /** (png as base64, strokes json) or null when the sketch is gone. */
    fun pack(ctx: Context, id: String): Pair<String, String>? = try {
        val bos = ByteArrayOutputStream()
        png(ctx, id).inputStream().use { it.copyTo(bos) }
        Pair(Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP), json(ctx, id).takeIf { it.exists() }?.readText() ?: "")
    } catch (e: Exception) { null }

    fun unpack(ctx: Context, id: String, pngB64: String, jsonText: String): Boolean = try {
        png(ctx, id).writeBytes(Base64.decode(pngB64, Base64.DEFAULT))
        if (jsonText.isNotEmpty()) json(ctx, id).writeText(jsonText)
        true
    } catch (e: Exception) { false }
}
