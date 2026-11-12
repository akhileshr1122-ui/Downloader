package com.haloapps.downloader.security

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Removes harmful content from a file without risking the good parts.
 *
 * Rules it follows:
 * 1. Works only on copies. The original is never modified here.
 * 2. Every cleaned copy is verified before it's accepted:
 *    - PDF: same byte length, still opens, same page count, first page renders, no threats left.
 *    - Archive/Office: valid zip with correct checksums, every kept file byte-identical
 *      (same CRC-32 and size) to the original, edited XML still parses, nothing dangling.
 * 3. If anything can't be verified, it refuses and leaves the file alone.
 */
object SafeCleaner {

    sealed class Outcome {
        data class Cleaned(val file: File, val newExtension: String?, val summary: String) : Outcome()
        data class Refused(val reason: String) : Outcome()
    }

    fun clean(original: File, fix: Fix, workDir: File): Outcome {
        workDir.mkdirs()
        val out = File(workDir, "clean-${System.nanoTime()}.tmp")
        val outcome = try {
            when (fix) {
                Fix.STRIP_PDF_SCRIPTS -> cleanPdf(original, out)
                Fix.REMOVE_ARCHIVE_ENTRIES -> cleanArchive(original, out)
                Fix.STRIP_OFFICE_MACROS -> cleanOffice(original, out)
                Fix.NONE -> Outcome.Refused("This kind of threat can't be removed safely — quarantine or delete the file instead")
            }
        } catch (e: Exception) {
            Outcome.Refused("Cleaning stopped to protect the file (${e.javaClass.simpleName})")
        }
        if (outcome !is Outcome.Cleaned) out.delete()
        return outcome
    }

    // ---------- PDF ----------

    private fun cleanPdf(original: File, out: File): Outcome {
        if (original.length() > 200L * 1024 * 1024) return Outcome.Refused("PDF is too large to clean safely on the phone")
        val before = pdfFingerprint(original)
            ?: return Outcome.Refused("This PDF can't be opened for checking (it may be encrypted), so it was left unchanged")
        val bytes = original.readBytes()
        val n = PdfCleaner.clean(bytes)
        if (n == 0) return Outcome.Refused("Nothing to remove")
        out.writeBytes(bytes)

        // Verify
        if (out.length() != original.length()) return Outcome.Refused("Size check failed")
        val after = pdfFingerprint(out) ?: return Outcome.Refused("Cleaned PDF didn't open — original kept")
        if (after != before) return Outcome.Refused("Cleaned PDF didn't match the original's pages — original kept")
        val left = listOf("/JavaScript", "/JS", "/Launch", "/OpenAction", "/AA", "/EmbeddedFile").filter { PdfCleaner.hasToken(bytes, it) }
        if (left.isNotEmpty()) return Outcome.Refused("Couldn't remove everything — original kept")
        return Outcome.Cleaned(out, null, "Disarmed $n script/auto-action item${if (n == 1) "" else "s"}; text and pages are unchanged")
    }

