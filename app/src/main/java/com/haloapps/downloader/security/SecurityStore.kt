package com.haloapps.downloader.security

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class Verdict { CLEAN, SUSPICIOUS, DANGEROUS }

/** A finding with severity CLEAN is just an informational note. */
data class Finding(val severity: Verdict, val text: String)

enum class Fix { NONE, STRIP_PDF_SCRIPTS, REMOVE_ARCHIVE_ENTRIES, STRIP_OFFICE_MACROS }

data class ScanReport(
    val fileName: String,
    val verdict: Verdict,
    val findings: List<Finding>,
    val sha256: String,
    val fix: Fix,
    val scannedAt: Long,
) {
    val summary: String
        get() = when (verdict) {
            Verdict.CLEAN -> "No threats found"
            Verdict.SUSPICIOUS -> findings.firstOrNull { it.severity == Verdict.SUSPICIOUS }?.text ?: "Looks suspicious"
            Verdict.DANGEROUS -> findings.firstOrNull { it.severity == Verdict.DANGEROUS }?.text ?: "Threat found"
        }

    fun toJson(): JSONObject = JSONObject()
        .put("name", fileName)
        .put("verdict", verdict.name)
        .put("sha", sha256)
        .put("fix", fix.name)
        .put("at", scannedAt)
        .put("findings", JSONArray().apply {
            findings.forEach { put(JSONObject().put("s", it.severity.name).put("t", it.text)) }
        })

    companion object {
        fun fromJson(o: JSONObject): ScanReport {
            val arr = o.optJSONArray("findings") ?: JSONArray()
            val list = (0 until arr.length()).map {
                val f = arr.getJSONObject(it)
                Finding(Verdict.valueOf(f.getString("s")), f.getString("t"))
            }
            return ScanReport(
                fileName = o.optString("name"),
                verdict = Verdict.valueOf(o.optString("verdict", "CLEAN")),
                findings = list,
                sha256 = o.optString("sha"),
                fix = runCatching { Fix.valueOf(o.optString("fix")) }.getOrDefault(Fix.NONE),
                scannedAt = o.optLong("at"),
            )
        }
    }
}

/**
 * A file the app cleaned. The untouched original is kept privately at [backupPath] so it can be
 * restored. [originalPath] is where a phone file lived (null for downloads).
 */
data class CleanedFile(
    val name: String,
    val uri: String,
    val report: ScanReport?,
    val at: Long,
    val backupPath: String? = null,
    val originalPath: String? = null,
    val summary: String = "",
)

/** A file moved out of Downloads into the app's private quarantine folder. */
data class QuarantinedFile(val name: String, val path: String, val reason: String, val size: Long, val at: Long)

class SecurityStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("security", Context.MODE_PRIVATE)

    var autoScan: Boolean
        get() = prefs.getBoolean("auto_scan", true)
        set(v) = prefs.edit().putBoolean("auto_scan", v).apply()

    /** Automatically clean threats that can be removed safely (originals are kept for undo). */
    var autoClean: Boolean
        get() = prefs.getBoolean("auto_clean", true)
        set(v) = prefs.edit().putBoolean("auto_clean", v).apply()

    var virusTotalKey: String
        get() = prefs.getString("vt_key", "").orEmpty()
        set(v) = prefs.edit().putString("vt_key", v.trim()).apply()

    fun report(downloadId: Long): ScanReport? =
        prefs.getString("r_$downloadId", null)?.let { runCatching { ScanReport.fromJson(JSONObject(it)) }.getOrNull() }

    fun saveReport(downloadId: Long, report: ScanReport) {
        prefs.edit().putString("r_$downloadId", report.toJson().toString()).remove("busy_$downloadId").apply()
    }

    fun isScanning(downloadId: Long) = prefs.getBoolean("busy_$downloadId", false)
    fun setScanning(downloadId: Long, busy: Boolean) {
        prefs.edit().apply { if (busy) putBoolean("busy_$downloadId", true) else remove("busy_$downloadId") }.apply()
    }

    fun forget(downloadId: Long) {
        prefs.edit().remove("r_$downloadId").remove("busy_$downloadId").apply()
    }

    // Cleaned copies
    fun cleaned(): List<CleanedFile> = readArray("cleaned").map {
        CleanedFile(
            name = it.optString("name"),
            uri = it.optString("uri"),
            report = it.optJSONObject("report")?.let(ScanReport::fromJson),
            at = it.optLong("at"),
            backupPath = if (it.isNull("backup")) null else it.optString("backup"),
            originalPath = if (it.isNull("original")) null else it.optString("original"),
            summary = it.optString("summary"),
        )
    }

    fun addCleaned(file: CleanedFile) {
        val list = listOf(file) + cleaned()
        writeArray("cleaned", list.take(100).map {
            JSONObject().put("name", it.name).put("uri", it.uri).put("at", it.at)
                .put("report", it.report?.toJson()).put("backup", it.backupPath)
                .put("original", it.originalPath).put("summary", it.summary)
        })
    }

    fun removeCleaned(uri: String) {
        writeArray("cleaned", readArray("cleaned").filter { it.optString("uri") != uri })
    }

    // Quarantine
    fun quarantined(): List<QuarantinedFile> = readArray("quarantine").map {
        QuarantinedFile(it.optString("name"), it.optString("path"), it.optString("reason"), it.optLong("size"), it.optLong("at"))
    }

    fun addQuarantined(file: QuarantinedFile) {
        val list = listOf(file) + quarantined()
        writeArray("quarantine", list.map {
            JSONObject().put("name", it.name).put("path", it.path).put("reason", it.reason)
                .put("size", it.size).put("at", it.at)
        })
    }

    fun removeQuarantined(path: String) {
        writeArray("quarantine", readArray("quarantine").filter { it.optString("path") != path })
    }

    private fun readArray(key: String): List<JSONObject> {
        val arr = runCatching { JSONArray(prefs.getString(key, "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    private fun writeArray(key: String, items: List<JSONObject>) {
        prefs.edit().putString(key, JSONArray().apply { items.forEach { put(it) } }.toString()).apply()
    }
}
