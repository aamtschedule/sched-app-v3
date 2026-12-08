package com.aamt.schedule

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Class modules (PDFs, slides, docs, pictures ...) a student attaches to a subject.
 * Files are copied into the app's private storage, so they keep working when the original is moved or deleted.
 * Shape of modules.json: { "AMT1208": [ {id, name, size, mime, ts, file}, ... ] }
 */
object ModulesStore {
    data class Module(val id: String, val name: String, val size: Long, val mime: String, val ts: Long, val file: String)

    private const val FILE = "modules.json"
    const val MAX_BYTES = 200L * 1024 * 1024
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
    private fun save(ctx: Context) {
        val o = cache ?: return
        try {
            val tmp = File(ctx.filesDir, "$FILE.tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(File(ctx.filesDir, FILE))) File(ctx.filesDir, FILE).writeText(o.toString())
        } catch (e: Exception) { }
        BackupStore.requestMirror(ctx)
    }

    private fun dir(ctx: Context): File = File(ctx.filesDir, "modules").apply { mkdirs() }

    fun fileOf(ctx: Context, m: Module): File = File(dir(ctx), m.file)

    fun uriOf(ctx: Context, m: Module): Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", fileOf(ctx, m))

    @Synchronized
    fun list(ctx: Context, subject: String): List<Module> {
        val a = root(ctx).optJSONArray(subject) ?: return emptyList()
        val out = ArrayList<Module>()
        for (i in 0 until a.length()) {
            val x = a.optJSONObject(i) ?: continue
            out.add(Module(x.optString("id"), x.optString("name"), x.optLong("size"), x.optString("mime"), x.optLong("ts"), x.optString("file")))
        }
        return out
    }

    fun find(ctx: Context, subject: String, id: String): Module? = list(ctx, subject).firstOrNull { it.id == id }

    fun isImage(m: Module): Boolean {
        val ext = m.name.substringAfterLast('.', "").lowercase(Locale.US)
        return m.mime.startsWith("image/") || ext in listOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic")
    }

    fun isPdf(m: Module): Boolean = m.mime == "application/pdf" || m.name.lowercase(Locale.US).endsWith(".pdf")

    fun allFiles(ctx: Context): List<Module> {
        val out = ArrayList<Module>()
        for (k in root(ctx).keys()) out.addAll(list(ctx, k))
        return out
    }

    fun filesDir(ctx: Context): File = dir(ctx)

    /** Restores modules from a backup: [copier] copies the stored file back, returns false when it is missing. */
    @Synchronized
    fun mergeFrom(ctx: Context, incoming: JSONObject, copier: (String) -> Boolean): Int {
        val o = root(ctx)
        var added = 0
        for (k in incoming.keys()) {
            val src = incoming.optJSONArray(k) ?: continue
            val dst = o.optJSONArray(k) ?: JSONArray().also { o.put(k, it) }
            val have = HashSet<String>()
            for (i in 0 until dst.length()) have.add(dst.optJSONObject(i)?.optString("id") ?: "")
            for (i in 0 until src.length()) {
                val x = src.optJSONObject(i) ?: continue
                if (have.contains(x.optString("id"))) continue
                if (!copier(x.optString("file"))) continue
                dst.put(x); added++
            }
        }
        if (added > 0) save(ctx)
        return added
    }

    fun count(ctx: Context, subject: String): Int = list(ctx, subject).size

    /** Copies the picked file into private storage. Blocking: call from a background thread. */
    @Synchronized
    fun add(ctx: Context, subject: String, uri: Uri): Module? {
        val cr = ctx.contentResolver
        var name = "file"
        var size = -1L
        try {
            cr.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (ni >= 0) name = c.getString(ni) ?: name
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (e: Exception) { }
        if (size > MAX_BYTES) return null
        val now = System.currentTimeMillis()
        val id = now.toString() + (Math.random() * 1000).toInt()
        val stored = id + "_" + name.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
        val out = File(dir(ctx), stored)
        try {
            val input = cr.openInputStream(uri) ?: return null
            input.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
        } catch (e: Exception) { out.delete(); return null }
        val len = out.length()
        if (len > MAX_BYTES) { out.delete(); return null }
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        val mime = cr.getType(uri) ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        val o = root(ctx)
        val a = o.optJSONArray(subject) ?: JSONArray().also { o.put(subject, it) }
        val m = JSONObject().put("id", id).put("name", name).put("size", len).put("mime", mime).put("ts", now).put("file", stored)
        val fresh = JSONArray()
        fresh.put(m)
        for (i in 0 until a.length()) fresh.put(a.get(i))
        o.put(subject, fresh)
        save(ctx)
        return Module(id, name, len, mime, now, stored)
    }

    @Synchronized
    fun rename(ctx: Context, subject: String, id: String, newName: String) {
        val a = root(ctx).optJSONArray(subject) ?: return
        for (i in 0 until a.length()) {
            val x = a.optJSONObject(i) ?: continue
            if (x.optString("id") == id) { x.put("name", newName); break }
        }
        save(ctx)
    }

    @Synchronized
    fun remove(ctx: Context, subject: String, id: String) {
        val a = root(ctx).optJSONArray(subject) ?: return
        val keep = JSONArray()
        for (i in 0 until a.length()) {
            val x = a.optJSONObject(i) ?: continue
            if (x.optString("id") == id) {
                try { File(dir(ctx), x.optString("file")).delete() } catch (e: Exception) { }
                try { AnnotStore.removeFor(ctx, id) } catch (e: Exception) { }
            }
            else keep.put(x)
        }
        root(ctx).put(subject, keep)
        save(ctx)
    }

    fun sizeText(b: Long): String = when {
        b >= 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f GB", b / 1073741824.0)
        b >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", b / 1048576.0)
        b >= 1024 -> String.format(Locale.US, "%d KB", b / 1024)
        else -> "$b B"
    }
}
