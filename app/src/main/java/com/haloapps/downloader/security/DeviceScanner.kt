package com.haloapps.downloader.security

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.haloapps.downloader.MainActivity
import com.haloapps.downloader.R
import com.haloapps.downloader.data.Category
import com.haloapps.downloader.data.FileTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

data class FileThreat(val path: String, val report: ScanReport) {
    val name: String get() = File(path).name
}

data class DeviceScanResult(
    val at: Long,
    val appsScanned: Int,
    val apps: List<AppReport>,
    val filesScanned: Int,
    val files: List<FileThreat>,
    val filesChecked: Boolean,
    val checks: List<DeviceCheck>,
)

data class DeviceProgress(val step: String, val fraction: Float?)

/** Whole-phone scan: installed apps, storage, and device security settings. */
class DeviceScanner(context: Context) {
    private val app = context.applicationContext
    val store = SecurityStore(app)
    val apps = AppScanner(app)
    private val threats = ThreatScanner(app, store)
    private val protection by lazy { Protection(app) }
    private val prefs = app.getSharedPreferences("device_scan", Context.MODE_PRIVATE)
    private val resultFile = File(app.filesDir, "device_scan.json")

    var autoProtect: Boolean
        get() = prefs.getBoolean("auto", true)
        set(v) {
            prefs.edit().putBoolean("auto", v).apply()
            schedule(app, v)
        }

    val trusted: Set<String> get() = prefs.getStringSet("trusted", emptySet()).orEmpty()

    fun trust(pkg: String) = prefs.edit().putStringSet("trusted", trusted + pkg).apply()
    fun resetTrusted() = prefs.edit().remove("trusted").apply()

