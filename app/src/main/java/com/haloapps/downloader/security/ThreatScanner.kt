package com.haloapps.downloader.security

import android.app.DownloadManager
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.haloapps.downloader.data.FileTypes
import com.haloapps.downloader.data.Category
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** Something the scanner can read: a finished download or a file Uri. */
interface ScanSource {
    val name: String
    fun open(): InputStream
}

class DownloadSource(context: Context, private val id: Long, override val name: String) : ScanSource {
    private val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    override fun open(): InputStream = ParcelFileDescriptor.AutoCloseInputStream(dm.openDownloadedFile(id))
}

class UriSource(context: Context, private val uri: Uri, override val name: String) : ScanSource {
    private val resolver = context.contentResolver
    override fun open(): InputStream = resolver.openInputStream(uri) ?: error("Can't open $name")
}

class FileSource(private val file: File, override val name: String) : ScanSource {
    override fun open(): InputStream = file.inputStream()
}

/**
 * On-device threat checks for downloaded files, plus an optional VirusTotal hash lookup.
 *
 * This is not a signature-based antivirus engine. It catches the tricks most malware
 * downloads rely on: programs disguised as documents or media, booby-trapped PDFs,
 * macro documents, risky files hidden in archives, malicious scripts, and Android apps
 * with the permission pattern of banking trojans. VirusTotal adds 70+ real AV engines.
 */
