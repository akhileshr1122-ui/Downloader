package com.haloapps.downloader.security

import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

/** Kinds of files the cleaner finds. [preselect] = safe to tick by default. */
enum class JunkKind(val title: String, val about: String, val preselect: Boolean) {
    APKS("Installer files", "App installers (.apk) you've downloaded. Apps already installed don't need them.", true),
    THUMBNAILS("Thumbnail caches", "Small preview images. Android makes them again when needed.", true),
    TEMP("Temporary & log files", "Half-finished downloads, temp files, logs and crash dumps older than a day.", true),
    EMPTY("Empty folders", "Folders with nothing in them, left behind by apps.", true),
    HALO("Halo's own cache", "Halo's temporary files. Cleaning backups are kept so Undo still works.", true),
    DUPLICATES("Duplicate files", "Exact copies of the same file. One copy of each is always kept (not ticked).", false),
    LARGE("Large files", "Files over 100 MB, so you can decide. Nothing here is ticked for you.", false),
}

data class JunkFile(
    val path: String,
    val size: Long,
    val kind: JunkKind,
    /** Extra detail, e.g. "already installed" or "copy of DCIM/a.jpg". */
    val note: String = "",
    val modified: Long = 0,
)

data class JunkGroup(val kind: JunkKind, val files: List<JunkFile>) {
    val size get() = files.sumOf { it.size }
}

/**
 * Finds files that can go to free up space: leftover installers, caches, temp files, empty
 * folders, duplicates and big files. Only deletes what you tick, and never touches app data.
 */
class JunkCleaner(context: Context) {
    private val app = context.applicationContext

    private val keepFolders = setOf(
        "android", "dcim", "download", "downloads", "pictures", "music", "movies", "documents",
        "alarms", "notifications", "podcasts", "ringtones", "recordings", "audiobooks", "screenshots",
    )
    private val tempExt = setOf("tmp", "temp", "log", "dmp", "crdownload", "part", "partial", "download", "trace")

    suspend fun scan(progress: (String, Float?) -> Unit): List<JunkGroup> = withContext(Dispatchers.IO) {
        val root = Environment.getExternalStorageDirectory()
        val found = mutableListOf<JunkFile>()
        val all = mutableListOf<File>()
        val dayAgo = System.currentTimeMillis() - 24 * 3600_000L
        var seen = 0

        // Walk storage (skipping other apps' private folders, which Android doesn't allow reading).
        fun walk(dir: File, depth: Int): Boolean {
            val kids = dir.listFiles() ?: return false
            var hasFiles = false
            for (f in kids) {
                if (f.isDirectory) {
                    val rel = f.path.removePrefix(root.path).trimStart('/').lowercase()
                    if (rel == "android/data" || rel == "android/obb" || rel == "android/media") { hasFiles = true; continue }
                    if (depth > 12) { hasFiles = true; continue }
                    val inThumbs = f.name.equals(".thumbnails", true) || f.name.equals(".thumbs", true)
                    val sub = walk(f, depth + 1)
                    if (inThumbs) {
                        f.walkTopDown().filter { it.isFile }.forEach { t ->
                            found += JunkFile(t.path, t.length(), JunkKind.THUMBNAILS, modified = t.lastModified())
                        }
                    }
                    if (!sub && depth >= 1 && f.name.lowercase() !in keepFolders && f.listFiles()?.isEmpty() == true) {
                        found += JunkFile(f.path, 0, JunkKind.EMPTY, modified = f.lastModified())
                    }
                    if (sub) hasFiles = true
                } else {
                    hasFiles = true
                    seen++
                    if (seen % 400 == 0) progress("Looking through files… $seen", null)
                    val ext = f.name.substringAfterLast('.', "").lowercase()
                    val inThumbDir = f.path.lowercase().let { it.contains("/.thumbnails/") || it.contains("/.thumbs/") }
                    if (!inThumbDir) all += f
                    when {
                        inThumbDir -> Unit
                        ext == "apk" || ext == "apks" || ext == "xapk" ->
                            found += JunkFile(f.path, f.length(), JunkKind.APKS, apkNote(f), f.lastModified())
                        (ext in tempExt || f.name.startsWith("~$") || f.name.startsWith(".pending-")) && f.lastModified() < dayAgo ->
                            found += JunkFile(f.path, f.length(), JunkKind.TEMP, modified = f.lastModified())
                        f.length() >= 100L * 1024 * 1024 ->
                            found += JunkFile(f.path, f.length(), JunkKind.LARGE, modified = f.lastModified())
                    }
                }
            }
            return hasFiles
        }
        progress("Looking through files…", null)
        walk(root, 0)
        coroutineContext.ensureActive()

        // Halo's own cache (cleaning backups are kept so Undo keeps working).
        app.cacheDir.walkTopDown().filter { it.isFile }.forEach {
            found += JunkFile(it.path, it.length(), JunkKind.HALO, "Halo cache", it.lastModified())
        }

        // Duplicates: same size → same start/end → same full hash.
        progress("Finding duplicates…", 0f)
        val candidates = all.filter { it.length() >= 20 * 1024 && !it.name.startsWith(".") }
            .groupBy { it.length() }.values.filter { it.size > 1 }
        var done = 0
        for (sameSize in candidates) {
            coroutineContext.ensureActive()
            done++
            if (done % 20 == 0) progress("Finding duplicates…", done.toFloat() / candidates.size)
            val byQuick = sameSize.groupBy { quickHash(it) }.values.filter { it.size > 1 }
            for (q in byQuick) {
                for (same in q.groupBy { fullHash(it) }.values.filter { it.size > 1 }) {
                    // Keep the oldest copy (usually the original); the rest are duplicates.
                    val keep = same.minWith(compareBy<File> { it.lastModified() }.thenBy { it.path.length })
                    same.filter { it != keep }.forEach {
                        found += JunkFile(it.path, it.length(), JunkKind.DUPLICATES, "copy of ${shortPath(keep.path)}", it.lastModified())
                    }
                }
            }
        }

        // A file is listed once, under its most specific kind.
        val unique = found.sortedBy { it.kind.ordinal }.distinctBy { it.path }
        JunkKind.entries.mapNotNull { k ->
            unique.filter { it.kind == k }
                .sortedByDescending { it.size }
                .takeIf { it.isNotEmpty() }?.let { JunkGroup(k, it) }
        }
    }

