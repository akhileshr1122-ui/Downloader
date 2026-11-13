package com.haloapps.downloader.automate

import android.content.Context
import android.net.Uri
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Reads a list for a flow from pasted text, a CSV file or an Excel (.xlsx) file. */
object TableImport {

    /** Pasted text: one link per line, or a table with a header row (comma or tab separated). */
    fun fromText(text: String): FlowInput {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return FlowInput.EMPTY
        val delimiter = when {
            lines.first().contains('\t') -> '\t'
            lines.first().contains(',') && !lines.first().startsWith("http") -> ','
            else -> null
        }
        if (delimiter == null) {
            return FlowInput(listOf("url"), lines.map { mapOf("url" to it) })
        }
        return toInput(lines.map { parseCsvLine(it, delimiter) })
    }

    fun fromUri(context: Context, uri: Uri): FlowInput {
        val name = (uri.lastPathSegment ?: "").lowercase()
        val type = context.contentResolver.getType(uri).orEmpty()
        context.contentResolver.openInputStream(uri)?.use { input ->
            val bytes = input.readBytes()
            val isZip = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
            return if (isZip || name.endsWith(".xlsx") || type.contains("spreadsheetml")) {
                toInput(readXlsx(bytes.inputStream()))
            } else {
                val text = bytes.toString(Charsets.UTF_8).removePrefix("﻿")
                val firstLine = text.lineSequence().firstOrNull().orEmpty()
                val d = if (firstLine.count { it == '\t' } > firstLine.count { it == ',' }) '\t'
                else if (firstLine.count { it == ';' } > firstLine.count { it == ',' }) ';' else ','
                toInput(parseCsv(text, d))
            }
        }
        return FlowInput.EMPTY
    }

    /** First row = column names. A single column of links with no header is called "url". */
    private fun toInput(table: List<List<String>>): FlowInput {
        val rows = table.filter { r -> r.any { it.isNotBlank() } }
        if (rows.isEmpty()) return FlowInput.EMPTY
        val first = rows.first()
        val headerLooksLikeData = first.any { it.startsWith("http", ignoreCase = true) }
        val width = rows.maxOf { it.size }
        val columns = if (headerLooksLikeData) {
            (0 until width).map { if (it == 0) "url" else "column${it + 1}" }
        } else {
            val seen = mutableSetOf<String>()
            (0 until width).map { i ->
                var c = first.getOrNull(i)?.trim()?.ifBlank { null } ?: "column${i + 1}"
                while (!seen.add(c)) c += "_"
                c
            }
        }
        val data = if (headerLooksLikeData) rows else rows.drop(1)
        return FlowInput(columns, data.map { r -> columns.mapIndexed { i, c -> c to (r.getOrNull(i)?.trim() ?: "") }.toMap() })
    }

    // ---------- CSV ----------

    private fun parseCsvLine(line: String, d: Char): List<String> = parseCsv(line, d).firstOrNull().orEmpty()

    fun parseCsv(text: String, d: Char = ','): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                quoted && c == '"' && i + 1 < text.length && text[i + 1] == '"' -> { cell.append('"'); i++ }
                c == '"' -> quoted = !quoted
                !quoted && c == d -> { row += cell.toString(); cell.clear() }
                !quoted && (c == '\n' || c == '\r') -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    row += cell.toString(); cell.clear()
                    rows += row; row = mutableListOf()
                }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row += cell.toString(); rows += row }
        return rows
    }

    // ---------- Excel (.xlsx), first sheet ----------

    private fun readXlsx(input: InputStream): List<List<String>> {
        var shared: List<String> = emptyList()
        var sheetXml: ByteArray? = null
        var firstSheetName: String? = null
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                when {
                    e.name == "xl/sharedStrings.xml" -> shared = readSharedStrings(zip.readBytes())
                    e.name.startsWith("xl/worksheets/sheet") && e.name.endsWith(".xml") -> {
                        // Keep the lowest-numbered sheet (sheet1.xml).
                        if (firstSheetName == null || e.name < firstSheetName!!) {
                            firstSheetName = e.name
                            sheetXml = zip.readBytes()
                        }
                    }
                }
            }
        }
        return sheetXml?.let { readSheet(it, shared) }.orEmpty()
    }

    private fun readSharedStrings(xml: ByteArray): List<String> {
        val out = mutableListOf<String>()
        val p = Xml.newPullParser()
        p.setInput(xml.inputStream(), "UTF-8")
        val sb = StringBuilder()
        var inT = false
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> when (p.name) {
                    "si" -> sb.clear()
                    "t" -> inT = true
                }
                XmlPullParser.TEXT -> if (inT) sb.append(p.text)
                XmlPullParser.END_TAG -> when (p.name) {
                    "t" -> inT = false
                    "si" -> out += sb.toString()
                }
            }
        }
        return out
    }

    private fun readSheet(xml: ByteArray, shared: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        val p = Xml.newPullParser()
        p.setInput(xml.inputStream(), "UTF-8")
        var row = mutableMapOf<Int, String>()
        var col = 0
        var type = ""
        var value = StringBuilder()
        var inValue = false
        while (true) {
            when (p.next()) {
                XmlPullParser.END_DOCUMENT -> break
                XmlPullParser.START_TAG -> when (p.name) {
                    "row" -> row = mutableMapOf()
                    "c" -> {
                        col = columnIndex(p.getAttributeValue(null, "r").orEmpty(), row.size)
                        type = p.getAttributeValue(null, "t").orEmpty()
                        value = StringBuilder()
                    }
                    "v", "t" -> inValue = true
                }
                XmlPullParser.TEXT -> if (inValue) value.append(p.text)
                XmlPullParser.END_TAG -> when (p.name) {
                    "v", "t" -> inValue = false
                    "c" -> {
                        val raw = value.toString()
                        row[col] = when (type) {
                            "s" -> shared.getOrNull(raw.trim().toIntOrNull() ?: -1).orEmpty()
                            "b" -> if (raw == "1") "TRUE" else "FALSE"
                            else -> raw.removeSuffix(".0")
                        }
                    }
                    "row" -> {
                        val width = (row.keys.maxOrNull() ?: -1) + 1
                        rows += (0 until width).map { row[it].orEmpty() }
                    }
                }
            }
        }
        return rows
    }

    /** "C7" → 2 */
    private fun columnIndex(ref: String, fallback: Int): Int {
        val letters = ref.takeWhile { it.isLetter() }.uppercase()
        if (letters.isEmpty()) return fallback
        return letters.fold(0) { acc, c -> acc * 26 + (c - 'A' + 1) } - 1
    }
}
