package com.gemmavillage.app.shelf

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.StatFs
import com.gemmavillage.core.bench.BenchRunResult
import com.gemmavillage.core.download.DownloadControl
import com.gemmavillage.core.download.DownloadOutcome
import com.gemmavillage.core.download.ModelDownloader
import com.gemmavillage.core.model.ImportOutcome
import com.gemmavillage.core.model.ModelCatalog
import com.gemmavillage.core.model.ModelEntry
import com.gemmavillage.core.model.ModelImporter
import com.gemmavillage.core.model.StorageRules
import com.gemmavillage.core.model.VerifyResult
import com.gemmavillage.core.model.verifyModelFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

enum class EntryStatus {
    NOT_INSTALLED,
    DOWNLOADING,
    PAUSED,
    VERIFYING,
    INSTALLED,
    ERROR,
}

data class ShelfEntryUi(
    val entry: ModelEntry,
    val status: EntryStatus,
    val downloadedBytes: Long = 0L,
    val verified: Boolean = false,
    val message: String? = null,
)

data class ShelfUiState(
    val entries: List<ShelfEntryUi> = emptyList(),
    val freeBytes: Long = 0L,
    val wifiOnly: Boolean = true,
    val benchRuns: List<BenchRunResult> = emptyList(),
)

/**
 * Owns the on-disk shelf: downloads, resume, import, delete, verify, and local bench records.
 * Every catalog entry, official, abliterated, or non-Gemma, goes through the same code here.
 */
