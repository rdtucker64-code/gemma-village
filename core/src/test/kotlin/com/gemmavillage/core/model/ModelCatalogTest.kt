package com.gemmavillage.core.model

import com.gemmavillage.core.turn.TurnPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
    @Test
    fun catalogIsWellPinnedAndUnique() {
        val entries = ModelCatalog.entries
        assertTrue("Expected at least 8 entries", entries.size >= 8)
        assertEquals(entries.size, entries.map { it.id }.toSet().size)
        for (entry in entries) {
            assertTrue("${entry.id}: bad commit", entry.commit.matches(Regex("[0-9a-f]{40}")))
            assertTrue("${entry.id}: bad sha", entry.sha256.matches(Regex("[0-9a-f]{64}")))
            assertTrue("${entry.id}: download URL must pin the commit", entry.downloadUrl.contains("/resolve/${entry.commit}/"))
            assertTrue("${entry.id}: download URL must not use main", !entry.downloadUrl.contains("/resolve/main/"))
            assertTrue("${entry.id}: file name", entry.fileName.endsWith(".litertlm"))
            assertTrue("${entry.id}: size", entry.sizeBytes > 0)
            assertTrue("${entry.id}: backend", entry.backends.isNotEmpty())
        }
    }

    @Test
    fun abliteratedGemmaVariantsAreFirstClassEntries() {
        val abliterated = ModelCatalog.abliteratedEntries()
        assertTrue("Expected at least two abliterated entries", abliterated.size >= 2)
        assertTrue(abliterated.any { it.id == "gemma4-e2b-abliterated" })
        assertTrue(abliterated.any { it.id == "gemma4-e4b-abliterated" })
        for (entry in abliterated) {
            assertEquals(ModelFamily.GEMMA, entry.family)
            assertEquals(ModelVariant.ABLITERATED, entry.variant)
            assertTrue(entry.isAbliterated)
            assertFalse("Abliterated entries must download directly, not hide behind import", entry.importOnly)
            assertFalse("Abliterated entries are public pinned files", entry.gated)
            assertEquals("Apache-2.0", entry.licenseName)
            assertTrue(entry.downloadUrl.startsWith("https://huggingface.co/"))
        }
    }

    @Test
    fun nonGemmaFamiliesShareTheSameEntryShape() {
        val nonGemma = ModelCatalog.nonGemmaEntries()
        assertTrue(nonGemma.any { it.family == ModelFamily.QWEN })
        assertTrue(nonGemma.any { it.family == ModelFamily.LLAMA })
        val qwen = ModelCatalog.require("qwen3-1.7b")
        assertFalse(qwen.gated)
        assertFalse(qwen.importOnly)
        assertTrue(qwen.backends.contains(BackendKind.GPU))
        assertTrue(qwen.backends.contains(BackendKind.CPU))

        val llama = ModelCatalog.require("llama3.2-1b")
        assertEquals(ModelFamily.LLAMA, llama.family)
        assertTrue("Llama 3.2 1B is gated on Hugging Face", llama.gated)
        assertTrue("Gated Llama uses the import path", llama.importOnly)
        assertEquals("Llama 3.2 Community Licence", llama.licenseName)
    }

    @Test
    fun tensorG5EntryUsesTheTensorBackend() {
        val g5 = ModelCatalog.require("gemma4-e2b-g5")
        assertTrue(g5.backends.contains(BackendKind.GOOGLE_TENSOR))
        assertEquals("gemma4-e2b-abliterated", ModelCatalog.DEFAULT_MODEL_ID)
        assertTrue("Baseline live model asks for thinking", ModelCatalog.require(ModelCatalog.DEFAULT_MODEL_ID).liveThinking)
        for (entry in ModelCatalog.entries.filter { it.family == ModelFamily.GEMMA }) {
            assertTrue("${entry.id}: Gemma live models ask for thinking with a budget", entry.liveThinking)
        }
        assertFalse("Qwen entries keep thinking off", ModelCatalog.require("qwen3-1.7b").liveThinking)
        // Thinking budget and output cap: thinking tokens count toward maxOutputToken, so the cap
        // must leave room for the tool call after the 512-token thinking budget.
        assertEquals(512, TurnPolicy.LIVE_THINKING_BUDGET_TOKENS)
        assertTrue("Action output cap is at least 1024 tokens", TurnPolicy.MAX_OUTPUT_TOKENS >= 1024)
        assertTrue(
            "Thinking budget plus tool-call room fits in the action cap",
            TurnPolicy.LIVE_THINKING_BUDGET_TOKENS + TurnPolicy.MIN_TOOL_CALL_TOKENS <= TurnPolicy.MAX_OUTPUT_TOKENS,
        )
        assertTrue(
            "Thinking budget plus reply room fits in the journal cap",
            TurnPolicy.LIVE_THINKING_BUDGET_TOKENS + TurnPolicy.MIN_TOOL_CALL_TOKENS <= TurnPolicy.MAX_OUTPUT_TOKENS_JOURNAL,
        )
        assertEquals(512, TurnPolicy.replyRoomTokens(false))
        assertEquals(768, TurnPolicy.replyRoomTokens(true))
        assertTrue(TurnPolicy.MAX_OUTPUT_TOKENS < TurnPolicy.MAX_OUTPUT_TOKENS_JOURNAL)
        assertNull(ModelCatalog.byId("does-not-exist"))
    }
}
