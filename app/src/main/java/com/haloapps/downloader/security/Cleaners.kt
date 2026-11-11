package com.haloapps.downloader.security

import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Disarms a PDF by renaming its dangerous keys to same-length harmless names.
 * Keeping every name the same length keeps the PDF's byte offsets valid, so the
 * document still opens normally — the scripts, auto-actions and launch commands
 * just stop meaning anything to the reader.
 */
object PdfCleaner {
    private val replacements = listOf(
        "/JavaScript" to "/NoScriptXX",
        "/JS" to "/NJ",
        "/Launch" to "/NoLnch",
        "/OpenAction" to "/NoOpenActn",
        "/AA" to "/NA",
        "/EmbeddedFile" to "/NoEmbeddFile",
        "/RichMedia" to "/NoRichMed",
    ).onEach { (a, b) -> check(a.length == b.length) }

    private fun isDelimiter(b: Byte): Boolean = when (b.toInt().toChar()) {
        ' ', '\r', '\n', '\t', '\u000C', '\u0000', '(', ')', '<', '>', '[', ']', '{', '}', '/', '%' -> true
        else -> false
    }

    private fun matchesAt(bytes: ByteArray, i: Int, token: ByteArray): Boolean {
        if (i + token.size > bytes.size) return false
        for (j in token.indices) if (bytes[i + j] != token[j]) return false
        val next = i + token.size
        return next == bytes.size || isDelimiter(bytes[next])
    }

    fun hasToken(bytes: ByteArray, token: String): Boolean {
        val t = token.toByteArray(Charsets.US_ASCII)
        for (i in 0..bytes.size - t.size) if (bytes[i] == t[0] && matchesAt(bytes, i, t)) return true
        return false
    }

    /** Returns how many items were neutralized. Modifies [bytes] in place. */
    fun clean(bytes: ByteArray): Int {
        var count = 0
        for ((from, to) in replacements) {
            val f = from.toByteArray(Charsets.US_ASCII)
            val r = to.toByteArray(Charsets.US_ASCII)
            var i = 0
            while (i <= bytes.size - f.size) {
                if (bytes[i] == f[0] && matchesAt(bytes, i, f)) {
                    System.arraycopy(r, 0, bytes, i, r.size)
                    count++
                    i += f.size
                } else {
                    i++
                }
            }
        }
        return count
    }
}

/** Rebuilds a zip without the programs, scripts and test-virus files inside it. */
object ArchiveCleaner {

    fun isDoubleExtension(name: String): Boolean {
        val parts = name.lowercase(Locale.ROOT).substringAfterLast('/').split('.')
        return parts.size >= 3 && parts.last() in ThreatScanner.RISKY_EXTS &&
            parts[parts.size - 2] in setOf("pdf", "doc", "docx", "xls", "xlsx", "jpg", "jpeg", "png", "mp4", "mp3", "txt", "zip")
    }

    fun isRiskyEntry(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT).substringAfterLast('/')
        if (lower.contains('‮')) return true
        val ext = lower.substringAfterLast('.', "")
        return ext in ThreatScanner.RISKY_EXTS || isDoubleExtension(lower)
    }

    /** Returns the names that were removed. */
    fun clean(input: InputStream, output: OutputStream): List<String> {
        val removed = mutableListOf<String>()
        ZipInputStream(input).use { zin ->
            ZipOutputStream(output).use { zout ->
                while (true) {
                    val e = zin.nextEntry ?: break
                    if (!e.isDirectory && isRiskyEntry(e.name)) {
                        removed += e.name.substringAfterLast('/')
                        continue
                    }
                    if (e.isDirectory) {
                        zout.putNextEntry(ZipEntry(e.name))
                        zout.closeEntry()
                        continue
                    }
                    // Buffer small entries so test-virus files can be caught by content.
                    val firstChunk = zin.readNBytesCompat(4096)
                    if (firstChunk.size < 4096 && ThreatScanner.containsAscii(firstChunk, ThreatScanner.EICAR)) {
                        removed += e.name.substringAfterLast('/') + " (EICAR test)"
                        continue
                    }
                    val out = ZipEntry(e.name).apply { if (e.time > 0) time = e.time }
                    zout.putNextEntry(out)
                    zout.write(firstChunk)
                    zin.copyTo(zout)
                    zout.closeEntry()
                }
            }
        }
        return removed
    }
}
