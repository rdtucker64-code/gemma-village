package com.gemmavillage.core.model

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** Storage and verification helpers shared by downloads, imports, and shelf checks. */
object StorageRules {
    /** Extra room required beyond the file itself so a download cannot fill the phone. */
    const val HEADROOM_BYTES: Long = 1024L * 1024L * 1024L

    fun requiredBytes(entry: ModelEntry): Long = entry.sizeBytes + HEADROOM_BYTES

    fun canStore(entry: ModelEntry, freeBytes: Long): Boolean = freeBytes >= requiredBytes(entry)

    fun shortfallBytes(entry: ModelEntry, freeBytes: Long): Long =
        (requiredBytes(entry) - freeBytes).coerceAtLeast(0L)
}

object ModelHash {
    private const val BUFFER = 1024 * 1024

    fun sha256(file: File, onProgress: ((bytesHashed: Long) -> Unit)? = null): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
                total += read
                onProgress?.invoke(total)
            }
        }
        return digest.digest().toHex()
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(BUFFER)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString(separator = "") { "%02x".format(it) }
}

sealed interface VerifyResult {
    data class Ok(val sizeBytes: Long, val sha256: String) : VerifyResult
    data class Missing(val path: String) : VerifyResult
    data class SizeMismatch(val expected: Long, val actual: Long) : VerifyResult
    data class HashMismatch(val expected: String, val actual: String, val sizeBytes: Long) : VerifyResult
}

/** Checks the pinned byte size first, then the SHA-256. Used for every family and variant. */
fun verifyModelFile(
    file: File,
    entry: ModelEntry,
    onProgress: ((bytesHashed: Long) -> Unit)? = null,
): VerifyResult {
    if (!file.isFile) return VerifyResult.Missing(file.absolutePath)
    val actualSize = file.length()
    if (actualSize != entry.sizeBytes) {
        return VerifyResult.SizeMismatch(expected = entry.sizeBytes, actual = actualSize)
    }
    val actualHash = ModelHash.sha256(file, onProgress)
    return if (actualHash == entry.sha256) {
        VerifyResult.Ok(sizeBytes = actualSize, sha256 = actualHash)
    } else {
        VerifyResult.HashMismatch(expected = entry.sha256, actual = actualHash, sizeBytes = actualSize)
    }
}

class ModelVerificationException(message: String) : Exception(message)

sealed interface ImportOutcome {
    data class Completed(val file: File, val sha256: String) : ImportOutcome
    data class Failed(val message: String) : ImportOutcome
}

/**
 * Imports a user-downloaded file (for example the licence-gated Llama bundle) into the same
 * app-private shelf slot used by direct downloads. Size and SHA-256 must match the pinned entry.
 */
object ModelImporter {
    fun importFile(
        entry: ModelEntry,
        source: File,
        target: File,
        onProgress: ((bytesHashed: Long) -> Unit)? = null,
    ): ImportOutcome {
        if (!source.isFile) return ImportOutcome.Failed("File not found: ${source.absolutePath}")

        return when (val check = verifyModelFile(source, entry, onProgress)) {
            is VerifyResult.Missing -> ImportOutcome.Failed("File not found: ${check.path}")
            is VerifyResult.SizeMismatch -> ImportOutcome.Failed(
                "Size mismatch: expected ${check.expected} bytes, got ${check.actual} bytes. " +
                    "Check that you picked the ${entry.fileName} file from the pinned release."
            )
            is VerifyResult.HashMismatch -> ImportOutcome.Failed(
                "SHA-256 mismatch: the file is not the pinned ${entry.displayName} build. " +
                    "Expected ${check.expected}, got ${check.actual}."
            )
            is VerifyResult.Ok -> {
                val parent = target.parentFile
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    return ImportOutcome.Failed("Cannot create model folder: ${parent.absolutePath}")
                }
                if (source.canonicalFile == target.canonicalFile) {
                    return ImportOutcome.Completed(target, check.sha256)
                }
                val staging = File(parent, target.name + ".importing")
                staging.delete()
                try {
                    source.inputStream().use { input ->
                        staging.outputStream().use { output -> input.copyTo(output, 1024 * 1024) }
                    }
                    if (staging.length() != entry.sizeBytes) {
                        staging.delete()
                        return ImportOutcome.Failed("Copy was incomplete. Nothing was imported.")
                    }
                    target.delete()
                    if (!staging.renameTo(target)) {
                        staging.copyTo(target, overwrite = true)
                        staging.delete()
                    }
                    if (!target.isFile || target.length() != entry.sizeBytes) {
                        target.delete()
                        return ImportOutcome.Failed("Could not place the model file in app storage.")
                    }
                    ImportOutcome.Completed(target, check.sha256)
                } catch (t: Throwable) {
                    staging.delete()
                    ImportOutcome.Failed("Import failed: ${t.message ?: t.javaClass.simpleName}")
                }
            }
        }
    }
}
