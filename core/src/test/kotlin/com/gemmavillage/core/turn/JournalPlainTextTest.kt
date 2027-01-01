package com.gemmavillage.core.turn

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JournalPlainTextTest {
    private class JournalPort : TurnPort {
        var savedJournal: JournalEntry? = null
        var consumingSlot: Boolean? = null
        var finishedState: WorldState? = null

        override fun turnExists(turnId: String): Boolean = false
        override fun startTurn(turn: TurnSpec, nowMs: Long): Boolean = true
        override fun callExists(callId: String): Boolean = false
        override fun saveCall(call: AppliedCall, turnId: String, nowMs: Long): Boolean = true
        override fun saveJournal(entry: JournalEntry, turnId: String, nowMs: Long) {
            savedJournal = entry
        }

        override fun finishTurn(
            turn: TurnSpec,
            outcome: TurnOutcome,
            state: WorldState,
            nowMs: Long,
            bodyStats: String,
            perceptionSummary: String,
            warnings: List<String>,
            durationMs: Long,
            consumingSlot: Boolean,
        ) {
            this.consumingSlot = consumingSlot
            this.finishedState = state
        }
    }

    @Test
    fun compressionReplyIsSavedVerbatimWithNoToolsAndNoPerception() {
        val base = WorldGenerator.create("test_world", WorldKind.TEST, 7L)
        val state = base.copy(
            resident = base.resident.copy(
                pendingCompression = true,
                awakeTurnsSinceCompression = 24,
                conversationSeeded = true,
                lastCompressionSlot = -1L,
            ),
        )
        val raw = "  First line.\n\n    Indented line with trailing spaces.   \n" +
            "x".repeat(base.body.journalMaxChars + 40) + "\n"
        val session = PersistentTestSession()
        session.enqueue(
            ModelTurnReply(
                calls = emptyList(),
                text = raw,
                finishReason = "STOP",
                rawText = raw,
            ),
        )
        val port = JournalPort()
        val runner = WorldTurnRunner(port = port)
        val run = runner.runTurn(
            state,
            state.slot,
            TurnKind.JOURNAL,
            emptyList(),
            emptyList(),
            session,
            ModelRunSettings(thinkingBudgetTokens = 512, actionMaxOutputTokens = 1024, journalMaxOutputTokens = 1280),
        )

        assertFalse(run.failed)
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, run.outcome.endReason)
        assertTrue(run.outcome.consumedSlot)
        assertEquals("Plain text is not trimmed or truncated", raw, run.outcome.journalEntry?.text)
        assertEquals("Durable journal callback receives verbatim text", raw, port.savedJournal?.text)
        assertNull("Journal turn calls no tool", run.outcome.action)
        assertTrue(port.consumingSlot ?: false)

        val frame = session.frames.single()
        assertEquals(FrameKind.COMPRESSION, frame.kind)
        assertTrue("Final line is the default journal shape", frame.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
        assertFalse("Compression has no ambient perception", frame.text.contains("\nPerception\n"))
        assertTrue("Compression offers no tools", frame.options.offeredTools.isEmpty())
        assertEquals(0, session.sendCount)
    }
}
