package com.haloapps.downloader.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.haloapps.downloader.data.Category
import com.haloapps.downloader.data.FileTypes
import com.haloapps.downloader.data.normalizeUrl
import org.json.JSONTokener
import java.util.Collections

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen(state: UiState, vm: MainViewModel) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val captured = remember { Collections.synchronizedSet(LinkedHashSet<String>()) }
    var capturedCount by remember { mutableIntStateOf(0) }
    var address by remember { mutableStateOf(state.browserUrl) }
    var loading by remember { mutableFloatStateOf(0f) }
    var canBack by remember { mutableStateOf(false) }
    var canForward by remember { mutableStateOf(false) }

    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.mediaPlaybackRequiresUserGesture = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    // Remember media/files the page loads by itself (e.g. videos started by JavaScript).
                    val u = request.url.toString()
                    if (u.startsWith("http")) {
                        val item = FileTypes.itemFor(u, "", "")
                        if (item != null && item.category != Category.PAGE && item.category != Category.IMAGE &&
                            FileTypes.extOf(item.fileName) != "ts"
                        ) {
                            if (captured.add(item.url)) view.post { capturedCount = captured.size }
                        }
                    }
                    return null
                }

                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                    address = url
                    captured.clear()
                    capturedCount = 0
                }

                override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                    address = url
                    canBack = view.canGoBack()
                    canForward = view.canGoForward()
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val scheme = request.url.scheme
                    return !(scheme == "http" || scheme == "https")
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    loading = newProgress / 100f
                }
            }
            setDownloadListener { url, userAgent, contentDisposition, mimetype, contentLength ->
                vm.downloadFromBrowser(url, userAgent, contentDisposition, mimetype, contentLength, this.url ?: url)
            }
            loadUrl(state.browserUrl)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webView.stopLoading()
            webView.destroy()
        }
    }

    BackHandler(enabled = !state.showResults) {
        if (webView.canGoBack()) webView.goBack() else vm.closeBrowser()
    }

    fun scanPage() {
        val extra = synchronized(captured) { captured.toList() }
        webView.evaluateJavascript("(function(){return document.documentElement.outerHTML;})()") { result ->
            val html = runCatching { JSONTokener(result).nextValue() as? String }.getOrNull().orEmpty()
            vm.scanHtml(html, webView.url ?: address, webView.title.orEmpty(), extra)
        }
    }

    Scaffold(
        topBar = {
            Surface(shadowElevation = 2.dp) {
                Column(Modifier.statusBarsPadding()) {
                    Row(Modifier.padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = vm::closeBrowser) { Icon(Icons.Rounded.Close, "Close browser") }
                        OutlinedTextField(
                            value = address,
                            onValueChange = { address = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium,
                            shape = RoundedCornerShape(24.dp),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = {
                                focus.clearFocus()
                                val target = normalizeUrl(address)
                                    ?: "https://www.google.com/search?q=" + java.net.URLEncoder.encode(address, "UTF-8")
                                webView.loadUrl(target)
                            }),
                        )
                        IconButton(onClick = { webView.reload() }) { Icon(Icons.Rounded.Refresh, "Reload") }
                    }
                    if (loading < 1f) {
                        LinearProgressIndicator(progress = { loading }, modifier = Modifier.fillMaxWidth().height(2.dp))
                    }
                }
            }
        },
        bottomBar = {
            Surface(shadowElevation = 8.dp) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { webView.goBack() }, enabled = canBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back")
                    }
                    IconButton(onClick = { webView.goForward() }, enabled = canForward) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowForward, "Forward")
                    }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = { scanPage() },
                        enabled = !state.scanning,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.height(48.dp),
                    ) {
                        if (state.scanning) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Search, null, Modifier.size(20.dp))
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(if (capturedCount > 0) "Find files (+$capturedCount media)" else "Find files on this page")
                    }
                }
            }
        },
    ) { pad ->
        AndroidView(factory = { webView }, modifier = Modifier.padding(pad).fillMaxSize())
    }
}
