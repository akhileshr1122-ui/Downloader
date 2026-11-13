package com.haloapps.downloader.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.haloapps.downloader.automate.Flow
import com.haloapps.downloader.automate.FlowInput
import com.haloapps.downloader.automate.FlowStep
import com.haloapps.downloader.automate.RunStatus
import com.haloapps.downloader.automate.StepType
import com.haloapps.downloader.automate.TableImport
import com.haloapps.downloader.data.Category
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AutomateScreen(state: UiState, vm: MainViewModel) {
    val flows by vm.flowStore.flows.collectAsStateWithLifecycle()
    val status by vm.flowRunner.status.collectAsStateWithLifecycle()
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(state.openFlowId) {
        state.openFlowId?.let {
            editingId = it
            vm.consumeOpenFlow()
        }
    }

    val editing = editingId?.let { id -> flows.firstOrNull { it.id == id } }
    if (editing != null) {
        FlowEditor(editing, vm, onClose = { editingId = null })
        return
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Text(
                "Automate",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 20.dp, top = 28.dp),
            )
            Text(
                "Show Halo what to do once — it repeats it for every link in your list. It can tap every button like one you tapped, open every link like one you opened, fill forms from your spreadsheet, go through every page, and download whatever shows up.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            )
            Button(
                onClick = { vm.startRecording(null) },
                enabled = !state.recording,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(14.dp),
            ) {
                Icon(Icons.Rounded.FiberManualRecord, null, tint = Color.White, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (state.recording) "Recording in the browser…" else "Record a new flow")
            }
        }

        status?.let { st -> item { RunCard(st, onStop = vm.flowRunner::stop, onClose = vm.flowRunner::dismiss, onShow = { vm.setTab(Tab.BROWSER) }) } }
        status?.takeIf { it.log.isNotEmpty() }?.let { st ->
            items(st.log.takeLast(40).reversed()) { line ->
                Row(Modifier.padding(horizontal = 24.dp, vertical = 3.dp), verticalAlignment = Alignment.Top) {
                    Icon(
                        if (line.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null,
                        tint = if (line.ok) Green else Red, modifier = Modifier.size(14.dp).padding(top = 2.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(line.text, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        if (flows.isNotEmpty()) item { SectionHeader("Your flows") }
        items(flows, key = { it.id }) { f ->
            Row(
                Modifier.fillMaxWidth().clickable { editingId = f.id }.padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(Blue.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.SmartToy, null, tint = Blue) }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(f.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${f.steps.size} steps" + if (f.input.rows.isNotEmpty()) " · ${f.input.rows.size} rows" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { vm.runFlow(f.id) }, enabled = status?.finished != false) {
                    Icon(Icons.Rounded.PlayArrow, "Run", tint = Blue)
                }
            }
        }
        if (flows.isEmpty()) {
            item {
                Column(Modifier.padding(20.dp)) {
                    SectionHeader("How it works", padded = false)
                    listOf(
                        "1. Tap Record — the browser opens. Do the task once, normally.",
                        "2. Tap Done. Halo turns what you did into steps.",
                        "3. In the editor, tell Halo what to repeat: “tap every one like this”, “open every link like this”, or “this is the next-page button”.",
                        "4. Add your list — paste links, or import a CSV / Excel file. Use {{column}} to fill forms from it.",
                        "5. Tap Run. Halo does every row, waits for pages and buttons, and accepts the downloads.",
                    ).forEach {
                        Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun RunCard(st: RunStatus, onStop: () -> Unit, onClose: () -> Unit, onShow: () -> Unit) {
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(if (st.finished) MaterialTheme.colorScheme.surfaceVariant else Blue.copy(alpha = 0.10f))
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!st.finished) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            else Icon(Icons.Rounded.CheckCircle, null, tint = if (st.failedRows == 0) Green else Orange)
            Spacer(Modifier.width(10.dp))
            Text(st.flowName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(
            (if (st.rows > 1) "Row ${st.row} of ${st.rows} · " else "") + st.step,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "${st.okRows} done · ${st.failedRows} failed · ${st.downloads} downloads",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (st.finished) {
                OutlinedButton(onClick = onClose) { Text("Close") }
            } else {
                Button(onClick = onShow) { Text("Watch") }
                OutlinedButton(onClick = onStop) { Text("Stop") }
            }
        }
    }
}

@Composable
private fun SectionHeader(text: String, padded: Boolean = true) {
    Text(
        text.uppercase(),
        modifier = if (padded) Modifier.padding(start = 20.dp, top = 24.dp, bottom = 6.dp) else Modifier.padding(bottom = 6.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// ---------------- Editor ----------------

@Composable
private fun FlowEditor(flow: Flow, vm: MainViewModel, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember(flow.id) { mutableStateOf(flow.name) }
    var valueFor by remember { mutableStateOf<Int?>(null) }
    var kindsFor by remember { mutableStateOf<Int?>(null) }
    var pasting by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var addMenu by remember { mutableStateOf(false) }

    fun save(f: Flow) = vm.saveFlow(f)
    fun setSteps(steps: List<FlowStep>) = save(flow.copy(steps = steps))

    /** After importing a list, point the first "Open page" step at the link column. */
    fun applyInput(input: FlowInput) {
        if (input.rows.isEmpty()) {
            vm.toast("Couldn't read any rows")
            return
        }
        val linkCol = input.columns.firstOrNull { c -> input.rows.take(5).all { it[c].orEmpty().startsWith("http") } }
        var steps = flow.steps
        val open = steps.indexOfFirst { it.type == StepType.OPEN }
        var msg = "Loaded ${input.rows.size} rows"
        if (linkCol != null && open >= 0 && !steps[open].value.contains("{{")) {
            steps = steps.toMutableList().also { it[open] = it[open].copy(value = "{{$linkCol}}") }
            msg += " — the first step now opens each “$linkCol” link"
        } else if (linkCol != null && open < 0) {
            steps = listOf(FlowStep(type = StepType.OPEN, value = "{{$linkCol}}")) + steps
            msg += " — added a step to open each link"
        }
        save(flow.copy(input = input, steps = steps))
        vm.toast(msg)
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val input = withContext(Dispatchers.IO) { runCatching { TableImport.fromUri(context, uri) }.getOrNull() }
            if (input == null) vm.toast("Couldn't read that file — use .xlsx or .csv") else applyInput(input)
        }
    }

    // Indent loop bodies
    val depths = remember(flow.steps) {
        var d = 0
        flow.steps.map { s ->
            if (s.type == StepType.END_LOOP) d = maxOf(0, d - 1)
            val here = d
            if (s.type == StepType.FOR_EACH_LINK) d++
            here
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
        item {
            Row(Modifier.padding(start = 4.dp, end = 12.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; save(flow.copy(name = it.ifBlank { "Flow" })) },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    textStyle = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = { vm.runFlow(flow.id) }, shape = RoundedCornerShape(12.dp)) {
                    Icon(Icons.Rounded.PlayArrow, null)
                    Text("Run")
                }
            }
        }

        // ---- List ----
        item { SectionHeader("Run it for") }
        item {
            Column(
                Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).padding(14.dp),
            ) {
                if (flow.input.rows.isEmpty()) {
                    Text("Just once (no list).", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "Add links or a spreadsheet to repeat the flow for each row. Column names become {{name}} you can type into forms.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.TableChart, null, tint = Green, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("${flow.input.rows.size} rows", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    }
                    Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        flow.input.columns.forEach { c -> Text("{{$c}}", style = MaterialTheme.typography.labelMedium, fontFamily = FontFamily.Monospace, color = Blue) }
                    }
                    flow.input.rows.take(3).forEach { r ->
                        Text(
                            flow.input.columns.joinToString("  ·  ") { r[it].orEmpty() },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    if (flow.input.rows.size > 3) Text("…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { pasting = true }) { Text("Paste links") }
                    FilledTonalButton(onClick = { importer.launch("*/*") }) { Text("Excel / CSV") }
                    if (flow.input.rows.isNotEmpty()) TextButton(onClick = { save(flow.copy(input = FlowInput.EMPTY)) }) { Text("Clear") }
                }
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().clickable { save(flow.copy(skipFailedRows = !flow.skipFailedRows)) }.padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Keep going if a row fails", style = MaterialTheme.typography.bodyLarge)
                    Text("Off = stop the whole run at the first problem.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = flow.skipFailedRows, onCheckedChange = { save(flow.copy(skipFailedRows = it)) })
            }
        }

        // ---- Steps ----
        item { SectionHeader("Steps") }
        itemsIndexed(flow.steps, key = { _, s -> s.id }) { i, step ->
            StepRow(
                index = i,
                step = step,
                depth = depths.getOrElse(i) { 0 },
                isLast = i == flow.steps.lastIndex,
                onChange = { new -> setSteps(flow.steps.toMutableList().also { it[i] = new }) },
                onEditValue = { if (step.type == StepType.DOWNLOAD_ALL) kindsFor = i else valueFor = i },
                onToForEach = {
                    val s = flow.steps.toMutableList()
                    s[i] = step.copy(type = StepType.FOR_EACH_LINK)
                    s += FlowStep(type = StepType.END_LOOP)
                    setSteps(s)
                    vm.toast("Steps after this now run inside each link. Move “End of loop” to where each link is finished.")
                },
                onUnloop = {
                    val s = flow.steps.toMutableList()
                    if (step.type == StepType.FOR_EACH_LINK) {
                        var d = 0
                        for (j in i + 1 until s.size) {
                            if (s[j].type == StepType.FOR_EACH_LINK) d++
                            if (s[j].type == StepType.END_LOOP) { if (d == 0) { s.removeAt(j); break } else d-- }
                        }
                    }
                    s[i] = step.copy(type = StepType.CLICK)
                    setSteps(s)
                },
                onWaitFirst = {
                    setSteps(flow.steps.toMutableList().also { it.add(i, FlowStep(type = StepType.WAIT_FOR, sig = step.sig)) })
                },
                onMove = { delta ->
                    val j = i + delta
                    if (j in flow.steps.indices) {
                        val s = flow.steps.toMutableList()
                        val t = s[i]; s[i] = s[j]; s[j] = t
                        setSteps(s)
                    }
                },
                onDelete = { setSteps(flow.steps.toMutableList().also { it.removeAt(i) }) },
            )
        }
        item {
            Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                OutlinedButton(onClick = { addMenu = true }, shape = RoundedCornerShape(12.dp)) {
                    Icon(Icons.Rounded.Add, null)
                    Spacer(Modifier.width(6.dp))
                    Text("Add a step")
                }
                DropdownMenu(expanded = addMenu, onDismissRequest = { addMenu = false }) {
                    fun add(step: FlowStep) {
                        setSteps(flow.steps + step)
                        addMenu = false
                    }
                    DropdownMenuItem(text = { Text("Download everything on the page") }, onClick = { add(FlowStep(type = StepType.DOWNLOAD_ALL, value = "ALL")) })
                    DropdownMenuItem(text = { Text("Open a link from my list") }, onClick = {
                        add(FlowStep(type = StepType.OPEN, value = "{{${flow.input.columns.firstOrNull() ?: "url"}}}"))
                    })
                    DropdownMenuItem(text = { Text("Wait a few seconds") }, onClick = { add(FlowStep(type = StepType.WAIT, value = "3")) })
                    DropdownMenuItem(text = { Text("Go back") }, onClick = { add(FlowStep(type = StepType.BACK)) })
                    DropdownMenuItem(text = { Text("End of loop") }, onClick = { add(FlowStep(type = StepType.END_LOOP)) })
                }
            }
        }
        item {
            Text(
                "To add more taps, tap Record again in the browser, or record a fresh flow.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
            TextButton(onClick = { confirmDelete = true }, modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp)) {
                Icon(Icons.Rounded.Delete, null, tint = Red)
                Spacer(Modifier.width(6.dp))
                Text("Delete this flow", color = Red)
            }
        }
    }

    // ---- Dialogs ----
    valueFor?.let { i ->
        val step = flow.steps.getOrNull(i)
        if (step == null) {
            valueFor = null
        } else {
            ValueDialog(
                title = when (step.type) {
                    StepType.OPEN -> "Link to open"
                    StepType.WAIT -> "Seconds to wait"
                    StepType.SELECT -> "Option to choose"
                    else -> "Text to type"
                },
                initial = step.value,
                columns = flow.input.columns,
                secret = step.secret,
                numeric = step.type == StepType.WAIT,
                onDismiss = { valueFor = null },
                onSave = { v ->
                    setSteps(flow.steps.toMutableList().also { it[i] = step.copy(value = v) })
                    valueFor = null
                },
            )
        }
    }
    kindsFor?.let { i ->
        val step = flow.steps.getOrNull(i)
        if (step == null) {
            kindsFor = null
        } else {
            KindsDialog(
                initial = step.value,
                onDismiss = { kindsFor = null },
                onSave = { v ->
                    setSteps(flow.steps.toMutableList().also { it[i] = step.copy(value = v) })
                    kindsFor = null
                },
            )
        }
    }
    if (pasting) {
        PasteDialog(onDismiss = { pasting = false }, onSave = { text ->
            pasting = false
            applyInput(TableImport.fromText(text))
        })
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete “${flow.name}”?") },
            confirmButton = {
                TextButton(onClick = { confirmDelete = false; onClose(); vm.deleteFlow(flow.id) }) { Text("Delete", color = Red) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun StepRow(
    index: Int,
    step: FlowStep,
    depth: Int,
    isLast: Boolean,
    onChange: (FlowStep) -> Unit,
    onEditValue: () -> Unit,
    onToForEach: () -> Unit,
    onUnloop: () -> Unit,
    onWaitFirst: () -> Unit,
    onMove: (Int) -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val isLoop = step.type == StepType.FOR_EACH_LINK || step.type == StepType.CLICK_ALL || step.type == StepType.REPEAT_NEXT
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { menu = true }
            .padding(start = 16.dp + (depth * 20).dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(28.dp).clip(CircleShape).background(if (isLoop) Orange.copy(alpha = 0.15f) else Blue.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) {
            Text("${index + 1}", style = MaterialTheme.typography.labelMedium, color = if (isLoop) Orange else Blue, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(step.description, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            val tags = listOfNotNull(
                "optional".takeIf { step.optional },
                "needs a value".takeIf { step.secret && step.value.isBlank() },
                "loop".takeIf { isLoop },
            )
            if (tags.isNotEmpty()) {
                Text(tags.joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = if (step.secret && step.value.isBlank()) Red else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Step options") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                val close = { menu = false }
                when (step.type) {
                    StepType.CLICK -> {
                        if (step.sig?.optString("tag") == "a") MenuItem("Open every link like this, one by one") { close(); onToForEach() }
                        MenuItem("Tap every one like this on the page") { close(); onChange(step.copy(type = StepType.CLICK_ALL)) }
                        MenuItem("This is the next-page button — repeat on every page") { close(); onChange(step.copy(type = StepType.REPEAT_NEXT)) }
                        MenuItem("Wait until it appears first") { close(); onWaitFirst() }
                    }
                    StepType.CLICK_ALL, StepType.REPEAT_NEXT, StepType.FOR_EACH_LINK -> MenuItem("Just tap it once") { close(); onUnloop() }
                    StepType.TYPE, StepType.OPEN, StepType.SELECT, StepType.WAIT, StepType.DOWNLOAD_ALL ->
                        MenuItem(if (step.type == StepType.DOWNLOAD_ALL) "Choose file types…" else "Edit / use a column…") { close(); onEditValue() }
                    else -> Unit
                }
                if (step.type != StepType.END_LOOP && step.type != StepType.OPEN) {
                    MenuItem(if (step.optional) "Required (stop if it's missing)" else "Optional (skip if it's not there)") {
                        close(); onChange(step.copy(optional = !step.optional))
                    }
                }
                HorizontalDivider()
                if (index > 0) MenuItem("Move up") { close(); onMove(-1) }
                if (!isLast) MenuItem("Move down") { close(); onMove(1) }
                MenuItem("Delete step") { close(); onDelete() }
            }
        }
    }
}

@Composable
private fun MenuItem(label: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, onClick = onClick)
}

@Composable
private fun ValueDialog(
    title: String,
    initial: String,
    columns: List<String>,
    secret: Boolean,
    numeric: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var v by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(
                    value = v,
                    onValueChange = { v = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text),
                )
                if (columns.isNotEmpty() && !numeric) {
                    Text(
                        "Fill from your list:",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        columns.forEach { c -> AssistChip(onClick = { v = "{{$c}}" }, label = { Text(c) }) }
                    }
                }
                if (secret) {
                    Text(
                        "Password fields aren't recorded. What you type here is kept only on this phone.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(v) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun KindsDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    val options = listOf(Category.VIDEO, Category.AUDIO, Category.IMAGE, Category.DOCUMENT, Category.ARCHIVE, Category.APP, Category.OTHER)
    var chosen by remember {
        mutableStateOf(initial.split(',').mapNotNull { k -> options.firstOrNull { it.name == k.trim() } }.toSet())
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Which files?") },
        text = {
            Column {
                Text("None ticked = every file.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                options.forEach { c ->
                    Row(
                        Modifier.fillMaxWidth().clickable { chosen = if (c in chosen) chosen - c else chosen + c },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = c in chosen, onCheckedChange = { chosen = if (c in chosen) chosen - c else chosen + c })
                        Icon(c.icon(), null, tint = c.tint(), modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(c.label)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(if (chosen.isEmpty()) "ALL" else chosen.joinToString(",") { it.name }) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PasteDialog(onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Paste your list") },
        text = {
            Column {
                Text(
                    "One link per line. Or paste a table copied from Excel / Sheets — the first row becomes the column names.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp).padding(top = 8.dp),
                    placeholder = { Text("https://…\nhttps://…") },
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) { Text("Use list") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
