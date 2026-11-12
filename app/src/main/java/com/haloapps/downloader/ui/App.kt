package com.haloapps.downloader.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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

    LaunchedEffect(state.message) {
        state.message?.let {
            vm.consumeMessage()
            snackbar.showSnackbar(it)
        }
    }
    LaunchedEffect(Unit) { vm.refreshDownloads() }

    Box(Modifier.fillMaxSize()) {
        if (state.browserOpen) {
            BrowserScreen(state, vm)
        } else {
            BackHandler(enabled = state.tab != Tab.FIND && !state.showResults) { vm.setTab(Tab.FIND) }
            val active = downloads.rows.count { it.isActive }
            val threats = downloads.reports.values.count { it.verdict != Verdict.CLEAN }
            Scaffold(
                bottomBar = {
                    NavigationBar {
                        val colors = NavigationBarItemDefaults.colors(indicatorColor = Grouped)
                        NavigationBarItem(
                            selected = state.tab == Tab.FIND,
                            onClick = { vm.setTab(Tab.FIND) },
                            icon = { Icon(Icons.Rounded.Search, null) },
                            label = { Text("Find") },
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
                            label = { Text("Downloads") },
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
                when (state.tab) {
                    Tab.FIND -> HomeScreen(state, vm, Modifier.padding(pad))
                    Tab.DOWNLOADS -> DownloadsScreen(vm, Modifier.padding(pad))
                    Tab.PROTECT -> ProtectScreen(vm, Modifier.padding(pad))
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
