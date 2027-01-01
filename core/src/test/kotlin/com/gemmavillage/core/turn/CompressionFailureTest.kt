package com.gemmavillage.core.turn

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompressionFailureTest {
    private fun state(): WorldState {
        val base = WorldGenerator.create("test_world", WorldKind.TEST, 7L)
        return base.copy(
            resident = base.resident.copy(
                pendingCompression = true,
                awakeTurnsSinceCompression = 24,
                conversationSeeded = false,
                lastCompressionSlot = -1L,
                pendingResult = "Previous detail stays",
            ),
        )
    }

    private fun settings() = ModelRunSettings(
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
    )

    private fun run(state: WorldState, session: PersistentTestSession): TurnOutcome {
        val spec = TurnSpec(
            turnId = "t_compression_failure_${state.slot}",
            worldId = state.worldId,
            residentId = state.resident.id,
            slot = state.slot,
            day = WorldClock.dayOf(state.slot),
            hour = WorldClock.hourOf(state.slot),
            kind = TurnKind.JOURNAL,
        )
        return TurnLoop().run(state, spec, emptyList(), emptyList(), session, settings())
    }

    @Test
    fun blankJournalRepliesRetryThenFailWithoutTimeOrStateChange() {
        val initial = state()
        val session = PersistentTestSession()
        repeat(3) {
            session.enqueue(ModelTurnReply(calls = emptyList(), text = "   \n", finishReason = "STOP", rawText = "   \n"))
        }
        val outcome = run(initial, session)

        assertTrue(outcome.failed)
        assertFalse(outcome.consumedSlot)
        assertEquals(TurnPolicy.END_NO_TOOL_CALL, outcome.endReason)
        assertEquals(3, outcome.attempts.size)
        assertEquals(initial, outcome.state)
        assertEquals(0, outcome.timeAdvancedMinutes)
        assertTrue(initial.slot == outcome.state.slot)
        assertNull(outcome.journalEntry)
        assertTrue(outcome.warnings.any { "compression failed after bounded retries" in it })
        assertEquals(3, session.startCount)
        assertEquals(0, session.sendCount)
        for (frame in session.frames) {
            assertEquals(FrameKind.COMPRESSION, frame.kind)
            assertTrue(frame.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
            assertFalse(frame.text.contains("\nPerception\n"))
        }
    }

    @Test
    fun journalToolCallsAreRefusedNeverExecutedAndStillCountAsFailure() {
        val initial = state()
        val session = PersistentTestSession()
        repeat(3) {
            session.enqueue(
                ModelTurnReply(
                    calls = listOf(ActionCall("write_journal", mapOf("entry" to "should not save"))),
                    text = "",
                    finishReason = "STOP",
                    rawText = "",
                ),
            )
        }
        val outcome = run(initial, session)

        assertTrue(outcome.failed)
        assertFalse(outcome.consumedSlot)
        assertEquals(TurnPolicy.END_CALL_REFUSED, outcome.endReason)
        assertEquals(3, outcome.attempts.size)
        assertEquals(initial, outcome.state)
        assertEquals(0, outcome.callsApplied)
        assertNull(outcome.action)
        assertNull(outcome.journalEntry)
        assertEquals(0, outcome.state.resident.journalCount)
        assertEquals(0, outcome.timeAdvancedMinutes)
        assertTrue("A failed journal turn must not seed the action conversation", !outcome.state.resident.conversationSeeded)
        for (frame in session.frames) {
            assertEquals(FrameKind.COMPRESSION, frame.kind)
            assertTrue(frame.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
            assertFalse(frame.text.contains("\nPerception\n"))
        }
    }
}
