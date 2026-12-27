package com.gemmavillage.app.world

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.gemmavillage.core.turn.RunLogExporter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Writes the plain-text run log (UTF-8 with BOM) and the world backup, then opens the share sheet. */
object RunLogShare {
    fun writeExport(context: Context, worldId: String, text: String): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "${worldId}_run_$stamp.txt")
        val withBom = if (text.startsWith(RunLogExporter.BOM)) text else RunLogExporter.BOM + text
        file.writeText(withBom, Charsets.UTF_8)
        return file
    }

    /** Writes one off-device world backup JSON file (plain UTF-8, no BOM). */
    fun writeBackup(context: Context, worldId: String, json: String): File {
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val file = File(dir, "${worldId}_backup_$stamp.json")
        file.writeText(json, Charsets.UTF_8)
        return file
    }

    fun share(context: Context, file: File) = share(context, file, "text/plain", "Share run log")

    fun shareBackup(context: Context, file: File) = share(context, file, "application/json", "Share world backup")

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
