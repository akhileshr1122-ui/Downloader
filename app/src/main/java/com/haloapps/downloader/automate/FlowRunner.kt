package com.haloapps.downloader.automate

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** What the runner needs from the browser. All calls happen on the main thread. */
interface FlowHost {
    val currentUrl: String?
    fun loadUrl(url: String)
    fun goBack()
    val canGoBack: Boolean
    /** While on, a tap that tries to send the page to another site opens it in a hidden background page instead. */
    fun setKeepPage(on: Boolean)
    /** Work the browser itself is still doing (background pages preparing files, files being saved), or null. */
    fun nativeBusy(): String?
    /** Runs JavaScript in the page (the flow script is injected first). */
    fun runScript(js: String)
    fun pageHtml(callback: (String) -> Unit)
}

data class LogLine(val row: Int, val text: String, val ok: Boolean)

data class RunStatus(
    val flowId: String,
    val flowName: String,
    val row: Int,
    val rows: Int,
    val step: String,
    val okRows: Int = 0,
    val failedRows: Int = 0,
    val downloads: Int = 0,
    /** Downloads from this run that failed even after trying again. */
    val failedDownloads: Int = 0,
    val log: List<LogLine> = emptyList(),
    val finished: Boolean = false,
)

private class StepFailed(message: String) : Exception(message)

private val PLACEHOLDER = Regex("\\{\\{\\s*(item|link)\\s*\\}\\}")

private fun looksLikeLink(v: String): Boolean {
    val t = v.trim()
    return t.startsWith("http://") || t.startsWith("https://") || Regex("^[\\w-]+(\\.[\\w-]+)+(/\\S*)?$").matches(t)
}

/** Thrown inside a loop when there's no "next one" left to tap — ends the loop normally. */
private class NoMoreItems : Exception("No more left")

/** What a running loop remembers: the buttons it has already tapped. */
private class LoopCtx(val done: JSONArray = JSONArray())

/**
 * Runs a flow over every row of its list: opens pages, taps, types, loops through links and
 * pages, and downloads — waiting for pages to load and buttons to appear along the way.
 */
