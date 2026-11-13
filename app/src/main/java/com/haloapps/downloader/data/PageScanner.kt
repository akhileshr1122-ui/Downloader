package com.haloapps.downloader.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class PageScanner(private val client: OkHttpClient) {

    class Result(val title: String, val pageUrl: String, val items: List<LinkItem>)

    private class Loaded(val finalUrl: String, val html: String?, val file: LinkItem?)

    suspend fun scan(
        url: String,
        followPages: Boolean,
        deepCheck: Boolean,
        progress: (String) -> Unit,
    ): Result {
        progress("Loading page…")
        val page = load(url, null)
        page.file?.let { return Result(it.fileName, url, listOf(it)) }
        return process(page.html.orEmpty(), page.finalUrl, null, emptyList(), followPages, deepCheck, progress)
    }

    suspend fun scanHtml(
        html: String,
        pageUrl: String,
        title: String?,
        extraUrls: List<String>,
        followPages: Boolean,
        deepCheck: Boolean,
        progress: (String) -> Unit,
        extraPages: List<Pair<String, String>> = emptyList(),
    ): Result = process(html, pageUrl, title, extraUrls, followPages, deepCheck, progress, extraPages)

    private suspend fun process(
        html: String,
        pageUrl: String,
        title: String?,
        extraUrls: List<String>,
        followPages: Boolean,
        deepCheck: Boolean,
        progress: (String) -> Unit,
        extraPages: List<Pair<String, String>> = emptyList(),
    ): Result = coroutineScope {
        progress("Finding links…")
        val first = withContext(Dispatchers.Default) { LinkExtractor.extract(html, pageUrl, extraUrls) }
        val all = LinkedHashMap<String, LinkItem>()
        first.links.forEach { all[it.url] = it }
        // Pages opened in the background by this page (e.g. a download pop-up)
        for ((extraHtml, extraUrl) in extraPages) {
            val links = withContext(Dispatchers.Default) { LinkExtractor.extract(extraHtml, extraUrl).links }
            links.filter { it.category != Category.PAGE }.forEach { all.putIfAbsent(it.url, it) }
            FileTypes.itemFor(extraUrl, "Opened by this page", pageUrl)?.let { all.putIfAbsent(it.url, it.copy(category = Category.LINK)) }
        }

        if (followPages) {
            val host = pageUrl.toHttpUrlOrNull()?.host
            val pages = first.links
                .filter { (it.category == Category.PAGE || it.category == Category.LINK) && it.url != pageUrl && (it.category == Category.LINK || sameSite(it.url, host)) }
                .take(MAX_PAGES)
            if (pages.isNotEmpty()) {
                val done = AtomicInteger()
                val sem = Semaphore(4)
                val found = pages.map { p ->
                    async {
                        sem.withPermit {
                            val loaded = attempt { load(p.url, pageUrl) }
                            progress("Scanning linked pages ${done.incrementAndGet()}/${pages.size}…")
                            when {
                                loaded == null -> emptyList()
                                loaded.file != null -> listOf(loaded.file)
                                loaded.html != null -> withContext(Dispatchers.Default) {
                                    LinkExtractor.extract(loaded.html, loaded.finalUrl).links
                                        .filter { it.category != Category.PAGE }
                                }
                                else -> emptyList()
                            }
                        }
                    }
                }.awaitAll()
                for (list in found) for (item in list) {
                    val existing = all[item.url]
                    if (existing == null || existing.category == Category.PAGE || existing.category == Category.LINK) all[item.url] = item
                }
            }
        }

        var items = all.values.toList()
        if (deepCheck) {
            items = probe(items, progress)
        } else {
            // Always check "Download" links: they're often the real file behind a button.
            val links = items.filter { it.category == Category.LINK }.take(40)
            if (links.isNotEmpty()) {
                val checked = probe(links, progress).associateBy { it.url }
                items = items.map { checked[it.url] ?: it }
            }
        }
        Result(title?.takeIf { it.isNotBlank() } ?: first.title, pageUrl, items)
    }

    private suspend fun load(url: String, referer: String?): Loaded {
        val rb = Request.Builder().url(url)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US,en;q=0.9")
        if (referer != null) rb.header("Referer", referer)
        val response = client.newCall(rb.build()).await()
        return withContext(Dispatchers.IO) {
            response.use { r ->
                if (!r.isSuccessful) throw HttpStatusException(r.code)
                val finalUrl = r.request.url.toString()
                val type = r.header("Content-Type")
                val disposition = r.header("Content-Disposition")
                val mimeCategory = FileTypes.categoryForMime(type)
                val length = r.body?.contentLength() ?: -1L
                val isFile = disposition?.contains("attachment", ignoreCase = true) == true ||
                    (mimeCategory != null && mimeCategory != Category.PAGE) ||
                    length > 15L * 1024 * 1024
                if (isFile) {
                    val base = FileTypes.itemFor(finalUrl, "", referer ?: url, forceFile = true)
                        ?: LinkItem(finalUrl, "download", Category.OTHER, referer = referer ?: url)
                    var item = FileTypes.refine(base.copy(url = url), type, disposition, length)
                    if (item.category == Category.PAGE) item = item.copy(category = Category.OTHER)
                    Loaded(finalUrl, null, item)
                } else {
                    val body = r.body ?: throw IOException("The page was empty")
                    Loaded(finalUrl, body.string(), null)
                }
            }
        }
    }

    private suspend fun probe(items: List<LinkItem>, progress: (String) -> Unit): List<LinkItem> = coroutineScope {
        val targets = items.take(MAX_PROBES)
        val done = AtomicInteger()
        val sem = Semaphore(8)
        val probed = targets.map { item ->
            async {
                sem.withPermit {
                    val result = attempt { probeOne(item) } ?: item
                    progress("Checking links ${done.incrementAndGet()}/${targets.size}…")
                    result
                }
            }
        }.awaitAll()
        probed + items.drop(MAX_PROBES)
    }

    private suspend fun probeOne(item: LinkItem): LinkItem {
        fun builder() = Request.Builder().url(item.url).apply {
            if (item.referer.isNotBlank()) header("Referer", item.referer)
        }
        var response: Response? = attempt { client.newCall(builder().head().build()).await() }
        if (response == null || !response.isSuccessful) {
            response?.close()
            // Some servers refuse HEAD; ask for a single byte instead.
            response = attempt { client.newCall(builder().header("Range", "bytes=0-0").build()).await() }
        }
        val r = response ?: return item
        r.use {
            if (!it.isSuccessful) return item
            val size = it.header("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull()
                ?: if (it.code == 206) -1L else it.header("Content-Length")?.toLongOrNull() ?: -1L
            return FileTypes.refine(item, it.header("Content-Type"), it.header("Content-Disposition"), size)
        }
    }

    private fun sameSite(url: String, host: String?): Boolean {
        if (host == null) return false
        val other = url.toHttpUrlOrNull()?.host?.removePrefix("www.") ?: return false
        val base = host.removePrefix("www.")
        return other == base || other.endsWith(".$base") || base.endsWith(".$other")
    }

    companion object {
        const val MAX_PAGES = 25
        const val MAX_PROBES = 300
    }
}
