package com.haloapps.downloader.ui

import android.app.Application
import android.content.Context
import android.webkit.WebSettings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.haloapps.downloader.data.Category
import com.haloapps.downloader.data.DownloadRow
import com.haloapps.downloader.data.Downloader
import com.haloapps.downloader.data.FileTypes
import com.haloapps.downloader.data.HttpStatusException
import com.haloapps.downloader.data.LinkItem
import com.haloapps.downloader.data.PageScanner
import com.haloapps.downloader.data.buildClient
import com.haloapps.downloader.data.extractUrl
import com.haloapps.downloader.data.hostOf
import com.haloapps.downloader.data.browserTarget
import com.haloapps.downloader.data.normalizeUrl
import com.haloapps.downloader.automate.Flow
import com.haloapps.downloader.automate.FlowRunner
import com.haloapps.downloader.automate.FlowStep
import com.haloapps.downloader.automate.FlowStore
import com.haloapps.downloader.automate.StepType
import com.haloapps.downloader.security.AppReport
import com.haloapps.downloader.security.CleanedFile
import com.haloapps.downloader.security.DeviceScanResult
import com.haloapps.downloader.security.DeviceScanner
import com.haloapps.downloader.security.FileThreat
import com.haloapps.downloader.security.Verdict
import com.haloapps.downloader.security.Protection
import com.haloapps.downloader.security.QuarantinedFile
import com.haloapps.downloader.security.ScanReport
import com.haloapps.downloader.security.Fix
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

enum class Tab { FIND, BROWSER, AUTOMATE, DOWNLOADS, PROTECT }

data class UiState(
    val url: String = "",
    val tab: Tab = Tab.FIND,
    val showResults: Boolean = false,
    val browserUrl: String = "",
    /** Bumped every time something asks the browser to load [browserUrl]. */
    val browserNav: Int = 0,
    /** Automate: recording a new flow in the browser, and how many steps so far. */
    val recording: Boolean = false,
    val recordedSteps: Int = 0,
    /** Automate: open this flow in the editor. */
    val openFlowId: String? = null,
    /** Automate: waiting for you to tap a box/button on the page. */
    val pick: PickRequest? = null,
    /** Automate: after picking a box, ask what to type into it. */
    val editStepId: String? = null,
    /** Text to hand to Android's share sheet (reports). */
    val shareText: String? = null,
    val scanning: Boolean = false,
    val progress: String = "",
    val error: String? = null,
    val pageTitle: String = "",
    val pageUrl: String = "",
    val items: List<LinkItem> = emptyList(),
    val selected: Set<String> = emptySet(),
    val filter: Category? = null,
    val query: String = "",
    val followPages: Boolean = false,
    val deepCheck: Boolean = false,
    val autoScan: Boolean = true,
    val autoClean: Boolean = true,
    val virusTotalKey: String = "",
    val recent: List<String> = emptyList(),
    val message: String? = null,
) {
    fun visibleItems(): List<LinkItem> = items.filter { item ->
        (if (filter == null) item.category != Category.PAGE else item.category == filter) &&
            (query.isBlank() || item.fileName.contains(query, true) || item.label.contains(query, true) || item.url.contains(query, true))
    }
}

/** "Tap the box/button you mean" — adds a step to [flowId] at [insertAt]. */
data class PickRequest(val flowId: String, val kind: StepType, val insertAt: Int, val openUrl: String?) {
    val prompt: String
        get() = when (kind) {
            StepType.TYPE -> "Tap the box you want Halo to fill"
            StepType.ON_POPUP -> "Open the pop-up, then tap the button Halo should press"
            else -> "Tap the button or link Halo should tap"
        }
}

data class DeviceUi(
    val result: DeviceScanResult? = null,
    val running: Boolean = false,
    val step: String = "",
    val fraction: Float? = null,
    val hasFileAccess: Boolean = false,
    val autoProtect: Boolean = true,
    val trusted: Set<String> = emptySet(),
    val cleaned: List<CleanedFile> = emptyList(),
    val busyItem: String? = null,
) {
    val appThreats get() = result?.apps.orEmpty().filter { it.verdict != Verdict.CLEAN && it.packageName !in trusted }
    val fileThreats get() = result?.files.orEmpty()
    val threatCount get() = appThreats.size + fileThreats.size
    val settingIssues get() = result?.checks.orEmpty().count { it.ok == false }
}

