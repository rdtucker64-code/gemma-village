package com.gemmavillage.app.shelf

import com.gemmavillage.core.bench.BenchRunResult
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class InstalledRecord(
    val modelId: String,
    val sha256: String,
    val sizeBytes: Long,
    val source: String,
    val installedAtEpochMs: Long,
    val verified: Boolean = true,
)

@Serializable
data class ShelfPersisted(
    val installed: Map<String, InstalledRecord> = emptyMap(),
    val benchRuns: List<BenchRunResult> = emptyList(),
    val wifiOnly: Boolean = true,
)

/** Small local JSON store for shelf records and bench results. No network, no upload. */
class ShelfStore(private val file: File) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }
    private val lock = Any()

    fun load(): ShelfPersisted = synchronized(lock) {
        if (!file.isFile) return ShelfPersisted()
        try {
            json.decodeFromString(ShelfPersisted.serializer(), file.readText())
        } catch (t: Throwable) {
            // A corrupt shelf file must not block the app; model files on disk are scanned again.
            ShelfPersisted()
        }
    }

    fun save(state: ShelfPersisted) = synchronized(lock) {
        try {
            file.parentFile?.let { parent -> if (!parent.exists()) parent.mkdirs() }
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(ShelfPersisted.serializer(), state))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        } catch (t: Throwable) {
            // Storage errors are reported by the shelf UI through file checks; never crash here.
        }
    }
}
