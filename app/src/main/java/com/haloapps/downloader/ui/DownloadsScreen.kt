package com.haloapps.downloader.ui

import android.app.DownloadManager
import android.content.Intent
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haloapps.downloader.data.DownloadRow
import com.haloapps.downloader.data.FileTypes
import com.haloapps.downloader.data.formatBytes
import com.haloapps.downloader.security.Fix
import com.haloapps.downloader.security.ScanReport
import com.haloapps.downloader.security.Verdict
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadsScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val ui by vm.downloads.collectAsStateWithLifecycle()
    val appState by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var sheetFor by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            vm.refreshDownloads()
            delay(1000)
        }
    }

    fun openDownload(id: Long) {
        val intent = vm.downloader.openIntent(id)
        if (intent == null) vm.toast("File not found") else runCatching { context.startActivity(intent) }.onFailure { vm.toast("No app on your phone can open this file") }
    }

    val threats = ui.reports.values.count { it.verdict != Verdict.CLEAN }

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 28.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Downloads", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                IconButton(onClick = {
                    runCatching { context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) { Icon(Icons.Rounded.FolderOpen, "Open Downloads folder") }
                IconButton(onClick = vm::clearFinished) { Icon(Icons.Rounded.DeleteSweep, "Clear finished") }
            }
        }
        item { ProtectionBanner(ui.rows.count { it.isDone }, threats, appState.autoScan) }
        ui.rows.count { it.isFailed }.takeIf { it > 0 }?.let { failed ->
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "$failed download${if (failed == 1) "" else "s"} failed",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = vm::retryFailedDownloads) {
                            Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Retry all")
                        }
                    }
                }
            }
        }

        if (ui.rows.isEmpty() && ui.cleaned.none { it.originalPath == null } && ui.quarantined.isEmpty()) {
            item {
                Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.Download, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    Text("No downloads yet", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Files you download show up here. Everything is saved to Downloads/Downloader.",
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        items(ui.rows, key = { it.id }) { row ->
            DownloadItem(
                row = row,
                report = ui.reports[row.id],
                scanning = row.id in ui.scanning,
                onClick = { if (row.isDone) sheetFor = row.id },
                onCancel = { if (row.isActive) vm.deleteDownload(row.id) else vm.forgetDownload(row.id) },
            )
        }

        val cleanedDownloads = ui.cleaned.filter { it.originalPath == null }
        if (cleanedDownloads.isNotEmpty()) {
            item { Header("Cleaned files") }
            items(cleanedDownloads, key = { "c" + it.uri }) { f ->
                SimpleRow(
                    icon = Icons.Rounded.GppGood,
                    tint = (f.report?.verdict ?: Verdict.CLEAN).color(),
                    title = f.name,
                    subtitle = f.summary.ifBlank { f.report?.summary ?: "Cleaned" } + " · Downloads/Downloader/Cleaned",
                    onClick = { runCatching { context.startActivity(vm.protection.openCleanedIntent(f)) }.onFailure { vm.toast("No app can open this file") } },
                    actionIcon = if (f.backupPath != null) Icons.Rounded.Restore else Icons.Rounded.Delete,
                    actionLabel = if (f.backupPath != null) "Restore original" else "Delete",
                    onAction = { if (f.backupPath != null) vm.restoreCleanedDownload(f) else vm.deleteCleaned(f) },
                )
            }
        }

        if (ui.quarantined.isNotEmpty()) {
            item { Header("Quarantine") }
            items(ui.quarantined, key = { "q" + it.path }) { f ->
                var confirm by remember { mutableStateOf(false) }
                SimpleRow(
                    icon = Icons.Rounded.Lock,
                    tint = Red,
                    title = f.name,
                    subtitle = f.reason + " · " + formatBytes(f.size),
                    onClick = { confirm = !confirm },
                    actionIcon = Icons.Rounded.Delete,
                    actionLabel = "Delete forever",
                    onAction = { vm.deleteQuarantined(f) },
                )
                if (confirm) {
                    Row(Modifier.padding(start = 70.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        androidx.compose.material3.TextButton(onClick = { vm.restoreQuarantined(f); confirm = false }) {
                            Icon(Icons.Rounded.Restore, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Restore anyway (not recommended)")
                        }
                    }
                }
            }
        }
    }

    val selectedId = sheetFor
    if (selectedId != null) {
        val row = ui.rows.firstOrNull { it.id == selectedId }
        if (row == null) {
            LaunchedEffect(selectedId) { sheetFor = null }
        } else {
            ModalBottomSheet(
                onDismissRequest = { sheetFor = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = Color.White,
            ) {
                FileSheet(
                    row = row,
                    report = ui.reports[row.id],
                    scanning = row.id in ui.scanning,
                    onOpen = { openDownload(row.id) },
                    onScan = { vm.scanNow(row.id) },
                    onClean = { vm.cleanDownload(row.id); sheetFor = null },
                    onQuarantine = { vm.quarantineDownload(row.id); sheetFor = null },
                    onDelete = { vm.deleteDownload(row.id); sheetFor = null },
                )
            }
        }
    }
}

@Composable
private fun ProtectionBanner(done: Int, threats: Int, autoScan: Boolean) {
    val (icon, tint, text) = when {
        threats > 0 -> Triple(Icons.Rounded.GppBad, Red, "$threats file${if (threats == 1) "" else "s"} need${if (threats == 1) "s" else ""} your attention — tap to clean or quarantine")
        !autoScan -> Triple(Icons.Rounded.GppMaybe, Orange, "Automatic scanning is off. Turn it on under Find → Protection.")
        else -> Triple(Icons.Rounded.Shield, Green, if (done > 0) "Protected — finished downloads are scanned automatically" else "Protected — downloads will be scanned when they finish")
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(tint.copy(alpha = 0.10f))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint)
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Header(text: String) {
    Text(
        text.uppercase(),
        modifier = Modifier.padding(start = 20.dp, top = 24.dp, bottom = 6.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun DownloadItem(row: DownloadRow, report: ScanReport?, scanning: Boolean, onClick: () -> Unit, onCancel: () -> Unit) {
    val category = FileTypes.categoryForExt(FileTypes.extOf(row.title)).let {
        if (it == com.haloapps.downloader.data.Category.PAGE) com.haloapps.downloader.data.Category.OTHER else it
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = row.isDone, onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(category.tint().copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) { Icon(category.icon(), null, tint = category.tint()) }
            if (row.isDone && (report != null || scanning)) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                        .padding(1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (scanning) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                    } else if (report != null) {
                        Icon(report.verdict.icon(), null, tint = report.verdict.color(), modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(row.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (row.isActive) {
                Spacer(Modifier.height(6.dp))
                if (row.total > 0) {
                    LinearProgressIndicator(progress = { row.progress }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(4.dp))
            }
            val secondary = when {
                row.isDone && scanning -> "${row.statusText} · Scanning for threats…"
                row.isDone && report != null -> "${row.statusText} · ${report.summary}"
                else -> listOf(row.statusText, row.description).filter { it.isNotBlank() }.joinToString(" · ")
            }
            Text(
                secondary,
                style = MaterialTheme.typography.bodySmall,
                color = when {
                    row.isFailed -> Red
                    report != null && report.verdict != Verdict.CLEAN && !scanning -> report.verdict.color()
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onCancel) {
            Icon(Icons.Rounded.Close, if (row.isActive) "Cancel download" else "Remove from list", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SimpleRow(
    icon: ImageVector,
    tint: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    actionIcon: ImageVector,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = tint) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = onAction) { Icon(actionIcon, actionLabel, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun FileSheet(
    row: DownloadRow,
    report: ScanReport?,
    scanning: Boolean,
    onOpen: () -> Unit,
    onScan: () -> Unit,
    onClean: () -> Unit,
    onQuarantine: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text(row.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(row.statusText, row.description).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))

            // Verdict card
            val verdict = report?.verdict
            val tint = verdict?.color() ?: MaterialTheme.colorScheme.onSurfaceVariant
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(tint.copy(alpha = 0.10f))
                    .padding(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (scanning) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(verdict?.icon() ?: Icons.Rounded.GppMaybe, null, tint = tint)
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        when {
                            scanning -> "Scanning…"
                            verdict == Verdict.CLEAN -> "No threats found"
                            verdict == Verdict.SUSPICIOUS -> "Suspicious"
                            verdict == Verdict.DANGEROUS -> "Threat found"
                            else -> "Not scanned yet"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (report != null && !scanning) {
                    report.findings.forEach { f ->
                        Row(Modifier.padding(top = 8.dp)) {
                            Box(Modifier.padding(top = 6.dp).size(6.dp).clip(CircleShape).background(f.severity.color()))
                            Spacer(Modifier.width(8.dp))
                            Text(f.text, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (report.findings.isEmpty()) {
                        Text("Checked file type, contents and name. Nothing risky found.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                    }
                    Text(
                        "Scanned " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(report.scannedAt)) +
                            " · SHA-256 " + report.sha256.take(12) + "…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        val risky = report != null && report.verdict != Verdict.CLEAN
        if (risky && report?.fix != Fix.NONE && report != null) {
            SheetAction(Icons.Rounded.AutoFixHigh, "Clean it", "Strip out the harmful part. The cleaned copy is checked before it replaces anything, and the original is kept 30 days.", Blue, onClean)
        }
        if (risky) {
            SheetAction(Icons.Rounded.Lock, "Quarantine", "Move it out of Downloads so it can't be opened", Orange, onQuarantine)
        }
        SheetAction(
            Icons.AutoMirrored.Rounded.OpenInNew,
            if (risky) "Open anyway" else "Open",
            if (risky) "Not recommended" else null,
            if (risky) MaterialTheme.colorScheme.onSurfaceVariant else Blue,
            onOpen,
        )
        SheetAction(Icons.Rounded.Refresh, if (report == null) "Scan now" else "Scan again", null, MaterialTheme.colorScheme.onSurface, onScan)
        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
        SheetAction(Icons.Rounded.Delete, "Delete file", null, Red, onDelete)
    }
}

@Composable
private fun SheetAction(icon: ImageVector, title: String, subtitle: String?, tint: Color, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = if (tint == Red) Red else MaterialTheme.colorScheme.onSurface)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun Verdict.icon(): ImageVector = when (this) {
    Verdict.CLEAN -> Icons.Rounded.GppGood
    Verdict.SUSPICIOUS -> Icons.Rounded.GppMaybe
    Verdict.DANGEROUS -> Icons.Rounded.GppBad
}
