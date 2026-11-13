package com.haloapps.downloader.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.haloapps.downloader.data.Category
import com.haloapps.downloader.data.FileTypes
import com.haloapps.downloader.data.LinkItem
import com.haloapps.downloader.data.formatBytes
import com.haloapps.downloader.data.hostOf

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultsScreen(state: UiState, vm: MainViewModel) {
    BackHandler { vm.closeResults() }

    val visible = remember(state.items, state.filter, state.query) { state.visibleItems() }
    val counts = remember(state.items) { state.items.groupingBy { it.category }.eachCount() }
    val fileCount = state.items.count { it.category != Category.PAGE }
    val selectedItems = remember(state.items, state.selected) { state.items.filter { it.url in state.selected } }
    val allVisibleSelected = visible.isNotEmpty() && visible.all { it.url in state.selected }

    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.downloadSelected() else vm.toast("Storage permission is needed to save files")
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            state.pageTitle.ifBlank { hostOf(state.pageUrl) },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            "${hostOf(state.pageUrl)} · $fileCount file${if (fileCount == 1) "" else "s"}",
                            maxLines = 1,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = vm::closeResults) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                },
                actions = {
                    if (visible.isNotEmpty()) {
                        TextButton(onClick = { vm.selectAll(visible, !allVisibleSelected) }) {
                            Text(if (allVisibleSelected) "Select none" else "Select all")
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (selectedItems.isNotEmpty()) {
                Surface(shadowElevation = 12.dp) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("${selectedItems.size} selected", fontWeight = FontWeight.SemiBold)
                            val known = selectedItems.filter { it.sizeBytes > 0 }
                            if (known.isNotEmpty()) {
                                Text(
                                    formatBytes(known.sumOf { it.sizeBytes }) + if (known.size < selectedItems.size) "+" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Button(
                            onClick = {
                                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                                    storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                } else {
                                    vm.downloadSelected()
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.height(48.dp),
                        ) {
                            Icon(Icons.Rounded.Download, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Download")
                        }
                    }
                }
            }
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            if (state.scanning) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    state.progress,
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    FilterChip(
                        selected = state.filter == null,
                        onClick = { vm.setFilter(null) },
                        label = { Text("All files  $fileCount") },
                    )
                }
                items(Category.entries.filter { (counts[it] ?: 0) > 0 }) { c ->
                    FilterChip(
                        selected = state.filter == c,
                        onClick = { vm.setFilter(c) },
                        label = { Text("${c.label}  ${counts[c]}") },
                        leadingIcon = { Icon(c.icon(), null, Modifier.size(18.dp), tint = c.tint()) },
                    )
                }
            }
            if (state.items.size > 8) {
                OutlinedTextField(
                    value = state.query,
                    onValueChange = vm::setQuery,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    placeholder = { Text("Filter by name") },
                    leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                )
            }

            if (visible.isEmpty()) {
                EmptyResults(state, vm)
            } else {
                LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
                    items(visible, key = { it.url }) { item ->
                        LinkRow(
                            item = item,
                            checked = item.url in state.selected,
                            onToggle = { vm.toggle(item.url) },
                            onScanPage = when (item.category) {
                                Category.PAGE -> ({ vm.setUrl(item.url); vm.scan(item.url) })
                                Category.LINK -> ({ vm.openBrowser(item.url) })
                                else -> null
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LinkRow(item: LinkItem, checked: Boolean, onToggle: () -> Unit, onScanPage: (() -> Unit)?) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(item.category.tint().copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(item.category.icon(), null, tint = item.category.tint())
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.fileName,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            val meta = listOfNotNull(
                FileTypes.extOf(item.fileName).uppercase().ifBlank { null },
                item.sizeBytes.takeIf { it > 0 }?.let(::formatBytes),
                hostOf(item.url).ifBlank { null },
            ).joinToString(" · ")
            Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            if (item.label.isNotBlank() && item.label != item.fileName) {
                Text(
                    item.label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onScanPage != null) {
            IconButton(onClick = onScanPage) {
                Icon(
                    if (item.category == Category.LINK) Icons.Rounded.Public else Icons.Rounded.Search,
                    if (item.category == Category.LINK) "Open in browser" else "Find files on this page",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
    }
}

@Composable
private fun EmptyResults(state: UiState, vm: MainViewModel) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(Icons.Rounded.SearchOff, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        val filtered = state.filter != null || state.query.isNotBlank()
        Text(
            if (filtered) "Nothing matches" else "No files found on this page",
            style = MaterialTheme.typography.titleMedium,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            if (filtered) "Try another category or clear the filter."
            else "Turn on “Check every link” or “Scan linked pages” on the home screen, or open the page in the browser if it needs a login or loads files with JavaScript.",
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!filtered && state.tab != Tab.BROWSER) {
            Spacer(Modifier.height(16.dp))
            FilledTonalButton(onClick = { vm.openBrowser(state.pageUrl) }, shape = RoundedCornerShape(14.dp)) {
                Icon(Icons.Rounded.Public, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Open in browser")
            }
        }
    }
}
