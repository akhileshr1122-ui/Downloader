package com.haloapps.downloader.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.haloapps.downloader.data.Category
import com.haloapps.downloader.data.FileTypes
import com.haloapps.downloader.data.browserTarget
import com.haloapps.downloader.data.hostOf
import com.haloapps.downloader.automate.FlowHost
import kotlinx.coroutines.launch
import org.json.JSONTokener
import java.util.Collections
import java.util.UUID

internal data class PendingDownload(val url: String, val ua: String?, val disposition: String?, val mime: String?, val length: Long, val referer: String)
private data class LongPress(val url: String, val isImage: Boolean)

/**
 * Halo's browser. Adds download buttons to pages, and keeps you on one page:
 * pop-ups, new tabs, pop-unders, "click anywhere" ad redirects and app-launch links are blocked.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility", "JavascriptInterface")
@Composable
fun BrowserScreen(state: UiState, vm: MainViewModel, active: Boolean) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    val captured = remember { Collections.synchronizedSet(LinkedHashSet<String>()) }
    var capturedCount by remember { mutableIntStateOf(0) }
    var pageFound by remember { mutableIntStateOf(0) }
    var blocked by remember { mutableIntStateOf(0) }
    var address by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(false) }
    var loading by remember { mutableFloatStateOf(1f) }
    var canBack by remember { mutableStateOf(false) }
    var canForward by remember { mutableStateOf(false) }
    var onStartPage by remember { mutableStateOf(true) }
    var secure by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PendingDownload?>(null) }
    var longPress by remember { mutableStateOf<LongPress?>(null) }
    var streamSheet by remember { mutableStateOf(false) }
    var fullscreenView by remember { mutableStateOf<View?>(null) }
    var fullscreenCallback by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
    var fileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }

    // Sites the user chose to allow redirects to, this session.
    val allowedSites = remember { mutableSetOf<String>() }
    // Sites allowed to start downloads on their own (e.g. a site that builds each song in the page).
    val allowedDownloadSites = remember { mutableSetOf<String>() }
    // Files a page builds in memory (blob:/data:), arriving from the page in pieces.
    val blobs = remember { java.util.concurrent.ConcurrentHashMap<String, Pair<java.io.File, java.io.OutputStream>>() }
    // Last time the user touched the page — downloads and new pages need a real tap.
    val lastTouch = remember { longArrayOf(0L) }
    val lastLinkTap = remember { longArrayOf(0L) }
    // Last time you tapped something that looks like a download button (reported by the page script).
    val lastDownloadTap = remember { java.util.concurrent.atomic.AtomicLong(0L) }
    // A pop-up you triggered, kept open out of sight so the site's "open this first" check passes.
    var bgView by remember { mutableStateOf<WebView?>(null) }
    // Pages a tap tried to send us to while Halo works through a list: loaded out of sight so the
    // list page keeps its state (several at once — each finishes its own download).
    val parked = remember { androidx.compose.runtime.mutableStateListOf<WebView>() }
    val keepPage = remember { booleanArrayOf(false) }
    // When each background page was opened, and which have started their download.
    val parkedSince = remember { java.util.concurrent.ConcurrentHashMap<WebView, Long>() }
    var bgUrl by remember { mutableStateOf<String?>(null) }
    fun recentTouch(ms: Long) = SystemClock.uptimeMillis() - lastTouch[0] < ms

    val token = remember { UUID.randomUUID().toString() }
    val bridgeName = remember { "halo_" + UUID.randomUUID().toString().replace("-", "").take(10) }
    val pilot = vm.autopilot
    val runner = vm.flowRunner
    val autoRun by pilot.run.collectAsStateWithLifecycle()
    val flowStatus by runner.status.collectAsStateWithLifecycle()
    /** Halo itself is driving the page (learned routine or a flow) — allow its pop-ups and downloads. */
    fun automating() = pilot.isRunning || runner.isRunning
    val flowScript = remember {
        context.assets.open("flow.js").bufferedReader().use { it.readText() }
            .replace("__BRIDGE__", bridgeName).replace("__TOKEN__", token)
    }
    val hooks = remember { BrowserHooks() }
    val autoScript = remember {
        context.assets.open("autopilot.js").bufferedReader().use { it.readText() }
            .replace("__BRIDGE__", bridgeName).replace("__TOKEN__", token)
    }
    val script = remember {
        context.assets.open("download_buttons.js").bufferedReader().use { it.readText() }
            .replace("__BRIDGE__", bridgeName).replace("__TOKEN__", token)
    }

    // Filled in below, after the main WebView exists.
    val closeBackgroundRef = remember { arrayOfNulls<() -> Unit>(1) }
    val openBackgroundRef = remember { arrayOfNulls<(Message, Boolean) -> Unit>(1) }

    val fileChooser = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        fileCallback?.onReceiveValue(uris.toTypedArray())
        fileCallback = null
    }

    fun showBlocked(message: String, goUrl: String? = null) {
        blocked++
        scope.launch {
            val r = snackbar.showSnackbar(message, actionLabel = if (goUrl != null) "Go anyway" else null, duration = SnackbarDuration.Short)
            if (r == SnackbarResult.ActionPerformed && goUrl != null) {
                allowedSites += BrowserGuard.site(Uri.parse(goUrl).host)
                vm.openBrowser(goUrl)
            }
        }
    }

    val webView = remember {
        HaloWebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.mediaPlaybackRequiresUserGesture = true
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(true) // so we can intercept and block new windows
            settings.setGeolocationEnabled(false)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            addJavascriptInterface(object {
                @JavascriptInterface
                fun download(t: String, url: String, name: String) {
                    if (t != token) return
                    post {
                        if (!recentTouch(2500) && !automating()) return@post // only real taps (or Halo's auto-run)
                        vm.downloadUrl(url, name, this@apply.url ?: url)
                        hooks.afterDownload()
                    }
                }

                @JavascriptInterface
                fun tap(t: String, looksLikeDownload: Boolean) {
                    if (t == token && looksLikeDownload) lastDownloadTap.set(SystemClock.uptimeMillis())
                }

                @JavascriptInterface
                fun found(t: String, n: Int) {
                    if (t == token) post { pageFound = n }
                }

                @JavascriptInterface
                fun stream(t: String) {
                    if (t == token) post { if (recentTouch(2500) || automating()) streamSheet = true }
                }

                @JavascriptInterface
                fun blobChunk(t: String, id: String, base64: String) {
                    if (t != token) return
                    val out = blobs[id]?.second ?: return
                    runCatching { out.write(android.util.Base64.decode(base64, android.util.Base64.DEFAULT)) }
                }

                @JavascriptInterface
                fun blobDone(t: String, id: String, name: String, mime: String) {
                    if (t != token) return
                    val (file, out) = blobs.remove(id) ?: return
                    runCatching { out.close() }
                    post {
                        vm.saveInPageFile(file, name, mime, this@apply.url ?: "")
                        hooks.afterDownload()
                    }
                }

                @JavascriptInterface
                fun blobFailed(t: String, id: String, why: String) {
                    if (t != token) return
                    blobs.remove(id)?.let { (file, out) -> runCatching { out.close() }; file.delete() }
                    post { vm.toast("Couldn't save that file ($why)") }
                }

                @JavascriptInterface
                fun flowResult(t: String, id: String, ok: Boolean, data: String) {
                    if (t == token) runner.onResult(id, ok, data)
                }

                @JavascriptInterface
                fun flowRecord(t: String, json: String) {
                    if (t != token) return
                    post {
                        val id = vm.recordEvent(json) ?: return@post
                        hooks.thumb(json) { vm.setRecordedThumb(id, it) }
                    }
                }

                @JavascriptInterface
                fun flowPicked(t: String, json: String) {
                    if (t != token) return
                    post { hooks.thumb(json) { thumb -> vm.completePick(json, thumb) } }
                }

                @JavascriptInterface
                fun record(t: String, json: String) {
                    if (t == token) post { pilot.onTap(json) }
                }

                @JavascriptInterface
                fun autoDone(t: String, index: Int) {
                    if (t == token) post { hooks.autoDone(index) }
                }

                @JavascriptInterface
                fun autoMissing(t: String, index: Int) {
                    if (t == token) post { hooks.autoMissing(index) }
                }
            }, bridgeName)

            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_UP) {
                    lastTouch[0] = SystemClock.uptimeMillis()
                    val type = hitTestResult.type
                    if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE) {
                        lastLinkTap[0] = lastTouch[0]
                    }
                }
                false
            }

            setOnLongClickListener {
                val h = hitTestResult
                val extra = h.extra
                when {
                    extra.isNullOrBlank() || !extra.startsWith("http") -> false
                    h.type == WebView.HitTestResult.IMAGE_TYPE || h.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                        longPress = LongPress(extra, true); true
                    }
                    h.type == WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                        longPress = LongPress(extra, false); true
                    }
                    else -> false
                }
            }

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    if (BrowserGuard.isBlocked(request.url)) return BrowserGuard.blockedResponse()
                    // Remember media the page loads by itself (e.g. videos started by JavaScript).
                    val u = request.url.toString()
                    if (u.startsWith("http")) {
                        val item = FileTypes.itemFor(u, "", "")
                        if (item != null && item.category in setOf(Category.VIDEO, Category.AUDIO, Category.DOCUMENT, Category.ARCHIVE, Category.APP) &&
                            FileTypes.extOf(item.fileName) !in setOf("ts", "m4s")
                        ) {
                            if (captured.add(item.url)) view.post { capturedCount = captured.size }
                        }
                    }
                    return null
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val target = request.url.toString()
                    val scheme = request.url.scheme?.lowercase()
                    if (scheme != "http" && scheme != "https") {
                        if (request.isForMainFrame) showBlocked("Blocked the page from opening another app")
                        return true
                    }
                    if (!request.isForMainFrame) return false
                    // A direct file link (not an image to look at): download it without opening it first,
                    // so one-time links aren't used up before the real download starts.
                    if (automating() || keepPage[0]) directFile(target)?.let { item ->
                        vm.downloadUrl(target, item.fileName, view.url ?: target)
                        hooks.afterDownload()
                        return true
                    }
                    if (request.isRedirect) return false
                    if (keepPage[0] && view.url != null && !BrowserGuard.sameSite(view.url, target)) {
                        hooks.park(target)
                        return true
                    }
                    if (BrowserGuard.isBlocked(request.url)) {
                        showBlocked("Blocked an ad redirect")
                        return true
                    }
                    val current = view.url
                    val crossSite = current != null && !current.startsWith("about:") && !BrowserGuard.sameSite(current, target)
                    val tappedLink = SystemClock.uptimeMillis() - lastLinkTap[0] < 1500
                    val tappedDownload = SystemClock.uptimeMillis() - lastDownloadTap.get() < 2000
                    val allowed = BrowserGuard.site(request.url.host) in allowedSites
                    if (crossSite && !tappedLink && !tappedDownload && !allowed && !automating()) {
                        showBlocked("Blocked a redirect to ${hostOf(target)}", target)
                        return true
                    }
                    return false
                }

                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    runner.onPageStarted()
                    if (url.startsWith("about:")) return
                    onStartPage = false
                    address = url
                    secure = url.startsWith("https")
                    captured.clear()
                    capturedCount = 0
                    pageFound = 0
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (!url.startsWith("about:")) {
                        view.evaluateJavascript(script, null)
                        view.evaluateJavascript(
                            "$flowScript;window.__haloRecOn=${hooks.recording()};window.__haloPick=${hooks.pickKind()?.let { "'$it'" } ?: "null"};",
                            null,
                        )
                        hooks.pageFinished(url)
                    }
                    runner.onPageFinished()
                    canBack = view.canGoBack()
                    canForward = view.canGoForward()
                }

                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                    if (!url.startsWith("about:")) {
                        address = url
                        view.evaluateJavascript(script, null)
                    }
                    canBack = view.canGoBack()
                    canForward = view.canGoForward()
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    loading = newProgress / 100f
                }

                // Pop-ups / new tabs. Ones you didn't tap for are blocked. Ones you did tap for open in a
                // hidden background page: the site sees its pop-up opened (many download sites only show
                // their links after that), but no ad page jumps in front of you.
                override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                    val now = SystemClock.uptimeMillis()
                    if ((!isUserGesture || now - lastTouch[0] > 2000) && !automating()) {
                        showBlocked("Blocked a pop-up")
                        return false
                    }
                    val anchorTap = now - lastLinkTap[0] < 1500
                    openBackgroundRef[0]?.invoke(resultMsg, anchorTap)
                    return true
                }

                override fun onPermissionRequest(request: PermissionRequest) = request.deny()

                override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                    callback.invoke(origin, false, false)
                }

                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    // Halo's own taps must never throw a video into full screen.
                    if (automating()) {
                        callback.onCustomViewHidden()
                        return
                    }
                    fullscreenView = view
                    fullscreenCallback = callback
                }

                override fun onHideCustomView() {
                    fullscreenView = null
                    fullscreenCallback = null
                }

                override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                    fileCallback?.onReceiveValue(emptyArray())
                    fileCallback = callback
                    val type = params.acceptTypes?.firstOrNull { it.isNotBlank() } ?: "*/*"
                    runCatching { fileChooser.launch(type) }.onFailure {
                        callback.onReceiveValue(emptyArray())
                        fileCallback = null
                    }
                    return true
                }
            }

            setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
                val referer = this.url ?: url
                val p = PendingDownload(url, userAgent, contentDisposition, mimetype, contentLength, referer)
                if (recentTouch(5000) || automating() || BrowserGuard.site(Uri.parse(referer).host) in allowedDownloadSites) {
                    hooks.beginDownload(p)
                } else {
                    // A download the page started on its own — ask first.
                    pending = p
                }
            }
        }
    }

    fun closeBackground() {
        bgView?.let { runCatching { it.stopLoading(); it.destroy() } }
        bgView = null
        bgUrl = null
    }

    fun showBackground() {
        val u = bgUrl ?: return
        closeBackground()
        webView.loadUrl(u)
    }

    fun openBackground(resultMsg: Message, anchorTap: Boolean) {
        closeBackground()
        var firstUrl: String? = null
        var downloaded = false
        var announced = false
        val bg = HaloWebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = true
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                    if (BrowserGuard.isBlocked(request.url)) BrowserGuard.blockedResponse() else null

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val scheme = request.url.scheme?.lowercase()
                    if (scheme != "http" && scheme != "https") return true
                    val u = request.url.toString()
                    if (request.isForMainFrame && !downloaded) directFile(u)?.let { item ->
                        downloaded = true
                        if (firstUrl == null) firstUrl = u
                        vm.downloadUrl(u, item.fileName, webView.url ?: u)
                        hooks.afterDownload()
                        view.post { closeBackground() }
                        return true
                    }
                    return false
                }

                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    if (url.startsWith("about:") || downloaded) return
                    val uri = Uri.parse(url)
                    if (firstUrl == null) {
                        firstUrl = url
                        // A normal "open in new tab" link on the same site: just open it here.
                        if (anchorTap && BrowserGuard.sameSite(webView.url, url) && !BrowserGuard.isBlocked(uri)) {
                            view.post { closeBackground(); webView.loadUrl(url) }
                            return
                        }
                        // The pop-up is the file itself.
                        val item = FileTypes.itemFor(url, "", "")
                        if (item != null && item.category != Category.PAGE && item.category != Category.LINK) {
                            downloaded = true
                            vm.downloadUrl(url, "", webView.url ?: url)
                            hooks.afterDownload()
                            view.post { closeBackground() }
                            return
                        }
                    }
                    if (firstUrl == url) runner.onPopup(url)
                    bgUrl = if (BrowserGuard.isBlocked(uri)) null else url
                    if (BrowserGuard.isBlocked(uri) && !announced) {
                        announced = true
                        showBlocked("Kept an ad pop-up hidden")
                    }
                }

                override fun onPageFinished(view: WebView, url: String) {
                    if (downloaded || announced || bgUrl == null) return
                    announced = true
                    scope.launch {
                        val r = snackbar.showSnackbar(
                            "Pop-up opened in the background: ${hostOf(url)}",
                            actionLabel = "Show",
                            duration = SnackbarDuration.Long,
                        )
                        if (r == SnackbarResult.ActionPerformed) showBackground()
                    }
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message) = false
            }
            setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
                // Started from a pop-up you tapped for, so it's yours.
                downloaded = true
                vm.downloadFromBrowser(url, userAgent, contentDisposition, mimetype, contentLength, webView.url ?: url)
                hooks.afterDownload()
            }
        }
        bgView = bg
        (resultMsg.obj as WebView.WebViewTransport).webView = bg
        resultMsg.sendToTarget()
        // Don't keep hidden pages forever.
        webView.postDelayed({ if (bgView === bg) closeBackground() }, 5 * 60_000L)
    }

    // ---------- Auto-download (learned routines) ----------

    fun injectStep() {
        val step = pilot.currentStep() ?: return
        val json = org.json.JSONObject()
            .put("sig", step.sig)
            .put("action", step.action)
            .put("index", pilot.currentIndex())
            .put("wait", if (step.downloadish || step.action != "click") 60_000 else 6_000)
        webView.evaluateJavascript("$autoScript;window.__haloRun($json);", null)
    }

    fun stopAuto() {
        pilot.stop()
        webView.evaluateJavascript("if(window.__haloRunTimer)clearInterval(window.__haloRunTimer);", null)
    }

    fun autoStopped(message: String) {
        stopAuto()
        scope.launch { snackbar.showSnackbar(message, duration = SnackbarDuration.Long) }
    }

    hooks.pageFinished = pf@{ url ->
        if (runner.isRunning || vm.state.value.recording) return@pf
        if (pilot.isRunning) {
            injectStep()
        } else {
            pilot.recipeFor(url)?.let { r ->
                pilot.start(r, url)
                injectStep()
            }
        }
    }
    hooks.autoDone = done@{ index ->
        if (!pilot.isRunning || index != pilot.currentIndex()) return@done
        val next = pilot.advance()
        if (next == null) {
            // Everything tapped; give the site a moment to start the download.
            webView.postDelayed({
                if (pilot.isRunning && pilot.currentStep() == null) autoStopped("Halo tapped through, but no download started — do it yourself once and it'll learn the new way.")
            }, 25_000)
        } else {
            webView.postDelayed({ if (pilot.isRunning) injectStep() }, 1_000)
        }
    }
    hooks.autoMissing = missing@{ index ->
        if (!pilot.isRunning || index != pilot.currentIndex()) return@missing
        val step = pilot.currentStep() ?: return@missing
        if (!step.downloadish && step.action == "click") {
            hooks.autoDone(index) // optional tap (cookie banner etc.) — skip it
        } else {
            autoStopped("Couldn't find “${step.label}” on this page — do it yourself once and Halo will learn the new way.")
        }
    }
    hooks.recording = { vm.state.value.recording }
    hooks.park = park@{ url ->
        if (BrowserGuard.isBlocked(Uri.parse(url))) {
            runner.onPopup(url)
            return@park
        }
        // A direct file link (e.g. ".../tunnel?filename=song.mp3"): hand it straight to the downloader.
        // Opening it in a page first uses up one-time links, and the real download then fails (410).
        directFile(url)?.let { item ->
            runner.onParked(url)
            vm.downloadUrl(url, item.fileName, webView.url ?: url)
            hooks.afterDownload()
            return@park
        }
        parkedSince.keys.filter { it !in parked }.forEach { parkedSince.remove(it) }
        val v = HaloWebView(context)
        v.settings.javaScriptEnabled = true
        v.settings.domStorageEnabled = true
        v.settings.mediaPlaybackRequiresUserGesture = true
        v.settings.javaScriptCanOpenWindowsAutomatically = false
        CookieManager.getInstance().setAcceptThirdPartyCookies(v, true)
        v.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (BrowserGuard.isBlocked(request.url)) BrowserGuard.blockedResponse() else null

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val sch = request.url.scheme?.lowercase()
                return sch != "http" && sch != "https"
            }
        }
        v.setDownloadListener { dUrl, ua, cd, mime, len ->
            parkedSince.remove(v)
            if (dUrl.startsWith("http")) {
                vm.downloadFromBrowser(dUrl, ua, cd, mime, len, url)
                hooks.afterDownload()
            }
            // Done with this page soon after its download starts.
            v.postDelayed({ if (parked.remove(v)) runCatching { v.destroy() } }, 5_000)
        }
        v.loadUrl(url)
        parked += v
        while (parked.size > 6) parked.removeAt(0).let { old -> runCatching { old.destroy() } }
        v.postDelayed({ if (parked.remove(v)) runCatching { v.destroy() } }, 3 * 60_000L)
        parkedSince[v] = SystemClock.uptimeMillis()
        runner.onParked(url)
    }
    hooks.beginDownload = { p ->
        if (p.url.startsWith("blob:") || p.url.startsWith("data:")) {
            // The page built this file itself: read it out of the page in pieces and save it.
            val id = UUID.randomUUID().toString().take(12)
            val name = FileTypes.fileNameFromDisposition(p.disposition)
                ?: android.webkit.URLUtil.guessFileName(p.url, p.disposition, p.mime).takeIf { !it.startsWith("downloadfile") }
                ?: ""
            val file = java.io.File(context.cacheDir, "inpage-$id").apply { parentFile?.mkdirs() }
            blobs[id] = file to file.outputStream().buffered()
            val js = "(function(u,id,name){var B=window.$bridgeName,T='$token';" +
                "var x=new XMLHttpRequest();x.open('GET',u,true);x.responseType='blob';" +
                "x.onload=function(){var b=x.response,CH=393216,off=0;" +
                "function next(){if(off>=b.size){B.blobDone(T,id,name,b.type||'');return;}" +
                "var r=new FileReader();r.onload=function(){var s=r.result;B.blobChunk(T,id,s.substring(s.indexOf(',')+1));off+=CH;next();};" +
                "r.onerror=function(){B.blobFailed(T,id,'read failed');};r.readAsDataURL(b.slice(off,off+CH));}next();};" +
                "x.onerror=function(){B.blobFailed(T,id,'the page no longer has it');};x.send();})(" +
                "${org.json.JSONObject.quote(p.url)},'$id',${org.json.JSONObject.quote(name)});"
            webView.evaluateJavascript(js, null)
        } else {
            vm.downloadFromBrowser(p.url, p.ua, p.disposition, p.mime, p.length, p.referer)
            hooks.afterDownload()
        }
    }
    hooks.pickKind = { vm.state.value.pick?.kind?.name }
    hooks.thumb = { json, done -> captureThumb(context, webView, json, done) }
    hooks.afterDownload = {
        runner.onDownload()
        val wasRunning = pilot.isRunning
        val learned = pilot.onDownload()
        if (wasRunning) {
            scope.launch { snackbar.showSnackbar("Done — Halo downloaded it for you") }
        } else if (learned != null) {
            scope.launch {
                val r = snackbar.showSnackbar(
                    "Learned how you download on ${learned.site} (${learned.steps.size} step${if (learned.steps.size == 1) "" else "s"})",
                    actionLabel = "Auto next time",
                    duration = SnackbarDuration.Long,
                )
                if (r == SnackbarResult.ActionPerformed) pilot.setEnabled(learned.id, true)
            }
        }
    }

    // Let Halo's own clicks open pop-ups while it's working, and stop if it gets stuck.
    LaunchedEffect(autoRun != null) {
        webView.settings.javaScriptCanOpenWindowsAutomatically = autoRun != null
        while (autoRun != null) {
            kotlinx.coroutines.delay(5_000)
            if (pilot.isRunning && pilot.stalledFor() > 120_000) autoStopped("Auto-download stopped — the page didn't respond.")
        }
    }

    closeBackgroundRef[0] = ::closeBackground
    openBackgroundRef[0] = ::openBackground

    DisposableEffect(Unit) {
        onDispose {
            parked.forEach { runCatching { it.destroy() } }
            parked.clear()
            closeBackground()
            webView.stopLoading()
            webView.destroy()
        }
    }

    // Load whatever the rest of the app asks for (Open in browser, shared links, typed address).
    LaunchedEffect(state.browserNav) {
        if (state.browserUrl.isNotBlank()) {
            onStartPage = false
            address = state.browserUrl
            webView.loadUrl(state.browserUrl)
        }
    }

    val flowActive = flowStatus?.finished == false
    LaunchedEffect(active, flowActive) {
        // While a flow runs, the page keeps working even when you switch to another app.
        HaloWebView.setKeepAlive(flowActive)
        if (active || flowActive) webView.onResume() else webView.onPause()
        webView.keepScreenOn = flowActive
    }

    // Let flows drive this browser.
    DisposableEffect(Unit) {
        runner.attach(object : FlowHost {
            override val currentUrl: String? get() = webView.url
            override fun loadUrl(url: String) {
                onStartPage = false
                address = url
                webView.loadUrl(url)
            }
            override fun goBack() { if (webView.canGoBack()) webView.goBack() }
            override val canGoBack: Boolean get() = webView.canGoBack()
            override fun setKeepPage(on: Boolean) { keepPage[0] = on }
            override fun nativeBusy(): String? {
                val now = SystemClock.uptimeMillis()
                // Background pages opened in the last 90 s that haven't started their download yet.
                val preparing = parkedSince.entries.count { (v, t) -> v in parked && now - t < 90_000 }
                val saving = blobs.size
                return listOfNotNull(
                    preparing.takeIf { it > 0 }?.let { "$it page${if (it == 1) "" else "s"} preparing a download" },
                    saving.takeIf { it > 0 }?.let { "$it file${if (it == 1) "" else "s"} being saved" },
                ).joinToString(", ").ifBlank { null }
            }
            override fun runScript(js: String) = webView.evaluateJavascript("$flowScript;$js", null)
            override fun pageHtml(callback: (String) -> Unit) {
                webView.evaluateJavascript("(function(){return document.documentElement.outerHTML;})()") { r ->
                    callback(runCatching { JSONTokener(r).nextValue() as? String }.getOrNull().orEmpty())
                }
            }
        })
        onDispose { runner.attach(null) }
    }

    // Turn recording on/off in the current page.
    LaunchedEffect(state.recording) {
        webView.evaluateJavascript("$flowScript;window.__haloRecOn=${state.recording};", null)
    }

    // "Tap the box you mean": open the flow's page if nothing is open, and switch the page into pick mode.
    LaunchedEffect(state.pick) {
        val pick = state.pick
        if (pick != null && onStartPage && pick.openUrl != null) {
            onStartPage = false
            address = pick.openUrl
            webView.loadUrl(pick.openUrl)
        }
        webView.evaluateJavascript("$flowScript;window.__haloPick=${pick?.kind?.name?.let { "'$it'" } ?: "null"};", null)
    }

    BackHandler(enabled = active && !state.showResults) {
        when {
            fullscreenView != null -> fullscreenCallback?.onCustomViewHidden()
            webView.canGoBack() -> webView.goBack()
            !onStartPage -> { onStartPage = true; webView.loadUrl("about:blank"); address = "" }
            else -> vm.setTab(Tab.FIND)
        }
    }

    fun go(text: String) {
        closeBackground()
        stopAuto()
        pilot.reset()
        focus.clearFocus()
        editing = false
        val target = browserTarget(text)
        if (target.isNotBlank()) {
            if (state.recording) vm.recordOpen(target)
            onStartPage = false
            address = target
            webView.loadUrl(target)
        }
    }

    fun scanPage() {
        val extra = synchronized(captured) { captured.toList() }
        val js = "(function(){return document.documentElement.outerHTML;})()"
        fun decode(r: String?) = runCatching { JSONTokener(r).nextValue() as? String }.getOrNull().orEmpty()
        webView.evaluateJavascript(js) { result ->
            val html = decode(result)
            val bg = bgView
            val bu = bgUrl
            if (bg != null && bu != null) {
                bg.evaluateJavascript(js) { r2 ->
                    vm.scanHtml(html, webView.url ?: address, webView.title.orEmpty(), extra, listOf(decode(r2) to bu))
                }
            } else {
                vm.scanHtml(html, webView.url ?: address, webView.title.orEmpty(), extra)
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            // Toolbar
            Surface(shadowElevation = 2.dp) {
                Column {
                    Row(Modifier.padding(horizontal = 2.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { webView.goBack() }, enabled = canBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                        IconButton(onClick = { webView.goForward() }, enabled = canForward) { Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Forward") }
                        OutlinedTextField(
                            value = if (editing) address else prettyAddress(address),
                            onValueChange = { address = it; editing = true },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            placeholder = { Text("Search or type a web address") },
                            textStyle = MaterialTheme.typography.bodyMedium,
                            shape = RoundedCornerShape(24.dp),
                            leadingIcon = if (!onStartPage && !editing) {
                                { Icon(if (secure) Icons.Rounded.Lock else Icons.Rounded.Public, null, Modifier.size(16.dp)) }
                            } else null,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { go(address) }),
                        )
                        if (!state.recording) {
                            IconButton(onClick = { vm.startRecording(webView.url) }) {
                                Icon(Icons.Rounded.FiberManualRecord, "Record a flow", tint = Red)
                            }
                        }
                        if (loading < 1f && !onStartPage) {
                            IconButton(onClick = { webView.stopLoading() }) { Icon(Icons.Rounded.Close, "Stop") }
                        } else {
                            IconButton(onClick = { if (onStartPage) go(address) else webView.reload() }) {
                                Icon(if (onStartPage) Icons.Rounded.Search else Icons.Rounded.Refresh, "Reload")
                            }
                        }
                    }
                    if (loading < 1f && !onStartPage) {
                        LinearProgressIndicator(progress = { loading }, modifier = Modifier.fillMaxWidth().height(2.dp))
                    }
                    state.pick?.let { pick ->
                        Banner(color = Green) {
                            Text(pick.prompt, color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            TextButton(onClick = vm::cancelPick) { Text("Cancel", color = Color.White) }
                        }
                    }
                    if (state.recording) {
                        Banner(color = Red) {
                            Icon(Icons.Rounded.FiberManualRecord, null, tint = Color.White, modifier = Modifier.size(14.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Recording · ${state.recordedSteps} step${if (state.recordedSteps == 1) "" else "s"} — do it once",
                                color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = vm::cancelRecording) { Text("Cancel", color = Color.White) }
                            TextButton(onClick = vm::stopRecording) { Text("Done", color = Color.White, fontWeight = FontWeight.Bold) }
                        }
                    }
                    flowStatus?.let { st ->
                        Banner(color = if (st.finished) Color(0xFF1C1C1E) else Blue) {
                            if (!st.finished) {
                                CircularProgressIndicator(Modifier.size(14.dp), color = Color.White, strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(
                                    st.flowName + if (st.rows > 1) " · row ${st.row}/${st.rows}" else "",
                                    color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (st.finished) "${st.step} · ${st.okRows} done, ${st.failedRows} failed, ${st.downloads} downloads${if (st.failedDownloads > 0) " (${st.failedDownloads} failed — see Files)" else ""}" else st.step,
                                    color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (st.finished) {
                                TextButton(onClick = vm::shareRunReport) { Text("Report", color = Color.White, fontWeight = FontWeight.Bold) }
                                TextButton(onClick = runner::dismiss) { Text("Close", color = Color.White) }
                            }
                            else TextButton(onClick = runner::stop) { Text("Stop", color = Color.White, fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
                parked.forEach { pv ->
                    key(pv) { AndroidView(factory = { pv }, modifier = Modifier.size(2.dp).alpha(0f)) }
                }
                bgView?.let { bg ->
                    key(bg) {
                        AndroidView(factory = { bg }, modifier = Modifier.size(2.dp).alpha(0f))
                    }
                }
                if (onStartPage) {
                    StartPage(state.recent, pilot, onOpen = ::go)
                } else {
                    // Floating bar: files found + blocked count
                    Row(
                        Modifier.align(Alignment.BottomCenter).padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        autoRun?.let { run ->
                            Pill(color = Color(0xEE1C1C1E), onClick = { stopAuto() }) {
                                CircularProgressIndicator(Modifier.size(14.dp), color = Color.White, strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "Auto ${minOf(run.index + 1, run.total)}/${run.total}: ${run.label} · Stop",
                                    color = Color.White,
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 220.dp),
                                )
                            }
                        }
                        bgUrl?.let { u ->
                            Pill(color = Color(0xEE1C1C1E), onClick = { showBackground() }) {
                                Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pop-up: ${hostOf(u)}", color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            }
                        }
                        if (blocked > 0 && bgUrl == null) {
                            Pill(color = Color(0xEE1C1C1E)) {
                                Icon(Icons.Rounded.Shield, null, tint = Green, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("$blocked blocked", color = Color.White, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                        val total = pageFound + capturedCount
                        Pill(color = Blue, onClick = { if (!state.scanning) scanPage() }) {
                            if (state.scanning) CircularProgressIndicator(Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
                            else Icon(Icons.Rounded.Download, null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (total > 0) "$total on this page · Get all" else "Find files",
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp))
    }

    // Full-screen video
    fullscreenView?.let { v ->
        Dialog(
            onDismissRequest = { fullscreenCallback?.onCustomViewHidden() },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            AndroidView(factory = { (v.parent as? android.view.ViewGroup)?.removeView(v); v }, modifier = Modifier.fillMaxSize().background(Color.Black))
        }
    }

    pending?.let { p ->
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Download this file?") },
            text = {
                Text(
                    "${hostOf(p.referer)} is trying to download " +
                        (FileTypes.fileNameFromDisposition(p.disposition) ?: Uri.parse(p.url).lastPathSegment ?: "a file") +
                        " without you tapping a download link.",
                )
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        allowedDownloadSites += BrowserGuard.site(Uri.parse(p.referer).host)
                        hooks.beginDownload(p)
                        pending = null
                    }) { Text("Always for this site") }
                    TextButton(onClick = {
                        hooks.beginDownload(p)
                        pending = null
                    }) { Text("Download") }
                }
            },
            dismissButton = { TextButton(onClick = { pending = null }) { Text("Block") } },
        )
    }

    longPress?.let { lp ->
        AlertDialog(
            onDismissRequest = { longPress = null },
            title = { Text(if (lp.isImage) "Image" else "Link", maxLines = 1) },
            text = { Text(lp.url, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                TextButton(onClick = {
                    vm.downloadUrl(lp.url, "", webView.url ?: lp.url)
                    longPress = null
                }) { Text(if (lp.isImage) "Download image" else "Download link") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                            .setPrimaryClip(ClipData.newPlainText("link", lp.url))
                        longPress = null
                    }) { Text("Copy") }
                    if (!lp.isImage) TextButton(onClick = { go(lp.url); longPress = null }) { Text("Open") }
                }
            },
        )
    }

    if (streamSheet) {
        val media = synchronized(captured) { captured.toList() }
            .mapNotNull { FileTypes.itemFor(it, "", "") }
            .filter { it.category == Category.VIDEO || it.category == Category.AUDIO }
        AlertDialog(
            onDismissRequest = { streamSheet = false },
            title = { Text(if (media.isEmpty()) "Can't save this video" else "Pick the video to save") },
            text = {
                if (media.isEmpty()) {
                    Text("This player streams the video in small pieces (like YouTube or Netflix), so there's no single file to download. Try playing it first — if the site uses a normal video file, it'll show up here.")
                } else {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        media.forEach { m ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    vm.downloadUrl(m.url, m.fileName, webView.url ?: m.url)
                                    streamSheet = false
                                }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(m.category.icon(), null, tint = m.category.tint())
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(m.fileName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(hostOf(m.url), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { streamSheet = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun Pill(color: Color, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Surface(
        color = color,
        shape = RoundedCornerShape(22.dp),
        shadowElevation = 6.dp,
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) { content() }
    }
}

@Composable
private fun StartPage(recent: List<String>, pilot: AutoPilot, onOpen: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    val recipes by pilot.recipes.collectAsStateWithLifecycle()
    var learning by remember { mutableStateOf(pilot.learning) }
    Column(
        Modifier
            .fillMaxSize()
            .background(Color.White)
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Text("Browse & download", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
            "Download buttons appear on videos, images and file links. Pop-ups, new tabs and ad redirects are blocked.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(20.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Search or type a web address") },
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { onOpen(query) }),
        )
        if (recent.isNotEmpty()) {
            Spacer(Modifier.height(20.dp))
            Text("RECENT", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            recent.take(8).forEach { url ->
                Row(
                    Modifier.fillMaxWidth().clickable { onOpen(url) }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.History, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(url, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        Text("AUTO-DOWNLOAD", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(
            Modifier.fillMaxWidth().clickable { learning = !learning; pilot.learning = learning }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Learn how I download", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Halo remembers the buttons you tap on each site before a download, then can do them for you next time — waiting through countdowns and skipping pop-ups.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = learning, onCheckedChange = { learning = it; pilot.learning = it })
        }
        recipes.forEach { r ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${r.site}  ${r.pageKind}", style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        r.summary + if (r.runs > 0) " · done ${r.runs}×" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Switch(checked = r.enabled, onCheckedChange = { pilot.setEnabled(r.id, it) })
                IconButton(onClick = { pilot.delete(r.id) }) {
                    Icon(Icons.Rounded.Close, "Forget", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (recipes.isEmpty()) {
            Text(
                "Nothing learned yet. Download something the way you normally do and Halo will offer to do it next time.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Home, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "Tip: set Halo as your default browser in Android Settings → Apps → Default apps to open every link here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun prettyAddress(url: String): String =
    url.removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/')


/** Callbacks the WebView needs that are defined after it's created. */
private class BrowserHooks {
    var pageFinished: (String) -> Unit = {}
    var autoDone: (Int) -> Unit = {}
    var autoMissing: (Int) -> Unit = {}
    var afterDownload: () -> Unit = {}
    var recording: () -> Boolean = { false }
    /** Takes a small picture of the element described by the rect in [json]. */
    var thumb: (json: String, done: (String) -> Unit) -> Unit = { _, done -> done("") }
    var pickKind: () -> String? = { null }
    var beginDownload: (PendingDownload) -> Unit = {}
    var park: (String) -> Unit = {}
}


@Composable
private fun Banner(color: Color, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(color).padding(start = 14.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}


/**
 * Takes a small picture of an element (rect in device pixels relative to the WebView, from the page
 * script) so flow steps can show what the box/button looked like.
 */
private fun captureThumb(context: Context, webView: WebView, json: String, done: (String) -> Unit) {
    val activity = context as? android.app.Activity ?: return done("")
    val rect = runCatching { org.json.JSONObject(json).getJSONObject("rect") }.getOrNull() ?: return done("")
    val loc = IntArray(2)
    webView.getLocationInWindow(loc)
    val pad = 12
    val left = (loc[0] + rect.optDouble("x").toInt() - pad).coerceAtLeast(loc[0])
    val top = (loc[1] + rect.optDouble("y").toInt() - pad).coerceAtLeast(loc[1])
    val right = (loc[0] + (rect.optDouble("x") + rect.optDouble("w")).toInt() + pad).coerceAtMost(loc[0] + webView.width)
    val bottom = (loc[1] + (rect.optDouble("y") + rect.optDouble("h")).toInt() + pad).coerceAtMost(loc[1] + webView.height)
    if (right - left < 8 || bottom - top < 8) return done("")
    val w = right - left
    val h = (bottom - top).coerceAtMost(w * 2) // keep tall elements reasonable
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    try {
        android.view.PixelCopy.request(
            activity.window,
            android.graphics.Rect(left, top, left + w, top + h),
            bmp,
            { result ->
                if (result != android.view.PixelCopy.SUCCESS) return@request done("")
                val scale = minOf(1f, 360f / w)
                val small = if (scale < 1f) Bitmap.createScaledBitmap(bmp, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1), true) else bmp
                val out = java.io.ByteArrayOutputStream()
                small.compress(Bitmap.CompressFormat.JPEG, 72, out)
                done(android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP))
            },
            android.os.Handler(android.os.Looper.getMainLooper()),
        )
    } catch (_: Exception) {
        done("")
    }
}

/** A link that is clearly a file to save (audio, video, documents, archives, apps…), not a page or an image. */
private fun directFile(url: String) = FileTypes.itemFor(url, "", "")?.takeIf {
    it.category != Category.PAGE && it.category != Category.LINK && it.category != Category.IMAGE
}
