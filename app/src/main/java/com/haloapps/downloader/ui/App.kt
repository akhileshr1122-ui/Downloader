package com.haloapps.downloader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haloapps.downloader.security.Verdict

@Composable
fun DownloaderApp(vm: MainViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val downloads by vm.downloads.collectAsStateWithLifecycle()
    val device by vm.device.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    // The browser stays alive once opened, so switching tabs doesn't lose your page.
    var browserStarted by rememberSaveable { mutableStateOf(false) }
    if (state.tab == Tab.BROWSER && !browserStarted) browserStarted = true

    LaunchedEffect(state.message) {
        state.message?.let {
            vm.consumeMessage()
            snackbar.showSnackbar(it)
        }
    }
    LaunchedEffect(Unit) { vm.refreshDownloads() }

    // Reports go out through Android's share sheet (WhatsApp, email, copy…).
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(state.shareText) {
        val text = state.shareText ?: return@LaunchedEffect
        vm.consumeShare()
        val send = android.content.Intent(android.content.Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_SUBJECT, "Halo Automate report")
            .putExtra(android.content.Intent.EXTRA_TEXT, text)
        runCatching { context.startActivity(android.content.Intent.createChooser(send, "Send report")) }
    }

    BackHandler(enabled = state.tab != Tab.FIND && state.tab != Tab.BROWSER && !state.showResults) { vm.setTab(Tab.FIND) }

    val active = downloads.rows.count { it.isActive }
    val threats = downloads.reports.values.count { it.verdict != Verdict.CLEAN }

    Box(Modifier.fillMaxSize()) {
        Scaffold(
            bottomBar = {
                NavigationBar {
                    val colors = NavigationBarItemDefaults.colors(indicatorColor = Grouped)
                    // 5 tabs: keep labels short
                    NavigationBarItem(
                        selected = state.tab == Tab.FIND,
                        onClick = { vm.setTab(Tab.FIND) },
                        icon = { Icon(Icons.Rounded.Search, null) },
                        label = { Text("Find") },
                        colors = colors,
                    )
                    NavigationBarItem(
                        selected = state.tab == Tab.BROWSER,
                        onClick = { vm.setTab(Tab.BROWSER) },
                        icon = { Icon(Icons.Rounded.Public, null) },
                        label = { Text("Browser") },
                        colors = colors,
                    )
                    NavigationBarItem(
                        selected = state.tab == Tab.AUTOMATE,
                        onClick = { vm.setTab(Tab.AUTOMATE) },
                        icon = { Icon(Icons.Rounded.SmartToy, null) },
                        label = { Text("Automate") },
                        colors = colors,
                    )
                    NavigationBarItem(
                        selected = state.tab == Tab.DOWNLOADS,
                        onClick = { vm.setTab(Tab.DOWNLOADS) },
                        icon = {
                            BadgedBox(badge = {
                                when {
                                    threats > 0 -> Badge(containerColor = Red) { Text("!") }
                                    active > 0 -> Badge(containerColor = Blue) { Text("$active") }
                                }
                            }) { Icon(Icons.Rounded.Download, null) }
                        },
                        label = { Text("Files") },
                        colors = colors,
                    )
                    NavigationBarItem(
                        selected = state.tab == Tab.PROTECT,
                        onClick = { vm.setTab(Tab.PROTECT) },
                        icon = {
                            BadgedBox(badge = {
                                if (device.threatCount > 0) Badge(containerColor = Red) { Text("${device.threatCount}") }
                            }) { Icon(Icons.Rounded.Shield, null) }
                        },
                        label = { Text("Protect") },
                        colors = colors,
                    )
                }
            },
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                if (browserStarted) BrowserScreen(state, vm, active = state.tab == Tab.BROWSER)
                if (state.tab != Tab.BROWSER) {
                    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        when (state.tab) {
                            Tab.FIND -> HomeScreen(state, vm)
                            Tab.AUTOMATE -> AutomateScreen(state, vm)
                            Tab.DOWNLOADS -> DownloadsScreen(vm)
                            Tab.PROTECT -> ProtectScreen(vm)
                            Tab.BROWSER -> Unit
                        }
                    }
                }
            }
        }

        if (state.showResults) ResultsScreen(state, vm)

        SnackbarHost(
            snackbar,
            Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 84.dp),
        )
    }
}