    /** Page count + size of each page + a render of page 1, or null if it won't open. */
    private fun pdfFingerprint(file: File): String? = try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { r ->
                val sb = StringBuilder("pages=${r.pageCount};")
                for (i in 0 until r.pageCount) {
                    r.openPage(i).use { p ->
                        sb.append("${p.width}x${p.height};")
                        if (i == 0) {
                            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                            bmp.eraseColor(android.graphics.Color.WHITE)
                            p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            bmp.recycle()
                        }
                    }
                }
                if (r.pageCount == 0) null else sb.toString()
            }
        }
    } catch (_: Exception) {
        null
    }

    // ---------- Archives ----------

    private fun cleanArchive(original: File, out: File): Outcome {
        val removed = mutableListOf<String>()
        val keep = mutableSetOf<String>()
        ZipFile(original).use { zip ->
            ZipOutputStream(out.outputStream()).use { zout ->
                for (e in zip.entries()) {
                    if (!e.isDirectory && isHarmfulArchiveEntry(zip, e)) {
                        removed += e.name.substringAfterLast('/')
                        continue
                    }
                    copyEntry(zip, e, zout)
                    keep += e.name
                }
            }
        }
        if (removed.isEmpty()) return Outcome.Refused("Nothing to remove")
        verifyZip(original, out, keep, emptyMap())?.let { return Outcome.Refused(it) }
        return Outcome.Cleaned(out, null, "Removed ${removed.size} risky file${if (removed.size == 1) "" else "s"} (${removed.take(3).joinToString(", ")}${if (removed.size > 3) "…" else ""}); everything else is byte-for-byte identical")
    }

    private fun isHarmfulArchiveEntry(zip: ZipFile, e: ZipEntry): Boolean {
        if (ArchiveCleaner.isRiskyEntry(e.name)) return true
        if (e.size in 0..4096) {
            val head = zip.getInputStream(e).use { it.readNBytesCompat(4096) }
            if (ThreatScanner.containsAscii(head, ThreatScanner.EICAR)) return true
        }
        return false
    }

    // ---------- Office macros ----------

    private val macroContentTypes = mapOf(
        "application/vnd.ms-word.document.macroEnabled.main+xml" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml",
        "application/vnd.ms-excel.sheet.macroEnabled.main+xml" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml",
        "application/vnd.ms-powerpoint.presentation.macroEnabled.main+xml" to "application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml",
        "application/vnd.ms-powerpoint.slideshow.macroEnabled.main+xml" to "application/vnd.openxmlformats-officedocument.presentationml.slideshow.main+xml",
    )

    private fun isMacroPart(name: String): Boolean {
        val n = name.lowercase(Locale.ROOT)
        return n.endsWith("vbaproject.bin") || n.endsWith("vbadata.xml") || n.endsWith("vbaproject.bin.rels")
    }

    private fun cleanOffice(original: File, out: File): Outcome {
        val removed = mutableListOf<String>()
        val keep = mutableSetOf<String>()
        val edited = mutableMapOf<String, String>()
        ZipFile(original).use { zip ->
            if (zip.getEntry("[Content_Types].xml") == null) return Outcome.Refused("Not a standard Office file — left unchanged")
            if (zip.entries().asSequence().none { isMacroPart(it.name) }) return Outcome.Refused("Nothing to remove")
            ZipOutputStream(out.outputStream()).use { zout ->
                for (e in zip.entries()) {
                    when {
                        isMacroPart(e.name) -> removed += e.name
                        e.name == "[Content_Types].xml" -> {
                            var xml = zip.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) }
                            xml = xml.replace(Regex("<Override\\b[^>]*PartName=\"[^\"]*(?i:vbaProject\\.bin|vbaData\\.xml)\"[^>]*/>"), "")
                            xml = xml.replace(Regex("<Default\\b[^>]*ContentType=\"application/vnd\\.ms-office\\.vbaProject\"[^>]*/>"), "")
                            for ((from, to) in macroContentTypes) xml = xml.replace(from, to)
                            writeText(zout, e, xml)
                            edited[e.name] = xml
                            keep += e.name
                        }
                        e.name.endsWith(".rels") -> {
                            val xml = zip.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) }
                            val cleaned = xml.replace(Regex("<Relationship\\b[^>]*(?i:vbaProject|vbaData)[^>]*/>"), "")
                            if (cleaned != xml) {
                                writeText(zout, e, cleaned)
                                edited[e.name] = cleaned
                            } else {
                                copyEntry(zip, e, zout)
                            }
                            keep += e.name
                        }
                        else -> {
                            copyEntry(zip, e, zout)
                            keep += e.name
                        }
                    }
                }
            }
        }
        val types = edited["[Content_Types].xml"] ?: return Outcome.Refused("Not a standard Office file — left unchanged")
        if (types.contains("vbaProject", ignoreCase = true) || types.contains("macroEnabled")) {
            return Outcome.Refused("This Office file uses an unusual macro layout — left unchanged")
        }
        verifyZip(original, out, keep, edited)?.let { return Outcome.Refused(it) }

        // Every part listed in [Content_Types].xml must exist.
        val parts = Regex("PartName=\"/([^\"]+)\"").findAll(types).map { it.groupValues[1] }.toList()
        if (parts.any { it !in keep }) return Outcome.Refused("Office file structure check failed — original kept")

        val newExt = when {
            types.contains("wordprocessingml") -> "docx"
            types.contains("spreadsheetml") -> "xlsx"
            types.contains("presentationml.slideshow") -> "ppsx"
            types.contains("presentationml") -> "pptx"
            else -> null
        }
        return Outcome.Cleaned(out, newExt, "Removed the macros (${removed.size} part${if (removed.size == 1) "" else "s"}); text, tables and formatting are unchanged")
    }

    // ---------- Helpers ----------

    private fun copyEntry(zip: ZipFile, e: ZipEntry, zout: ZipOutputStream) {
        val n = ZipEntry(e.name)
        if (e.time > 0) n.time = e.time
        e.comment?.let { n.comment = it }
        zout.putNextEntry(n)
        if (!e.isDirectory) zip.getInputStream(e).use { it.copyTo(zout) }
        zout.closeEntry()
    }

    private fun writeText(zout: ZipOutputStream, e: ZipEntry, text: String) {
        val n = ZipEntry(e.name)
        if (e.time > 0) n.time = e.time
        zout.putNextEntry(n)
        zout.write(text.toByteArray(Charsets.UTF_8))
        zout.closeEntry()
    }

    /**
     * Checks the cleaned zip: every entry reads back with a valid checksum, the set of files is
     * exactly what we meant to keep, untouched files are byte-identical to the original, and
     * edited XML files still parse. Returns an error message, or null if all good.
     */
    private fun verifyZip(original: File, cleaned: File, expected: Set<String>, edited: Map<String, String>): String? {
        val originalCrc = HashMap<String, Pair<Long, Long>>()
        ZipFile(original).use { z ->
            for (e in z.entries()) {
                if (e.isDirectory || e.name !in expected || e.name in edited) continue
                val crc = CRC32()
                var size = 0L
                z.getInputStream(e).use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        crc.update(buf, 0, n)
                        size += n
                    }
                }
                originalCrc[e.name] = crc.value to size
            }
        }

        val seen = HashSet<String>()
        // ZipInputStream checks each entry's CRC as it reads; a mismatch throws.
        ZipInputStream(cleaned.inputStream()).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                seen += e.name
                val crc = CRC32()
                var size = 0L
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = zin.read(buf)
                    if (n < 0) break
                    crc.update(buf, 0, n)
                    size += n
                }
                if (e.isDirectory) continue
                originalCrc[e.name]?.let { (c, s) ->
                    if (c != crc.value || s != size) return "A kept file changed while cleaning — original kept"
                }
            }
        }
        if (seen != expected) return "File list check failed — original kept"
        for ((name, xml) in edited) {
            if (!xmlParses(xml)) return "Edited part $name isn't valid — original kept"
        }
        return null
    }

    private fun xmlParses(xml: String): Boolean = try {
        val p = Xml.newPullParser()
        p.setInput(xml.reader())
        while (p.next() != XmlPullParser.END_DOCUMENT) Unit
        true
    } catch (_: Exception) {
        false
    }
}
