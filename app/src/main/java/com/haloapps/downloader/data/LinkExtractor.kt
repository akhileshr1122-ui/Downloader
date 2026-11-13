package com.haloapps.downloader.data

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.net.URL

/** Pulls every downloadable thing out of a page's HTML. */
object LinkExtractor {

    class Result(val title: String, val links: List<LinkItem>)

    private val ignoredSchemes = listOf("javascript:", "mailto:", "tel:", "data:", "blob:", "sms:", "intent:")
    /** Words that mark a button or link as a download, in common languages. */
    val downloadWords = Regex(
        "(?i)download|descargar|t[ée]l[ée]charger|herunterladen|baixar|scarica|скачать|下载|下載|ダウンロード|다운로드|indir|pobierz|direct link|get link|get file|mirror"
    )
    private val downloadPath = Regex("(?i)(/download|/dl/|/get/|/file/|[?&](download|dl|file)=)")
    private val appStores = setOf("play.google.com", "apps.apple.com", "itunes.apple.com", "apps.microsoft.com", "galaxystore.samsung.com")

    private val rawUrl = Regex("""https?://[^\s"'<>`\\{}|^]+""")

    fun extract(html: String, baseUrl: String, extraUrls: Collection<String> = emptyList()): Result {
        val doc = Jsoup.parse(html, baseUrl)
        val out = LinkedHashMap<String, LinkItem>()

        fun add(abs: String?, label: String, forceFile: Boolean = false, hint: String? = null, filesOnly: Boolean = false) {
            if (abs.isNullOrBlank()) return
            val r = abs.trim()
            if (r.startsWith("#") || ignoredSchemes.any { r.startsWith(it, ignoreCase = true) }) return
            val item = FileTypes.itemFor(r, label, baseUrl, forceFile, hint) ?: return
            if (filesOnly && item.category == Category.PAGE) return
            val existing = out[item.url]
            if (existing == null) {
                out[item.url] = item
            } else if (existing.label.isBlank() && item.label.isNotBlank()) {
                out[item.url] = existing.copy(label = item.label)
            } else if ((existing.category == Category.PAGE || existing.category == Category.LINK) &&
                item.category != Category.PAGE && item.category != Category.LINK
            ) {
                out[item.url] = item
            }
        }

        fun resolve(relative: String): String? =
            runCatching { URL(URL(doc.location().ifBlank { baseUrl }), relative.trim()).toString() }.getOrNull()

        fun largestFromSrcset(srcset: String): String? {
            if (srcset.isBlank()) return null
            return srcset.split(",")
                .map { it.trim().split(Regex("\\s+")) }
                .filter { it.isNotEmpty() && it[0].isNotBlank() }
                .maxByOrNull { parts ->
                    parts.getOrNull(1)?.dropLast(1)?.toDoubleOrNull() ?: 0.0
                }?.get(0)
        }

        fun Element.labelText(): String =
            text().ifBlank { attr("title") }.ifBlank { attr("aria-label") }.ifBlank { attr("alt") }

        // Links
        for (a in doc.select("a[href], area[href]")) {
            val hasDownloadAttr = a.hasAttr("download")
            add(a.absUrl("href"), a.labelText(), forceFile = hasDownloadAttr, hint = a.attr("download"))
            // "Download" buttons whose link doesn't show a file name
            val href = a.absUrl("href")
            val key = FileTypes.itemFor(href, "", baseUrl)?.url
            val current = key?.let { out[it] }
            if (key != null && current != null && current.category == Category.PAGE) {
                val hint = listOf(a.text(), a.attr("title"), a.attr("aria-label"), a.className(), a.id()).joinToString(" ")
                val host = runCatching { java.net.URI(href).host?.removePrefix("www.") }.getOrNull()
                if ((downloadWords.containsMatchIn(hint) || downloadPath.containsMatchIn(href)) && host !in appStores) {
                    out[key] = current.copy(category = Category.LINK, label = current.label.ifBlank { "Download link" })
                }
            }
            // Common "data-" download attributes on buttons
            for (attr in listOf("data-href", "data-url", "data-download", "data-file")) {
                if (a.hasAttr(attr)) add(a.absUrl(attr), a.labelText(), filesOnly = true)
            }
        }
        for (el in doc.select("[data-download-url], [data-file-url], button[data-href], button[data-url]")) {
            for (attr in listOf("data-download-url", "data-file-url", "data-href", "data-url")) {
                if (el.hasAttr(attr)) add(el.absUrl(attr), el.labelText(), filesOnly = true)
            }
        }

        // Images (including lazy-loaded and the biggest srcset candidate)
        for (img in doc.select("img")) {
            val alt = img.attr("alt")
            for (attr in listOf("src", "data-src", "data-original", "data-lazy-src", "data-full", "data-large", "data-hi-res", "data-zoom-image")) {
                if (img.hasAttr(attr)) add(img.absUrl(attr), alt, filesOnly = true)
            }
            for (attr in listOf("srcset", "data-srcset")) {
                largestFromSrcset(img.attr(attr))?.let { add(resolve(it), alt, filesOnly = true) }
            }
        }

        // Media
        for (el in doc.select("video, audio, source, track, embed")) {
            for (attr in listOf("src", "data-src")) {
                if (el.hasAttr(attr)) add(el.absUrl(attr), el.attr("title"), forceFile = el.tagName() != "embed")
            }
            if (el.hasAttr("poster")) add(el.absUrl("poster"), "Poster", filesOnly = true)
            largestFromSrcset(el.attr("srcset"))?.let { add(resolve(it), "", filesOnly = true) }
        }
        for (el in doc.select("object[data]")) add(el.absUrl("data"), el.attr("title"), filesOnly = true)
        for (el in doc.select("iframe[src]")) add(el.absUrl("src"), el.attr("title"))

        // Social / meta tags (og:video etc.)
        val metaKeys = setOf(
            "og:video", "og:video:url", "og:video:secure_url", "og:audio", "og:audio:url",
            "og:audio:secure_url", "og:image", "og:image:url", "twitter:image", "twitter:player:stream",
        )
        for (meta in doc.select("meta[content]")) {
            val key = meta.attr("property").ifBlank { meta.attr("name") }.lowercase()
            if (key in metaKeys) add(meta.absUrl("content"), key, filesOnly = true)
        }
        for (link in doc.select("link[href][rel~=(?i)enclosure|image_src]")) add(link.absUrl("href"), "", filesOnly = true)

        // File URLs hidden in scripts and JSON (e.g. "url":"https:\/\/cdn...\/file.zip")
        val unescaped = html.replace("\\/", "/").replace("\\u002F", "/").replace("\\u002f", "/").replace("&amp;", "&")
        for (m in rawUrl.findAll(unescaped)) {
            add(m.value.trimEnd(')', '.', ',', ';', ']', '}', '\''), "", filesOnly = true)
        }

        // Files the in-app browser saw being loaded over the network
        for (u in extraUrls) add(u, "", filesOnly = true)

        return Result(doc.title(), out.values.toList())
    }
}
