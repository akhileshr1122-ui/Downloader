package com.haloapps.downloader.data

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager

data class DownloadRow(
    val id: Long,
    val title: String,
    val description: String,
    val status: Int,
    val downloaded: Long,
    val total: Long,
    val reason: Int,
    val mediaType: String?,
    val url: String = "",
    val localUri: String = "",
) {
    val isDone get() = status == DownloadManager.STATUS_SUCCESSFUL
    val isFailed get() = status == DownloadManager.STATUS_FAILED
    val isActive get() = !isDone && !isFailed

    val progress: Float get() = if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f

    val statusText: String
        get() = when (status) {
            DownloadManager.STATUS_PENDING -> "Waiting"
            DownloadManager.STATUS_RUNNING -> if (total > 0) "${formatBytes(downloaded)} of ${formatBytes(total)}" else formatBytes(downloaded).ifBlank { "Starting" }
            DownloadManager.STATUS_PAUSED -> when (reason) {
                DownloadManager.PAUSED_WAITING_FOR_NETWORK -> "Waiting for network"
                DownloadManager.PAUSED_QUEUED_FOR_WIFI -> "Waiting for Wi-Fi"
                DownloadManager.PAUSED_WAITING_TO_RETRY -> "Retrying…"
                else -> "Paused"
            }
            DownloadManager.STATUS_SUCCESSFUL -> formatBytes(total.takeIf { it > 0 } ?: downloaded)
            DownloadManager.STATUS_FAILED -> "Failed · " + when (reason) {
                DownloadManager.ERROR_INSUFFICIENT_SPACE -> "not enough storage"
                DownloadManager.ERROR_FILE_ALREADY_EXISTS -> "file already exists"
                DownloadManager.ERROR_TOO_MANY_REDIRECTS -> "too many redirects"
                DownloadManager.ERROR_CANNOT_RESUME -> "connection dropped"
                DownloadManager.ERROR_HTTP_DATA_ERROR -> "network error"
                in 400..599 -> "server said $reason"
                else -> "error $reason"
            }
            else -> ""
        }
}

/** Thin wrapper around Android's DownloadManager (background downloads, notifications, resume). */
class Downloader(context: Context) {
    private val app = context.applicationContext
    private val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    private val prefs = app.getSharedPreferences("downloads", Context.MODE_PRIVATE)

    @Synchronized
    private fun ids(): MutableList<Long> =
        prefs.getString("ids", "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }.toMutableList()

    @Synchronized
    private fun save(ids: List<Long>) {
        prefs.edit().putString("ids", ids.joinToString(",")).apply()
    }

    fun isTracked(id: Long) = id in ids()

    fun enqueue(items: List<LinkItem>, folder: String, userAgent: String): Int =
        enqueueIds(items, folder, userAgent).size

    /** Starts the downloads and returns their ids. */
    fun enqueueIds(items: List<LinkItem>, folder: String, userAgent: String): List<Long> {
        val added = mutableListOf<Long>()
        val cookies = runCatching { CookieManager.getInstance() }.getOrNull()
        val list = ids()
        for (item in items) {
            try {
                val uri = Uri.parse(item.url)
                val req = DownloadManager.Request(uri)
                    .setTitle(item.fileName)
                    .setDescription(uri.host.orEmpty())
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Downloader/$folder/${item.fileName}")
                    .setAllowedOverMetered(true)
                    .setAllowedOverRoaming(true)
                req.addRequestHeader("User-Agent", userAgent)
                if (item.referer.isNotBlank()) req.addRequestHeader("Referer", item.referer)
                cookies?.getCookie(item.url)?.takeIf { it.isNotBlank() }?.let { req.addRequestHeader("Cookie", it) }
                item.mimeType?.takeIf { it.isNotBlank() && it != "application/octet-stream" }?.let { req.setMimeType(it) }
                val id = dm.enqueue(req)
                list.add(0, id)
                added += id
            } catch (_: Exception) {
                // Bad URL or unsupported scheme — skip it.
            }
        }
        save(list.take(500))
        return added
    }

    /**
     * Tries a failed download again (same link, same file name and folder).
     * Returns the new id, or null if it couldn't be restarted.
     */
    fun retry(row: DownloadRow, userAgent: String): Long? = try {
        val uri = Uri.parse(row.url)
        val local = Uri.parse(row.localUri).path.orEmpty()
        val sub = local.substringAfter("/Download/", "").ifBlank { "Downloader/${uri.host}/${row.title}" }
        val req = DownloadManager.Request(uri)
            .setTitle(row.title)
            .setDescription(row.description)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, sub)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
        req.addRequestHeader("User-Agent", userAgent)
        runCatching { CookieManager.getInstance().getCookie(row.url) }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.let { req.addRequestHeader("Cookie", it) }
        row.mediaType?.takeIf { it.isNotBlank() && it != "application/octet-stream" }?.let { req.setMimeType(it) }
        runCatching { dm.remove(row.id) }
        val id = dm.enqueue(req)
        val list = ids()
        val at = list.indexOf(row.id)
        if (at >= 0) list[at] = id else list.add(0, id)
        save(list)
        id
    } catch (_: Exception) {
        null
    }

