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

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
                Text(
                    "Gemma Village",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    "Model shelf · sandbox world",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TabButton("Shelf", tab == 0, { tab = 0 }, Modifier.weight(1f))
                TabButton("World", tab == 1, { tab = 1 }, Modifier.weight(1f))
                TabButton("Observer", tab == 2, { tab = 2 }, Modifier.weight(1f))
            }
            when (tab) {
                0 -> ShelfScreen(container, shelfState)
                1 -> WorldScreen(container, container.sandboxWorld)
                else -> ObserverScreen(container, container.sandboxWorld)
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
                "The 64×64 sandbox slice is on the World tab. Download the baseline model " +
                    "(Gemma 4 E2B IT — Abliterated) first; downloads and hashes stay on this phone.",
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
