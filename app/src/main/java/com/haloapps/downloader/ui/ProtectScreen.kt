package com.haloapps.downloader.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haloapps.downloader.security.AppReport
import com.haloapps.downloader.security.DeviceCheck
import com.haloapps.downloader.security.FileThreat
import com.haloapps.downloader.security.Fix
import com.haloapps.downloader.security.Verdict
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProtectScreen(vm: MainViewModel, modifier: Modifier = Modifier) {
    val d by vm.device.collectAsStateWithLifecycle()
    val app by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var appSheet by remember { mutableStateOf<String?>(null) }
    var fileSheet by remember { mutableStateOf<String?>(null) }
    var showCleaner by remember { mutableStateOf(false) }
    // Long-press selection: "f:<path>" for files, "a:<package>" for apps.
    var selected by remember { mutableStateOf(setOf<String>()) }
    var confirmDelete by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val selecting = selected.isNotEmpty()

    if (showCleaner) {
        CleanerScreen(vm, onBack = { showCleaner = false }, modifier = modifier)
        return
    }
    BackHandler(selecting) { selected = emptySet() }
    // Drop selections for threats that are gone.
    val liveIds = d.appThreats.map { "a:" + it.packageName } + d.fileThreats.map { "f:" + it.path }
    if (selecting && selected.any { it !in liveIds }) selected = selected.filter { it in liveIds }.toSet()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onProtectResume() }

    val legacyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.onProtectResume() }
    fun requestFileAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
            runCatching { context.startActivity(intent) }
                .onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
        } else {
            legacyPermission.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    val powerful = d.result?.apps.orEmpty().filter { it.powers.isNotEmpty() && it.verdict == Verdict.CLEAN }
    val cleanedPhoneFiles = d.cleaned.filter { it.originalPath != null }

    Box(modifier) {
    LazyColumn(
        Modifier.fillMaxSize().dragSelect(
            state = listState,
            scope = scope,
            idOf = { key -> (key as? String)?.let { k -> when { k.startsWith("f") -> "f:" + k.drop(1); k.startsWith("a") -> "a:" + k.drop(1); else -> null } } },
            order = { liveIds },
            selected = { selected },
            onChange = { selected = it },
        ),
        state = listState,
        contentPadding = PaddingValues(bottom = if (selecting) 120.dp else 32.dp),
    ) {
        item {
            Text(
                "Protect",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 20.dp, top = 28.dp, bottom = 8.dp),
            )
        }
        item { StatusCard(d, onScan = vm::startDeviceScan, onCancel = vm::cancelDeviceScan) }
        item {
            Notice(
                icon = Icons.Rounded.CleaningServices,
                tint = Green,
                title = "Cleaner",
                text = "Free up space: leftover installers, caches, temp files, empty folders, duplicates and big files.",
                button = "Open",
                onClick = { showCleaner = true },
            )
        }

        if (!d.hasFileAccess) {
            item {
                Notice(
                    icon = Icons.Rounded.FolderOpen,
                    tint = Blue,
                    title = "Allow file access to scan your storage",
                    text = "Needed to find and clean harmful files in Downloads, WhatsApp, Bluetooth and other folders. Apps are scanned either way.",
                    button = "Allow",
                    onClick = ::requestFileAccess,
                )
            }
        }

        // Threats
        if (d.threatCount > 0) {
            item {
                Row(Modifier.fillMaxWidth().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Header("Threats") }
                    if (selecting) {
                        TextButton(onClick = { selected = if (selected.size == liveIds.size) emptySet() else liveIds.toSet() }, modifier = Modifier.padding(top = 14.dp)) {
                            Text(if (selected.size == liveIds.size) "Select none" else "Select all")
                        }
                    } else {
                        Text(
                            "Long-press to select",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 24.dp, bottom = 6.dp, end = 12.dp),
                        )
                    }
                }
            }
            items(d.appThreats, key = { "a" + it.packageName }) { r ->
                val id = "a:" + r.packageName
                AppRow(r, d.busyItem == r.packageName, if (selecting) id in selected else null) {
                    if (selecting) selected = selected.toggle(id) else appSheet = r.packageName
                }
            }
            items(d.fileThreats, key = { "f" + it.path }) { t ->
                val id = "f:" + t.path
                ThreatFileRow(t, d.busyItem == t.path || (d.busyItem == "bulk" && id in selected), if (selecting) id in selected else null) {
                    if (selecting) selected = selected.toggle(id) else fileSheet = t.path
                }
            }
            if (d.fileThreats.any { it.report.fix != Fix.NONE }) {
                item {
                    FilledTonalButton(
                        onClick = vm::cleanAllFiles,
                        enabled = d.busyItem == null,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Icon(Icons.Rounded.AutoFixHigh, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Clean all files that can be cleaned")
                    }
                }
            }
        }

        // Device settings
        d.result?.checks?.takeIf { it.isNotEmpty() }?.let { checks ->
            item { Header("Phone security") }
            items(checks, key = { "c" + it.id }) { c -> CheckRow(c) { openFix(context, c.id) } }
        }

        // Apps with strong access (not threats, but worth knowing)
        if (powerful.isNotEmpty()) {
            item { Header("Apps with powerful access") }
            item {
                Text(
                    "Not threats — but these apps can see a lot. Make sure you recognise each one.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                )
            }
            items(powerful, key = { "p" + it.packageName }) { r ->
                AppRow(r, false) { appSheet = r.packageName }
            }
        }

        // Cleaned phone files with undo
        if (cleanedPhoneFiles.isNotEmpty()) {
            item { Header("Cleaned files") }
            items(cleanedPhoneFiles, key = { "x" + it.uri }) { f ->
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconTile(Icons.Rounded.GppGood, Green)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        Text(
                            f.summary.ifBlank { "Cleaned" } + " · " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(f.at)),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (f.backupPath != null) {
                        TextButton(onClick = { vm.restoreOriginal(f) }, enabled = d.busyItem == null) { Text("Undo") }
                    }
                    IconButton(onClick = { vm.dismissCleaned(f) }) {
                        Icon(Icons.Rounded.CheckCircle, "Keep cleaned version", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        // Settings
        item { Header("Automatic protection") }
        item {
            Group2 {
                ToggleRow(
                    "Watch my phone",
                    "Checks every new app within the hour and scans the whole phone once a day.",
                    d.autoProtect, vm::setAutoProtect,
                )
                HorizontalDivider(Modifier.padding(start = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                ToggleRow(
                    "Clean harmful files automatically",
                    "Strips scripts out of PDFs and removes malware from archives. A cleaned file only replaces the original after it passes checks; the original is kept 30 days so you can undo. Macros in Office files are only removed when you ask.",
                    app.autoClean, vm::setAutoClean,
                )
            }
        }
        if (d.trusted.isNotEmpty()) {
            item {
                TextButton(onClick = vm::resetTrusted, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text("Stop trusting ${d.trusted.size} app${if (d.trusted.size == 1) "" else "s"}")
                }
            }
        }
        item {
            Text(
                "How it works: Halo checks your apps for the behaviour real Android malware shows (banking trojans, spyware, fake system apps, hidden apps), " +
                    "scans your files for disguised programs, booby-trapped PDFs, macros and risky archives, and checks your phone's security settings. " +
                    "Add a VirusTotal key on the Find tab to also check sideloaded apps against 70+ antivirus engines. " +
                    "Android doesn't let any app remove another app by itself, so Halo opens the uninstall screen for you.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
            )
        }
    }

    // Actions for the selected threats.
    androidx.compose.animation.AnimatedVisibility(
        visible = selecting,
        modifier = Modifier.align(Alignment.BottomCenter),
        enter = androidx.compose.animation.slideInVertically { it },
        exit = androidx.compose.animation.slideOutVertically { it },
    ) {
        val files = selected.filter { it.startsWith("f:") }.map { it.drop(2) }.toSet()
        val apps = selected.filter { it.startsWith("a:") }.map { it.drop(2) }
        val cleanable = d.fileThreats.count { it.path in files && it.report.fix != Fix.NONE }
        val busy = d.busyItem != null
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.inverseSurface,
            shadowElevation = 8.dp,
            modifier = Modifier.padding(12.dp).fillMaxWidth(),
        ) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${selected.size} selected",
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f).padding(start = 4.dp),
                    )
                    IconButton(onClick = { selected = emptySet() }) {
                        Icon(Icons.Rounded.Close, "Cancel", tint = MaterialTheme.colorScheme.inverseOnSurface)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (files.isNotEmpty()) {
                        SelAction(Icons.Rounded.Delete, "Delete", Red, !busy, Modifier.weight(1f)) { confirmDelete = true }
                        SelAction(Icons.Rounded.Lock, "Quarantine", Orange, !busy, Modifier.weight(1f)) {
                            vm.bulkFiles(files, "quarantine"); selected = selected - files.map { "f:$it" }.toSet()
                        }
                        if (cleanable > 0) SelAction(Icons.Rounded.AutoFixHigh, "Clean $cleanable", Green, !busy, Modifier.weight(1f)) {
                            vm.bulkFiles(files, "clean")
                        }
                    }
                    if (apps.isNotEmpty()) SelAction(Icons.Rounded.Delete, "Uninstall ${apps.size}", Red, true, Modifier.weight(1f)) {
                        // Android asks you to confirm each one.
                        apps.forEach { pkg -> runCatching { context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                        selected = selected - apps.map { "a:$it" }.toSet()
                    }
                }
            }
        }
    }
    }

    if (confirmDelete) {
        val files = selected.filter { it.startsWith("f:") }.map { it.drop(2) }.toSet()
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete ${files.size} file${if (files.size == 1) "" else "s"}?") },
            text = { Text("They'll be removed from your phone for good. Choose Quarantine instead if you might want them back.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.bulkFiles(files, "delete")
                    selected = selected - files.map { "f:$it" }.toSet()
                    confirmDelete = false
                }) { Text("Delete", color = Red) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    // App details
    val sheetApp = appSheet?.let { pkg -> d.result?.apps?.firstOrNull { it.packageName == pkg } }
    if (appSheet != null && sheetApp == null) appSheet = null
    if (sheetApp != null) {
        ModalBottomSheet(
            onDismissRequest = { appSheet = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color.White,
        ) {
            AppSheet(
                r = sheetApp,
                busy = d.busyItem == sheetApp.packageName,
                trusted = sheetApp.packageName in d.trusted,
                onUninstall = {
                    runCatching { context.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${sheetApp.packageName}"))) }
                    appSheet = null
                },
                onAppInfo = {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${sheetApp.packageName}")))
                    }
                },
                onVirusTotal = { vm.checkAppWithVirusTotal(sheetApp) },
                onTrust = { vm.trustApp(sheetApp.packageName); appSheet = null },
            )
        }
    }

    // File details
    val sheetFile = fileSheet?.let { p -> d.fileThreats.firstOrNull { it.path == p } }
    if (fileSheet != null && sheetFile == null) fileSheet = null
    if (sheetFile != null) {
        ModalBottomSheet(
            onDismissRequest = { fileSheet = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Color.White,
        ) {
            FileThreatSheet(
                t = sheetFile,
                onClean = { vm.cleanFile(sheetFile); fileSheet = null },
                onQuarantine = { vm.quarantineFile(sheetFile); fileSheet = null },
                onDelete = { vm.deleteFile(sheetFile); fileSheet = null },
            )
        }
    }
}

// ---------- Pieces ----------

@Composable
private fun StatusCard(d: DeviceUi, onScan: () -> Unit, onCancel: () -> Unit) {
    val r = d.result
    val (icon, tint, title) = when {
        d.running -> Triple(Icons.Rounded.Search, Blue, "Scanning your phone…")
        r == null -> Triple(Icons.Rounded.GppMaybe, MaterialTheme.colorScheme.onSurfaceVariant, "Not scanned yet")
        d.threatCount > 0 -> Triple(Icons.Rounded.GppBad, Red, "${d.threatCount} threat${if (d.threatCount == 1) "" else "s"} found")
        d.settingIssues > 0 -> Triple(Icons.Rounded.GppMaybe, Orange, "No threats · ${d.settingIssues} setting${if (d.settingIssues == 1) "" else "s"} to fix")
        else -> Triple(Icons.Rounded.Verified, Green, "Your phone looks safe")
    }
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(tint.copy(alpha = 0.08f))
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(tint.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
            if (d.running) CircularProgressIndicator(Modifier.size(40.dp), color = tint, strokeWidth = 3.dp)
            else Icon(icon, null, tint = tint, modifier = Modifier.size(40.dp))
        }
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        val sub = when {
            d.running -> d.step
            r == null -> "Checks your apps, files and phone settings."
            else -> buildString {
                append("${r.appsScanned} apps")
                if (r.filesChecked) append(" · ${r.filesScanned} files")
                append(" · " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.at)))
            }
        }
        Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(14.dp))
        if (d.running) {
            val f = d.fraction
            if (f != null) LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = onCancel) { Text("Stop") }
        } else {
            Button(onClick = onScan, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text(if (r == null) "Scan phone" else "Scan again")
            }
        }
    }
}

@Composable
private fun Notice(icon: ImageVector, tint: Color, title: String, text: String, button: String, onClick: () -> Unit) {
    Row(
        Modifier
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onClick) { Text(button) }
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
private fun Group2(content: @Composable () -> Unit) {
    Column(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) { content() }
}

@Composable
private fun ToggleRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun IconTile(icon: ImageVector, tint: Color) {
    Box(
        Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(tint.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = tint) }
}

@Composable
private fun rememberAppIcon(pkg: String): ImageBitmap? {
    val context = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, pkg) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()
        }
    }
    return icon
}

