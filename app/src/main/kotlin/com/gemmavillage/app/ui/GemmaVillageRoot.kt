package com.gemmavillage.app.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gemmavillage.app.AppContainer
import com.gemmavillage.app.BuildConfig
import com.gemmavillage.app.shelf.EntryStatus
import com.gemmavillage.app.shelf.ShelfEntryUi
import com.gemmavillage.app.shelf.ShelfRepository
import com.gemmavillage.app.shelf.ShelfUiState
import com.gemmavillage.core.bench.ActionFormat
import com.gemmavillage.core.bench.BenchRunResult
import com.gemmavillage.core.model.ModelCatalog
import com.gemmavillage.core.model.ModelEntry
import com.gemmavillage.core.model.ModelVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun GemmaVillageTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Color(0xFF2E6B4F),
            onPrimary = Color.White,
            secondary = Color(0xFF52634F),
            background = Color(0xFFF7F5EF),
            surface = Color(0xFFFFFBF4),
            surfaceVariant = Color(0xFFE7E4DA),
            onSurfaceVariant = Color(0xFF46483F),
            error = Color(0xFFB3261E),
        ),
        content = content,
    )
}

@Composable
fun GemmaVillageRoot(container: AppContainer) {
    val shelfState by container.shelf.state.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var testMode by rememberSaveable { mutableStateOf(false) }
    val effectiveTestMode = testMode && container.testWorld != null

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
                Text(
                    "Gemma Village",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "Model shelf · bench · Phase 1 slice",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TabButton("Shelf", tab == 0, { tab = 0 }, Modifier.weight(1f))
                TabButton("Bench", tab == 1, { tab = 1 }, Modifier.weight(1f))
                TabButton("World", tab == 2, { tab = 2 }, Modifier.weight(1f))
                TabButton("Observer", tab == 3, { tab = 3 }, Modifier.weight(1f))
            }
            when (tab) {
                0 -> ShelfScreen(container, shelfState)
                1 -> BenchScreen(container, shelfState)
                2 -> WorldScreen(container, container.coordinatorFor(effectiveTestMode), effectiveTestMode) { testMode = it }
                else -> ObserverScreen(container, container.coordinatorFor(effectiveTestMode), effectiveTestMode) { testMode = it }
            }
        }
    }
}

@Composable
private fun TabButton(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val padding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
    val text: @Composable () -> Unit = {
        Text(
            label,
            maxLines = 1,
            softWrap = false,
            fontSize = 12.sp,
            style = MaterialTheme.typography.labelMedium,
        )
    }
    if (selected) {
        Button(onClick = onClick, modifier = modifier, contentPadding = padding) { text() }
    } else {
        OutlinedButton(onClick = onClick, modifier = modifier, contentPadding = padding) { text() }
    }
}

@Composable
private fun FormatButton(
    label: String,
    value: String,
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    if (selected == value) {
        Button(onClick = { onSelect(value) }, enabled = enabled) { Text(label) }
    } else {
        OutlinedButton(onClick = { onSelect(value) }, enabled = enabled) { Text(label) }
    }
}

// ---------------------------------------------------------------------------------------------
// Model Shelf
// ---------------------------------------------------------------------------------------------