class ShelfRepository(
    context: Context,
    val modelsDir: File,
    private val store: ShelfStore,
    private val downloader: ModelDownloader = ModelDownloader(),
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val controls = ConcurrentHashMap<String, DownloadControl>()
    private val lastPublishedBytes = ConcurrentHashMap<String, Long>()
    private val entryStates = ConcurrentHashMap<String, ShelfEntryUi>()
    private val installedRecords = ConcurrentHashMap<String, InstalledRecord>()
    private val benchRuns = CopyOnWriteArrayList<BenchRunResult>()

    @Volatile
    private var wifiOnly: Boolean = true

    private val _state = MutableStateFlow(ShelfUiState())
    val state: StateFlow<ShelfUiState> = _state.asStateFlow()

    init {
        if (!modelsDir.exists()) modelsDir.mkdirs()
        val saved = store.load()
        installedRecords.putAll(saved.installed)
        benchRuns.addAll(saved.benchRuns)
        wifiOnly = saved.wifiOnly
        scanDisk()
        publish()
    }

    fun fileFor(entry: ModelEntry): File = File(modelsDir, "${entry.id}.litertlm")

    /** Returns the model file only when it exists with the pinned byte size. */
    fun installedFile(id: String): File? {
        val entry = ModelCatalog.byId(id) ?: return null
        val file = fileFor(entry)
        return if (file.isFile && file.length() == entry.sizeBytes) file else null
    }

    fun download(id: String) {
        val entry = ModelCatalog.byId(id) ?: return
        val current = entryStates[id] ?: return
        if (current.status == EntryStatus.DOWNLOADING || current.status == EntryStatus.VERIFYING) return

        if (entry.importOnly) {
            entryStates[id] = current.copy(
                status = EntryStatus.ERROR,
                message = "Licence-gated entry. Use the Licence page and Import file.",
            )
            publish()
            return
        }

        val networkProblem = networkProblem()
        if (networkProblem != null) {
            entryStates[id] = current.copy(status = EntryStatus.ERROR, message = networkProblem)
            publish()
            return
        }

        val target = fileFor(entry)
        val existing = if (target.isFile) target.length() else 0L
        val free = freeBytes()
        if (existing == 0L && !StorageRules.canStore(entry, free)) {
            entryStates[id] = current.copy(
                status = EntryStatus.ERROR,
                message = "Not enough free space. Need ${gb(StorageRules.requiredBytes(entry))} " +
                    "(file plus 1 GB headroom); ${gb(free)} free.",
            )
            publish()
            return
        }

        val control = DownloadControl()
        controls[id] = control
        lastPublishedBytes[id] = existing
        entryStates[id] = ShelfEntryUi(
            entry = entry,
            status = EntryStatus.DOWNLOADING,
            downloadedBytes = existing,
            verified = false,
            message = null,
        )
        publish()

        scope.launch {
            val outcome = downloader.download(entry, target, control) { done, _ ->
                val ui = entryStates[id]
                if (ui != null && ui.status == EntryStatus.DOWNLOADING) {
                    entryStates[id] = ui.copy(downloadedBytes = done)
                    val last = lastPublishedBytes[id] ?: 0L
                    if (done == entry.sizeBytes || done - last >= PROGRESS_STEP_BYTES || done < last) {
                        lastPublishedBytes[id] = done
                        publish()
                    }
                }
            }
            controls.remove(id, control)
            lastPublishedBytes.remove(id)

            when (outcome) {
                is DownloadOutcome.Completed -> {
                    installedRecords[id] = InstalledRecord(
                        modelId = id,
                        sha256 = entry.sha256,
                        sizeBytes = entry.sizeBytes,
                        source = "download",
                        installedAtEpochMs = System.currentTimeMillis(),
                        verified = true,
                    )
                    entryStates[id] = ShelfEntryUi(entry, EntryStatus.INSTALLED, entry.sizeBytes, verified = true)
                    persist()
                }
                is DownloadOutcome.Paused -> {
                    entryStates[id] = ShelfEntryUi(
                        entry = entry,
                        status = EntryStatus.PAUSED,
                        downloadedBytes = outcome.bytes,
                        verified = false,
                        message = "Paused. Resume to continue from ${gb(outcome.bytes)}.",
                    )
                }
                DownloadOutcome.Cancelled -> {
                    installedRecords.remove(id)
                    entryStates[id] = ShelfEntryUi(entry, EntryStatus.NOT_INSTALLED)
                    persist()
                }
                is DownloadOutcome.Failed -> {
                    val remaining = if (target.isFile) target.length() else 0L
                    val resumable = remaining in 1 until entry.sizeBytes
                    entryStates[id] = ShelfEntryUi(
                        entry = entry,
                        status = if (resumable) EntryStatus.PAUSED else EntryStatus.ERROR,
                        downloadedBytes = remaining,
                        verified = false,
                        message = outcome.message,
                    )
                }
            }
            publish()
        }
    }

    fun pause(id: String) {
        controls[id]?.pause()
    }

    fun cancel(id: String) {
        val control = controls[id]
        if (control != null) {
            control.cancel()
            return
        }
        val entry = ModelCatalog.byId(id) ?: return
        val ui = entryStates[id] ?: return
        if (ui.status == EntryStatus.INSTALLED) return
        val target = fileFor(entry)
        if (target.isFile) target.delete()
        installedRecords.remove(id)
        entryStates[id] = if (entry.importOnly) {
            ShelfEntryUi(
                entry = entry,
                status = EntryStatus.NOT_INSTALLED,
                message = "Licence-gated. Accept the licence on Hugging Face, download the file, then import it.",
            )
        } else {
            ShelfEntryUi(entry, EntryStatus.NOT_INSTALLED)
        }
        persist()
        publish()
    }

    fun delete(id: String) {
        val entry = ModelCatalog.byId(id) ?: return
        controls[id]?.cancel()
        controls.remove(id)
        fileFor(entry).delete()
        installedRecords.remove(id)
        entryStates[id] = defaultState(entry)
        persist()
        publish()
    }

    fun verify(id: String) {
        val entry = ModelCatalog.byId(id) ?: return
        val current = entryStates[id] ?: return
        if (current.status == EntryStatus.DOWNLOADING || current.status == EntryStatus.VERIFYING) return
        val target = fileFor(entry)
        entryStates[id] = ShelfEntryUi(entry, EntryStatus.VERIFYING, downloadedBytes = 0L, message = "Checking SHA-256…")
        publish()

        scope.launch {
            var lastPercent = -1
            val check = verifyModelFile(target, entry) { hashed ->
                val percent = ((hashed * 100) / entry.sizeBytes.coerceAtLeast(1)).toInt()
                if (percent != lastPercent && percent % 5 == 0) {
                    lastPercent = percent
                    entryStates[id] = ShelfEntryUi(
                        entry = entry,
                        status = EntryStatus.VERIFYING,
                        message = "Checking SHA-256… $percent%",
                    )
                    publish()
                }
            }
            when (check) {
                is VerifyResult.Ok -> {
                    installedRecords[id] = InstalledRecord(
                        modelId = id,
                        sha256 = entry.sha256,
                        sizeBytes = entry.sizeBytes,
                        source = "verify",
                        installedAtEpochMs = System.currentTimeMillis(),
                        verified = true,
                    )
                    entryStates[id] = ShelfEntryUi(entry, EntryStatus.INSTALLED, entry.sizeBytes, verified = true)
                    persist()
                }
                is VerifyResult.Missing -> {
                    installedRecords.remove(id)
                    entryStates[id] = defaultState(entry).copy(message = "File is missing. Download or import it again.")
                    persist()
                }
                is VerifyResult.SizeMismatch -> {
                    installedRecords.remove(id)
                    target.delete()
                    entryStates[id] = ShelfEntryUi(
                        entry = entry,
                        status = EntryStatus.ERROR,
                        message = "Size mismatch: expected ${check.expected} bytes, got ${check.actual}. The bad file was removed.",
                    )
                    persist()
                }
                is VerifyResult.HashMismatch -> {
                    installedRecords.remove(id)
                    target.delete()
                    entryStates[id] = ShelfEntryUi(
                        entry = entry,
                        status = EntryStatus.ERROR,
                        message = "SHA-256 mismatch. The bad file was removed. Expected ${check.expected.take(12)}…, got ${check.actual.take(12)}…",
                    )
                    persist()
                }
            }
            publish()
        }
    }

    fun importFromUri(id: String, uri: Uri) {
        val entry = ModelCatalog.byId(id) ?: return
        val current = entryStates[id] ?: return
        if (current.status == EntryStatus.DOWNLOADING || current.status == EntryStatus.VERIFYING) return

        entryStates[id] = ShelfEntryUi(entry, EntryStatus.VERIFYING, message = "Copying the selected file…")
        publish()

        scope.launch {
            val staging = File(appContext.cacheDir, "import_${entry.id}.part")
            try {
                staging.delete()
                val input = appContext.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Cannot open the selected file.")
                input.use { source ->
                    staging.outputStream().use { out -> source.copyTo(out, 1024 * 1024) }
                }
                if (staging.length() > entry.sizeBytes) {
                    entryStates[id] = ShelfEntryUi(
                        entry = entry,
                        status = EntryStatus.ERROR,
                        message = "Selected file is larger than the pinned size (${entry.sizeBytes} bytes). Nothing was imported.",
                    )
                    publish()
                    return@launch
                }
                entryStates[id] = ShelfEntryUi(
                    entry = entry,
                    status = EntryStatus.VERIFYING,
                    downloadedBytes = staging.length(),
                    message = "Checking SHA-256…",
                )
                publish()

                var lastPercent = -1
                val outcome = ModelImporter.importFile(entry, staging, fileFor(entry)) { hashed ->
                    val percent = ((hashed * 100) / entry.sizeBytes.coerceAtLeast(1)).toInt()
                    if (percent != lastPercent && percent % 10 == 0) {
                        lastPercent = percent
                        entryStates[id] = ShelfEntryUi(
                            entry = entry,
                            status = EntryStatus.VERIFYING,
                            message = "Checking SHA-256… $percent%",
                        )
                        publish()
                    }
                }
                when (outcome) {
                    is ImportOutcome.Completed -> {
                        installedRecords[id] = InstalledRecord(
                            modelId = id,
                            sha256 = entry.sha256,
                            sizeBytes = entry.sizeBytes,
                            source = "import",
                            installedAtEpochMs = System.currentTimeMillis(),
                            verified = true,
                        )
                        entryStates[id] = ShelfEntryUi(entry, EntryStatus.INSTALLED, entry.sizeBytes, verified = true)
                        persist()
                    }
                    is ImportOutcome.Failed -> {
                        entryStates[id] = defaultState(entry).copy(message = outcome.message)
                    }
                }
            } catch (t: Throwable) {
                entryStates[id] = defaultState(entry).copy(
                    message = "Import failed: ${t.message ?: t.javaClass.simpleName}",
                )
            } finally {
                staging.delete()
                publish()
            }
        }
    }

    fun setWifiOnly(value: Boolean) {
        wifiOnly = value
        persist()
        publish()
    }

    fun recordBenchRuns(runs: List<BenchRunResult>) {
        if (runs.isEmpty()) return
        benchRuns.addAll(0, runs)
        persist()
        publish()
    }

    fun clearBenchRuns() {
        benchRuns.clear()
        persist()
        publish()
    }

    private fun defaultState(entry: ModelEntry): ShelfEntryUi = if (entry.importOnly) {
        ShelfEntryUi(
            entry = entry,
            status = EntryStatus.NOT_INSTALLED,
            message = "Licence-gated. Accept the licence on Hugging Face, download the file, then import it.",
        )
    } else {
        ShelfEntryUi(entry, EntryStatus.NOT_INSTALLED)
    }

    private fun scanDisk() {
        for (entry in ModelCatalog.entries) {
            val file = fileFor(entry)
            val record = installedRecords[entry.id]
            val state = when {
                file.isFile && file.length() == entry.sizeBytes -> {
                    val verified = record != null && record.sha256 == entry.sha256 && record.verified
                    ShelfEntryUi(
                        entry = entry,
                        status = EntryStatus.INSTALLED,
                        downloadedBytes = entry.sizeBytes,
                        verified = verified,
                        message = if (verified) null else "Size matches. Press Verify to check SHA-256.",
                    )
                }
                file.isFile && file.length() in 1 until entry.sizeBytes -> ShelfEntryUi(
                    entry = entry,
                    status = EntryStatus.PAUSED,
                    downloadedBytes = file.length(),
                    verified = false,
                    message = "Partial file on disk. Resume to continue, or Cancel to remove it.",
                )
                file.isFile && file.length() > entry.sizeBytes -> ShelfEntryUi(
                    entry = entry,
                    status = EntryStatus.ERROR,
                    downloadedBytes = file.length(),
                    verified = false,
                    message = "File is larger than the pinned size. Delete it and download or import again.",
                )
                else -> defaultState(entry)
            }
            entryStates[entry.id] = state
        }
    }

    private fun freeBytes(): Long = runCatching { StatFs(modelsDir.absolutePath).availableBytes }.getOrDefault(0L)

    private fun publish() {
        _state.value = ShelfUiState(
            entries = ModelCatalog.entries.map { entry ->
                entryStates[entry.id] ?: defaultState(entry)
            },
            freeBytes = freeBytes(),
            wifiOnly = wifiOnly,
            benchRuns = benchRuns.sortedByDescending { it.startedAtEpochMs },
        )
    }

    private fun persist() {
        store.save(
            ShelfPersisted(
                installed = installedRecords.toMap(),
                benchRuns = benchRuns.toList(),
                wifiOnly = wifiOnly,
            ),
        )
    }

    private fun networkProblem(): String? {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return "No network connection. Connect to Wi-Fi and try again."
            val caps = cm.getNetworkCapabilities(network)
                ?: return "No network connection. Connect to Wi-Fi and try again."
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return "This network has no internet access."
            }
            val metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            if (wifiOnly && metered) {
                return "Wi-Fi only is on. Connect to Wi-Fi, or turn off Wi-Fi only to use mobile data."
            }
            null
        } catch (t: Throwable) {
            "Cannot check the network: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun gb(bytes: Long): String = String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)

    companion object {
        private const val PROGRESS_STEP_BYTES = 4L * 1024L * 1024L
    }
}