class ThreatScanner(private val context: Context, private val store: SecurityStore) {

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    }

    suspend fun scan(source: ScanSource, useVirusTotal: Boolean = true): ScanReport = withContext(Dispatchers.IO) {
        val findings = mutableListOf<Finding>()
        val name = source.name
        val ext = FileTypes.extOf(name)
        val claimed = FileTypes.categoryForExt(ext)
        var fix = Fix.NONE

        checkName(name)?.let(findings::add)

        // One pass: SHA-256 of the whole file + the first 8 KB for type sniffing.
        val digest = MessageDigest.getInstance("SHA-256")
        val head = ByteArray(8192)
        var headLen = 0
        var size = 0L
        source.open().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (headLen < head.size) {
                    val c = minOf(n, head.size - headLen)
                    System.arraycopy(buf, 0, head, headLen, c)
                    headLen += c
                }
                digest.update(buf, 0, n)
                size += n
            }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        val h = head.copyOf(headLen)
        val kind = sniff(h)

        findings += headerFindings(ext, claimed, h, kind)
        val looksHarmless = claimed in HARMLESS

        when {
            kind == Kind.PDF || ext == "pdf" -> {
                val pdf = checkPdf(source)
                findings += pdf
                if (pdf.any { it.severity != Verdict.CLEAN && it.text.startsWith(PDF_FIXABLE_PREFIX) }) fix = Fix.STRIP_PDF_SCRIPTS
            }
            kind == Kind.ZIP -> {
                val zip = checkZip(source, ext, looksHarmless)
                findings += zip.findings
                if (zip.removable && ext in PLAIN_ARCHIVES) fix = Fix.REMOVE_ARCHIVE_ENTRIES
                if (zip.macros && ext in OFFICE_MACRO_EXTS) fix = Fix.STRIP_OFFICE_MACROS
                if (zip.isApk) findings += checkApk(source, size)
            }
            kind == Kind.OLE -> {
                if (ext in setOf("doc", "xls", "ppt") && containsAscii(readUpTo(source, 4L * 1024 * 1024), "VBA")) {
                    findings += Finding(Verdict.SUSPICIOUS, "Old-style Office file with macros — don't enable editing or macros")
                }
            }
            ext in SCRIPT_EXTS || kind == Kind.SCRIPT -> findings += checkScript(source)
        }

        if (useVirusTotal) findings += virusTotalLookup(sha)

        val verdict = findings.maxOfOrNull { it.severity } ?: Verdict.CLEAN
        if (verdict == Verdict.CLEAN) fix = Fix.NONE
        ScanReport(name, verdict, findings, sha, fix, System.currentTimeMillis())
    }

    /**
     * Fast check for big media files during a phone scan: reads only the name and the first 8 KB,
     * which is enough to catch programs disguised as photos, videos or music.
     */
    suspend fun quickScan(source: ScanSource): ScanReport = withContext(Dispatchers.IO) {
        val name = source.name
        val ext = FileTypes.extOf(name)
        val h = source.open().use { it.readNBytesCompat(8192) }
        val findings = mutableListOf<Finding>()
        checkName(name)?.let(findings::add)
        findings += headerFindings(ext, FileTypes.categoryForExt(ext), h, sniff(h))
        val verdict = findings.maxOfOrNull { it.severity } ?: Verdict.CLEAN
        ScanReport(name, verdict, findings, "", Fix.NONE, System.currentTimeMillis())
    }

    private fun headerFindings(ext: String, claimed: Category, h: ByteArray, kind: Kind): List<Finding> {
        val findings = mutableListOf<Finding>()
        if (containsAscii(h, EICAR)) {
            findings += Finding(Verdict.DANGEROUS, "EICAR antivirus test file (harmless test, detected correctly)")
        }
        val looksHarmless = claimed in HARMLESS
        when (kind) {
            Kind.WINDOWS_EXE, Kind.ELF, Kind.MACH_O -> {
                if (looksHarmless) {
                    findings += Finding(Verdict.DANGEROUS, "This is really a ${kind.label} disguised as a .$ext file")
                } else {
                    findings += Finding(Verdict.CLEAN, "${kind.label.replaceFirstChar { it.uppercase() }} — it can't run on your phone, but only run it on a computer if you trust the site")
                }
            }
            Kind.SCRIPT -> {
                if (looksHarmless) findings += Finding(Verdict.DANGEROUS, "This is really a script disguised as a .$ext file")
            }
            Kind.ZIP -> {
                // A zip can't be a photo/video/song; an APK hiding as media is caught in the full scan.
                if (claimed in setOf(Category.IMAGE, Category.VIDEO, Category.AUDIO)) {
                    findings += Finding(Verdict.SUSPICIOUS, "This .$ext file is really an archive or app package")
                }
            }
            else -> Unit
        }
        return findings
    }

    // ---- Individual checks ----

    private fun checkName(name: String): Finding? {
        if (name.contains('‮')) {
            return Finding(Verdict.DANGEROUS, "File name uses a hidden character to fake its extension")
        }
        val parts = name.lowercase(Locale.ROOT).split('.')
        if (parts.size >= 3) {
            val last = parts.last()
            val before = parts[parts.size - 2]
            val beforeCategory = FileTypes.categoryForExt(before)
            if (last in RISKY_EXTS && beforeCategory in setOf(Category.DOCUMENT, Category.IMAGE, Category.VIDEO, Category.AUDIO)) {
                return Finding(Verdict.DANGEROUS, "Double extension (.$before.$last) — a classic trick to hide a program")
            }
        }
        return null
    }

    private fun checkPdf(source: ScanSource): List<Finding> {
        val bytes = readUpTo(source, 64L * 1024 * 1024)
        val out = mutableListOf<Finding>()
        val hasJs = PdfCleaner.hasToken(bytes, "/JavaScript") || PdfCleaner.hasToken(bytes, "/JS")
        val hasLaunch = PdfCleaner.hasToken(bytes, "/Launch")
        val hasEmbedded = PdfCleaner.hasToken(bytes, "/EmbeddedFile")
        val hasAuto = PdfCleaner.hasToken(bytes, "/OpenAction") || PdfCleaner.hasToken(bytes, "/AA")
        if (hasLaunch) out += Finding(Verdict.DANGEROUS, "$PDF_FIXABLE_PREFIX tries to launch other programs")
        if (hasJs) out += Finding(Verdict.SUSPICIOUS, "$PDF_FIXABLE_PREFIX contains JavaScript" + if (hasAuto) " that runs when opened" else "")
        if (hasEmbedded) out += Finding(Verdict.SUSPICIOUS, "$PDF_FIXABLE_PREFIX has files hidden inside it")
        if (out.isEmpty() && PdfCleaner.hasToken(bytes, "/ObjStm")) {
            out += Finding(Verdict.CLEAN, "Parts of this PDF are compressed, so only the visible structure was checked")
        }
        return out
    }

    private class ZipResult(val findings: List<Finding>, val removable: Boolean, val isApk: Boolean, val macros: Boolean)

    private fun checkZip(source: ScanSource, ext: String, looksHarmless: Boolean): ZipResult {
        val out = mutableListOf<Finding>()
        val risky = mutableListOf<String>()
        var hasDex = false
        var hasManifest = false
        var hasMacros = false
        var macroFixable = false
        var entries = 0
        try {
            ZipInputStream(source.open()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    entries++
                    if (entries > 20000) {
                        out += Finding(Verdict.SUSPICIOUS, "Archive has an extreme number of files (possible zip bomb)")
                        break
                    }
                    val entryName = e.name
                    val lower = entryName.lowercase(Locale.ROOT)
                    if (lower == "classes.dex") hasDex = true
                    if (lower == "androidmanifest.xml") hasManifest = true
                    if (lower.endsWith("vbaproject.bin")) hasMacros = true
                    if (!e.isDirectory && ArchiveCleaner.isRiskyEntry(entryName)) risky += entryName.substringAfterLast('/')
                    if (!e.isDirectory && e.size in 0..4096) {
                        val small = zip.readNBytesCompat(4096)
                        if (containsAscii(small, EICAR)) risky += "${entryName.substringAfterLast('/')} (EICAR test)"
                    }
                }
            }
        } catch (z: ZipException) {
            if (z.message?.contains("encrypt", ignoreCase = true) == true) {
                out += Finding(Verdict.SUSPICIOUS, "Password-protected archive — contents can't be checked (a common malware trick)")
            }
        } catch (_: Exception) {
        }

        val isApk = hasDex && hasManifest
        if (isApk && looksHarmless) {
            out += Finding(Verdict.DANGEROUS, "This is really an Android app disguised as a .$ext file")
        }
        if (hasMacros) {
            out += Finding(Verdict.SUSPICIOUS, "Office document with macros — don't enable macros when you open it")
        }
        macroFixable = hasMacros
        if (risky.isNotEmpty() && ext !in setOf("apk", "apks", "xapk", "apkm", "jar", "aab")) {
            val names = risky.take(4).joinToString(", ") + if (risky.size > 4) " +${risky.size - 4} more" else ""
            val severity = if (risky.any { it.contains("EICAR") || ArchiveCleaner.isDoubleExtension(it) }) Verdict.DANGEROUS else Verdict.SUSPICIOUS
            out += Finding(severity, "Archive contains programs or scripts: $names")
        }
        return ZipResult(out, risky.isNotEmpty(), isApk, macroFixable)
    }

    private fun checkApk(source: ScanSource, size: Long): List<Finding> {
        if (size > 500L * 1024 * 1024) return emptyList()
        val tmp = File(context.cacheDir, "scan-${System.nanoTime()}.apk")
        try {
            source.open().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            @Suppress("DEPRECATION")
            val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS
            @Suppress("DEPRECATION")
            val info: PackageInfo = context.packageManager.getPackageArchiveInfo(tmp.path, flags)
                ?: return listOf(Finding(Verdict.SUSPICIOUS, "Android app that couldn't be read — it may be damaged or tampered with"))

            val perms = info.requestedPermissions?.toSet().orEmpty()
            val hits = mutableListOf<String>()
            if (perms.any { it in SMS_PERMS }) hits += "read/send your SMS"
            if (perms.contains("android.permission.READ_CALL_LOG") || perms.contains("android.permission.PROCESS_OUTGOING_CALLS")) hits += "read your call log"
            if (perms.contains("android.permission.SYSTEM_ALERT_WINDOW")) hits += "draw over other apps"
            if (perms.contains("android.permission.REQUEST_INSTALL_PACKAGES")) hits += "install other apps"
            if (info.services?.any { it.permission == "android.permission.BIND_ACCESSIBILITY_SERVICE" } == true) hits += "control your screen (accessibility)"
            if (info.services?.any { it.permission == "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE" } == true) hits += "read all notifications"
            if (info.receivers?.any { it.permission == "android.permission.BIND_DEVICE_ADMIN" } == true) hits += "become device admin"

            val pkg = info.packageName ?: "unknown"
            return when {
                hits.size >= 3 -> listOf(Finding(Verdict.DANGEROUS, "App ($pkg) asks to ${hits.joinToString(", ")} — the pattern banking trojans use"))
                hits.isNotEmpty() -> listOf(Finding(Verdict.SUSPICIOUS, "App ($pkg) asks to ${hits.joinToString(", ")}"))
                else -> listOf(Finding(Verdict.CLEAN, "Android app ($pkg) with no high-risk permissions. Play Protect will check it again when you install."))
            }
        } catch (_: Exception) {
            return emptyList()
        } finally {
            tmp.delete()
        }
    }

    private fun checkScript(source: ScanSource): List<Finding> {
        val text = String(readUpTo(source, 2L * 1024 * 1024), Charsets.UTF_8)
        val hits = SCRIPT_PATTERNS.filter { (regex, _) -> regex.containsMatchIn(text) }.map { it.second }
        return when {
            hits.size >= 2 -> listOf(Finding(Verdict.DANGEROUS, "Script that " + hits.joinToString(" and ")))
            hits.size == 1 -> listOf(Finding(Verdict.SUSPICIOUS, "Script that " + hits.first()))
            else -> listOf(Finding(Verdict.CLEAN, "Script file — only run it if you trust where it came from"))
        }
    }

    fun virusTotalLookup(sha: String): List<Finding> {
        val key = store.virusTotalKey
        if (key.isBlank()) return emptyList()
        return try {
            val req = Request.Builder().url("https://www.virustotal.com/api/v3/files/$sha").header("x-apikey", key).build()
            http.newCall(req).execute().use { r ->
                when (r.code) {
                    200 -> {
                        val attrs = JSONObject(r.body?.string().orEmpty()).getJSONObject("data").getJSONObject("attributes")
                        val stats = attrs.getJSONObject("last_analysis_stats")
                        val malicious = stats.optInt("malicious")
                        val suspicious = stats.optInt("suspicious")
                        val total = stats.keys().asSequence().sumOf { stats.optInt(it) }
                        val label = attrs.optJSONObject("popular_threat_classification")?.optString("suggested_threat_label").orEmpty()
                        val named = if (label.isNotBlank()) " ($label)" else ""
                        when {
                            malicious >= 3 -> listOf(Finding(Verdict.DANGEROUS, "VirusTotal: $malicious of $total engines flag this as malware$named"))
                            malicious + suspicious > 0 -> listOf(Finding(Verdict.SUSPICIOUS, "VirusTotal: ${malicious + suspicious} of $total engines flag this — could be a false alarm$named"))
                            else -> listOf(Finding(Verdict.CLEAN, "VirusTotal: clean on all $total engines"))
                        }
                    }
                    404 -> listOf(Finding(Verdict.CLEAN, "VirusTotal hasn't seen this exact file before"))
                    401, 403 -> listOf(Finding(Verdict.CLEAN, "VirusTotal key was rejected — check it in Protection settings"))
                    429 -> listOf(Finding(Verdict.CLEAN, "VirusTotal limit reached (free keys allow 4 checks a minute) — rescan later"))
                    else -> emptyList()
                }
            }
        } catch (_: Exception) {
            listOf(Finding(Verdict.CLEAN, "Couldn't reach VirusTotal — only on-device checks were used"))
        }
    }

    // ---- Helpers ----

    private enum class Kind(val label: String) {
        WINDOWS_EXE("Windows program"), ELF("Linux program"), MACH_O("Mac program"),
        SCRIPT("script"), ZIP("zip"), PDF("pdf"), OLE("office"), OTHER("file"),
    }

    private fun sniff(h: ByteArray): Kind {
        fun at(i: Int) = if (i < h.size) h[i].toInt() and 0xFF else -1
        return when {
            at(0) == 'M'.code && at(1) == 'Z'.code -> Kind.WINDOWS_EXE
            at(0) == 0x7F && at(1) == 'E'.code && at(2) == 'L'.code && at(3) == 'F'.code -> Kind.ELF
            (at(0) == 0xFE && at(1) == 0xED && at(2) == 0xFA && (at(3) == 0xCE || at(3) == 0xCF)) ||
                (at(0) == 0xCF && at(1) == 0xFA && at(2) == 0xED && at(3) == 0xFE) ||
                (at(0) == 0xCE && at(1) == 0xFA && at(2) == 0xED && at(3) == 0xFE) -> Kind.MACH_O
            at(0) == 'P'.code && at(1) == 'K'.code && at(2) == 3 && at(3) == 4 -> Kind.ZIP
            at(0) == '#'.code && at(1) == '!'.code -> Kind.SCRIPT
            at(0) == 0xD0 && at(1) == 0xCF && at(2) == 0x11 && at(3) == 0xE0 -> Kind.OLE
            containsAscii(h.copyOf(minOf(h.size, 1024)), "%PDF") -> Kind.PDF
            else -> Kind.OTHER
        }
    }

    private fun readUpTo(source: ScanSource, limit: Long): ByteArray =
        source.open().use { it.readNBytesCompat(limit.toInt()) }

    companion object {
        const val PDF_FIXABLE_PREFIX = "PDF"
        const val EICAR = "EICAR-STANDARD-ANTIVIRUS-TEST-FILE"

        val RISKY_EXTS = setOf(
            "exe", "scr", "com", "pif", "bat", "cmd", "vbs", "vbe", "js", "jse", "wsf", "wsh", "hta",
            "ps1", "lnk", "msi", "jar", "apk", "dll", "cpl", "reg", "sh",
        )
        val SCRIPT_EXTS = setOf("bat", "cmd", "ps1", "vbs", "vbe", "js", "jse", "wsf", "hta", "sh")
        val PLAIN_ARCHIVES = setOf("zip", "cbz")
        val OFFICE_MACRO_EXTS = setOf("docm", "xlsm", "pptm", "ppsm", "docx", "xlsx", "pptx")
        val HARMLESS = setOf(Category.DOCUMENT, Category.IMAGE, Category.VIDEO, Category.AUDIO)
        val SMS_PERMS = setOf(
            "android.permission.SEND_SMS", "android.permission.READ_SMS",
            "android.permission.RECEIVE_SMS", "android.permission.RECEIVE_MMS",
        )
        private val SCRIPT_PATTERNS = listOf(
            Regex("(?i)-e(nc|ncodedcommand)?\\s+[A-Za-z0-9+/=]{40,}") to "runs hidden encoded commands",
            Regex("(?i)(DownloadString|DownloadFile|Invoke-WebRequest|\\biwr\\b|Start-BitsTransfer|bitsadmin)") to "downloads more files from the internet",
            Regex("(?i)(\\bIEX\\b|Invoke-Expression|eval\\s*\\(\\s*atob)") to "executes downloaded code",
            Regex("(?i)(WScript\\.Shell|Shell\\.Application|CreateObject\\(\"Scripting)") to "controls Windows directly",
            Regex("(?i)certutil\\s+-(decode|urlcache)") to "abuses certutil to fetch or unpack payloads",
            Regex("(?i)(curl|wget)[^\\n|]*\\|\\s*(ba)?sh") to "downloads and runs code in one step",
            Regex("(?i)(vssadmin\\s+delete\\s+shadows|cipher\\s+/w|rm\\s+-rf\\s+/(\\s|$))") to "deletes backups or wipes files",
            Regex("(?i)(Set-MpPreference\\s+-Disable|DisableRealtimeMonitoring)") to "turns off Windows Defender",
        )

        fun containsAscii(hay: ByteArray, needle: String): Boolean {
            val n = needle.toByteArray(Charsets.US_ASCII)
            if (n.isEmpty() || hay.size < n.size) return false
            outer@ for (i in 0..hay.size - n.size) {
                for (j in n.indices) if (hay[i + j] != n[j]) continue@outer
                return true
            }
            return false
        }
    }
}

/** InputStream.readNBytes needs API 33; this works everywhere. */
fun InputStream.readNBytesCompat(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(minOf(limit, 1 shl 20))
    val buf = ByteArray(64 * 1024)
    var remaining = limit
    while (remaining > 0) {
        val n = read(buf, 0, minOf(buf.size, remaining))
        if (n < 0) break
        out.write(buf, 0, n)
        remaining -= n
    }
    return out.toByteArray()
}