data class CleanerUi(
    val running: Boolean = false,
    val step: String = "",
    val fraction: Float? = null,
    val groups: List<com.haloapps.downloader.security.JunkGroup>? = null,
    val selected: Set<String> = emptySet(),
    val cleaning: Boolean = false,
    val freedNote: String? = null,
) {
    val selectedSize get() = groups.orEmpty().flatMap { it.files }.filter { it.path in selected }.sumOf { it.size }
}

data class DownloadsUi(
    val rows: List<DownloadRow> = emptyList(),
    val reports: Map<Long, ScanReport> = emptyMap(),
    val scanning: Set<Long> = emptySet(),
    val cleaned: List<CleanedFile> = emptyList(),
    val quarantined: List<QuarantinedFile> = emptyList(),
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)
    val downloader = Downloader(app)
    val protection = Protection(app)
    val autopilot = AutoPilot(app)
    val flowStore = FlowStore(app)
    val flowRunner = FlowRunner(
        viewModelScope,
        downloadAll = { html, url, kinds -> downloadAllOnPage(html, url, kinds) },
        activeDownloads = { withContext(Dispatchers.IO) { downloader.query().count { it.isActive } } },
        downloadRows = { withContext(Dispatchers.IO) { downloader.query() } },
        retryDownload = { row -> withContext(Dispatchers.IO) { downloader.retry(row, userAgent) } },
    )
    private val recorded = mutableListOf<FlowStep>()

    init {
        com.haloapps.downloader.automate.FlowService.runner = flowRunner
    }

    val userAgent: String by lazy {
        runCatching { WebSettings.getDefaultUserAgent(app) }.getOrNull()
            ?: "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36"
    }
    private val scanner by lazy { PageScanner(buildClient(userAgent)) }

    private val _state = MutableStateFlow(
        UiState(
            recent = prefs.getString("recent", "").orEmpty().split('\n').filter { it.isNotBlank() },
            followPages = prefs.getBoolean("follow", false),
            deepCheck = prefs.getBoolean("deep", false),
            autoScan = protection.store.autoScan,
            autoClean = protection.store.autoClean,
            virusTotalKey = protection.store.virusTotalKey,
        )
    )
    val state = _state.asStateFlow()

    private val _downloads = MutableStateFlow(DownloadsUi())
    val downloads = _downloads.asStateFlow()

    private var scanJob: Job? = null

    // ---------- Automate ----------

    fun startRecording(currentUrl: String?) {
        recorded.clear()
        currentUrl?.takeIf { it.startsWith("http") }?.let { recorded += FlowStep(type = StepType.OPEN, value = it) }
        _state.update { it.copy(recording = true, recordedSteps = recorded.size, tab = Tab.BROWSER) }
        toast("Recording — do it once, then tap Done")
    }

    fun recordOpen(url: String) {
        if (!_state.value.recording) return
        recorded += FlowStep(type = StepType.OPEN, value = url)
        _state.update { it.copy(recordedSteps = recorded.size) }
    }

    /** An action the page script saw you do while recording. */
    /** Returns the id of the recorded step, so a picture of the element can be attached. */
    fun recordEvent(json: String): String? {
        if (!_state.value.recording) return null
        val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return null
        val sig = o.optJSONObject("sig") ?: return null
        val last = recorded.lastOrNull()
        if (recorded.isEmpty()) recorded += FlowStep(type = StepType.OPEN, value = o.optString("url"))
        val step = when (o.optString("kind")) {
            "click" -> {
                if (last != null && last.type == StepType.CLICK && last.sig.toString() == sig.toString()) return null
                // Taps inside pop-ups are optional: the pop-up may not show next time.
                FlowStep(type = StepType.CLICK, sig = sig, optional = sig.optBoolean("popup")).also { recorded += it }
            }
            "type" -> {
                val st = FlowStep(type = StepType.TYPE, sig = sig, value = o.optString("value"), secret = o.optBoolean("secret"))
                if (last != null && last.type == StepType.TYPE && last.sig.toString() == sig.toString()) recorded[recorded.lastIndex] = st
                else recorded += st
                st
            }
            "select" -> FlowStep(type = StepType.SELECT, sig = sig, value = o.optString("value")).also { recorded += it }
            else -> return null
        }
        _state.update { it.copy(recordedSteps = recorded.size) }
        return step.id
    }

    fun setRecordedThumb(stepId: String, thumb: String) {
        if (thumb.isBlank()) return
        val i = recorded.indexOfFirst { it.id == stepId }
        if (i >= 0) recorded[i] = recorded[i].copy(thumb = thumb)
    }

    // ---- Picking an element for a new step ----

    /** The first page the flow opens, filled in with the first row / first link. */
    private fun openUrlFor(flow: Flow): String? {
        val firstRow = flow.input.rows.firstOrNull().orEmpty()
        val firstItem = flow.steps.firstOrNull { it.type == StepType.REPEAT_LIST }
            ?.let { com.haloapps.downloader.automate.RepeatSpec.decode(it.value).items.firstOrNull() }.orEmpty()
        return flow.steps.firstOrNull { it.type == StepType.OPEN }?.value
            ?.let { com.haloapps.downloader.automate.fillTemplate(it, firstRow + mapOf("item" to firstItem, "link" to firstItem)) }
            ?.takeIf { it.startsWith("http") }
    }

    fun startPick(flowId: String, kind: StepType, insertAt: Int) {
        val flow = flowStore.get(flowId) ?: return
        _state.update { it.copy(pick = PickRequest(flowId, kind, insertAt, openUrlFor(flow)), tab = Tab.BROWSER, showResults = false) }
    }

    private fun reportHeader(title: String): String {
        val app = getApplication<Application>()
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: "?"
        return "HALO AUTOMATE REPORT — $title\n" +
            "App ${version} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE}\n" +
            "Made ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date())}\n" +
            "(Typed text and passwords are left out; page addresses and button texts are included.)\n\n"
    }

    /** Share the last run's report (send it to whoever is fixing the flow). */
    fun shareRunReport() {
        val text = reportHeader("last run") + flowRunner.reportBody()
        _state.update { it.copy(shareText = text.take(90_000)) }
    }

    /** Diagnose one step on the page that's open and share the result. */
    fun shareStepReport(flowId: String, index: Int) {
        val flow = flowStore.get(flowId) ?: return
        val step = flow.steps.getOrNull(index) ?: return
        _state.update { it.copy(tab = Tab.BROWSER, showResults = false) }
        viewModelScope.launch {
            val body = flowRunner.diagnoseReport(step, openUrlFor(flow))
            _state.update { it.copy(shareText = (reportHeader("step ${index + 1} of “${flow.name}”") + body).take(90_000)) }
        }
    }

    fun consumeShare() = _state.update { it.copy(shareText = null) }

    /** Shows on the open page exactly what a step would tap. */
    fun previewStep(flowId: String, index: Int) {
        val flow = flowStore.get(flowId) ?: return
        val step = flow.steps.getOrNull(index) ?: return
        _state.update { it.copy(tab = Tab.BROWSER, showResults = false) }
        viewModelScope.launch { toast(flowRunner.preview(step, openUrlFor(flow))) }
    }

    fun cancelPick() = _state.update { it.copy(pick = null) }

    fun completePick(json: String, thumb: String) {
        val req = _state.value.pick ?: return
        val o = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return
        val sig = o.optJSONObject("sig") ?: return
        val flow = flowStore.get(req.flowId) ?: return cancelPick()
        val at = req.insertAt.coerceIn(0, flow.steps.size)
        // Picked inside a "Start loop … Repeat loop": tap the next one each time round.
        val inLoop = flow.steps.take(at).count { it.type == StepType.LOOP_START } > flow.steps.take(at).count { it.type == StepType.LOOP_END }
        val step = FlowStep(
            type = req.kind, sig = sig, thumb = thumb,
            optional = req.kind == StepType.CLICK && sig.optBoolean("popup") && !inLoop,
            nth = req.kind == StepType.CLICK && inLoop,
        )
        val steps = flow.steps.toMutableList().also { it.add(at, step) }
        flowStore.save(flow.copy(steps = steps))
        _state.update {
            it.copy(
                pick = null,
                tab = Tab.AUTOMATE,
                openFlowId = req.flowId,
                editStepId = if (req.kind == StepType.TYPE) step.id else null,
            )
        }
    }

    fun consumeEditStep() = _state.update { it.copy(editStepId = null) }

    fun stopRecording() {
        val steps = recorded.toList()
        recorded.clear()
        if (steps.isEmpty()) {
            _state.update { it.copy(recording = false, recordedSteps = 0) }
            toast("Nothing was recorded")
            return
        }
        val site = steps.firstOrNull { it.type == StepType.OPEN }?.value?.let { hostOf(it) }.orEmpty()
        val name = (if (site.isNotBlank()) "$site · " else "") +
            java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date())
        val flow = Flow(name = name, steps = steps)
        flowStore.save(flow)
        _state.update { it.copy(recording = false, recordedSteps = 0, tab = Tab.AUTOMATE, openFlowId = flow.id) }
    }

    fun cancelRecording() {
        recorded.clear()
        _state.update { it.copy(recording = false, recordedSteps = 0) }
    }

    fun consumeOpenFlow() = _state.update { it.copy(openFlowId = null) }

    fun saveFlow(flow: Flow) = flowStore.save(flow)
    fun deleteFlow(id: String) = flowStore.delete(id)

    fun runFlow(id: String) {
        val flow = flowStore.get(id) ?: return
        if (flow.steps.isEmpty()) return toast("This flow has no steps")
        if (flowRunner.isRunning) return toast("Another flow is running")
        _state.update { it.copy(tab = Tab.BROWSER, showResults = false) }
        flowRunner.start(flow)
        // Keeps the run going (and shows progress) while you use other apps.
        com.haloapps.downloader.automate.FlowService.start(getApplication())
    }

    private suspend fun downloadAllOnPage(html: String, url: String, kinds: String): Int = withContext(Dispatchers.Default) {
        val wanted = kinds.split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() && it != "ALL" }.toSet()
        val items = com.haloapps.downloader.data.LinkExtractor.extract(html, url).links.filter { item ->
            item.category != Category.PAGE && item.category != Category.LINK &&
                (wanted.isEmpty() || item.category.name in wanted)
        }
        if (items.isEmpty()) 0 else withContext(Dispatchers.IO) { downloader.enqueue(items, folderFor(url), userAgent) }
    }

    // ---------- Phone protection ----------

    val deviceScanner = DeviceScanner(app)
    private val _device = MutableStateFlow(DeviceUi())
    val device = _device.asStateFlow()
    private var deviceJob: Job? = null

    init {
        viewModelScope.launch { refreshDevice() }
    }

    suspend fun refreshDevice() {
        val snapshot = withContext(Dispatchers.IO) {
            Triple(deviceScanner.refreshInstalled(), deviceScanner.hasFileAccess(), protection.store.cleaned())
        }
        _device.update {
            it.copy(
                result = snapshot.first ?: it.result,
                hasFileAccess = snapshot.second,
                cleaned = snapshot.third,
                autoProtect = deviceScanner.autoProtect,
                trusted = deviceScanner.trusted,
            )
        }
    }

    fun onProtectResume() {
        viewModelScope.launch { refreshDevice() }
    }

    fun startDeviceScan() {
        if (_device.value.running) return
        _device.update { it.copy(running = true, step = "Starting…", fraction = null) }
        deviceJob = viewModelScope.launch {
            try {
                protection.pruneBackups()
                deviceScanner.run { p -> _device.update { it.copy(step = p.step, fraction = p.fraction) } }
                var msg: String? = null
                if (protection.store.autoClean) {
                    _device.update { it.copy(step = "Cleaning harmful content…", fraction = null) }
                    val (ok, _) = deviceScanner.cleanAll(onlyAuto = true)
                    if (ok > 0) msg = "Cleaned $ok file${if (ok == 1) "" else "s"} — originals kept for 30 days"
                }
                refreshDevice()
                val d = _device.value
                toast(msg ?: if (d.threatCount == 0) "Scan complete — no threats found" else "Scan complete — ${d.threatCount} to review")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Scan stopped: ${e.message ?: "error"}")
            } finally {
                _device.update { it.copy(running = false, step = "", fraction = null) }
            }
        }
    }

    fun cancelDeviceScan() {
        deviceJob?.cancel()
        _device.update { it.copy(running = false, step = "", fraction = null) }
    }

    fun setAutoProtect(v: Boolean) {
        deviceScanner.autoProtect = v
        _device.update { it.copy(autoProtect = v) }
    }

    fun setAutoClean(v: Boolean) {
        protection.store.autoClean = v
        _state.update { it.copy(autoClean = v) }
    }

    fun trustApp(pkg: String) {
        deviceScanner.trust(pkg)
        _device.update { it.copy(trusted = deviceScanner.trusted) }
        toast("Marked as trusted")
    }

    fun resetTrusted() {
        deviceScanner.resetTrusted()
        _device.update { it.copy(trusted = emptySet()) }
    }

    fun checkAppWithVirusTotal(report: AppReport) {
        if (protection.store.virusTotalKey.isBlank()) {
            toast("Add a free VirusTotal key under Find → Protection first")
            return
        }
        deviceAction(report.packageName) {
            val updated = deviceScanner.withVirusTotal(report)
            deviceScanner.replaceApp(updated)
            updated.findings.lastOrNull { it.text.startsWith("VirusTotal") }?.text ?: "VirusTotal check done"
        }
    }

    fun cleanFile(t: FileThreat) = deviceAction(t.path) { deviceScanner.cleanFile(t) }
    fun quarantineFile(t: FileThreat) = deviceAction(t.path) { deviceScanner.quarantineFile(t) }
    fun deleteFile(t: FileThreat) = deviceAction(t.path) { deviceScanner.deleteFile(t) }
    fun restoreOriginal(f: CleanedFile) = deviceAction(f.uri) { protection.restoreOriginal(f) }
    fun dismissCleaned(f: CleanedFile) = deviceAction(f.uri) { withContext(Dispatchers.IO) { protection.dismissCleaned(f) }; "Removed from list — the original backup was deleted" }

    /** Bulk action on several threat files at once (from long-press selection). */
    fun bulkFiles(paths: Set<String>, action: String) = deviceAction("bulk") {
        val list = _device.value.fileThreats.filter { it.path in paths }
        var ok = 0
        var skipped = 0
        for (t in list) {
            when (action) {
                "delete" -> deviceScanner.deleteFile(t)
                "quarantine" -> deviceScanner.quarantineFile(t)
                else -> if (t.report.fix == Fix.NONE) { skipped++; continue } else deviceScanner.cleanFile(t)
            }
            if (deviceScanner.load()?.files?.none { it.path == t.path } != false) ok++
        }
        val verb = when (action) { "delete" -> "Deleted"; "quarantine" -> "Quarantined"; else -> "Cleaned" }
        "$verb $ok file${if (ok == 1) "" else "s"}" +
            (if (skipped > 0) " · $skipped can't be cleaned (delete or quarantine them)" else "") +
            (if (ok + skipped < list.size) " · ${list.size - ok - skipped} couldn't be changed" else "")
    }

    // ---------- Cleaner ----------

    private val junk = com.haloapps.downloader.security.JunkCleaner(app)
    private val _cleaner = MutableStateFlow(CleanerUi())
    val cleaner = _cleaner.asStateFlow()
    private var cleanerJob: kotlinx.coroutines.Job? = null

    fun scanJunk() {
        if (_cleaner.value.running) return
        _cleaner.value = CleanerUi(running = true, step = "Starting…")
        cleanerJob = viewModelScope.launch {
            try {
                val groups = junk.scan { step, f -> _cleaner.update { it.copy(step = step, fraction = f) } }
                val pre = groups.filter { it.kind.preselect }.flatMap { g -> g.files.map { it.path } }.toSet()
                _cleaner.update { it.copy(running = false, groups = groups, selected = pre, step = "") }
            } catch (e: CancellationException) {
                _cleaner.update { it.copy(running = false) }
                throw e
            } catch (e: Exception) {
                _cleaner.update { it.copy(running = false, step = e.message ?: "Scan failed") }
            }
        }
    }

    fun cancelJunkScan() {
        cleanerJob?.cancel()
    }

    fun setJunkSelected(paths: Collection<String>, on: Boolean) =
        _cleaner.update { it.copy(selected = if (on) it.selected + paths else it.selected - paths.toSet()) }

    fun cleanJunk() {
        val st = _cleaner.value
        val files = st.groups.orEmpty().flatMap { it.files }.filter { it.path in st.selected }
        if (files.isEmpty() || st.cleaning) return
        _cleaner.update { it.copy(cleaning = true) }
        viewModelScope.launch {
            val (n, bytes) = junk.clean(files)
            val goneSet = files.map { it.path }.filter { !java.io.File(it).exists() }.toSet()
            _cleaner.update { c ->
                c.copy(
                    cleaning = false,
                    groups = c.groups?.mapNotNull { g -> g.copy(files = g.files.filter { it.path !in goneSet }).takeIf { it.files.isNotEmpty() } },
                    selected = c.selected - goneSet,
                    freedNote = "Freed ${com.haloapps.downloader.data.formatBytes(bytes)} · removed $n item${if (n == 1) "" else "s"}",
                )
            }
            // Threats list may have pointed at some of these files.
            if (goneSet.isNotEmpty()) refreshDevice()
        }
    }

    fun cleanAllFiles() = deviceAction("all") {
        val (ok, refused) = deviceScanner.cleanAll(onlyAuto = false)
        when {
            ok == 0 && refused == 0 -> "Nothing here can be cleaned — quarantine or delete instead"
            refused == 0 -> "Cleaned $ok file${if (ok == 1) "" else "s"}"
            else -> "Cleaned $ok. $refused couldn't be cleaned safely and were left unchanged."
        }
    }

    private fun deviceAction(key: String, block: suspend () -> String) {
        if (_device.value.busyItem != null) return
        _device.update { it.copy(busyItem = key) }
        viewModelScope.launch {
            val msg = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "Something went wrong"
            }
            _device.update { it.copy(busyItem = null) }
            refreshDevice()
            refreshDownloads()
            toast(msg)
        }
    }

    // ---------- Input ----------

    fun setUrl(url: String) = _state.update { it.copy(url = url, error = null) }
    fun setTab(tab: Tab) = _state.update { it.copy(tab = tab) }
    fun consumeMessage() = _state.update { it.copy(message = null) }
    fun toast(text: String) = _state.update { it.copy(message = text) }

    fun setFollowPages(v: Boolean) {
        prefs.edit().putBoolean("follow", v).apply()
        _state.update { it.copy(followPages = v) }
    }

    fun setDeepCheck(v: Boolean) {
        prefs.edit().putBoolean("deep", v).apply()
        _state.update { it.copy(deepCheck = v) }
    }

    fun setAutoScan(v: Boolean) {
        protection.store.autoScan = v
        _state.update { it.copy(autoScan = v) }
    }

    fun setVirusTotalKey(v: String) {
        protection.store.virusTotalKey = v
        _state.update { it.copy(virusTotalKey = v.trim()) }
    }

    fun clearRecent() {
        prefs.edit().remove("recent").apply()
        _state.update { it.copy(recent = emptyList()) }
    }

    fun handleShared(text: String?) {
        if (text.isNullOrBlank()) return
        _state.update { it.copy(tab = Tab.FIND, showResults = false, url = extractUrl(text)) }
        scan()
    }

    // ---------- Scanning pages ----------

    fun scan(input: String = _state.value.url) {
        val url = normalizeUrl(input)
        if (url == null) {
            _state.update { it.copy(error = "That doesn't look like a web link.") }
            return
        }
        scanJob?.cancel()
        _state.update { it.copy(url = url, scanning = true, error = null, progress = "Loading page…") }
        scanJob = viewModelScope.launch {
            try {
                val s = _state.value
                val result = scanner.scan(url, s.followPages, s.deepCheck) { p -> _state.update { it.copy(progress = p) } }
                addRecent(url)
                showResults(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = friendly(e)
                _state.update { it.copy(error = msg, message = if (it.showResults) msg else it.message) }
            } finally {
                _state.update { it.copy(scanning = false, progress = "") }
            }
        }
    }

    fun scanHtml(html: String, pageUrl: String, title: String, extra: List<String>, extraPages: List<Pair<String, String>> = emptyList()) {
        scanJob?.cancel()
        _state.update { it.copy(scanning = true, progress = "Reading page…", error = null) }
        scanJob = viewModelScope.launch {
            try {
                val s = _state.value
                val result = scanner.scanHtml(html, pageUrl, title, extra, s.followPages, s.deepCheck, { p ->
                    _state.update { it.copy(progress = p) }
                }, extraPages)
                showResults(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(message = friendly(e)) }
            } finally {
                _state.update { it.copy(scanning = false, progress = "") }
            }
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        _state.update { it.copy(scanning = false, progress = "") }
    }

    private fun showResults(r: PageScanner.Result) {
        _state.update {
            it.copy(
                items = r.items,
                pageTitle = r.title,
                pageUrl = r.pageUrl,
                selected = emptySet(),
                filter = null,
                query = "",
                showResults = true,
            )
        }
    }

    private fun addRecent(url: String) {
        val list = (listOf(url) + _state.value.recent.filter { it != url }).take(10)
        prefs.edit().putString("recent", list.joinToString("\n")).apply()
        _state.update { it.copy(recent = list) }
    }

    private fun friendly(e: Exception): String = when (e) {
        is UnknownHostException -> "Couldn't reach that site. Check the link or your connection."
        is SocketTimeoutException -> "The site took too long to respond."
        is SSLException -> "Secure connection to the site failed."
        is HttpStatusException -> when (e.code) {
            401, 403 -> "The site blocked the request (${e.code}). Try “Open in browser” — it works for sites that need a login."
            404 -> "That page doesn't exist (404)."
            429 -> "The site is rate-limiting requests. Wait a minute and try again."
            else -> "The site returned an error (${e.code})."
        }
        else -> e.message ?: "Something went wrong."
    }

    // ---------- Results ----------

    fun closeResults() = _state.update { it.copy(showResults = false) }
    fun setFilter(c: Category?) = _state.update { it.copy(filter = c) }
    fun setQuery(q: String) = _state.update { it.copy(query = q) }

    fun toggle(url: String) = _state.update {
        it.copy(selected = if (url in it.selected) it.selected - url else it.selected + url)
    }

    fun selectAll(items: List<LinkItem>, select: Boolean) = _state.update { s ->
        val urls = items.map { it.url }.toSet()
        s.copy(selected = if (select) s.selected + urls else s.selected - urls)
    }

    fun downloadSelected() {
        val s = _state.value
        val picked = s.items.filter { it.url in s.selected }
        if (picked.isEmpty()) return
        // "Download links" that still lead to a web page aren't files — open those in the browser instead.
        val pages = picked.filter { it.category == Category.LINK }
        val chosen = picked - pages.toSet()
        viewModelScope.launch {
            val n = if (chosen.isEmpty()) 0 else withContext(Dispatchers.IO) { downloader.enqueue(chosen, folderFor(s.pageUrl), userAgent) }
            val msg = when {
                chosen.isEmpty() && pages.size == 1 -> {
                    openBrowser(pages.first().url)
                    "That link opens a download page — opened it in the browser"
                }
                chosen.isEmpty() -> "These links open download pages, not files. Tap ↗ on one to open it in the browser."
                pages.isNotEmpty() -> "Downloading $n file${if (n == 1) "" else "s"}. ${pages.size} link${if (pages.size == 1) "" else "s"} open a page instead — tap ↗ to open."
                n == chosen.size -> "Downloading $n file${if (n == 1) "" else "s"} — see the Downloads tab"
                else -> "Started $n of ${chosen.size}. Some links couldn't be downloaded."
            }
            _state.update { it.copy(selected = it.selected - picked.map { p -> p.url }.toSet(), message = msg) }
        }
    }

    private fun folderFor(pageUrl: String): String =
        FileTypes.sanitize(hostOf(pageUrl).ifBlank { "Files" })

    // ---------- In-app browser ----------

    fun openBrowser(url: String = _state.value.url) {
        val target = browserTarget(url)
        _state.update {
            it.copy(tab = Tab.BROWSER, browserUrl = target, browserNav = it.browserNav + 1, showResults = false, error = null)
        }
    }

    fun closeBrowser() = _state.update { it.copy(showResults = false) }

    /**
     * Saves a file a web page built in memory (blob:/data: download) to Downloads/Downloader/<site>.
     * It's checked by the antivirus first; dangerous files aren't saved.
     */
    fun saveInPageFile(temp: java.io.File, suggestedName: String, mime: String, pageUrl: String) {
        viewModelScope.launch {
            val msg = withContext(Dispatchers.IO) {
                var name = FileTypes.sanitize(suggestedName.ifBlank { "download" })
                name = FileTypes.sanitize(FileTypes.withExtension(name, mime.ifBlank { null }))
                val report = runCatching {
                    com.haloapps.downloader.security.ThreatScanner(getApplication(), protection.store)
                        .scan(com.haloapps.downloader.security.FileSource(temp, name), useVirusTotal = false)
                }.getOrNull()
                if (report?.verdict == com.haloapps.downloader.security.Verdict.DANGEROUS) {
                    temp.delete()
                    return@withContext "Didn't save $name — ${report.summary}"
                }
                val ok = com.haloapps.downloader.data.saveToDownloads(getApplication(), temp, "Downloader/${folderFor(pageUrl)}", name, mime)
                temp.delete()
                if (ok) "Saved $name" else "Couldn't save $name"
            }
            toast(msg)
        }
    }

    /** A download button the app added to a web page was tapped. */
    fun downloadUrl(url: String, nameHint: String, referer: String) {
        if (!url.startsWith("http")) {
            toast("This item is built inside the page and can't be saved.")
            return
        }
        val item = FileTypes.itemFor(url, "", referer, forceFile = true, hintName = nameHint.ifBlank { null })
            ?.let { if (it.category == Category.PAGE) it.copy(category = Category.OTHER) else it }
            ?: return toast("Couldn't download that.")
        viewModelScope.launch {
            val ids = withContext(Dispatchers.IO) { downloader.enqueueIds(listOf(item), folderFor(referer), userAgent) }
            flowRunner.onQueued(ids)
            if (!flowRunner.isRunning || ids.isEmpty()) toast(if (ids.size == 1) "Downloading ${item.fileName}" else "Couldn't start that download.")
        }
    }

    /** A download link tapped inside the in-app browser. */
    fun downloadFromBrowser(url: String, ua: String?, disposition: String?, mime: String?, length: Long, referer: String) {
        if (!url.startsWith("http")) {
            toast("This download is generated inside the page and can't be saved. Try “Find files” instead.")
            return
        }
        val base = FileTypes.itemFor(url, "", referer, forceFile = true) ?: run {
            toast("Couldn't download that link.")
            return
        }
        var item = FileTypes.refine(base, mime, disposition, length)
        if (item.category == Category.PAGE) item = item.copy(category = Category.OTHER)
        viewModelScope.launch {
            val ids = withContext(Dispatchers.IO) { downloader.enqueueIds(listOf(item), folderFor(referer), ua ?: userAgent) }
            flowRunner.onQueued(ids)
            if (!flowRunner.isRunning || ids.isEmpty()) toast(if (ids.size == 1) "Downloading ${item.fileName}" else "Couldn't start that download.")
        }
    }

    // ---------- Downloads + protection ----------

    fun refreshDownloads() {
        viewModelScope.launch {
            val ui = withContext(Dispatchers.IO) {
                val rows = downloader.query()
                val store = protection.store
                DownloadsUi(
                    rows = rows,
                    reports = rows.mapNotNull { r -> store.report(r.id)?.let { r.id to it } }.toMap(),
                    scanning = rows.filter { store.isScanning(it.id) }.map { it.id }.toSet(),
                    cleaned = store.cleaned(),
                    quarantined = store.quarantined(),
                )
            }
            _downloads.value = ui
        }
    }

    /** Tries every failed download again. */
    fun retryFailedDownloads() {
        viewModelScope.launch {
            val n = withContext(Dispatchers.IO) {
                downloader.query().filter { it.isFailed }.count { downloader.retry(it, userAgent) != null }
            }
            toast(if (n == 0) "Nothing to retry" else "Trying $n download${if (n == 1) "" else "s"} again")
            refreshDownloads()
        }
    }

    fun scanNow(id: Long) {
        protection.requestScan(id)
        refreshDownloads()
    }

    fun cleanDownload(id: Long) = runAction { protection.clean(id) }
    fun quarantineDownload(id: Long) = runAction { protection.quarantine(id) }
    fun deleteDownload(id: Long) = runAction { protection.deleteDownload(id); "Deleted" }
    fun forgetDownload(id: Long) = runAction { withContext(Dispatchers.IO) { downloader.forget(id); protection.store.forget(id) }; null }
    fun clearFinished() = runAction { withContext(Dispatchers.IO) { downloader.clearFinished(downloader.query()) }; null }
    fun restoreQuarantined(f: QuarantinedFile) = runAction { protection.restore(f) }
    fun deleteQuarantined(f: QuarantinedFile) = runAction { withContext(Dispatchers.IO) { protection.deleteQuarantined(f) }; "Deleted permanently" }
    fun restoreCleanedDownload(f: CleanedFile) = runAction { protection.restoreOriginal(f) }
    fun deleteCleaned(f: CleanedFile) = runAction { withContext(Dispatchers.IO) { protection.deleteCleaned(f) }; "Deleted" }

    private fun runAction(block: suspend () -> String?) {
        viewModelScope.launch {
            val msg = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.message ?: "Something went wrong"
            }
            if (msg != null) toast(msg)
            refreshDownloads()
        }
    }
}