@Composable
private fun ShelfScreen(container: AppContainer, state: ShelfUiState) {
    val context = LocalContext.current
    val shelf = container.shelf
    var pendingImportId by remember { mutableStateOf<String?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = pendingImportId
        pendingImportId = null
        if (uri != null && id != null) shelf.importFromUri(id, uri)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Storage and rules", fontWeight = FontWeight.SemiBold)
                    Text(
                        "Free: ${formatBytes(state.freeBytes)}. Each download needs the file size plus 1 GB headroom. " +
                            "Every entry, official, abliterated, or non-Gemma, uses the same SHA-256 and storage checks.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = state.wifiOnly,
                            onCheckedChange = { shelf.setWifiOnly(it) },
                        )
                        Text("Wi-Fi only (default)", style = MaterialTheme.typography.bodySmall)
                    }
                    Text(
                        "Models stay in app-private storage and are never in git. A hash mismatch deletes the bad file.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        items(state.entries) { ui ->
            ShelfEntryCard(
                ui = ui,
                shelf = shelf,
                context = context,
                onImport = { id ->
                    pendingImportId = id
                    importLauncher.launch(arrayOf("*/*"))
                },
            )
        }
        item {
            Text(
                "The 64×64 playable slice is on the World tab. Download the baseline model " +
                    "(Gemma 4 E2B IT — Abliterated) first; downloads, hashes, and the bench stay on this phone.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ShelfEntryCard(
    ui: ShelfEntryUi,
    shelf: ShelfRepository,
    context: Context,
    onImport: (String) -> Unit,
) {
    val entry = ui.entry
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    entry.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = variantColor(entry.variant),
                    shape = MaterialTheme.shapes.small,
                ) {
                    Text(
                        variantLabel(entry),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                    )
                }
            }
            Text(
                "${entry.family.label} · ${entry.variant.label} · ${formatBytes(entry.sizeBytes)} · " +
                    entry.backends.joinToString("/") { it.label },
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
            )
            Text(
                "${entry.licenseName} · ${entry.quantization}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(entry.note, style = MaterialTheme.typography.bodySmall)
            Text(
                statusLabel(ui),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (ui.status == EntryStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
            if (ui.status == EntryStatus.DOWNLOADING || ui.status == EntryStatus.PAUSED) {
                val progress = (ui.downloadedBytes.toFloat() / entry.sizeBytes.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Text(
                    "${formatBytes(ui.downloadedBytes)} / ${formatBytes(entry.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (ui.status == EntryStatus.VERIFYING) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            ui.message?.let { message ->
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ui.status == EntryStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    entry.importOnly && ui.status != EntryStatus.INSTALLED -> {
                        OutlinedButton(onClick = { openUrl(context, entry.pageUrl) }) { Text("Licence page") }
                        Button(onClick = { onImport(entry.id) }) { Text("Import file") }
                    }
                    ui.status == EntryStatus.NOT_INSTALLED || ui.status == EntryStatus.ERROR -> {
                        Button(onClick = { shelf.download(entry.id) }) {
                            Text(if (ui.status == EntryStatus.ERROR) "Retry download" else "Download")
                        }
                        OutlinedButton(onClick = { onImport(entry.id) }) { Text("Import file") }
                    }
                    ui.status == EntryStatus.DOWNLOADING -> {
                        OutlinedButton(onClick = { shelf.pause(entry.id) }) { Text("Pause") }
                        OutlinedButton(onClick = { shelf.cancel(entry.id) }) { Text("Cancel") }
                    }
                    ui.status == EntryStatus.PAUSED -> {
                        Button(onClick = { shelf.download(entry.id) }) { Text("Resume") }
                        OutlinedButton(onClick = { shelf.cancel(entry.id) }) { Text("Cancel") }
                    }
                    ui.status == EntryStatus.INSTALLED -> {
                        OutlinedButton(onClick = { shelf.verify(entry.id) }) { Text("Verify") }
                        OutlinedButton(onClick = { shelf.delete(entry.id) }) { Text("Delete") }
                    }
                    ui.status == EntryStatus.VERIFYING -> Unit
                }
            }
        }
    }
}

private fun statusLabel(ui: ShelfEntryUi): String = when (ui.status) {
    EntryStatus.NOT_INSTALLED -> if (ui.entry.importOnly) "Licence-gated · not installed" else "Not downloaded"
    EntryStatus.DOWNLOADING -> "Downloading…"
    EntryStatus.PAUSED -> "Paused"
    EntryStatus.VERIFYING -> "Verifying…"
    EntryStatus.INSTALLED -> if (ui.verified) "Installed · SHA-256 verified" else "Installed · SHA-256 not verified yet"
    EntryStatus.ERROR -> "Error"
}

private fun variantLabel(entry: ModelEntry): String = when {
    entry.variant == ModelVariant.ABLITERATED -> "ABLITERATED"
    entry.family.name == "GEMMA" && entry.variant == ModelVariant.OFFICIAL -> "OFFICIAL GEMMA"
    else -> entry.family.label.uppercase(Locale.US)
}

private fun variantColor(variant: ModelVariant): Color = when (variant) {
    ModelVariant.OFFICIAL -> Color(0xFF2E6B4F)
    ModelVariant.ABLITERATED -> Color(0xFF6A3D9A)
    ModelVariant.OTHER -> Color(0xFF2B5C8A)
}

// ---------------------------------------------------------------------------------------------
// Bench
// ---------------------------------------------------------------------------------------------

@Composable
private fun BenchScreen(container: AppContainer, state: ShelfUiState) {
    val installed = state.entries.filter { it.status == EntryStatus.INSTALLED }
    var demo by rememberSaveable { mutableStateOf(false) }
    val demoActive = BuildConfig.DEBUG && demo
    val candidates: List<ModelEntry> = if (demoActive) {
        state.entries.map { it.entry }
    } else {
        installed.map { it.entry }
    }

    var selectedId by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(candidates) {
        if (candidates.none { it.id == selectedId }) selectedId = candidates.firstOrNull()?.id ?: ""
    }
    val selected = candidates.firstOrNull { it.id == selectedId }

    var backendName by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(selected?.id) {
        if (selected != null && selected.backends.none { it.name == backendName }) {
            backendName = selected.backends.first().name
        }
    }
    val backend = selected?.backends?.firstOrNull { it.name == backendName } ?: selected?.backends?.firstOrNull()

    var formatChoice by rememberSaveable { mutableStateOf("BOTH") }
    var showPicker by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Action-format bench", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(
                        "42 fixed cases. Native runs with manual tool execution; text runs use one \"verb key=value\" line. " +
                            "Each case starts a fresh conversation. Results stay on this phone.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (BuildConfig.DEBUG) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Switch(checked = demo, onCheckedChange = { demo = it; error = null }, enabled = !running)
                            Text("  Demo with fake model (debug only)", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (candidates.isEmpty()) {
                        Text(
                            "No model is installed. Download one on the Model Shelf tab" +
                                (if (BuildConfig.DEBUG) ", or turn on the debug demo." else "."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = { showPicker = true },
                        enabled = candidates.isNotEmpty() && !running,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Model: ${selected?.displayName ?: "none selected"}")
                    }
                    if (selected != null && backend != null) {
                        Text("Backend", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (option in selected.backends) {
                                if (option == backend) {
                                    Button(onClick = { backendName = option.name }, enabled = !running) { Text(option.label) }
                                } else {
                                    OutlinedButton(onClick = { backendName = option.name }, enabled = !running) { Text(option.label) }
                                }
                            }
                        }
                        Text("Action format", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FormatButton("Both", "BOTH", formatChoice, !running) { formatChoice = it }
                            FormatButton("Native", "NATIVE", formatChoice, !running) { formatChoice = it }
                            FormatButton("Text", "TEXT", formatChoice, !running) { formatChoice = it }
                        }
                    }
                    Button(
                        onClick = {
                            val model = selected ?: return@Button
                            val chosenBackend = backend ?: return@Button
                            running = true
                            error = null
                            progress = "Starting…"
                            val formats = when (formatChoice) {
                                "NATIVE" -> listOf(ActionFormat.NATIVE_TOOL_CALLS)
                                "TEXT" -> listOf(ActionFormat.TEXT_LINES)
                                else -> listOf(ActionFormat.NATIVE_TOOL_CALLS, ActionFormat.TEXT_LINES)
                            }
                            val file = if (demoActive) null else container.shelf.installedFile(model.id)
                            scope.launch {
                                try {
                                    val results = withContext(Dispatchers.IO) {
                                        container.bench.run(model, chosenBackend, formats, demoActive, file) { message ->
                                            mainHandler.post { progress = message }
                                        }
                                    }
                                    progress = "Done. ${results.size} result(s) saved on this phone."
                                } catch (t: Throwable) {
                                    error = "Bench failed: ${t.message ?: t.javaClass.simpleName}"
                                    progress = ""
                                } finally {
                                    running = false
                                }
                            }
                        },
                        enabled = !running && selected != null && backend != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (running) "Running…" else "Run bench")
                    }
                    if (progress.isNotBlank()) {
                        if (running) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(progress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    error?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (demoActive) {
                        Text(
                            "Demo uses the fake model. Memory, battery temperature, and thermal status still come from this phone, " +
                                "but they do not reflect real model work.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        val shown = state.benchRuns
        if (shown.isNotEmpty()) {
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Bench results (${shown.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { container.shelf.clearBenchRuns() }, enabled = !running) { Text("Clear") }
                }
            }
            items(shown) { result -> BenchResultCard(result) }
        } else {
            item {
                Text(
                    "No bench results yet. Download and install a model, or use the debug demo.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showPicker) {
        AlertDialog(
            onDismissRequest = { showPicker = false },
            title = { Text("Choose model") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (candidate in candidates) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedId = candidate.id
                                    showPicker = false
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = candidate.id == selectedId,
                                onClick = {
                                    selectedId = candidate.id
                                    showPicker = false
                                },
                            )
                            Column(Modifier.weight(1f)) {
                                Text(candidate.displayName, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "${candidate.family.label} · ${candidate.variant.label} · ${formatBytes(candidate.sizeBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showPicker = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun BenchResultCard(result: BenchRunResult) {
    val entry = ModelCatalog.byId(result.modelId)
    val formatLabel = ActionFormat.entries.firstOrNull { it.name == result.format }?.label ?: result.format
    val percent = String.format(Locale.US, "%.1f%%", result.validRate * 100.0)
    val tokenText = result.decodeTokensPerSecondAvg?.let { String.format(Locale.US, " · Decode %.1f tok/s", it) } ?: ""
    val loadText = result.loadTimeMs?.let { " · Load $it ms" } ?: ""
    val memory = result.peakMemoryKb?.let { formatBytes(it.toLong() * 1024L) } ?: "n/a"
    val battery = result.batteryTempC?.let { String.format(Locale.US, "%.1f°C", it) } ?: "n/a"

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(entry?.displayName ?: result.modelId, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                "${result.family} · ${result.variant} · $formatLabel · backend ${result.backend}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "Valid first actions: ${result.firstTryValid} / ${result.total} ($percent)",
                fontWeight = FontWeight.Medium,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "Wrong tool ${result.wrongTool} · Wrong args/target ${result.wrongArgument} · Parse failures ${result.parseFailures} · " +
                    "No action ${result.noAction} · Invalid calls ${result.invalidCalls} · Model errors ${result.modelErrors}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Avg turn ${result.averageTurnMs} ms · p95 ${result.p95TurnMs} ms$loadText$tokenText",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "Peak memory $memory · Battery $battery · Thermal ${result.thermalStatus ?: "n/a"}",
                style = MaterialTheme.typography.bodySmall,
            )
            if (result.notes.isNotBlank()) {
                Text(result.notes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Small helpers
// ---------------------------------------------------------------------------------------------

private fun openUrl(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
    bytes >= 1_000L -> String.format(Locale.US, "%.1f KB", bytes / 1_000.0)
    else -> "$bytes B"
}
