package com.aamt.schedule

import android.content.Context
import org.json.JSONArray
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
        BackupStore.requestMirror(ctx)
    }

    /** Adds notes from a backup that this phone does not have yet. Returns how many were added. */
    @Synchronized
    fun mergeFrom(ctx: Context, incoming: JSONObject): Int {
        val root = load(ctx)
        var added = 0
        for (k in incoming.keys()) {
            val src = incoming.optJSONArray(k) ?: continue
            val dst = root.optJSONArray(k) ?: JSONArray().also { root.put(k, it) }
            val have = HashSet<String>()
            for (i in 0 until dst.length()) { val n = dst.optJSONObject(i) ?: continue; have.add(n.optString("id")); have.add(n.optString("uid")) }
            for (i in 0 until src.length()) {
                val n = src.optJSONObject(i) ?: continue
                val id = n.optString("id"); val uid = n.optString("uid")
                if (have.contains(id) || (uid.isNotEmpty() && have.contains(uid))) continue
                dst.put(n); added++
            }
        }
        if (added > 0) save(ctx)
        return added
    }
}
