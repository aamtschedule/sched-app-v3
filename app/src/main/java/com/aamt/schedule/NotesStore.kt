package com.aamt.schedule

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Notes live in a private file (not only in memory), so they survive closing the app,
 * restarts and app updates. Shape: { "AMT1208": [ {id, ts, created, title, body}, ... ], ... }
 */
object NotesStore {
    private const val FILE = "notes.json"
    private var cache: JSONObject? = null

    @Synchronized
    fun load(ctx: Context): JSONObject {
        cache?.let { return it }
        val f = File(ctx.filesDir, FILE)
        var o: JSONObject? = null
        if (f.exists()) {
            o = try { JSONObject(f.readText()) } catch (e: Exception) {
                try { f.copyTo(File(ctx.filesDir, "notes.damaged.json"), true) } catch (x: Exception) { }
                null
            }
        }
        if (o == null) {
            // first run of this version: bring over notes from the older in-preferences copy
            val old = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE).getString("notes_v1", null)
            o = try { if (old != null) JSONObject(old) else JSONObject() } catch (e: Exception) { JSONObject() }
        }
        cache = o
        return o!!
    }

    @Synchronized
    fun save(ctx: Context) {
        val o = cache ?: return
        try {
            val tmp = File(ctx.filesDir, "$FILE.tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(File(ctx.filesDir, FILE))) File(ctx.filesDir, FILE).writeText(o.toString())
        } catch (e: Exception) { }
    }
}
