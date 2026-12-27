package com.gemmavillage.core.download

import com.gemmavillage.core.model.BackendKind
import com.gemmavillage.core.model.ModelEntry
import com.gemmavillage.core.model.ModelFamily
import com.gemmavillage.core.model.ModelHash
import com.gemmavillage.core.model.ModelVariant
import com.gemmavillage.core.model.NativeToolSupport
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.util.Collections

class ModelDownloaderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: HttpServer
    private lateinit var baseUrl: String
    private val content = ByteArray(120_000) { (it % 193).toByte() }
    private val rangeHeaders: MutableList<String?> = Collections.synchronizedList(mutableListOf())
    private val requestCount = java.util.concurrent.atomic.AtomicInteger(0)

    private fun entryFor(bytes: ByteArray = content): ModelEntry = ModelEntry(
        id = "unit-test",
        displayName = "Unit Test Model",
        family = ModelFamily.OTHER,
        variant = ModelVariant.OTHER,
        repo = "example/unit-test",
        commit = "a".repeat(40),
        fileName = "unit-test.litertlm",
        sizeBytes = bytes.size.toLong(),
        sha256 = ModelHash.sha256(bytes),
        licenseName = "Apache-2.0",
        licenseUrl = "https://www.apache.org/licenses/LICENSE-2.0",
        gated = false,
        importOnly = false,
        nativeTools = NativeToolSupport.UNKNOWN,
        backends = listOf(BackendKind.CPU),
        contextTokens = 1024,
        quantization = "test",
        note = "test",
    )

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/full") { exchange -> serveBytes(exchange, content, honourRange = false) }
        server.createContext("/resume") { exchange -> serveBytes(exchange, content, honourRange = true) }
        server.createContext("/redirect") { exchange ->
            exchange.responseHeaders.add("Location", "/full")
            exchange.sendResponseHeaders(302, -1)
            exchange.close()
        }
        server.createContext("/gated") { exchange ->
            exchange.sendResponseHeaders(401, -1)
            exchange.close()
        }
        server.createContext("/missing") { exchange ->
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        }
        server.createContext("/truncated") { exchange ->
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            exchange.sendResponseHeaders(200, content.size.toLong())
            exchange.responseBody.use { out -> out.write(content, 0, content.size / 2) }
            exchange.close()
        }
        server.createContext("/badhash") { exchange ->
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            val bad = ByteArray(content.size) { 5 }
            exchange.sendResponseHeaders(200, bad.size.toLong())
            exchange.responseBody.use { out -> out.write(bad) }
            exchange.close()
        }
        server.executor = null
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun serveBytes(exchange: HttpExchange, bytes: ByteArray, honourRange: Boolean) {
        requestCount.incrementAndGet()
        val range = exchange.requestHeaders.getFirst("Range")
        rangeHeaders += range
        val start = if (honourRange && range != null && range.startsWith("bytes=") && range.endsWith("-")) {
            range.removePrefix("bytes=").removeSuffix("-").toLongOrNull()?.toInt() ?: 0
        } else {
            0
        }
        if (start > 0) {
            val remaining = bytes.size - start
            exchange.responseHeaders.add("Content-Range", "bytes $start-${bytes.size - 1}/${bytes.size}")
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            exchange.sendResponseHeaders(206, remaining.toLong())
            exchange.responseBody.use { out -> out.write(bytes, start, remaining) }
        } else {
            exchange.responseHeaders.add("Content-Type", "application/octet-stream")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { out -> out.write(bytes) }
        }
        exchange.close()
    }

    private fun downloader(path: String, bufferSize: Int = 16 * 1024): ModelDownloader =
        ModelDownloader(connectTimeoutMs = 5_000, readTimeoutMs = 5_000, bufferSize = bufferSize) { "$baseUrl$path" }

    @Test
    fun downloadsAndVerifies() {
        val entry = entryFor()
        val target = File(temp.root, "models/unit-test.litertlm")
        val seen = mutableListOf<Long>()
        val outcome = downloader("/full").download(entry, target) { done, total ->
            seen += done
            assertEquals(content.size.toLong(), total)
        }
        assertTrue(outcome is DownloadOutcome.Completed)
        assertEquals(entry.sha256, (outcome as DownloadOutcome.Completed).sha256)
        assertTrue(target.isFile)
        assertTrue(target.readBytes().contentEquals(content))
        assertTrue("Progress must be reported", seen.isNotEmpty())
        assertEquals(content.size, target.length().toInt())
    }

    @Test
    fun followsRedirects() {
        val entry = entryFor()
        val target = File(temp.root, "redirected.litertlm")
        val outcome = downloader("/redirect").download(entry, target)
        assertTrue(outcome is DownloadOutcome.Completed)
        assertTrue(target.readBytes().contentEquals(content))
    }

    @Test
    fun pausesThenResumesWithRange() {
        val entry = entryFor()
        val target = File(temp.root, "resume.litertlm")
        val control = DownloadControl()
        var paused = false
        val first = downloader("/resume").download(entry, target, control) { done, _ ->
            if (!paused && done >= 32 * 1024) {
                paused = true
                control.pause()
            }
        }
        assertTrue("Expected pause, got $first", first is DownloadOutcome.Paused)
        val partial = (first as DownloadOutcome.Paused).bytes
        assertTrue("Partial file must exist on pause", partial in 1 until entry.sizeBytes)
        assertEquals(partial, target.length())

        val second = downloader("/resume").download(entry, target)
        assertTrue("Expected completion after resume, got $second", second is DownloadOutcome.Completed)
        assertTrue(target.readBytes().contentEquals(content))
        assertTrue("Resume must send a Range header", rangeHeaders.any { it == "bytes=$partial-" })
    }

    @Test
    fun completeExistingFileIsVerifiedWithoutNetwork() {
        val entry = entryFor()
        val target = File(temp.root, "existing.litertlm").apply { writeBytes(content) }
        val before = requestCount.get()
        val outcome = downloader("/full").download(entry, target)
        assertTrue(outcome is DownloadOutcome.Completed)
        assertEquals("No network call is needed for a complete good file", before, requestCount.get())
    }

    @Test
    fun wrongHashIsRejectedAndDeleted() {
        val entry = entryFor()
        val target = File(temp.root, "bad.litertlm")
        val outcome = downloader("/badhash").download(entry, target)
        assertTrue(outcome is DownloadOutcome.Failed)
        assertTrue((outcome as DownloadOutcome.Failed).message.contains("SHA-256"))
        assertFalse("Bad hash must delete the file", target.exists())
    }

    @Test
    fun truncatedDownloadFailsAndKeepsPartialForResume() {
        val entry = entryFor()
        val target = File(temp.root, "truncated.litertlm")
        val outcome = downloader("/truncated").download(entry, target)
        assertTrue("Expected failure, got $outcome", outcome is DownloadOutcome.Failed)
        assertTrue(target.isFile)
        assertTrue(target.length() < entry.sizeBytes)
    }

    @Test
    fun gatedAndMissingGiveClearErrors() {
        val entry = entryFor()
        val gated = downloader("/gated").download(entry, File(temp.root, "gated.litertlm"))
        assertTrue(gated is DownloadOutcome.Failed)
        assertTrue((gated as DownloadOutcome.Failed).message.contains("licence", ignoreCase = true))

        val missing = downloader("/missing").download(entry, File(temp.root, "missing.litertlm"))
        assertTrue(missing is DownloadOutcome.Failed)
        assertTrue((missing as DownloadOutcome.Failed).message.contains("404"))
    }

    @Test
    fun pauseBeforeStartDoesNothing() {
        val entry = entryFor()
        val target = File(temp.root, "paused.litertlm")
        val control = DownloadControl().apply { pause() }
        val before = requestCount.get()
        val outcome = downloader("/full").download(entry, target, control)
        assertTrue(outcome is DownloadOutcome.Paused)
        assertEquals(0L, (outcome as DownloadOutcome.Paused).bytes)
        assertEquals(before, requestCount.get())
        assertFalse(target.exists())
    }

    @Test
    fun cancelDeletesPartialFile() {
        val entry = entryFor()
        val target = File(temp.root, "cancel.litertlm")
        val control = DownloadControl()
        val outcome = downloader("/resume").download(entry, target, control) { done, _ ->
            if (done >= 16 * 1024) control.cancel()
        }
        assertTrue(outcome is DownloadOutcome.Cancelled)
        assertFalse("Cancel must remove the partial file", target.exists())
    }
}
