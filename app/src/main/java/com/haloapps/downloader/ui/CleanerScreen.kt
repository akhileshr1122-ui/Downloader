package com.haloapps.downloader.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haloapps.downloader.data.formatBytes
import com.haloapps.downloader.security.JunkCleaner
import com.haloapps.downloader.security.JunkKind

/** Frees up space: finds junk, lets you pick (tap, or long-press and drag), then deletes it. */
@Composable
fun CleanerScreen(vm: MainViewModel, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val c by vm.cleaner.collectAsStateWithLifecycle()
    val d by vm.device.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(setOf<JunkKind>()) }
    var confirm by remember { mutableStateOf(false) }

    BackHandler(onBack = onBack)
    LaunchedEffect(Unit) { if (c.groups == null && !c.running && d.hasFileAccess) vm.scanJunk() }

    val groups = c.groups.orEmpty()
    // Files visible in opened groups, in list order (for drag-selection).
    val visibleIds = groups.filter { it.kind in open }.flatMap { g -> g.files.map { it.path } }

    Box(modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().dragSelect(
                state = listState,
                scope = scope,
                idOf = { k -> (k as? String)?.takeIf { it.startsWith("j:") }?.drop(2) },
                order = { visibleIds },
                selected = { c.selected },
                onChange = { new ->
                    val removed = c.selected - new
                    val added = new - c.selected
                    if (removed.isNotEmpty()) vm.setJunkSelected(removed, false)
                    if (added.isNotEmpty()) vm.setJunkSelected(added, true)
                },
            ),
            state = listState,
            contentPadding = PaddingValues(bottom = 120.dp),
        ) {
            item {
                Row(Modifier.padding(start = 4.dp, top = 16.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                    Text("Cleaner", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    if (!c.running && c.groups != null) IconButton(onClick = vm::scanJunk) { Icon(Icons.Rounded.Sync, "Scan again") }
                }
            }

            if (!d.hasFileAccess) {
                item {
                    Text(
                        "Allow file access on the Protect screen first, so Halo can look through your storage.",
                        modifier = Modifier.padding(20.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (c.running) {
                item {
                    Column(Modifier.padding(20.dp)) {
                        Text(c.step, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.size(8.dp))
                        if (c.fraction != null) LinearProgressIndicator(progress = { c.fraction ?: 0f }, modifier = Modifier.fillMaxWidth())
                        else LinearProgressIndicator(Modifier.fillMaxWidth())
                        TextButton(onClick = vm::cancelJunkScan) { Text("Stop") }
                    }
                }
            }

            c.freedNote?.let { note ->
                item {
                    Surface(
                        color = Green.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth(),
                    ) { Text(note, Modifier.padding(14.dp), color = Green, fontWeight = FontWeight.SemiBold) }
                }
            }

            if (c.groups != null && !c.running) {
                item {
                    Text(
                        if (groups.isEmpty()) "Nothing to clean — your storage is tidy." else
                            "Found ${formatBytes(groups.sumOf { it.size })} you could free. Tap a group to see its files; long-press a file and drag to pick many.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
            }

            for (g in groups) {
                val ids = g.files.map { it.path }
                val nSel = ids.count { it in c.selected }
                item(key = "g:" + g.kind.name) {
                    Row(
                        Modifier.fillMaxWidth().clickable { open = if (g.kind in open) open - g.kind else open + g.kind }
                            .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = nSel == ids.size,
                            onCheckedChange = { vm.setJunkSelected(ids, nSel < ids.size) },
                        )
                        Box(
                            Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(g.kind.tint().copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) { Icon(g.kind.icon(), null, tint = g.kind.tint()) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(g.kind.title, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${g.files.size} · ${formatBytes(g.size)}" + if (nSel in 1 until ids.size) " · $nSel picked" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (g.kind in open) Text(g.kind.about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(if (g.kind in open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                    }
                }
                if (g.kind in open) {
                    items(g.files.take(500), key = { "j:" + it.path }) { f ->
                        val on = f.path in c.selected
                        Row(
                            Modifier.fillMaxWidth()
                                .background(if (on) MaterialTheme.colorScheme.primary.copy(alpha = 0.08f) else Color.Transparent)
                                .clickable { vm.setJunkSelected(listOf(f.path), !on) }
                                .padding(start = 28.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SelectDot(on, true)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.path.substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    listOf(JunkCleaner.shortPath(f.path).substringBeforeLast('/', ""), f.note).filter { it.isNotBlank() }.joinToString(" · "),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (f.size > 0) Text(formatBytes(f.size), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (g.files.size > 500) item { Text("+ ${g.files.size - 500} more (the group checkbox includes them)", Modifier.padding(start = 64.dp, top = 4.dp), style = MaterialTheme.typography.labelSmall) }
                }
            }

            item {
                Column(Modifier.padding(20.dp)) {
                    Text(
                        "Other apps' caches: Android only lets you clear those from Settings (Storage → Apps).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = {
                        runCatching { context.startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }, modifier = Modifier.padding(top = 8.dp)) {
                        Icon(Icons.Rounded.Storage, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Open storage settings")
                    }
                }
            }
        }

        if (c.selected.isNotEmpty()) {
            Button(
                onClick = { confirm = true },
                enabled = !c.cleaning,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 16.dp),
            ) {
                if (c.cleaning) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Color.White)
                else Icon(Icons.Rounded.CleaningServices, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Clean ${c.selected.size} · ${formatBytes(c.selectedSize)}", fontWeight = FontWeight.SemiBold)
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete ${c.selected.size} item${if (c.selected.size == 1) "" else "s"}?") },
            text = { Text("This frees ${formatBytes(c.selectedSize)}. Deleted files can't be brought back.") },
            confirmButton = { TextButton(onClick = { confirm = false; vm.cleanJunk() }) { Text("Clean", color = Red) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
    }
}

private fun JunkKind.icon(): ImageVector = when (this) {
    JunkKind.APKS -> Icons.Rounded.Android
    JunkKind.THUMBNAILS -> Icons.Rounded.Image
    JunkKind.TEMP -> Icons.Rounded.Description
    JunkKind.EMPTY -> Icons.Rounded.Folder
    JunkKind.HALO -> Icons.Rounded.CleaningServices
    JunkKind.DUPLICATES -> Icons.Rounded.ContentCopy
    JunkKind.LARGE -> Icons.AutoMirrored.Rounded.InsertDriveFile
}

private fun JunkKind.tint(): Color = when (this) {
    JunkKind.APKS -> Green
    JunkKind.THUMBNAILS -> Blue
    JunkKind.TEMP -> Orange
    JunkKind.EMPTY -> Color(0xFF8E8E93)
    JunkKind.HALO -> Blue
    JunkKind.DUPLICATES -> Color(0xFFAF52DE)
    JunkKind.LARGE -> Red
}
