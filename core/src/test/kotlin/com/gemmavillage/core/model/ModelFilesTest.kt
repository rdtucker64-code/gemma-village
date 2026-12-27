package com.gemmavillage.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModelFilesTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun entryFor(content: ByteArray, name: String = "unit-test", hash: String = ModelHash.sha256(content)): ModelEntry =
        ModelEntry(
            id = name,
            displayName = "Unit Test Model",
            family = ModelFamily.OTHER,
            variant = ModelVariant.OTHER,
            repo = "example/unit-test",
            commit = "a".repeat(40),
            fileName = "unit-test.litertlm",
            sizeBytes = content.size.toLong(),
            sha256 = hash,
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

    @Test
    fun verifyAcceptsExactBytesAndRejectsOtherCases() {
        val content = ByteArray(4096) { (it % 251).toByte() }
        val entry = entryFor(content)
        val good = temp.newFile("good.bin").apply { writeBytes(content) }
        assertEquals(VerifyResult.Ok(content.size.toLong(), entry.sha256), verifyModelFile(good, entry))

        val missing = temp.newFile("missing.bin")
        missing.delete()
        assertTrue(verifyModelFile(missing, entry) is VerifyResult.Missing)

        val short = temp.newFile("short.bin").apply { writeBytes(content.copyOf(content.size - 1)) }
        assertTrue(verifyModelFile(short, entry) is VerifyResult.SizeMismatch)

        val bad = temp.newFile("bad.bin").apply { writeBytes(ByteArray(content.size) { 7 }) }
        assertTrue(verifyModelFile(bad, entry) is VerifyResult.HashMismatch)
    }

    @Test
    fun storageRulesKeepOneGigabyteOfHeadroom() {
        val content = ByteArray(10)
        val entry = entryFor(content)
        assertEquals(entry.sizeBytes + 1024L * 1024L * 1024L, StorageRules.requiredBytes(entry))
        assertFalse(StorageRules.canStore(entry, entry.sizeBytes))
        assertFalse(StorageRules.canStore(entry, StorageRules.requiredBytes(entry) - 1))
        assertTrue(StorageRules.canStore(entry, StorageRules.requiredBytes(entry)))
        assertEquals(5L, StorageRules.shortfallBytes(entry, StorageRules.requiredBytes(entry) - 5))
    }

    @Test
    fun importCopiesOnlyThePinnedFile() {
        val content = ByteArray(8192) { (it % 97).toByte() }
        val entry = entryFor(content)
        val models = temp.newFolder("models")
        val target = models.resolve("unit-test.litertlm")

        val source = temp.newFile("download.bin").apply { writeBytes(content) }
        val ok = ModelImporter.importFile(entry, source, target)
        assertTrue(ok is ImportOutcome.Completed)
        assertEquals(entry.sha256, (ok as ImportOutcome.Completed).sha256)
        assertTrue(target.isFile)
        assertEquals(content.size.toLong(), target.length())

        val wrong = temp.newFile("wrong.bin").apply { writeBytes(ByteArray(content.size) { 1 }) }
        val target2 = models.resolve("second.litertlm")
        val failed = ModelImporter.importFile(entry, wrong, target2)
        assertTrue(failed is ImportOutcome.Failed)
        assertTrue((failed as ImportOutcome.Failed).message.contains("SHA-256"))
        assertFalse("Bad import must not leave a target file", target2.exists())

        val short = temp.newFile("short.bin").apply { writeBytes(content.copyOf(content.size - 10)) }
        val failedSize = ModelImporter.importFile(entry, short, models.resolve("third.litertlm"))
        assertTrue(failedSize is ImportOutcome.Failed)
        assertTrue((failedSize as ImportOutcome.Failed).message.contains("Size mismatch"))
        assertFalse(models.resolve("third.litertlm").exists())
    }
}