    fun hasFileAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ContextCompat.checkSelfPermission(app, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    // ---------- Full scan ----------

    suspend fun run(progress: (DeviceProgress) -> Unit): DeviceScanResult = withContext(Dispatchers.IO) {
        progress(DeviceProgress("Checking phone settings…", null))
        val checks = apps.deviceChecks()

        val packages = apps.userPackages()
        val access = apps.access()
        val appReports = mutableListOf<AppReport>()
        packages.forEachIndexed { i, pkg ->
            coroutineContext.ensureActive()
            progress(DeviceProgress("Checking apps ${i + 1}/${packages.size}…", 0.4f * i / packages.size.coerceAtLeast(1)))
            apps.analyze(pkg, access)?.let(appReports::add)
        }

        // VirusTotal for sideloaded apps (free keys allow 4 lookups a minute).
        if (store.virusTotalKey.isNotBlank()) {
            val candidates = appReports.filter { it.sideloaded }.take(MAX_VT_APPS)
            candidates.forEachIndexed { i, r ->
                coroutineContext.ensureActive()
                progress(DeviceProgress("Checking sideloaded apps with VirusTotal ${i + 1}/${candidates.size}…", 0.4f + 0.1f * i / candidates.size))
                if (i > 0) delay(15_500)
                val idx = appReports.indexOf(r)
                appReports[idx] = withVirusTotal(r)
            }
        }

        var files = emptyList<FileThreat>()
        var filesScanned = 0
        val fileAccess = hasFileAccess()
        if (fileAccess) {
            val (found, count) = scanStorage { done, name ->
                progress(DeviceProgress("Scanning files: $done · $name", null))
            }
            files = found
            filesScanned = count
        }

        val result = DeviceScanResult(
            at = System.currentTimeMillis(),
            appsScanned = packages.size,
            apps = appReports.filter { it.verdict != Verdict.CLEAN || it.powers.isNotEmpty() || it.sideloaded },
            filesScanned = filesScanned,
            files = files,
            filesChecked = fileAccess,
            checks = checks,
        )
        save(result)
        result
    }

    /** Hashes the app's APK and asks VirusTotal about it. */
    fun withVirusTotal(r: AppReport): AppReport {
        val path = apps.apkPath(r.packageName) ?: return r
        val sha = runCatching { sha256(File(path)) }.getOrNull() ?: return r
        val vt = threats.virusTotalLookup(sha)
        val findings = r.findings.filterNot { it.text.startsWith("VirusTotal") || it.text.startsWith("Couldn't reach VirusTotal") } + vt
        return r.copy(findings = findings, verdict = findings.maxOfOrNull { it.severity } ?: Verdict.CLEAN)
    }

    private suspend fun scanStorage(progress: (Int, String) -> Unit): Pair<List<FileThreat>, Int> {
        val root = Environment.getExternalStorageDirectory()
        val skip = setOf(File(root, "Android/data").path, File(root, "Android/obb").path)
        val found = mutableListOf<FileThreat>()
        var count = 0
        val walker = root.walkTopDown()
            .onEnter { dir -> dir == root || (!dir.name.startsWith(".") && dir.path !in skip) }
            .onFail { _, _ -> }
        for (f in walker) {
            if (!f.isFile) continue
            coroutineContext.ensureActive()
            if (count >= MAX_FILES) break
            count++
            if (count % 20 == 0) progress(count, f.name)
            val category = FileTypes.categoryForExt(FileTypes.extOf(f.name))
            val source = FileSource(f, f.name)
            val report = try {
                if (category in setOf(Category.IMAGE, Category.VIDEO, Category.AUDIO) || f.length() > 300L * 1024 * 1024) {
                    threats.quickScan(source)
                } else {
                    threats.scan(source, useVirusTotal = false)
                }
            } catch (_: Exception) {
                null
            }
            if (report != null && report.verdict != Verdict.CLEAN) found += FileThreat(f.path, report)
        }
        return found to count
    }

    // ---------- Actions on files found on the phone ----------

    /**
     * Strips the harmful part out of a file on the phone and puts the cleaned version where the
     * original was. Order matters for safety: verify the cleaned copy → back up the original →
     * swap in the cleaned file. If any step fails the original stays exactly as it was.
     */
    suspend fun cleanFile(threat: FileThreat): String = withContext(Dispatchers.IO) {
        val src = File(threat.path)
        if (!src.exists()) return@withContext forgetFile(threat.path, "File is already gone")
        val work = File(app.cacheDir, "clean").apply { mkdirs() }

        val outcome = SafeCleaner.clean(src, threat.report.fix, work)
        if (outcome !is SafeCleaner.Outcome.Cleaned) return@withContext (outcome as SafeCleaner.Outcome.Refused).reason

        val name = src.name
        val base = name.substringBeforeLast('.', name)
        var target = if (outcome.newExtension != null) File(src.parentFile, "$base.${outcome.newExtension}") else src
        if (target.path != src.path && target.exists()) target = File(src.parentFile, "$base (cleaned).${outcome.newExtension}")

        // 1. Back up the untouched original.
        val backupCopy = File(work, "orig-${System.nanoTime()}")
        val backup = try {
            src.inputStream().use { input -> backupCopy.outputStream().use { input.copyTo(it) } }
            if (backupCopy.length() != src.length()) null else protection.keepBackup(backupCopy, name)
        } catch (_: Exception) {
            null
        }
        if (backup == null) {
            backupCopy.delete(); outcome.file.delete()
            return@withContext "Couldn't keep a backup of the original, so nothing was changed"
        }

        // 2. Write the cleaned file next to the original, then swap it in.
        val tmp = File(src.parentFile, ".${target.name}.halo-tmp")
        try {
            outcome.file.inputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (tmp.length() != outcome.file.length()) error("short write")
            if (!tmp.renameTo(target)) {
                tmp.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
                tmp.delete()
            }
        } catch (e: Exception) {
            tmp.delete()
            outcome.file.delete()
            // Make sure the original is intact.
            if (!src.exists() || src.length() != backup.length()) {
                backup.inputStream().use { input -> src.outputStream().use { input.copyTo(it) } }
            }
            backup.delete()
            return@withContext "Couldn't save the cleaned file — the original was left as it was"
        }
        outcome.file.delete()
        if (target.path != src.path) src.delete()

        val after = runCatching { threats.scan(FileSource(target, target.name), useVirusTotal = false) }.getOrNull()
        store.addCleaned(
            CleanedFile(target.name, android.net.Uri.fromFile(target).toString(), after, System.currentTimeMillis(), backup.path, src.path, outcome.summary)
        )
        updateFiles { list ->
            val rest = list.filter { it.path != threat.path }
            if (after != null && after.verdict != Verdict.CLEAN) rest + FileThreat(target.path, after) else rest
        }
        outcome.summary + ". The original is kept for 30 days in case you need it."
    }

    /** Cleans every file that can be cleaned safely. Returns (cleaned, refused) counts. */
    suspend fun cleanAll(onlyAuto: Boolean): Pair<Int, Int> {
        val r = load() ?: return 0 to 0
        var ok = 0
        var refused = 0
        for (t in r.files) {
            val eligible = if (onlyAuto) ScanWorker.shouldAutoClean(t.report) else t.report.fix != Fix.NONE
            if (!eligible) continue
            cleanFile(t)
            if (load()?.files?.none { it.path == t.path } == true) ok++ else refused++
        }
        return ok to refused
    }

    suspend fun quarantineFile(threat: FileThreat): String = withContext(Dispatchers.IO) {
        val src = File(threat.path)
        if (!src.exists()) return@withContext forgetFile(threat.path, "File is already gone")
        val dir = File(app.filesDir, "quarantine").apply { mkdirs() }
        val dest = File(dir, "${System.currentTimeMillis()}_${FileTypes.sanitize(src.name)}")
        try {
            src.inputStream().use { input -> dest.outputStream().use { input.copyTo(it) } }
        } catch (e: Exception) {
            dest.delete()
            return@withContext "Couldn't quarantine: ${e.message}"
        }
        if (!src.delete()) {
            dest.delete()
            return@withContext "Couldn't remove the original file"
        }
        store.addQuarantined(QuarantinedFile(src.name, dest.path, threat.report.summary, dest.length(), System.currentTimeMillis()))
        forgetFile(threat.path, "Moved to quarantine")
    }

    suspend fun deleteFile(threat: FileThreat): String = withContext(Dispatchers.IO) {
        val f = File(threat.path)
        if (f.exists() && !f.delete()) return@withContext "Couldn't delete the file"
        forgetFile(threat.path, "Deleted")
    }

    private fun forgetFile(path: String, message: String): String {
        updateFiles { list -> list.filter { it.path != path } }
        return message
    }

    private fun updateFiles(change: (List<FileThreat>) -> List<FileThreat>) {
        val r = load() ?: return
        save(r.copy(files = change(r.files)))
    }

    /** Drops apps you've uninstalled since the last scan. */
    fun refreshInstalled(): DeviceScanResult? {
        val r = load() ?: return null
        val still = r.apps.filter { apps.isInstalled(it.packageName) }
        if (still.size == r.apps.size) return r
        return r.copy(apps = still).also(::save)
    }

    fun replaceApp(report: AppReport) {
        val r = load() ?: return
        val others = r.apps.filter { it.packageName != report.packageName }
        save(r.copy(apps = listOf(report) + others))
    }

    // ---------- New app watch ----------

    /** Checks apps installed or updated since last time. Returns reports for new risky apps. */
    fun checkChangedApps(): List<AppReport> {
        val pm = app.packageManager
        val lastSeq = prefs.getInt("seq", -1)
        val changed = pm.getChangedPackages(if (lastSeq < 0) 0 else lastSeq)
        if (changed != null) prefs.edit().putInt("seq", changed.sequenceNumber).apply()
        if (lastSeq < 0 || changed == null) return emptyList()
        val userPkgs = apps.userPackages().toSet()
        val access = apps.access()
        val reports = changed.packageNames.filter { it in userPkgs && it !in trusted }.mapNotNull { apps.analyze(it, access) }
        reports.filter { it.verdict != Verdict.CLEAN || it.powers.isNotEmpty() || it.sideloaded }.forEach(::replaceApp)
        return reports
    }

    // ---------- Persistence ----------

    fun load(): DeviceScanResult? = runCatching { fromJson(JSONObject(resultFile.readText())) }.getOrNull()

    private fun save(r: DeviceScanResult) {
        runCatching { resultFile.writeText(toJson(r).toString()) }
    }

    private fun toJson(r: DeviceScanResult): JSONObject = JSONObject()
        .put("at", r.at)
        .put("appsScanned", r.appsScanned)
        .put("filesScanned", r.filesScanned)
        .put("filesChecked", r.filesChecked)
        .put("apps", JSONArray().apply {
            r.apps.forEach { a ->
                put(
                    JSONObject().put("pkg", a.packageName).put("label", a.label).put("verdict", a.verdict.name)
                        .put("installer", a.installer).put("sideloaded", a.sideloaded)
                        .put("powers", JSONArray(a.powers))
                        .put("findings", findingsJson(a.findings))
                )
            }
        })
        .put("files", JSONArray().apply { r.files.forEach { put(JSONObject().put("path", it.path).put("report", it.report.toJson())) } })
        .put("checks", JSONArray().apply {
            r.checks.forEach { c ->
                put(JSONObject().put("id", c.id).put("title", c.title).put("detail", c.detail).put("ok", c.ok ?: JSONObject.NULL).put("fix", c.fixLabel))
            }
        })

    private fun findingsJson(list: List<Finding>) = JSONArray().apply {
        list.forEach { put(JSONObject().put("s", it.severity.name).put("t", it.text)) }
    }

    private fun fromJson(o: JSONObject): DeviceScanResult {
        fun arr(key: String): List<JSONObject> = o.optJSONArray(key)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty()
        return DeviceScanResult(
            at = o.optLong("at"),
            appsScanned = o.optInt("appsScanned"),
            filesScanned = o.optInt("filesScanned"),
            filesChecked = o.optBoolean("filesChecked"),
            apps = arr("apps").map { a ->
                val f = a.optJSONArray("findings") ?: JSONArray()
                val p = a.optJSONArray("powers") ?: JSONArray()
                AppReport(
                    packageName = a.getString("pkg"),
                    label = a.optString("label"),
                    verdict = Verdict.valueOf(a.optString("verdict", "CLEAN")),
                    findings = (0 until f.length()).map { i -> f.getJSONObject(i).let { Finding(Verdict.valueOf(it.getString("s")), it.getString("t")) } },
                    installer = if (a.isNull("installer")) null else a.optString("installer"),
                    sideloaded = a.optBoolean("sideloaded"),
                    powers = (0 until p.length()).map { p.getString(it) },
                )
            },
            files = arr("files").map { FileThreat(it.getString("path"), ScanReport.fromJson(it.getJSONObject("report"))) },
            checks = arr("checks").map { c ->
                DeviceCheck(
                    id = c.optString("id"),
                    title = c.optString("title"),
                    detail = c.optString("detail"),
                    ok = if (c.isNull("ok")) null else c.optBoolean("ok"),
                    fixLabel = if (c.isNull("fix")) null else c.optString("fix"),
                )
            },
        )
    }

    // ---------- Notifications ----------

    fun notifiedBefore(key: String): Boolean {
        val seen = prefs.getStringSet("notified", emptySet()).orEmpty()
        if (key in seen) return true
        prefs.edit().putStringSet("notified", (seen + key).toList().takeLast(300).toSet()).apply()
        return false
    }

    companion object {
        const val MAX_FILES = 25_000
        const val MAX_VT_APPS = 8

        fun sha256(file: File): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        /** Daily full scan + hourly check for newly installed apps. */
        fun schedule(context: Context, enabled: Boolean) {
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork("daily-scan")
                wm.cancelUniqueWork("app-watch")
                return
            }
            wm.enqueueUniquePeriodicWork(
                "daily-scan", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<DailyScanWorker>(1, TimeUnit.DAYS)
                    .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                    .setInitialDelay(6, TimeUnit.HOURS)
                    .build(),
            )
            wm.enqueueUniquePeriodicWork(
                "app-watch", ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<AppWatchWorker>(1, TimeUnit.HOURS).build(),
            )
        }

        fun notify(context: Context, id: Int, title: String, text: String, openProtect: Boolean = true) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.getSystemService(NotificationManager::class.java).createNotificationChannel(
                    NotificationChannel(Protection.CHANNEL, "Download protection", NotificationManager.IMPORTANCE_HIGH)
                )
            }
            val open = PendingIntent.getActivity(
                context, id,
                Intent(context, MainActivity::class.java)
                    .putExtra(if (openProtect) MainActivity.EXTRA_OPEN_PROTECT else MainActivity.EXTRA_OPEN_DOWNLOADS, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val n = NotificationCompat.Builder(context, Protection.CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            runCatching { NotificationManagerCompat.from(context).notify(id, n) }
        }
    }
}

class DailyScanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val scanner = DeviceScanner(applicationContext)
        Protection(applicationContext).pruneBackups()
        var result = runCatching { scanner.run { } }.getOrNull() ?: return Result.retry()
        if (scanner.store.autoClean) {
            val (cleaned, _) = runCatching { scanner.cleanAll(onlyAuto = true) }.getOrDefault(0 to 0)
            if (cleaned > 0) {
                DeviceScanner.notify(
                    applicationContext, 7002, "Cleaned $cleaned file${if (cleaned == 1) "" else "s"}",
                    "Harmful content was removed and each file was checked afterwards. Originals are kept for 30 days.",
                )
                result = scanner.load() ?: result
            }
        }
        val trusted = scanner.trusted
        val newApps = result.apps.filter { it.verdict != Verdict.CLEAN && it.packageName !in trusted }
            .filterNot { scanner.notifiedBefore("app:${it.packageName}:${it.verdict}") }
        val newFiles = result.files.filterNot { scanner.notifiedBefore("file:${it.path}:${it.report.sha256}") }
        val total = newApps.size + newFiles.size
        if (total > 0) {
            val names = (newApps.map { it.label } + newFiles.map { it.name }).take(3).joinToString(", ")
            DeviceScanner.notify(
                applicationContext, 7001,
                "Daily scan found $total threat${if (total == 1) "" else "s"}",
                "$names — tap to review and remove.",
            )
        }
        return Result.success()
    }
}

class AppWatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val scanner = DeviceScanner(applicationContext)
        val reports = runCatching { scanner.checkChangedApps() }.getOrDefault(emptyList())
        for (r in reports) {
            if (scanner.notifiedBefore("new:${r.packageName}:${r.verdict}")) continue
            when (r.verdict) {
                Verdict.DANGEROUS -> DeviceScanner.notify(applicationContext, r.packageName.hashCode(), "Dangerous app: ${r.label}",
                    (r.findings.firstOrNull { it.severity == Verdict.DANGEROUS }?.text ?: "") + " — tap to uninstall it.")
                Verdict.SUSPICIOUS -> DeviceScanner.notify(applicationContext, r.packageName.hashCode(), "Check this app: ${r.label}",
                    r.findings.firstOrNull { it.severity == Verdict.SUSPICIOUS }?.text ?: "")
                Verdict.CLEAN -> DeviceScanner.notify(applicationContext, r.packageName.hashCode(), "${r.label} is safe",
                    "Halo checked this new app and found no threats.")
            }
        }
        return Result.success()
    }
}
