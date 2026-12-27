package com.gemmavillage.core.download

import com.gemmavillage.core.model.ModelEntry
import com.gemmavillage.core.model.VerifyResult
import com.gemmavillage.core.model.verifyModelFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

sealed interface DownloadOutcome {
    data class Completed(val file: File, val sha256: String) : DownloadOutcome
    data class Paused(val bytes: Long) : DownloadOutcome
    data object Cancelled : DownloadOutcome
    data class Failed(val message: String, val cause: Throwable? = null) : DownloadOutcome
}

/** Pause and cancel flags. One control belongs to one download run. */
class DownloadControl {
    @Volatile
    var pauseRequested: Boolean = false
        private set

    @Volatile
    var cancelRequested: Boolean = false
        private set

    fun pause() {
        pauseRequested = true
    }

    fun cancel() {
        cancelRequested = true
    }
}

/**
 * Resumable HTTPS downloader for pinned Hugging Face files.
 *
 * - Follows redirects by hand so the Range header survives the CDN hop.
 * - Keeps a partial file on pause or network failure so Resume can use an HTTP Range request.
 * - Deletes the file when the byte size or SHA-256 does not match the pinned entry.
 */
class ModelDownloader(
    private val connectTimeoutMs: Int = 30_000,
    private val readTimeoutMs: Int = 60_000,
    private val bufferSize: Int = 256 * 1024,
    private val maxRedirects: Int = 8,
    private val urlFor: (ModelEntry) -> String = { it.downloadUrl },
) {
    fun download(
        entry: ModelEntry,
        target: File,
        control: DownloadControl = DownloadControl(),
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): DownloadOutcome {
        target.parentFile?.let { parent -> if (!parent.exists() && !parent.mkdirs()) {
            return DownloadOutcome.Failed("Cannot create model folder: ${parent.absolutePath}")
        } }

        if (control.cancelRequested) return DownloadOutcome.Cancelled
        if (control.pauseRequested) {
            return DownloadOutcome.Paused(if (target.isFile) target.length() else 0L)
        }

        var existing = if (target.isFile) target.length() else 0L
        if (existing > entry.sizeBytes) {
            target.delete()
            existing = 0L
        }

        // A complete file on disk only needs verification. A bad one is removed and fetched again.
        if (existing == entry.sizeBytes) {
            onProgress(existing, entry.sizeBytes)
            when (val check = verifyModelFile(target, entry)) {
                is VerifyResult.Ok -> return DownloadOutcome.Completed(target, check.sha256)
                is VerifyResult.HashMismatch -> target.delete()
                is VerifyResult.SizeMismatch -> target.delete()
                is VerifyResult.Missing -> Unit
            }
            existing = 0L
        }

        var restarted = false
        while (true) {
            if (control.cancelRequested) return DownloadOutcome.Cancelled
            if (control.pauseRequested) return DownloadOutcome.Paused(if (target.isFile) target.length() else 0L)

            val connection: HttpURLConnection = try {
                openFollowingRedirects(urlFor(entry), if (existing > 0) existing else null)
            } catch (e: IOException) {
                return DownloadOutcome.Failed("Network error: ${e.message ?: e.javaClass.simpleName}", e)
            }

            try {
                val code = connection.responseCode
                when {
                    code == HttpURLConnection.HTTP_NOT_FOUND -> {
                        return DownloadOutcome.Failed(
                            "File not found at the pinned commit (HTTP 404). The repository may have moved.",
                        )
                    }
                    code == HttpURLConnection.HTTP_UNAUTHORIZED || code == HttpURLConnection.HTTP_FORBIDDEN -> {
                        return DownloadOutcome.Failed(
                            "Download denied (HTTP $code). This file needs a Hugging Face licence sign-in. " +
                                "Accept the licence on the model page, download the pinned file, then use Import.",
                        )
                    }
                    code == 416 -> {
                        // Range not satisfiable. If a partial file caused it, drop it and restart once.
                        if (existing > 0 && !restarted) {
                            target.delete()
                            existing = 0L
                            restarted = true
                            continue
                        }
                        return DownloadOutcome.Failed("The server rejected the resume request (HTTP 416).")
                    }
                    code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL -> {
                        return DownloadOutcome.Failed("Download failed with HTTP $code.")
                    }
                }

                val append = code == HttpURLConnection.HTTP_PARTIAL && existing > 0
                if (!append) existing = 0L

                var written = existing
                var stop: String? = null
                try {
                    connection.inputStream.use { input ->
                        FileOutputStream(target, append).use { output ->
                            val buffer = ByteArray(bufferSize)
                            loop@ while (true) {
                                if (control.cancelRequested) {
                                    stop = "cancel"
                                    break@loop
                                }
                                if (control.pauseRequested) {
                                    stop = "pause"
                                    break@loop
                                }
                                val read = input.read(buffer)
                                if (read < 0) break@loop
                                output.write(buffer, 0, read)
                                written += read
                                if (written > entry.sizeBytes) {
                                    stop = "oversize"
                                    break@loop
                                }
                                onProgress(written, entry.sizeBytes)
                            }
                        }
                    }
                } catch (e: IOException) {
                    if (control.cancelRequested) {
                        target.delete()
                        return DownloadOutcome.Cancelled
                    }
                    return DownloadOutcome.Failed(
                        "Network error after ${if (target.isFile) target.length() else 0L} of " +
                            "${entry.sizeBytes} bytes. Resume to continue. (${e.message ?: e.javaClass.simpleName})",
                        e,
                    )
                }

                when (stop) {
                    "cancel" -> {
                        target.delete()
                        return DownloadOutcome.Cancelled
                    }
                    "pause" -> return DownloadOutcome.Paused(if (target.isFile) target.length() else 0L)
                    "oversize" -> {
                        target.delete()
                        return DownloadOutcome.Failed(
                            "The server sent more data than the pinned size (${entry.sizeBytes} bytes). The file was removed.",
                        )
                    }
                }

                val actualSize = if (target.isFile) target.length() else 0L
                if (actualSize != entry.sizeBytes) {
                    return DownloadOutcome.Failed(
                        "Download incomplete: got $actualSize of ${entry.sizeBytes} bytes. Resume to continue.",
                    )
                }

                return when (val check = verifyModelFile(target, entry)) {
                    is VerifyResult.Ok -> DownloadOutcome.Completed(target, check.sha256)
                    is VerifyResult.HashMismatch -> {
                        target.delete()
                        DownloadOutcome.Failed(
                            "SHA-256 mismatch. The downloaded file was deleted. Expected ${check.expected}, got ${check.actual}.",
                        )
                    }
                    is VerifyResult.SizeMismatch -> {
                        target.delete()
                        DownloadOutcome.Failed(
                            "Size mismatch after download (expected ${check.expected}, got ${check.actual}). The file was deleted.",
                        )
                    }
                    is VerifyResult.Missing -> DownloadOutcome.Failed("The downloaded file disappeared before it could be checked.")
                }
            } catch (e: IOException) {
                return DownloadOutcome.Failed("Network error: ${e.message ?: e.javaClass.simpleName}", e)
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun openFollowingRedirects(url: String, rangeStart: Long?): HttpURLConnection {
        var current = URI(url).toURL()
        for (hop in 0..maxRedirects) {
            val connection = (current.openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                requestMethod = "GET"
                setRequestProperty("User-Agent", "GemmaVillage/0.1 (Android model shelf)")
                setRequestProperty("Accept-Encoding", "identity")
                if (rangeStart != null && rangeStart > 0) {
                    setRequestProperty("Range", "bytes=$rangeStart-")
                }
            }
            connection.connect()
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) {
                    throw IOException("Redirect $code without a Location header")
                }
                current = current.toURI().resolve(location).toURL()
                if (hop == maxRedirects) throw IOException("Too many redirects")
                continue
            }
            return connection
        }
        throw IOException("Too many redirects")
    }
}
