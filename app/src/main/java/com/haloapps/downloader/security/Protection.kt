package com.haloapps.downloader.security

import android.Manifest
import android.app.DownloadManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.haloapps.downloader.MainActivity
import com.haloapps.downloader.R
import com.haloapps.downloader.data.Downloader
import com.haloapps.downloader.data.FileTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.OutputStream

/** All the antivirus actions: scan, clean, quarantine, restore. */
class Protection(context: Context) {
    private val app = context.applicationContext
    val store = SecurityStore(app)
    private val downloader = Downloader(app)
    private val scanner = ThreatScanner(app, store)
    private val dm = app.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    /** Queue a background scan of a finished download. */
    fun requestScan(downloadId: Long) {
        store.setScanning(downloadId, true)
        val work = OneTimeWorkRequestBuilder<ScanWorker>()
            .setInputData(workDataOf(ScanWorker.KEY_ID to downloadId))
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork("scan-$downloadId", ExistingWorkPolicy.REPLACE, work)
    }

    suspend fun scanDownload(downloadId: Long): ScanReport? {
        val row = withContext(Dispatchers.IO) { downloader.row(downloadId) }
        if (row == null || !row.isDone) {
            store.setScanning(downloadId, false)
            return null
        }
        return try {
            val report = scanner.scan(DownloadSource(app, downloadId, row.title))
            store.saveReport(downloadId, report)
            report
        } catch (e: Exception) {
            store.setScanning(downloadId, false)
            null
        }
    }

    /** Applies the safe fix: writes a cleaned copy and deletes the infected original. */
    suspend fun clean(downloadId: Long): String = withContext(Dispatchers.IO) {
        val report = store.report(downloadId) ?: return@withContext "Scan the file first"
        val name = report.fileName
        val cleanedName = name.substringBeforeLast('.', name) + " (cleaned)" +
            (FileTypes.extOf(name).takeIf { it.isNotEmpty() }?.let { ".$it" } ?: "")
        val source = DownloadSource(app, downloadId, name)
        val target = createDownloadFile(cleanedName) ?: return@withContext "Couldn't create the cleaned file"
        val message = try {
            when (report.fix) {
                Fix.STRIP_PDF_SCRIPTS -> {
                    val bytes = source.open().use { it.readBytes() }
                    val n = PdfCleaner.clean(bytes)
                    target.stream.use { it.write(bytes) }
                    "Removed $n dangerous item${if (n == 1) "" else "s"} from the PDF"
                }
                Fix.REMOVE_ARCHIVE_ENTRIES -> {
                    val removed = source.open().use { input -> target.stream.use { ArchiveCleaner.clean(input, it) } }
                    "Removed ${removed.size} risky file${if (removed.size == 1) "" else "s"} from the archive"
                }
                Fix.NONE -> {
                    target.stream.close()
                    target.discard()
                    return@withContext "This file can't be repaired — quarantine or delete it"
                }
            }
        } catch (e: Exception) {
            runCatching { target.stream.close() }
            target.discard()
            return@withContext "Cleaning failed: ${e.message ?: "unknown error"}"
        }
        target.finish()

        // Re-scan the cleaned copy so you can see it's safe now.
        val after = target.scanSource?.let { runCatching { scanner.scan(it) }.getOrNull() }
        store.addCleaned(CleanedFile(cleanedName, target.uri.toString(), after, System.currentTimeMillis()))

        // Remove the infected original.
        downloader.delete(downloadId)
        store.forget(downloadId)
        message + if (after != null && after.verdict == Verdict.CLEAN) ". The clean copy passed a re-scan." else "."
    }

    /** Moves the file out of Downloads into the app's private quarantine folder. */
    suspend fun quarantine(downloadId: Long): String = withContext(Dispatchers.IO) {
        val report = store.report(downloadId)
        val row = downloader.row(downloadId) ?: return@withContext "File not found"
        val dir = File(app.filesDir, "quarantine").apply { mkdirs() }
        val dest = File(dir, "${System.currentTimeMillis()}_${FileTypes.sanitize(row.title)}")
        try {
            DownloadSource(app, downloadId, row.title).open().use { input -> dest.outputStream().use { input.copyTo(it) } }
        } catch (e: Exception) {
            dest.delete()
            return@withContext "Couldn't quarantine: ${e.message ?: "unknown error"}"
        }
        store.addQuarantined(QuarantinedFile(row.title, dest.path, report?.summary ?: "Moved by you", dest.length(), System.currentTimeMillis()))
        downloader.delete(downloadId)
        store.forget(downloadId)
        "Moved to quarantine — it can't be opened from Downloads anymore"
    }

