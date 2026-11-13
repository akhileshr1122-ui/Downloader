package com.haloapps.downloader.data

import android.webkit.MimeTypeMap
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLDecoder
import java.util.Locale

enum class Category(val label: String) {
    VIDEO("Videos"),
    AUDIO("Audio"),
    IMAGE("Images"),
    DOCUMENT("Documents"),
    ARCHIVE("Archives"),
    APP("Apps"),
    OTHER("Other"),
    /** "Download" buttons/links that don't show a file name — checked to see where they lead. */
    LINK("Download links"),
    PAGE("Web pages"),
}

data class LinkItem(
    val url: String,
    val fileName: String,
    val category: Category,
    val label: String = "",
    val referer: String = "",
    val sizeBytes: Long = -1L,
    val mimeType: String? = null,
)

object FileTypes {
    private val video = setOf(
        "mp4", "m4v", "mkv", "webm", "mov", "avi", "wmv", "flv", "3gp", "mpg", "mpeg",
        "ts", "mts", "m2ts", "ogv", "vob",
    )
    private val audio = setOf(
        "mp3", "m4a", "aac", "wav", "flac", "ogg", "oga", "opus", "wma", "aiff", "aif",
        "mid", "midi", "amr", "m4b",
    )
    private val image = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "svg", "tif", "tiff", "heic", "heif",
        "avif", "ico", "raw", "cr2", "nef", "arw", "dng", "psd", "jfif",
    )
    private val document = setOf(
        "pdf", "doc", "docx", "docm", "xls", "xlsx", "xlsm", "ppt", "pptx", "pptm", "odt", "ods",
        "odp", "rtf", "txt", "csv", "tsv", "epub", "mobi", "azw", "azw3", "djvu", "cbz", "cbr",
        "md", "pages", "numbers", "key", "xps",
    )
    private val archive = setOf(
        "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "zst", "lz",
        "lzma", "cab", "iso", "img",
    )
    private val app = setOf(
        "apk", "apks", "xapk", "apkm", "aab", "exe", "msi", "msix", "appx", "dmg", "pkg",
        "deb", "rpm", "appimage", "jar", "bin", "run", "sh", "bat", "cmd", "ps1", "vbs", "ipa",
    )
    private val other = setOf(
        "torrent", "srt", "vtt", "ass", "ssa", "sub", "ttf", "otf", "ics", "vcf", "gpx", "kml",
        "kmz", "stl", "obj", "glb", "gltf", "fbx", "blend", "3mf", "ipynb", "m3u", "m3u8",
        "pls", "cue", "nfo", "sql", "db", "sqlite", "ova", "vmdk", "vdi", "qcow2",
    )

    /** Page assets that are never what someone wants to download. */
    private val skip = setOf(
        "css", "js", "mjs", "map", "woff", "woff2", "eot", "json", "xml", "rss", "atom",
        "webmanifest",
    )

    val fileExtensions: Set<String> = video + audio + image + document + archive + app + other

    fun categoryForExt(ext: String): Category = when (ext) {
        in video -> Category.VIDEO
        in audio -> Category.AUDIO
        in image -> Category.IMAGE
        in document -> Category.DOCUMENT
        in archive -> Category.ARCHIVE
        in app -> Category.APP
        in other -> Category.OTHER
        else -> Category.PAGE
    }

    /** null = not a download (scripts, json, etc.) or unknown. */
    fun categoryForMime(mime: String?): Category? {
        val m = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return null
        return when {
            m.isEmpty() -> null
            m.startsWith("text/html") || m == "application/xhtml+xml" -> Category.PAGE
            m.startsWith("video/") -> Category.VIDEO
            m.startsWith("audio/") -> Category.AUDIO
            m.startsWith("image/") -> Category.IMAGE
            m == "application/pdf" || m.startsWith("application/msword") ||
                m.contains("officedocument") || m.contains("opendocument") ||
                m.contains("ms-excel") || m.contains("ms-powerpoint") ||
                m == "application/epub+zip" || m == "text/plain" || m == "text/csv" ||
                m == "application/rtf" -> Category.DOCUMENT
            m == "application/vnd.android.package-archive" || m.contains("msdownload") ||
                m.contains("x-msi") || m.contains("apple-diskimage") ||
                m.contains("debian-package") -> Category.APP
            m.contains("zip") || m.contains("rar") || m.contains("7z") || m.contains("x-tar") ||
                m.contains("gzip") || m.contains("bzip") || m.contains("x-xz") -> Category.ARCHIVE
            m.startsWith("text/") || m.contains("json") || m.contains("javascript") ||
                m.contains("xml") -> null
            else -> Category.OTHER
        }
    }

    fun extOf(name: String): String {
        val e = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (e.length in 1..9 && e.all { it.isLetterOrDigit() }) e else ""
    }

    fun fileNameFromUrl(http: HttpUrl): String {
        val last = http.pathSegments.lastOrNull { it.isNotBlank() } ?: ""
        if (extOf(last) in fileExtensions) return last
        // download.php?file=report.pdf
        for (name in http.queryParameterNames) {
            val v = http.queryParameter(name) ?: continue
            val candidate = v.substringAfterLast('/')
            if (extOf(candidate) in fileExtensions) return candidate
        }
        return last
    }

    fun fileNameFromDisposition(disposition: String?): String? {
        if (disposition.isNullOrBlank()) return null
        Regex("filename\\*\\s*=\\s*(?:[\\w-]+'[^']*')?([^;]+)", RegexOption.IGNORE_CASE)
            .find(disposition)?.let { m ->
                val raw = m.groupValues[1].trim().trim('"').replace("+", "%2B")
                runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull()
                    ?.takeIf { it.isNotBlank() }?.let { return it }
            }
        Regex("filename\\s*=\\s*\"([^\"]+)\"", RegexOption.IGNORE_CASE)
            .find(disposition)?.let { return it.groupValues[1] }
        Regex("filename\\s*=\\s*([^;]+)", RegexOption.IGNORE_CASE)
            .find(disposition)?.let { return it.groupValues[1].trim() }
        return null
    }

    fun sanitize(name: String): String {
        var n = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.')
        if (n.isEmpty()) n = "download"
        if (n.length > 120) {
            val ext = extOf(n)
            n = if (ext.isNotEmpty()) n.take(110 - ext.length).trimEnd() + "." + ext else n.take(120)
        }
        return n
    }

    fun withExtension(name: String, mime: String?): String {
        if (extOf(name).isNotEmpty() || mime.isNullOrBlank()) return name
        val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: return name
        return "$name.$ext"
    }

    /** Builds an item for a link, or null when the link should be ignored entirely. */
    fun itemFor(
        url: String,
        label: String,
        referer: String,
        forceFile: Boolean = false,
        hintName: String? = null,
    ): LinkItem? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        val http = parsed.newBuilder().fragment(null).build()
        val fromUrl = fileNameFromUrl(http)
        val name = hintName?.trim()?.takeIf { it.isNotBlank() && extOf(it).isNotEmpty() } ?: fromUrl
        val ext = extOf(name)
        if (ext in skip) return null
        var category = categoryForExt(ext)
        if (category == Category.PAGE && forceFile) category = Category.OTHER
        val finalName = sanitize(name.ifBlank { http.host })
        return LinkItem(
            url = http.toString(),
            fileName = finalName,
            category = category,
            label = label.trim().replace(Regex("\\s+"), " ").take(140),
            referer = referer,
        )
    }

    /** Updates an item with what the server said about it (type, attachment name, size). */
    fun refine(item: LinkItem, contentType: String?, disposition: String?, size: Long): LinkItem {
        val dispName = fileNameFromDisposition(disposition)?.let(::sanitize)
        val attachment = disposition?.contains("attachment", ignoreCase = true) == true || dispName != null
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)?.ifBlank { null }
        val mimeCategory = categoryForMime(mime)
        var name = dispName ?: item.fileName
        var category = item.category
        if (attachment) {
            category = categoryForExt(extOf(name)).takeIf { it != Category.PAGE }
                ?: mimeCategory?.takeIf { it != Category.PAGE }
                ?: Category.OTHER
        } else if ((category == Category.PAGE || category == Category.LINK) && mimeCategory != null && mimeCategory != Category.PAGE) {
            category = mimeCategory
        }
        if (category != Category.PAGE) name = sanitize(withExtension(name, mime))
        return item.copy(
            fileName = name,
            category = category,
            sizeBytes = if (size > 0) size else item.sizeBytes,
            mimeType = mime ?: item.mimeType,
        )
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return ""
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var i = 0
    while (value >= 1024 && i < units.lastIndex) {
        value /= 1024
        i++
    }
    return if (value >= 100) "%.0f %s".format(Locale.US, value, units[i])
    else "%.1f %s".format(Locale.US, value, units[i])
}

fun hostOf(url: String): String =
    url.toHttpUrlOrNull()?.host?.removePrefix("www.") ?: ""

fun normalizeUrl(input: String): String? {
    val t = input.trim()
    if (t.isEmpty()) return null
    val withScheme = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(t)) t else "https://$t"
    return withScheme.toHttpUrlOrNull()?.toString()
}

fun extractUrl(text: String): String =
    Regex("https?://\\S+").find(text)?.value?.trimEnd(')', '.', ',', ';', ']', '"', '\'') ?: text.trim()

/** What the browser should load for typed text: a web address, or a Google search. */
fun browserTarget(input: String): String {
    val t = input.trim()
    if (t.isEmpty()) return ""
    val looksLikeUrl = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://").containsMatchIn(t) ||
        (!t.contains(' ') && (t.contains('.') || t.startsWith("localhost")))
    if (looksLikeUrl) normalizeUrl(t)?.let { return it }
    return "https://www.google.com/search?q=" + java.net.URLEncoder.encode(t, "UTF-8")
}
