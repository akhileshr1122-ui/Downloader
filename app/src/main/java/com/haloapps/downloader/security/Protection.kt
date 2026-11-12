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

    /**
     * Removes the harmful part of a download. The cleaned copy must pass [SafeCleaner]'s checks
     * before anything changes; the untouched original is kept privately so it can be restored.
     */
    suspend fun clean(downloadId: Long): String = withContext(Dispatchers.IO) {
        val report = store.report(downloadId) ?: return@withContext "Scan the file first"
        val name = report.fileName
        val work = File(app.cacheDir, "clean").apply { mkdirs() }
        val originalCopy = File(work, "orig-${System.nanoTime()}")
        try {
            DownloadSource(app, downloadId, name).open().use { input -> originalCopy.outputStream().use { input.copyTo(it) } }
        } catch (e: Exception) {
            originalCopy.delete()
            return@withContext "Couldn't read the file"
        }

        val outcome = SafeCleaner.clean(originalCopy, report.fix, work)
        if (outcome !is SafeCleaner.Outcome.Cleaned) {
            originalCopy.delete()
            return@withContext (outcome as SafeCleaner.Outcome.Refused).reason
        }

        val base = name.substringBeforeLast('.', name)
        val ext = outcome.newExtension ?: FileTypes.extOf(name)
        val cleanedName = if (ext.isNotEmpty()) "$base.$ext" else base
        val target = createDownloadFile(cleanedName)
        if (target == null) {
            originalCopy.delete(); outcome.file.delete()
            return@withContext "Couldn't save the cleaned file"
        }
        try {
            outcome.file.inputStream().use { input -> target.stream.use { input.copyTo(it) } }
            target.finish()
        } catch (e: Exception) {
            runCatching { target.stream.close() }
            target.discard()
            originalCopy.delete(); outcome.file.delete()
            return@withContext "Couldn't save the cleaned file — nothing was changed"
        }

        val backup = keepBackup(originalCopy, name)
        outcome.file.delete()
        val after = target.scanSource?.let { runCatching { scanner.scan(it, useVirusTotal = false) }.getOrNull() }
        store.addCleaned(
            CleanedFile(cleanedName, target.uri.toString(), after, System.currentTimeMillis(), backup?.path, null, outcome.summary)
        )
        downloader.delete(downloadId)
        store.forget(downloadId)
        outcome.summary + ". Saved to Downloads/Downloader/Cleaned; the original is kept for 30 days in case you need it."
    }

    /** Puts the untouched original back (replacing the cleaned copy). */
    suspend fun restoreOriginal(file: CleanedFile): String = withContext(Dispatchers.IO) {
        val backup = file.backupPath?.let(::File)
        if (backup == null || !backup.exists()) return@withContext "The original is no longer kept"
        val originalName = backup.name.substringAfter('_')
        if (file.originalPath != null) {
            val dest = File(file.originalPath)
            try {
                backup.inputStream().use { input -> dest.outputStream().use { input.copyTo(it) } }
            } catch (e: Exception) {
                return@withContext "Couldn't restore: ${e.message}"
            }
            val cleaned = Uri.parse(file.uri).path?.let(::File)
            if (cleaned != null && cleaned.path != dest.path) cleaned.delete()
        } else {
            val target = createDownloadFile(originalName) ?: return@withContext "Couldn't restore"
            try {
                backup.inputStream().use { input -> target.stream.use { input.copyTo(it) } }
                target.finish()
            } catch (e: Exception) {
                target.discard()
                return@withContext "Couldn't restore: ${e.message}"
            }
            runCatching { app.contentResolver.delete(Uri.parse(file.uri), null, null) }
        }
        backup.delete()
        store.removeCleaned(file.uri)
        "Original restored"
    }

    fun keepBackup(source: File, name: String): File? {
        val dir = File(app.filesDir, "backups").apply { mkdirs() }
        val dest = File(dir, "${System.currentTimeMillis()}_${FileTypes.sanitize(name)}")
        return try {
            if (!source.renameTo(dest)) {
                source.inputStream().use { input -> dest.outputStream().use { input.copyTo(it) } }
                source.delete()
            }
            dest
        } catch (_: Exception) {
            null
        }
    }

    /** Originals of cleaned files are kept 30 days. */
    fun pruneBackups() {
        val cutoff = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
        File(app.filesDir, "backups").listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        File(app.cacheDir, "clean").listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 3_600_000 }?.forEach { it.delete() }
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

    /** Forget a cleaned file and drop the kept original (the cleaned file itself stays). */
    fun dismissCleaned(file: CleanedFile) {
        file.backupPath?.let { File(it).delete() }
        store.removeCleaned(file.uri)
    }

    fun deleteCleaned(file: CleanedFile) {
        file.backupPath?.let { File(it).delete() }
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
        val protection = Protection(applicationContext)
        val report = protection.scanDownload(id) ?: return Result.success()
        if (report.verdict == Verdict.CLEAN) return Result.success()
        if (protection.store.autoClean && shouldAutoClean(report)) {
            val msg = protection.clean(id)
            if (protection.store.report(id) == null) { // report is cleared only when cleaning succeeded
                DeviceScanner.notify(applicationContext, id.toInt(), "Cleaned ${report.fileName}", msg, openProtect = false)
                return Result.success()
            }
        }
        Protection.notifyThreat(applicationContext, id, report)
        return Result.success()
    }

    companion object {
        const val KEY_ID = "download_id"

        /** Auto-clean only what's clearly harmful; macros you may want are left for you to decide. */
        fun shouldAutoClean(report: ScanReport) =
            report.fix != Fix.NONE && (report.verdict == Verdict.DANGEROUS || report.fix == Fix.STRIP_PDF_SCRIPTS)
    }
}