    suspend fun deleteDownload(downloadId: Long) = withContext(Dispatchers.IO) {
        downloader.delete(downloadId)
        store.forget(downloadId)
    }

    suspend fun restore(file: QuarantinedFile): String = withContext(Dispatchers.IO) {
        val src = File(file.path)
        if (!src.exists()) {
            store.removeQuarantined(file.path)
            return@withContext "File is gone"
        }
        val target = createDownloadFile(file.name) ?: return@withContext "Couldn't restore"
        try {
            src.inputStream().use { input -> target.stream.use { input.copyTo(it) } }
            target.finish()
        } catch (e: Exception) {
            target.discard()
            return@withContext "Couldn't restore: ${e.message}"
        }
        src.delete()
        store.removeQuarantined(file.path)
        "Restored to Downloads/Downloader/Cleaned"
    }

    fun deleteQuarantined(file: QuarantinedFile) {
        File(file.path).delete()
        store.removeQuarantined(file.path)
    }

    fun deleteCleaned(file: CleanedFile) {
        runCatching { app.contentResolver.delete(Uri.parse(file.uri), null, null) }
        runCatching { Uri.parse(file.uri).path?.let { if (file.uri.startsWith("file:")) File(it).delete() } }
        store.removeCleaned(file.uri)
    }

    fun openCleanedIntent(file: CleanedFile): Intent {
        val uri = Uri.parse(file.uri)
        return if (uri.scheme == "content") {
            val mime = app.contentResolver.getType(uri)
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(FileTypes.extOf(file.name)) ?: "*/*"
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        } else {
            Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    // ---- Writing new files into Downloads/Downloader/Cleaned ----

    private inner class NewFile(
        val uri: Uri,
        val stream: OutputStream,
        private val pendingValues: Boolean,
        val file: File?,
        val displayName: String,
    ) {
        val scanSource: ScanSource?
            get() = if (file != null) FileSource(file, displayName) else UriSource(app, uri, displayName)

        fun finish() {
            if (pendingValues && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                app.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            }
        }

        fun discard() {
            if (file != null) file.delete() else runCatching { app.contentResolver.delete(uri, null, null) }
        }
    }

    private fun createDownloadFile(name: String): NewFile? {
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(FileTypes.extOf(name)) ?: "application/octet-stream"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Downloader/Cleaned")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            val stream = app.contentResolver.openOutputStream(uri) ?: return null
            NewFile(uri, stream, true, null, name)
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Downloader/Cleaned")
            dir.mkdirs()
            var f = File(dir, name)
            var i = 1
            while (f.exists()) f = File(dir, name.substringBeforeLast('.', name) + "-$i" + name.substring(name.substringBeforeLast('.', name).length)).also { i++ }
            NewFile(Uri.fromFile(f), f.outputStream(), false, f, name)
        }
    }

    companion object {
        const val CHANNEL = "security"

        fun notifyThreat(context: Context, downloadId: Long, report: ScanReport) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return
            val nm = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Download protection", NotificationManager.IMPORTANCE_HIGH))
            }
            val open = PendingIntent.getActivity(
                context, downloadId.toInt(),
                Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN_DOWNLOADS, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val title = if (report.verdict == Verdict.DANGEROUS) "Threat found in ${report.fileName}" else "${report.fileName} looks suspicious"
            val n = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(report.summary + " — tap to clean or quarantine")
                .setStyle(NotificationCompat.BigTextStyle().bigText(report.summary + "\n\nTap to clean or quarantine it."))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            runCatching { NotificationManagerCompat.from(context).notify(downloadId.toInt(), n) }
        }
    }
}

/** Fires when Android finishes any download; scans the ones this app started. */
class DownloadCompleteReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
        if (id < 0) return
        val protection = Protection(context)
        if (!protection.store.autoScan) return
        if (!Downloader(context).isTracked(id)) return
        protection.requestScan(id)
    }
}

class ScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getLong(KEY_ID, -1L)
        if (id < 0) return Result.failure()
        val report = Protection(applicationContext).scanDownload(id) ?: return Result.success()
        if (report.verdict != Verdict.CLEAN) Protection.notifyThreat(applicationContext, id, report)
        return Result.success()
    }

    companion object {
        const val KEY_ID = "download_id"
    }
}
