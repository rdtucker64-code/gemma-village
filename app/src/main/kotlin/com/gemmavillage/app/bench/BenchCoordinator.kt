package com.gemmavillage.app.bench

import android.content.Context
import com.gemmavillage.core.bench.ActionFormat
import com.gemmavillage.core.bench.BenchCases
import com.gemmavillage.core.bench.BenchModelDescriptor
import com.gemmavillage.core.bench.BenchRunResult
import com.gemmavillage.core.bench.BenchRunner
import com.gemmavillage.core.bench.FakeBenchModel
import com.gemmavillage.core.model.BackendKind
import com.gemmavillage.core.model.ModelEntry
import java.io.File

/**
 * Runs the bench for one shelf entry, one backend, and one or both action formats.
 * A real run loads one LiteRT-LM engine, reuses it for both formats, and closes it at the end.
 */
class BenchCoordinator(
    private val context: Context,
    private val modelsDir: File,
    private val metrics: DeviceMetrics,
    private val onRecord: (List<BenchRunResult>) -> Unit,
) {
    fun run(
        entry: ModelEntry,
        backend: BackendKind,
        formats: List<ActionFormat>,
        fake: Boolean,
        modelFile: File?,
        onProgress: (String) -> Unit,
    ): List<BenchRunResult> {
        val results = mutableListOf<BenchRunResult>()

        if (fake) {
            for (format in formats) {
                onProgress("Fake model: ${format.label} …")
                val model = FakeBenchModel(
                    BenchModelDescriptor(entry.id, entry.family.name, entry.variant.name, backend.name),
                )
                val result = BenchRunner(model).run(format) { done, _ ->
                    onProgress("Fake model: ${format.label} $done/${BenchCases.ALL.size}")
                }
                results += result.copy(
                    notes = "Fake model demo. No model file was loaded.",
                    loadTimeMs = null,
                    peakMemoryKb = metrics.peakMemoryKb(),
                    batteryTempC = metrics.batteryTempC(),
                    thermalStatus = metrics.thermalStatus(),
                )
            }
            onRecord(results)
            return results
        }

        val file = modelFile ?: error("No installed file for ${entry.displayName}.")
        val cacheDir = File(context.cacheDir, "litertlm").apply { mkdirs() }
        val model = LitertBenchModel(entry, file.absolutePath, backend, cacheDir)
        try {
            onProgress("Loading ${entry.displayName} on ${backend.label} …")
            model.load()
            for (format in formats) {
                onProgress("${entry.displayName}: ${format.label} …")
                val result = BenchRunner(model).run(format) { done, _ ->
                    onProgress("${entry.displayName}: ${format.label} $done/${BenchCases.ALL.size}")
                }.copy(
                    loadTimeMs = model.loadTimeMs,
                    peakMemoryKb = metrics.peakMemoryKb(),
                    batteryTempC = metrics.batteryTempC(),
                    thermalStatus = metrics.thermalStatus(),
                    notes = "Real model run. Backend ${backend.label}; file ${entry.fileName} @ ${entry.commit.take(7)}.",
                )
                results += result
            }
        } finally {
            model.close()
        }
        onRecord(results)
        return results
    }
}
