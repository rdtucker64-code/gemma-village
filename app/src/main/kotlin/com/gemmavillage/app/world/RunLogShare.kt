package com.gemmavillage.app.world

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.gemmavillage.core.turn.RunLogExporter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Where a direct save landed, with the path/filename shown in the observer UI. */
data class SavedExport(
    val fileName: String,
    val displayPath: String,
    val storageNote: String,
)

/**
 * Writes the plain-text run log (UTF-8 with BOM) and the world backup. Files can be saved
 * directly to the phone's Downloads folder through MediaStore (no broad storage permission),
 * or written to the app cache for the separate share action.
 */
object RunLogShare {
    private const val DOWNLOAD_SUBDIR = "GemmaVillage"

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    fun writeExport(context: Context, worldId: String, text: String): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "${worldId}_run_${stamp()}.txt")
        file.writeText(withBom(text), Charsets.UTF_8)
        return file
    }

    /** Writes one off-device world backup JSON file (plain UTF-8, no BOM) to app cache for sharing. */
    fun writeBackup(context: Context, worldId: String, json: String): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "${worldId}_backup_${stamp()}.json")
        file.writeText(json, Charsets.UTF_8)
        return file
    }

    /** Saves the run log directly to Downloads (MediaStore on Android 10+). Same filename pattern. */
    fun saveExport(context: Context, worldId: String, text: String): SavedExport =
        saveToDownloads(
            context = context,
            fileName = "${worldId}_run_${stamp()}.txt",
            mime = "text/plain",
            bytes = withBom(text).toByteArray(Charsets.UTF_8),
        )

    /** Saves the world backup directly to Downloads (MediaStore on Android 10+). Same filename pattern. */
    fun saveBackup(context: Context, worldId: String, json: String): SavedExport =
        saveToDownloads(
            context = context,
            fileName = "${worldId}_backup_${stamp()}.json",
            mime = "application/json",
            bytes = json.toByteArray(Charsets.UTF_8),
        )

    fun share(context: Context, file: File) = share(context, file, "text/plain", "Share run log")

    fun shareBackup(context: Context, file: File) = share(context, file, "application/json", "Share world backup")

    private fun withBom(text: String): String =
        if (text.startsWith(RunLogExporter.BOM)) text else RunLogExporter.BOM + text

    private fun saveToDownloads(context: Context, fileName: String, mime: String, bytes: ByteArray): SavedExport {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOAD_SUBDIR")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(collection, values)
                ?: error("Could not create $fileName in Downloads.")
            try {
                resolver.openOutputStream(uri)?.use { output -> output.write(bytes) }
                    ?: error("Could not open $fileName in Downloads for writing.")
                val finish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, finish, null, null)
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw t
            }
            val savedName = queryDisplayName(context, uri) ?: fileName
            return SavedExport(
                fileName = savedName,
                displayPath = "${Environment.DIRECTORY_DOWNLOADS}/$DOWNLOAD_SUBDIR/$savedName",
                storageNote = "MediaStore Downloads (${uri})",
            )
        }
        // Android 8-9: no broad storage permission. Save in the app-specific Downloads folder.
        val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val dir = File(base, DOWNLOAD_SUBDIR).apply { mkdirs() }
        val file = File(dir, fileName)
        file.writeBytes(bytes)
        return SavedExport(
            fileName = file.name,
            displayPath = file.absolutePath,
            storageNote = "app-specific Downloads folder (no storage permission)",
        )
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? =
        runCatching {
            context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()

    private fun share(context: Context, file: File, mime: String, title: String) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, title))
    }
}
