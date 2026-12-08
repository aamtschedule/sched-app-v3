package com.aamt.schedule

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import java.io.File

/**
 * Keeps a copy of the notes and uploaded modules in a folder the student picks (for example in Documents).
 * Android deletes an app's private files when it is uninstalled, but not files in a folder the user chose.
 * After reinstalling, pick the same folder once and everything comes back.
 */
object BackupStore {
    private const val DIR = "AAMT Schedule Backup"
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private var task: Runnable? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)

    fun treeUri(ctx: Context): Uri? = prefs(ctx).getString("backup_tree", null)?.let { Uri.parse(it) }

    fun isSet(ctx: Context): Boolean {
        val t = treeUri(ctx) ?: return false
        return try { ctx.contentResolver.persistedUriPermissions.any { it.uri == t && it.isWritePermission } } catch (e: Exception) { false }
    }

    fun setTree(ctx: Context, uri: Uri) { prefs(ctx).edit().putString("backup_tree", uri.toString()).apply() }

    fun statusText(ctx: Context): String {
        val p = prefs(ctx)
        if (!isSet(ctx)) return "Not set up"
        val err = p.getString("backup_err", "") ?: ""
        val last = p.getLong("backup_last", 0L)
        return if (err.isNotEmpty()) "Last backup failed: $err"
        else if (last == 0L) "Waiting for the first backup" else "Last backup " + TimeFmt.stamp(last)
    }

    /** Called whenever notes / modules change; waits a few seconds so typing does not copy files constantly. */
    fun requestMirror(ctx: Context) {
        if (!isSet(ctx)) return
        val app = ctx.applicationContext
        task?.let { main.removeCallbacks(it) }
        val r = Runnable { Thread { mirrorNow(app) }.start() }
        task = r
        main.postDelayed(r, 4000)
    }

    fun mirrorNow(ctx: Context): Boolean = synchronized(lock) {
        val tree = treeUri(ctx) ?: return false
        if (!isSet(ctx)) return false
        val p = prefs(ctx)
        try {
            val root = DocumentFile.fromTreeUri(ctx, tree) ?: return false
            val dir = root.findFile(DIR)?.takeIf { it.isDirectory } ?: root.createDirectory(DIR) ?: return false
            val notes = File(ctx.filesDir, "notes.json")
            if (notes.exists()) put(ctx, dir, "notes.json", "application/json", notes)
            val mods = File(ctx.filesDir, "modules.json")
            if (mods.exists()) put(ctx, dir, "modules.json", "application/json", mods)
            val an = File(ctx.filesDir, "annots.json")
            if (an.exists()) put(ctx, dir, "annots.json", "application/json", an)
            val sd = dir.findFile("sketches")?.takeIf { it.isDirectory } ?: dir.createDirectory("sketches")
            if (sd != null) {
                val have = SketchStore.dir(ctx).listFiles()?.toList() ?: emptyList()
                val names = have.map { it.name }.toHashSet()
                for (f in have) if (sd.findFile(f.name) == null || f.name.endsWith(".json")) put(ctx, sd, f.name,
                    if (f.name.endsWith(".png")) "image/png" else "application/json", f)
                for (f in sd.listFiles()) { val n = f.name ?: continue; if (n !in names) f.delete() }
            }
            val md = dir.findFile("modules")?.takeIf { it.isDirectory } ?: dir.createDirectory("modules")
            if (md != null) {
                val all = ModulesStore.allFiles(ctx)
                val names = all.map { it.file }.toHashSet()
                for (m in all) {
                    if (md.findFile(m.file) != null) continue
                    val src = ModulesStore.fileOf(ctx, m)
                    if (src.exists()) copyTo(ctx, md, m.file, m.mime.ifEmpty { "application/octet-stream" }, src)
                }
                for (f in md.listFiles()) { val n = f.name ?: continue; if (n !in names) f.delete() }
            }
            p.edit().putLong("backup_last", System.currentTimeMillis()).putString("backup_err", "").apply()
            true
        } catch (e: Exception) {
            p.edit().putString("backup_err", (e.message ?: "unknown error").take(60)).apply()
            false
        }
    }

    private fun put(ctx: Context, dir: DocumentFile, name: String, mime: String, src: File) {
        dir.findFile(name)?.delete()
        copyTo(ctx, dir, name, mime, src)
    }

    private fun copyTo(ctx: Context, dir: DocumentFile, name: String, mime: String, src: File) {
        val f = dir.createFile(mime, name) ?: return
        ctx.contentResolver.openOutputStream(f.uri, "wt")?.use { o -> src.inputStream().use { it.copyTo(o) } }
    }

    private fun readText(ctx: Context, f: DocumentFile): String? =
        try { ctx.contentResolver.openInputStream(f.uri)?.use { it.readBytes().toString(Charsets.UTF_8) } } catch (e: Exception) { null }

    /** Pulls everything from the chosen folder that this phone does not have. Returns (notes added, modules added) or null if no backup was found. */
    fun restore(ctx: Context, tree: Uri): Pair<Int, Int>? {
        val root = DocumentFile.fromTreeUri(ctx, tree) ?: return null
        val dir = if (root.findFile("notes.json") != null || root.findFile("modules.json") != null) root
                  else root.findFile(DIR)?.takeIf { it.isDirectory } ?: return null
        var notes = 0
        var mods = 0
        dir.findFile("notes.json")?.let { f ->
            readText(ctx, f)?.let { t -> try { notes = NotesStore.mergeFrom(ctx, JSONObject(t)) } catch (e: Exception) { } }
        }
        dir.findFile("annots.json")?.let { f -> readText(ctx, f)?.let { t -> try { AnnotStore.mergeFrom(ctx, JSONObject(t)) } catch (e: Exception) { } } }
        dir.findFile("sketches")?.listFiles()?.forEach { f ->
            val n = f.name ?: return@forEach
            val out = File(SketchStore.dir(ctx), n)
            if (!out.exists()) try { ctx.contentResolver.openInputStream(f.uri)?.use { i -> out.outputStream().use { o -> i.copyTo(o) } } } catch (e: Exception) { }
        }
        val md = dir.findFile("modules")
        dir.findFile("modules.json")?.let { f ->
            readText(ctx, f)?.let { t ->
                try {
                    mods = ModulesStore.mergeFrom(ctx, JSONObject(t)) { name ->
                        val src = md?.findFile(name)
                        if (src == null) false else try {
                            val out = File(ModulesStore.filesDir(ctx), name)
                            ctx.contentResolver.openInputStream(src.uri)?.use { i -> out.outputStream().use { o -> i.copyTo(o) } } != null
                        } catch (e: Exception) { false }
                    }
                } catch (e: Exception) { }
            }
        }
        return Pair(notes, mods)
    }
}