    /** Deletes the chosen files. Returns (files removed, bytes freed). */
    suspend fun clean(files: List<JunkFile>): Pair<Int, Long> = withContext(Dispatchers.IO) {
        var n = 0
        var bytes = 0L
        val gone = mutableListOf<String>()
        // Files first, then folders (deepest first) so emptied folders can go too.
        for (f in files.sortedWith(compareBy<JunkFile> { it.kind == JunkKind.EMPTY }.thenByDescending { it.path.length })) {
            val file = File(f.path)
            val ok = if (file.isDirectory) file.listFiles()?.isEmpty() == true && file.delete() else file.delete() || !file.exists()
            if (ok) {
                n++
                bytes += f.size
                gone += f.path
            }
        }
        // Let the gallery and file apps know they're gone.
        runCatching { MediaScannerConnection.scanFile(app, gone.toTypedArray(), null, null) }
        n to bytes
    }

    private fun apkNote(f: File): String = runCatching {
        val pm = app.packageManager
        val info = pm.getPackageArchiveInfo(f.path, 0) ?: return ""
        val installed = runCatching { pm.getPackageInfo(info.packageName, 0) }.getOrNull() ?: return "not installed"
        val apkVer = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        val instVer = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else @Suppress("DEPRECATION") installed.versionCode.toLong()
        if (instVer >= apkVer) "already installed" else "newer than the installed app"
    }.getOrElse { if (it is PackageManager.NameNotFoundException) "not installed" else "" }

    private fun quickHash(f: File): String = runCatching {
        val md = MessageDigest.getInstance("MD5")
        RandomAccessFile(f, "r").use { raf ->
            val buf = ByteArray(16 * 1024)
            val n1 = raf.read(buf); if (n1 > 0) md.update(buf, 0, n1)
            if (raf.length() > buf.size * 2) {
                raf.seek(raf.length() / 2); val n2 = raf.read(buf); if (n2 > 0) md.update(buf, 0, n2)
                raf.seek(raf.length() - buf.size); val n3 = raf.read(buf); if (n3 > 0) md.update(buf, 0, n3)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault(f.path)

    private fun fullHash(f: File): String = runCatching {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }.getOrDefault(f.path)

    companion object {
        fun shortPath(path: String): String =
            path.removePrefix(Environment.getExternalStorageDirectory().path).trimStart('/')
    }
}