@Composable
private fun AppRow(r: AppReport, busy: Boolean, checked: Boolean? = null, onClick: () -> Unit) {
    val icon = rememberAppIcon(r.packageName)
    Row(
        Modifier.fillMaxWidth()
            .background(if (checked == true) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SelectDot(checked == true, checked != null)
        if (checked != null) Spacer(Modifier.width(12.dp))
        Box(Modifier.size(42.dp)) {
            if (icon != null) Image(icon, null, Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)))
            else IconTile(Icons.Rounded.Settings, MaterialTheme.colorScheme.onSurfaceVariant)
            if (r.verdict != Verdict.CLEAN) {
                Box(
                    Modifier.align(Alignment.BottomEnd).size(18.dp).clip(CircleShape).background(Color.White).padding(1.dp),
                    contentAlignment = Alignment.Center,
                ) { Icon(r.verdict.shieldIcon(), null, tint = r.verdict.color(), modifier = Modifier.size(16.dp)) }
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(r.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            val line = r.findings.firstOrNull { it.severity != Verdict.CLEAN }?.text ?: r.powers.joinToString(" · ")
            Text(
                line,
                style = MaterialTheme.typography.bodySmall,
                color = if (r.verdict != Verdict.CLEAN) r.verdict.color() else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun ThreatFileRow(t: FileThreat, busy: Boolean, checked: Boolean? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .background(if (checked == true) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SelectDot(checked == true, checked != null)
        if (checked != null) Spacer(Modifier.width(12.dp))
        IconTile(Icons.AutoMirrored.Rounded.InsertDriveFile, t.report.verdict.color())
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(t.report.summary, style = MaterialTheme.typography.bodySmall, color = t.report.verdict.color(), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(shortPath(t.path), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
}

@Composable
private fun CheckRow(c: DeviceCheck, onFix: () -> Unit) {
    val (icon, tint) = when (c.ok) {
        true -> Icons.Rounded.CheckCircle to Green
        false -> Icons.Rounded.Warning to Orange
        null -> Icons.Rounded.Info to Blue
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = tint)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(c.title, style = MaterialTheme.typography.bodyLarge)
            Text(c.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (c.fixLabel != null && c.ok != true) {
            TextButton(onClick = onFix) { Text(if (c.ok == false) "Fix" else "Open") }
        }
    }
}

@Composable
private fun AppSheet(
    r: AppReport,
    busy: Boolean,
    trusted: Boolean,
    onUninstall: () -> Unit,
    onAppInfo: () -> Unit,
    onVirusTotal: () -> Unit,
    onTrust: () -> Unit,
) {
    val icon = rememberAppIcon(r.packageName)
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
        Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Image(icon, null, Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)))
            Spacer(Modifier.width(14.dp))
            Column {
                Text(r.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                Text(r.packageName, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(16.dp))
        Column(
            Modifier
                .padding(horizontal = 24.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(r.verdict.color().copy(alpha = 0.10f))
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else Icon(r.verdict.shieldIcon(), null, tint = r.verdict.color())
                Spacer(Modifier.width(10.dp))
                Text(
                    when (r.verdict) {
                        Verdict.DANGEROUS -> "Dangerous — uninstall recommended"
                        Verdict.SUSPICIOUS -> "Suspicious — check you trust it"
                        Verdict.CLEAN -> "No threats found"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            (r.findings.map { it.severity to it.text } + r.powers.map { Verdict.CLEAN to it }).distinctBy { it.second }.forEach { (sev, text) ->
                Row(Modifier.padding(top = 8.dp)) {
                    Box(Modifier.padding(top = 6.dp).size(6.dp).clip(CircleShape).background(sev.color()))
                    Spacer(Modifier.width(8.dp))
                    Text(text, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        SheetRow(Icons.Rounded.Delete, "Uninstall", if (r.verdict == Verdict.DANGEROUS) "Recommended" else null, Red, onUninstall)
        SheetRow(Icons.Rounded.Settings, "App info", "Turn off its permissions or accessibility access", MaterialTheme.colorScheme.onSurface, onAppInfo)
        SheetRow(Icons.Rounded.Search, "Check with VirusTotal", "Compare this app against 70+ antivirus engines", MaterialTheme.colorScheme.onSurface, onVirusTotal)
        if (r.verdict != Verdict.CLEAN && !trusted) {
            HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
            SheetRow(Icons.Rounded.Verified, "I trust this app", "Stop warning me about it", MaterialTheme.colorScheme.onSurfaceVariant, onTrust)
        }
    }
}

@Composable
private fun FileThreatSheet(t: FileThreat, onClean: () -> Unit, onQuarantine: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text(t.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(shortPath(t.path), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(t.report.verdict.color().copy(alpha = 0.10f)).padding(16.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(t.report.verdict.shieldIcon(), null, tint = t.report.verdict.color())
                    Spacer(Modifier.width(10.dp))
                    Text(if (t.report.verdict == Verdict.DANGEROUS) "Threat found" else "Suspicious", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                }
                t.report.findings.forEach { f ->
                    Row(Modifier.padding(top = 8.dp)) {
                        Box(Modifier.padding(top = 6.dp).size(6.dp).clip(CircleShape).background(f.severity.color()))
                        Spacer(Modifier.width(8.dp))
                        Text(f.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (t.report.fix != Fix.NONE) {
            SheetRow(
                Icons.Rounded.AutoFixHigh, "Clean it",
                when (t.report.fix) {
                    Fix.STRIP_PDF_SCRIPTS -> "Disarm the scripts; pages and text stay exactly the same"
                    Fix.REMOVE_ARCHIVE_ENTRIES -> "Remove the risky files; everything else stays byte-for-byte identical"
                    Fix.STRIP_OFFICE_MACROS -> "Remove the macros and save as a normal Office file"
                    Fix.NONE -> ""
                } + ". Checked before it replaces the original, which is kept 30 days.",
                Blue, onClean,
            )
        }
        SheetRow(Icons.Rounded.Lock, "Quarantine", "Move it somewhere nothing can open it", Orange, onQuarantine)
        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = MaterialTheme.colorScheme.outlineVariant)
        SheetRow(Icons.Rounded.Delete, "Delete file", null, Red, onDelete)
    }
}

@Composable
private fun SheetRow(icon: ImageVector, title: String, subtitle: String?, tint: Color, onClick: () -> Unit) {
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

private fun Verdict.shieldIcon(): ImageVector = when (this) {
    Verdict.CLEAN -> Icons.Rounded.GppGood
    Verdict.SUSPICIOUS -> Icons.Rounded.GppMaybe
    Verdict.DANGEROUS -> Icons.Rounded.GppBad
}

private fun shortPath(path: String): String =
    path.removePrefix("/storage/emulated/0/").substringBeforeLast('/').ifBlank { "Internal storage" }

private fun openFix(context: Context, id: String) {
    val intents = when (id) {
        "lock", "encryption" -> listOf(Intent(Settings.ACTION_SECURITY_SETTINGS))
        "patch" -> listOf(Intent("android.settings.SYSTEM_UPDATE_SETTINGS"), Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
        "adb" -> listOf(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        "playprotect" -> listOf(
            Intent().setComponent(ComponentName("com.google.android.gms", "com.google.android.gms.security.settings.VerifyAppsSettingsActivity")),
            Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.gms")),
        )
        else -> listOf(Intent(Settings.ACTION_SETTINGS))
    }
    for (i in intents) {
        if (runCatching { context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
    }
}

private fun Set<String>.toggle(id: String) = if (id in this) this - id else this + id

@Composable
private fun SelAction(icon: ImageVector, label: String, tint: Color, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = if (enabled) tint else Color.Gray, modifier = Modifier.size(22.dp))
        Text(label, color = MaterialTheme.colorScheme.inverseOnSurface, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}
