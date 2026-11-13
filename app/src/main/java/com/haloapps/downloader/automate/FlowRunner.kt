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
    val log: List<LogLine> = emptyList(),
    val finished: Boolean = false,
)

private class StepFailed(message: String) : Exception(message)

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
) {
    private var host: FlowHost? = null
    private var job: Job? = null
    /** Pop-up rules for the current run, sent with every page action. */
    private var rules = JSONArray()
    private val results = ConcurrentHashMap<String, CompletableDeferred<Pair<Boolean, String>>>()
    private val started = AtomicInteger()
    private val finished = AtomicInteger()

    private val _status = MutableStateFlow<RunStatus?>(null)
    val status = _status.asStateFlow()

    val isRunning: Boolean get() = job?.isActive == true

    fun attach(h: FlowHost?) {
        host = h
    }

    // Signals from the browser
    fun onPageStarted() { started.incrementAndGet() }
    fun onPageFinished() { finished.incrementAndGet() }
    fun onDownload() {
        if (isRunning) _status.update { it?.copy(downloads = it.downloads + 1) }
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
                        _status.update { it?.copy(failedRows = it.failedRows + 1) }
                        log(i + 1, "Row ${i + 1} failed: ${e.message}", false)
                        if (!flow.skipFailedRows) throw StepFailed("Stopped after a failed row")
                    }
                }
                _status.update { it?.copy(finished = true, step = "Finished") }
            } catch (e: CancellationException) {
                _status.update { it?.copy(finished = true, step = "Stopped") }
            } catch (e: Exception) {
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
        val start = spec.start.coerceIn(0, r)
        execute(steps, 0, start, row, rowNo)
        val items = spec.items.ifEmpty { listOf("") }
        items.forEachIndexed { i, item ->
            _status.update { it?.copy(step = "Link ${i + 1}/${items.size}") }
            try {
                execute(steps, start, r, row + mapOf("item" to item, "link" to item), rowNo)
                log(rowNo, "Link ${i + 1} done", true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(rowNo, "Link ${i + 1} failed: ${e.message}", false)
                if (!flow.skipFailedRows) throw e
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
    ) {
        var pc = from
        var repeatStart = from
        var pagesSeen = 0
        while (pc < to) {
            val step = steps[pc]
            setStep("${pc + 1}/${steps.size} · ${step.description}")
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
                        val key = action(step.copy(optional = true), "clickNext", row, wait = if (first) 45_000 else 8_000, done = loop.done, quiet = true)
                        if (key.isBlank()) throw NoMoreItems()
                        loop.done.put(key)
                    } else {
                        action(step, "click", row)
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
                        if (rounds > 0 && spec.returnToPage && startUrl != null && host?.currentUrl != startUrl) load(startUrl)
                        setStep("Loop round ${rounds + 1}" + (spec.times?.let { " of $it" } ?: ""))
                        try {
                            execute(steps, pc + 1, end, row, rowNo, ctx)
                        } catch (e: NoMoreItems) {
                            break
                        }
                        rounds++
                    }
                    log(rowNo, "Loop ran $rounds time${if (rounds == 1) "" else "s"}", rounds > 0)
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
                        while (tapped < 500) {
                            if (listUrl != null && host?.currentUrl != listUrl) load(listUrl)
                            setStep("Tapping ${tapped + 1} · ${step.target}")
                            val key = action(
                                step.copy(optional = true), "clickNext", row,
                                wait = if (tapped == 0) 45_000 else 6_000, done = doneKeys, quiet = true,
                            )
                            if (key.isBlank()) break
                            doneKeys.put(key)
                            tapped++
                            delay(600)
                        }
                        if (listUrl != null && host?.currentUrl != listUrl) load(listUrl)
                        if (tapped == 0 && !step.optional) throw StepFailed("Couldn't find any ${step.target}")
                        log(rowNo, "Tapped $tapped × ${step.target}", true)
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
                            execute(steps, pc + 1, end, row, rowNo)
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
    ): String {
        val h = host ?: throw StepFailed("Browser closed")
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
        val startedBefore = started.get()
        h.runScript("window.__haloFlow.run($cmd);")
        val result = withTimeoutOrNull(waitMs + if (op == "clickAll") 600_000 else 10_000) { deferred.await() }
        results.remove(id)
        if (result == null || !result.first) {
            if (step.optional) {
                if (!quiet) log(0, "Skipped (not on this page): ${step.description}", true)
                return ""
            }
            throw StepFailed("Couldn't ${step.description.replaceFirstChar { it.lowercase() }}")
        }
        if (op == "click" || op == "clickAll" || op == "clickNth" || op == "clickNext" || op == "select") settle(startedBefore)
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