    fun query(): List<DownloadRow> {
        val ids = ids()
        if (ids.isEmpty()) return emptyList()
        val rows = HashMap<Long, DownloadRow>()
        dm.query(DownloadManager.Query().setFilterById(*ids.toLongArray()))?.use { c ->
            val iId = c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val iTitle = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)
            val iDesc = c.getColumnIndexOrThrow(DownloadManager.COLUMN_DESCRIPTION)
            val iStatus = c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val iSoFar = c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val iTotal = c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val iReason = c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
            val iType = c.getColumnIndexOrThrow(DownloadManager.COLUMN_MEDIA_TYPE)
            val iUri = c.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
            val iLocal = c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
            while (c.moveToNext()) {
                val id = c.getLong(iId)
                rows[id] = DownloadRow(
                    id = id,
                    title = c.getString(iTitle).orEmpty(),
                    description = c.getString(iDesc).orEmpty(),
                    status = c.getInt(iStatus),
                    downloaded = c.getLong(iSoFar),
                    total = c.getLong(iTotal),
                    reason = c.getInt(iReason),
                    mediaType = c.getString(iType),
                    url = c.getString(iUri).orEmpty(),
                    localUri = c.getString(iLocal).orEmpty(),
                )
            }
        }
        if (rows.size != ids.size) save(ids.filter { it in rows })
        return ids.mapNotNull { rows[it] }
    }

    fun row(id: Long): DownloadRow? = query().firstOrNull { it.id == id }

    fun openIntent(id: Long): Intent? {
        val uri = dm.getUriForDownloadedFile(id) ?: return null
        val mime = dm.getMimeTypeForDownloadedFile(id) ?: "*/*"
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** Removes from the list only; the file stays in Downloads. */
    fun forget(id: Long) = save(ids().filter { it != id })

    /** Cancels a running download, or deletes a finished file from storage. */
    fun delete(id: Long) {
        runCatching { dm.remove(id) }
        forget(id)
    }

    fun clearFinished(rows: List<DownloadRow>) {
        val finished = rows.filter { !it.isActive }.map { it.id }.toSet()
        save(ids().filter { it !in finished })
    }
}


/** Copies [src] into the public Downloads folder at [subPath]/[name]. Returns true on success. */
fun saveToDownloads(context: Context, src: java.io.File, subPath: String, name: String, mime: String): Boolean = try {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
        val values = android.content.ContentValues().apply {
            put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(android.provider.MediaStore.MediaColumns.MIME_TYPE, mime.ifBlank { "application/octet-stream" })
            put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + subPath)
            put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        if (uri == null) {
            false
        } else {
            resolver.openOutputStream(uri)?.use { out -> src.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, android.content.ContentValues().apply { put(android.provider.MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            true
        }
    } else {
        @Suppress("DEPRECATION")
        val dir = java.io.File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), subPath).apply { mkdirs() }
        var f = java.io.File(dir, name)
        var i = 1
        while (f.exists()) f = java.io.File(dir, name.substringBeforeLast('.', name) + "-${i++}" + name.removePrefix(name.substringBeforeLast('.', name)))
        src.copyTo(f)
        true
    }
} catch (e: Exception) {
    false
}