class FlowRunner(
    private val scope: CoroutineScope,
    private val downloadAll: suspend (html: String, pageUrl: String, kinds: String) -> Int,
    /** How many of the app's downloads are still waiting or downloading. */
    private val activeDownloads: suspend () -> Int = { 0 },
    /** The app's download list (to spot downloads from this run that failed). */
    private val downloadRows: suspend () -> List<com.haloapps.downloader.data.DownloadRow> = { emptyList() },
    /** Starts a failed download again; returns the new id. */
    private val retryDownload: suspend (com.haloapps.downloader.data.DownloadRow) -> Long? = { null },
) {
    // Downloads started during the current run, and the ones already tried again.
    private val runIds = java.util.Collections.synchronizedSet(mutableSetOf<Long>())
    private val retried = java.util.Collections.synchronizedSet(mutableSetOf<Long>())

    fun onQueued(ids: List<Long>) {
        if (isRunning) runIds += ids
    }

    /** Failed downloads of this run: try each once more, then report the ones that still fail. */
    private suspend fun settleFailedDownloads() {
        repeat(2) { pass ->
            val failed = runCatching { downloadRows() }.getOrDefault(emptyList())
                .filter { it.id in runIds && it.isFailed }
            val fresh = failed.filter { it.id !in retried }
            if (pass == 0 && fresh.isNotEmpty()) {
                trace("${fresh.size} download(s) failed — trying them again")
                for (r in fresh) {
                    trace("  retry ${r.title} (${r.statusText})")
                    val id = retryDownload(r)
                    runIds -= r.id
                    if (id != null) { runIds += id; retried += id }
                }
                waitUntilIdle("retried downloads to finish", includeDownloads = true)
            } else {
                if (failed.isNotEmpty()) {
                    trace("DOWNLOADS FAILED: ${failed.size}")
                    for (r in failed) {
                        trace("  FAILED ${r.title} — ${r.statusText} — ${r.url.take(160)}")
                        log(0, "Download failed: ${r.title} (${r.statusText.removePrefix("Failed · ")})", false)
                    }
                }
                _status.update { it?.copy(failedDownloads = failed.size) }
                return
            }
        }
    }
    private var host: FlowHost? = null
    private var job: Job? = null
    /** Pop-up rules for the current run, sent with every page action. */
    private var rules = JSONArray()
    private val results = ConcurrentHashMap<String, CompletableDeferred<Pair<Boolean, String>>>()
    private val started = AtomicInteger()
    private val finished = AtomicInteger()
    private val downloads = AtomicInteger()
    private val popups = AtomicInteger()
    private val parkedPages = AtomicInteger()
    // Nested "keep the page in place" requests (tapping a list, waiting for the site…).
    private var keepDepth = 0

    private fun keep(on: Boolean) {
        keepDepth = (keepDepth + if (on) 1 else -1).coerceAtLeast(0)
        host?.setKeepPage(keepDepth > 0)
    }

    // Detailed trace of the last run, for the shareable report.
    private val traceLines = java.util.Collections.synchronizedList(mutableListOf<String>())
    private var traceStart = 0L
    private var lastFlow: Flow? = null

    private fun trace(line: String) {
        val t = (System.currentTimeMillis() - traceStart) / 100 / 10.0
        traceLines += "[${t}s] $line"
        if (traceLines.size > 3000) traceLines.removeAt(0)
    }

    private val _status = MutableStateFlow<RunStatus?>(null)
    val status = _status.asStateFlow()

    val isRunning: Boolean get() = job?.isActive == true

    fun attach(h: FlowHost?) {
        host = h
    }

    // Signals from the browser
    fun onPageStarted() { started.incrementAndGet() }
    fun onPageFinished() {
        finished.incrementAndGet()
        if (isRunning) trace("page loaded: ${host?.currentUrl}")
    }
    fun onDownload() {
        downloads.incrementAndGet()
        if (isRunning) {
            trace("DOWNLOAD started")
            _status.update { it?.copy(downloads = it.downloads + 1) }
        }
    }
    /** A tap tried to take the page elsewhere; it was opened in a background page instead. */
    fun onParked(url: String) {
        parkedPages.incrementAndGet()
        if (isRunning) trace("page kept in place; opened in background: $url")
    }

    fun onPopup(url: String?) {
        popups.incrementAndGet()
        if (isRunning) trace("pop-up opened (kept in background): ${url ?: "?"}")
    }
    fun onResult(id: String, ok: Boolean, data: String) {
        results.remove(id)?.complete(ok to data)
    }

    fun dismiss() {
        if (!isRunning) _status.value = null
    }

    fun stop() {
        job?.cancel()
        _status.update { it?.copy(finished = true, step = "Stopped") }
    }

    fun start(flow: Flow) {
        if (isRunning) return
        val rows = flow.input.rows.ifEmpty { listOf(emptyMap()) }
        rules = JSONArray().apply {
            flow.steps.filter { it.type == StepType.ON_POPUP && it.sig != null }.forEach { put(it.sig) }
        }
        _status.value = RunStatus(flow.id, flow.name, 0, rows.size, "Starting…")
        runIds.clear()
        retried.clear()
        traceLines.clear()
        traceStart = System.currentTimeMillis()
        keepDepth = 0
        lastFlow = flow
        trace("run started: ${rows.size} row(s)")
        job = scope.launch {
            // Wait for the browser to be ready.
            val ready = withTimeoutOrNull(10_000) { while (host == null) delay(100); true }
            if (ready == null) {
                log(0, "The browser didn't open", false)
                _status.update { it?.copy(finished = true, step = "Couldn't start") }
                return@launch
            }
            try {
                rows.forEachIndexed { i, row ->
                    _status.update { it?.copy(row = i + 1) }
                    try {
                        executeTop(flow, row, i + 1)
                        _status.update { it?.copy(okRows = it.okRows + 1) }
                        log(i + 1, "Row ${i + 1} done", true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        trace("ROW ${i + 1} FAILED: ${e.message}")
                        _status.update { it?.copy(failedRows = it.failedRows + 1) }
                        log(i + 1, "Row ${i + 1} failed: ${e.message}", false)
                        if (!flow.skipFailedRows) throw StepFailed("Stopped after a failed row")
                    }
                }
                waitUntilIdle("downloads to finish", includeDownloads = true)
                settleFailedDownloads()
                _status.update { it?.copy(finished = true, step = "Finished") }
            } catch (e: CancellationException) {
                _status.update { it?.copy(finished = true, step = "Stopped") }
            } catch (e: Exception) {
                runCatching { settleFailedDownloads() }
                _status.update { it?.copy(finished = true, step = e.message ?: "Stopped") }
            }
        }
    }

    // ---------- Engine ----------

    /**
     * Runs the whole flow for one row. If it has a "repeat the steps above for more links" step,
     * the steps before the loop start run once, the loop body runs for each link ({{item}} / {{link}}),
     * and the steps after it run once.
     */
    private suspend fun executeTop(flow: Flow, row: Map<String, String>, rowNo: Int) {
        val steps = flow.steps
        val r = steps.indexOfFirst { it.type == StepType.REPEAT_LIST }
        if (r < 0) {
            execute(steps, 0, steps.size, row, rowNo)
            return
        }
        val spec = RepeatSpec.decode(steps[r].value)
        val items = spec.items.map { it.trim() }.filter { it.isNotEmpty() }
        val before = steps.subList(0, r)
        val usesPlaceholder = before.any { PLACEHOLDER.containsMatchIn(it.value) }

        /** The Open step at or before [i] (so a repeat starts from a fresh page), else [i]. */
        fun openBefore(i: Int): Int = (i downTo 0).firstOrNull { steps[it].type == StepType.OPEN } ?: i

        suspend fun runLink(n: Int, total: Int, from: Int, rowVars: Map<String, String>, swaps: Map<String, String>) {
            _status.update { it?.copy(step = "Link $n/$total") }
            trace("LINK $n/$total")
            try {
                execute(steps, from, r, rowVars, rowNo, swaps = swaps)
                waitUntilIdle("the site to finish link $n", includeDownloads = false)
                log(rowNo, "Link $n done", true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(rowNo, "Link $n failed: ${e.message}", false)
                if (!flow.skipFailedRows) throw e
            }
        }

        if (usesPlaceholder) {
            // Older style: every link (including the first) comes from the list as {{item}}.
            var from = spec.start.coerceIn(0, r)
            val firstUse = before.indexOfFirst { PLACEHOLDER.containsMatchIn(it.value) }
            if (firstUse in 0 until from) from = openBefore(firstUse)
            execute(steps, 0, from, row, rowNo)
            val list = items.ifEmpty { listOf("") }
            list.forEachIndexed { i, item -> runLink(i + 1, list.size, from, row + mapOf("item" to item, "link" to item), emptyMap()) }
        } else {
            // Link 1 runs exactly as recorded; each listed link then takes its place.
            val linkIdx = before.indexOfFirst { it.type == StepType.TYPE && looksLikeLink(it.value) }
                .takeIf { it >= 0 } ?: before.indexOfFirst { it.type == StepType.TYPE && !it.secret && it.value.isNotBlank() }
            var from = spec.start.coerceIn(0, r)
            if (linkIdx in 0 until from) {
                from = openBefore(linkIdx)
                trace("repeating from step ${from + 1} so each link gets typed in")
            }
            val total = items.size + 1
            runLink(1, total, 0, row, emptyMap())
            val original = steps.getOrNull(linkIdx)?.value
            if (original == null && items.isNotEmpty()) log(rowNo, "No typed link found in the steps — repeating them unchanged", false)
            items.forEachIndexed { i, item ->
                runLink(i + 2, total, from, row + mapOf("item" to item, "link" to item), original?.let { mapOf(it to item) } ?: emptyMap())
            }
        }
        execute(steps, r + 1, steps.size, row, rowNo)
    }

    private suspend fun execute(
        steps: List<FlowStep>,
        from: Int,
        to: Int,
        row: Map<String, String>,
        rowNo: Int,
        loop: LoopCtx? = null,
        /** Recorded value → replacement (e.g. link 1 → link 2) for this pass. */
        swaps: Map<String, String> = emptyMap(),
    ) {
        var pc = from
        var repeatStart = from
        var pagesSeen = 0
        while (pc < to) {
            val step = steps[pc].let { st -> swaps[st.value]?.let { st.copy(value = it) } ?: st }
            setStep("${pc + 1}/${steps.size} · ${step.description}")
            trace("STEP ${pc + 1} ${step.type}: ${step.description}")
            when (step.type) {
                StepType.OPEN -> {
                    val url = fillTemplate(step.value, row).ifBlank { row["url"].orEmpty() }
                    if (url.isBlank()) throw StepFailed("No link to open")
                    load(url)
                    repeatStart = pc + 1
                }

                StepType.CLICK -> {
                    if (step.nth && loop != null) {
                        // "Tap the next one": a new matching button each time round the loop.
                        val first = loop.done.length() == 0
                        if (!tapNext(step, row, loop.done, if (first) 45_000 else 12_000)) {
                            if (first) diagnoseInto(step)
                            throw NoMoreItems()
                        }
                    } else {
                        try {
                            action(step, "click", row)
                        } catch (e: StepFailed) {
                            diagnoseInto(step)
                            throw e
                        }
                    }
                }

                StepType.LOOP_START -> {
                    val end = loopEnd(steps, pc, to)
                    val spec = LoopSpec.decode(step.value)
                    val body = steps.subList(pc + 1, end)
                    val hasNext = body.any { it.type == StepType.CLICK && it.nth }
                    val max = spec.times ?: if (hasNext) 1000 else 1
                    if (spec.times == null && !hasNext) {
                        log(rowNo, "Loop has no “tap the next one” step, so it ran once", false)
                    }
                    val ctx = LoopCtx()
                    val startUrl = host?.currentUrl
                    var rounds = 0
                    while (rounds < max) {
                        if (rounds > 0 && spec.returnToPage && startUrl != null && host?.currentUrl != startUrl) returnTo(startUrl)
                        setStep("Loop round ${rounds + 1}" + (spec.times?.let { " of $it" } ?: ""))
                        try {
                            execute(steps, pc + 1, end, row, rowNo, ctx, swaps)
                        } catch (e: NoMoreItems) {
                            // None ready right now — if the site is still preparing more, wait for the next one.
                            val nextStep = body.firstOrNull { it.type == StepType.CLICK && it.nth }
                            if (spec.times == null && nextStep != null && waitForMoreOrIdle(nextStep, row, ctx.done)) continue
                            break
                        }
                        rounds++
                    }
                    waitUntilIdle("the site", includeDownloads = false)
                    log(rowNo, "Loop ran $rounds time${if (rounds == 1) "" else "s"}", rounds > 0)
                    body.firstOrNull { it.type == StepType.CLICK && it.nth }?.let { diagnoseInto(it) }
                    pc = end
                }

                StepType.CLICK_ALL -> {
                    val sig = step.sig
                    val isBox = sig?.optString("tag") == "input" && sig?.optString("type") in setOf("checkbox", "radio")
                    if (isBox) {
                        // Checkboxes don't leave the page: tick them all in one go.
                        val n = action(step, "clickAll", row)
                        log(rowNo, "Ticked $n × ${step.target}", true)
                    } else {
                        // Buttons/links may open pages or pop-ups: one at a time, back to the list each time.
                        // Each tapped button is remembered by what it is, so none are skipped or repeated.
                        val listUrl = host?.currentUrl
                        val doneKeys = JSONArray()
                        var tapped = 0
                        var first = true
                        keep(true)
                        try {
                            // Tap everything that's ready; while the site is still preparing more,
                            // keep watching and tap each new one as soon as it appears.
                            while (tapped < 1000) {
                                while (tapped < 1000) {
                                    if (listUrl != null && host?.currentUrl != listUrl) returnTo(listUrl)
                                    setStep("Tapping ${tapped + 1} · ${step.target}")
                                    if (!tapNext(step, row, doneKeys, if (first) 45_000 else 6_000)) break
                                    first = false
                                    tapped++
                                }
                                first = false
                                if (listUrl != null && host?.currentUrl != listUrl) returnTo(listUrl)
                                if (!waitForMoreOrIdle(step, row, doneKeys)) break
                            }
                        } finally {
                            keep(false)
                        }
                        if (listUrl != null && host?.currentUrl != listUrl) returnTo(listUrl)
                        diagnoseInto(step)
                        if (tapped == 0 && !step.optional) throw StepFailed("Couldn't find any ${step.target}")
                        log(rowNo, "Tapped $tapped × ${step.target}", tapped > 0)
                    }
                }

                StepType.TYPE -> action(step, "type", row)
                StepType.SELECT -> action(step, "select", row)
                StepType.WAIT_FOR -> action(step, "waitFor", row, wait = 90_000)
                StepType.WAIT -> delay(((step.value.toDoubleOrNull() ?: 3.0) * 1000).toLong())

                StepType.DOWNLOAD_ALL -> {
                    val h = host ?: throw StepFailed("Browser closed")
                    val html = CompletableDeferred<String>()
                    h.pageHtml { html.complete(it) }
                    val n = downloadAll(withTimeoutOrNull(15_000) { html.await() }.orEmpty(), h.currentUrl.orEmpty(), step.value)
                    log(rowNo, "Started $n download${if (n == 1) "" else "s"}", n > 0)
                    if (n == 0 && !step.optional) throw StepFailed("No files on the page")
                }

                StepType.FOR_EACH_LINK -> {
                    val end = loopEnd(steps, pc, to)
                    val links = runCatching { JSONArray(action(step, "links", row)) }.getOrNull()
                    val list = (0 until (links?.length() ?: 0)).map { links!!.getString(it) }
                    log(rowNo, "Found ${list.size} links like ${step.target}", list.isNotEmpty())
                    val listPage = host?.currentUrl
                    list.forEachIndexed { i, link ->
                        setStep("Link ${i + 1}/${list.size}")
                        load(link)
                        try {
                            execute(steps, pc + 1, end, row, rowNo, swaps = swaps)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            log(rowNo, "Link ${i + 1} skipped: ${e.message}", false)
                        }
                    }
                    if (listPage != null && end < to) load(listPage)
                    pc = end // END_LOOP is skipped below
                }

                StepType.REPEAT_NEXT -> {
                    val exists = runCatching { action(step.copy(optional = true), "exists", row) }.getOrDefault("0") == "1"
                    if (exists && pagesSeen < 200) {
                        pagesSeen++
                        action(step, "click", row)
                        log(rowNo, "Next page (${pagesSeen + 1})", true)
                        pc = repeatStart
                        continue
                    }
                }

                StepType.END_LOOP, StepType.LOOP_END, StepType.REPEAT_LIST, StepType.ON_POPUP -> Unit
                StepType.BACK -> {
                    val before = finished.get()
                    host?.goBack()
                    waitFor { finished.get() > before }
                }
            }
            pc++
        }
    }

    /**
     * Taps the next matching button not tapped yet. If the tap only opened a pop-up (no download,
     * same page), taps the same button once more — many download sites need two taps.
     * Returns false when there's none left.
     */
    private suspend fun tapNext(step: FlowStep, row: Map<String, String>, doneKeys: JSONArray, wait: Long): Boolean {
        val d0 = downloads.get()
        val p0 = popups.get()
        val k0 = parkedPages.get()
        val urlBefore = host?.currentUrl
        keep(true)
        val key = try {
            action(step.copy(optional = true), "clickNext", row, wait = wait, done = doneKeys, quiet = true)
        } catch (e: Exception) {
            keep(false)
            throw e
        }
        if (key.isBlank()) {
            keep(false)
            trace("  no more untapped matches (after scrolling / load more)")
            return false
        }
        doneKeys.put(key)
        delay(1_500)
        var dl = downloads.get() - d0
        val pop = popups.get() - p0
        val kept = parkedPages.get() - k0
        val moved = host?.currentUrl != urlBefore
        trace("  tapped [${key.take(120)}] → downloads +$dl, pop-ups +$pop, background pages +$kept, page ${if (moved) "changed to ${host?.currentUrl}" else "same"}")
        // A real pop-up (not the site's own download page opening in the background) and nothing else: tap again.
        if (dl == 0 && pop > 0 && kept == 0 && !moved) {
            trace("  tap only opened a pop-up — tapping the same button again")
            val again = action(step.copy(optional = true), "clickKey", row, wait = 4_000, key = key, quiet = true)
            delay(1_500)
            dl = downloads.get() - d0
            trace("  second tap ${if (again.isEmpty() && downloads.get() == d0) "(button gone or no change)" else "done"} → downloads now +$dl")
        }
        delay(400)
        keep(false)
        return true
    }

    /** Why the site / browser / downloads are still busy (empty = idle). */
    private suspend fun busyReasons(includeDownloads: Boolean): List<String> {
        val reasons = mutableListOf<String>()
        val probe = FlowStep(type = StepType.WAIT_FOR, optional = true)
        val page = runCatching { JSONObject(action(probe, "busy", emptyMap(), wait = 2_000, quiet = true)) }.getOrNull()
        page?.optJSONArray("reasons")?.let { a -> for (i in 0 until a.length()) reasons += a.getString(i) }
        host?.nativeBusy()?.let { reasons += it }
        if (includeDownloads) {
            val n = runCatching { activeDownloads() }.getOrDefault(0)
            if (n > 0) reasons += "$n file${if (n == 1) "" else "s"} still downloading"
        }
        return reasons
    }

    /**
     * Nothing left to tap right now. While the site is still working (converting / queued),
     * keep watching: returns true as soon as a new matching button is ready, false once the site
     * is idle with nothing left (or nothing has changed for 4 minutes).
     */
    private suspend fun waitForMoreOrIdle(step: FlowStep, row: Map<String, String>, doneKeys: JSONArray): Boolean {
        keep(true)
        try {
            var calm = 0
            var lastSig = ""
            var lastChange = System.currentTimeMillis()
            while (true) {
                val more = action(step.copy(optional = true), "hasNext", row, wait = 1_500, done = doneKeys, quiet = true) == "1"
                if (more) {
                    trace("  another one is ready")
                    return true
                }
                val reasons = busyReasons(includeDownloads = false)
                if (reasons.isEmpty()) {
                    if (++calm >= 3) return false
                } else {
                    calm = 0
                }
                val now = System.currentTimeMillis()
                val sig = reasons.joinToString(", ") + "|" + downloads.get()
                if (sig != lastSig) {
                    lastSig = sig
                    lastChange = now
                    if (reasons.isNotEmpty()) trace("waiting for more to be ready: ${reasons.joinToString(", ")} · ${downloads.get()} downloads so far")
                }
                setStep("Waiting for more to be ready" + (if (reasons.isNotEmpty()) ": " + reasons.joinToString(", ") else "…") + " · ${downloads.get()} downloads")
                if (now - lastChange > 4 * 60_000) {
                    log(0, "Stopped waiting — nothing changed for 4 minutes (${reasons.joinToString(", ")})", false)
                    return false
                }
                delay(2_000)
            }
        } finally {
            keep(false)
        }
    }

    /**
     * Gets back to the list page after a tap moved away. Uses Back first, because many sites keep
     * their list only in the open page (reloading it comes back empty); reloads only if that fails.
     */
    private suspend fun returnTo(url: String) {
        val h = host ?: return
        if (h.canGoBack) {
            val before = finished.get()
            trace("going back to the list")
            h.goBack()
            waitFor(15_000) { finished.get() > before || h.currentUrl == url }
            delay(800)
            if (h.currentUrl == url) return
        }
        load(url)
    }

    /**
     * Waits until nothing is left to do: the site's own queue ("1 downloading, 48 queued", spinners),
     * background pages still preparing files, files being saved, and (at the end) the app's downloads.
     * Keeps the page in place meanwhile. Gives up if nothing changes for 4 minutes.
     */
    private suspend fun waitUntilIdle(label: String, includeDownloads: Boolean) {
        if (host == null) return
        keep(true)
        try {
            val startedAt = System.currentTimeMillis()
            var lastChange = startedAt
            var lastSig = ""
            var calm = 0
            var waited = false
            while (true) {
                val reasons = busyReasons(includeDownloads)
                if (reasons.isEmpty()) {
                    if (++calm >= 3) break // quiet for ~6 seconds
                } else {
                    calm = 0
                    waited = true
                }
                val sig = reasons.joinToString(", ") + "|" + downloads.get()
                val now = System.currentTimeMillis()
                if (sig != lastSig) {
                    lastSig = sig
                    lastChange = now
                    if (reasons.isNotEmpty()) trace("waiting for $label: ${reasons.joinToString(", ")} · ${downloads.get()} downloads so far")
                }
                setStep("Waiting for $label" + (if (reasons.isNotEmpty()) ": " + reasons.joinToString(", ") else "…") + " · ${downloads.get()} downloads")
                if (now - lastChange > 4 * 60_000) {
                    log(0, "Stopped waiting — nothing changed for 4 minutes (${reasons.joinToString(", ")})", false)
                    break
                }
                if (now - startedAt > 3 * 60 * 60_000L) break
                delay(2_000)
            }
            if (waited) trace("$label: all done")
        } finally {
            keep(false)
        }
    }

    /** Adds a diagnosis of the open page for [step] to the report (what matched, what didn't and why). */
    private suspend fun diagnoseInto(step: FlowStep) {
        if (step.sig == null) return
        val many = if (step.type == StepType.FOR_EACH_LINK) "links" else "all"
        val data = try {
            action(step.copy(optional = true), "diagnose", emptyMap(), wait = 3_000, many = many, quiet = true)
        } catch (e: Exception) {
            ""
        }
        trace("DIAGNOSIS for “${step.description}”:\n" + prettyDiagnosis(data))
    }

    /** "Share a report about this step": diagnoses it on the open page. */
    suspend fun diagnoseReport(step: FlowStep, openUrl: String?): String {
        if (isRunning) return "A flow is running — wait for it to finish."
        val ready = withTimeoutOrNull(5_000) { while (host == null) delay(100); true }
        if (ready == null) return "The browser isn't open."
        val current = host?.currentUrl
        if ((current == null || current.startsWith("about:")) && openUrl != null) {
            try { load(openUrl) } catch (e: Exception) { return e.message ?: "Couldn't open the page" }
        }
        val many = if (step.type == StepType.FOR_EACH_LINK) "links" else "all"
        val data = try {
            action(step.copy(optional = true), "diagnose", emptyMap(), wait = 3_000, many = many, quiet = true)
        } catch (e: Exception) {
            ""
        }
        return "Step: ${step.type} — ${step.description}\nRecorded element: ${step.sig}\n\n" + prettyDiagnosis(data)
    }

    private fun prettyDiagnosis(data: String): String {
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return "  (couldn't read the page)"
        val sb = StringBuilder()
        sb.append("  page: ${o.optString("url")}  (${o.optString("title").take(60)})\n")
        sb.append("  candidates looked at: ${o.optInt("candidates")}, matched: ${o.optInt("matchCount")}\n")
        sb.append("  iframes: ${o.optJSONArray("iframes")}  shadow roots: ${o.optInt("shadowRoots")}  viewport: ${o.optString("viewport")}\n")
        val m = o.optJSONArray("matches") ?: JSONArray()
        sb.append("  MATCHES (${m.length()}):\n")
        for (i in 0 until m.length()) {
            val e = m.getJSONObject(i)
            sb.append("   ${i + 1}. <${e.optString("tag")}> “${e.optString("text")}” score=${e.optInt("score")} class=\"${e.optString("cls")}\" href=${e.optString("href")}\n")
            sb.append("      key=${e.optString("key")}\n")
            if (i < 3) sb.append("      html=${e.optString("html")}\n")
        }
        val n = o.optJSONArray("nearMisses") ?: JSONArray()
        sb.append("  NOT MATCHED but look related (${n.length()}):\n")
        for (i in 0 until n.length()) {
            val e = n.getJSONObject(i)
            sb.append("   - <${e.optString("tag")}> “${e.optString("text")}” → ${e.optString("reason")}  class=\"${e.optString("cls")}\" href=${e.optString("href")}\n")
            if (i < 8) sb.append("      html=${e.optString("html")}\n")
        }
        return sb.toString()
    }

    /** The report for the last run: flow definition, trace and diagnoses. */
    fun reportBody(): String {
        val f = lastFlow ?: return "No flow has run yet."
        val sb = StringBuilder()
        val st = _status.value
        sb.append("FLOW: ${f.name}\n")
        if (st != null) sb.append("RESULT: ${st.step} · ${st.okRows} rows ok, ${st.failedRows} failed, ${st.downloads} downloads${if (st.failedDownloads > 0) ", ${st.failedDownloads} downloads failed" else ""}\n")
        sb.append("Rows in list: ${f.input.rows.size} (values not included)\n\nSTEPS:\n")
        f.steps.forEachIndexed { i, step ->
            val value = when {
                step.secret -> "«password»"
                step.type == StepType.TYPE && !step.value.contains("{{") -> "«typed text, ${step.value.length} chars»"
                else -> step.value.take(200)
            }
            sb.append("${i + 1}. ${step.type}${if (step.nth) " (next one)" else ""}${if (step.optional) " (optional)" else ""}: ${step.description.take(120)}\n")
            if (step.sig != null) sb.append("   element: ${step.sig}\n")
            if (value.isNotBlank()) sb.append("   value: $value\n")
        }
        sb.append("\nTRACE:\n")
        synchronized(traceLines) { traceLines.forEach { sb.append(it).append('\n') } }
        return sb.toString()
    }

    /** Index of the END_LOOP that closes the loop starting at [start] (or the end of the flow). */
    private fun loopEnd(steps: List<FlowStep>, start: Int, to: Int): Int {
        var depth = 0
        for (i in start + 1 until to) {
            val t = steps[i].type
            if (t in LoopSpec.OPENERS) depth++
            else if (t in LoopSpec.CLOSERS) { if (depth == 0) return i else depth-- }
        }
        return to
    }

    /** Runs one page action and waits for any page load it causes. Returns the action's data. */
    private suspend fun action(
        step: FlowStep,
        op: String,
        row: Map<String, String>,
        wait: Long? = null,
        index: Int = -1,
        many: String? = null,
        done: JSONArray? = null,
        quiet: Boolean = false,
        key: String? = null,
    ): String {
        // If the browser was closed (e.g. Android tidied up the app), give it 2 minutes to come back.
        val h = host ?: run {
            trace("browser not available — waiting for it to come back")
            withTimeoutOrNull(120_000) { while (host == null) delay(500); host }
        } ?: throw StepFailed("Browser closed")
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Pair<Boolean, String>>()
        results[id] = deferred
        val waitMs = wait ?: if (step.optional) 8_000L else 45_000L
        val cmd = JSONObject()
            .put("id", id)
            .put("op", op)
            .put("sig", step.sig ?: JSONObject())
            .put("value", fillTemplate(step.value, row))
            .put("wait", waitMs)
            .put("delay", 350)
            .put("rules", rules)
            .put("index", index)
            .put("many", many ?: "")
            .put("done", done ?: JSONArray())
            .put("key", key ?: "")
        val startedBefore = started.get()
        h.runScript("window.__haloFlow.run($cmd);")
        val t0 = System.currentTimeMillis()
        val result = withTimeoutOrNull(waitMs + if (op == "clickAll") 600_000 else 10_000) { deferred.await() }
        results.remove(id)
        if (op != "diagnose" && op != "exists" && op != "busy") {
            trace("  $op → ${if (result == null) "NO ANSWER (page changed or timed out)" else if (result.first) "ok" else "failed"}" +
                "${result?.second?.takeIf { it.isNotBlank() }?.let { " (${it.take(100)})" } ?: ""} in ${System.currentTimeMillis() - t0}ms")
        }
        if (result == null || !result.first) {
            if (step.optional) {
                if (!quiet) log(0, "Skipped (not on this page): ${step.description}", true)
                return ""
            }
            throw StepFailed("Couldn't ${step.description.replaceFirstChar { it.lowercase() }}")
        }
        if (op == "click" || op == "clickAll" || op == "clickNth" || op == "clickNext" || op == "clickKey" || op == "select") settle(startedBefore)
        return result.second
    }

    /**
     * "Show me what this taps": outlines what the step matches on the page that's open
     * (opening [openUrl] first if nothing is), and describes it.
     */
    suspend fun preview(step: FlowStep, openUrl: String?): String {
        if (isRunning) return "A flow is running"
        val ready = withTimeoutOrNull(5_000) { while (host == null) delay(100); true }
        if (ready == null) return "The browser isn't open"
        val current = host?.currentUrl
        if ((current == null || current.startsWith("about:")) && openUrl != null) {
            try { load(openUrl) } catch (e: Exception) { return e.message ?: "Couldn't open the page" }
        }
        val many = when (step.type) {
            StepType.CLICK_ALL, StepType.REPEAT_NEXT -> "all"
            StepType.FOR_EACH_LINK -> "links"
            else -> null
        }
        val data = try {
            action(step.copy(optional = true), "preview", emptyMap(), wait = 3_000, many = many)
        } catch (e: Exception) {
            return e.message ?: "Couldn't check the page"
        }
        val o = runCatching { JSONObject(data) }.getOrNull() ?: return "Nothing on this page matches"
        val count = o.optInt("count")
        val samples = o.optJSONArray("samples")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            .filter { it.isNotBlank() }.joinToString(", ") { "“${it.take(30)}”" }
        return when {
            count == 0 -> "Nothing on this page matches — open the right page in the browser and try again"
            many == null -> "It taps $samples (outlined in orange)"
            else -> "Matches $count on this page: $samples${if (count > 5) "…" else ""} (numbered in orange)"
        }
    }

    private suspend fun load(url: String) {
        val h = host ?: throw StepFailed("Browser closed")
        val before = finished.get()
        trace("open $url")
        h.loadUrl(url)
        if (!waitFor(60_000) { finished.get() > before }) throw StepFailed("Page didn't load: $url")
        delay(800)
    }

    /** After a tap: if it started loading a new page, wait for that page. */
    private suspend fun settle(startedBefore: Int) {
        delay(1_200)
        if (started.get() > startedBefore) {
            waitFor(60_000) { finished.get() >= started.get() }
            delay(800)
        }
    }

    private suspend fun waitFor(ms: Long = 60_000, check: () -> Boolean): Boolean =
        withTimeoutOrNull(ms) { while (!check()) delay(200); true } ?: false

    private fun setStep(text: String) = _status.update { it?.copy(step = text) }

    private fun log(row: Int, text: String, ok: Boolean) =
        _status.update { s -> s?.copy(log = (s.log + LogLine(row, text, ok)).takeLast(200)) }
}
