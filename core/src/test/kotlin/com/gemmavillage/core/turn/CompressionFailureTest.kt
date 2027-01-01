package com.gemmavillage.core.turn

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    private fun run(
        state: WorldState,
        session: PersistentTestSession,
        kind: TurnKind = TurnKind.JOURNAL,
    ): TurnOutcome {
        val spec = TurnSpec(
            turnId = "t_compression_${kind.name.lowercase()}_${state.slot}_${state.resident.replyCount}",
            worldId = state.worldId,
            residentId = state.resident.id,
            slot = state.slot,
            day = WorldClock.dayOf(state.slot),
            hour = WorldClock.hourOf(state.slot),
            kind = kind,
        )
        return TurnLoop().run(state, spec, emptyList(), emptyList(), session, settings())
    }

    @Test
    fun writeJournalToolCallEntryIsSavedAndCompressionProceeds() {
        val initial = state()
        val session = PersistentTestSession()
        session.enqueue(
            ModelTurnReply(
                calls = listOf(ActionCall("write_journal", mapOf("entry" to "I remember the cold morning."))),
                text = "",
                finishReason = "STOP",
                rawText = "",
            ),
        )
        val outcome = run(initial, session)

        assertFalse(outcome.failed)
        assertTrue(outcome.consumedSlot)
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, outcome.endReason)
        assertEquals("I remember the cold morning.", outcome.journalEntry?.text)
        assertNull("Journal turn executes no tool call", outcome.action)
        assertEquals(1, outcome.attempts.size)
        assertEquals(1, session.startCount)
        assertEquals(0, session.retryCount)
        assertFalse(outcome.state.resident.pendingCompression)
        assertEquals(0, outcome.state.resident.awakeTurnsSinceCompression)
        assertFalse(outcome.state.resident.conversationSeeded)
        assertEquals(15, outcome.timeAdvancedMinutes)
    }

    @Test
    fun otherToolCallExtractsTextArgumentAsJournalEntry() {
        val initial = state()
        val session = PersistentTestSession()
        session.enqueue(
            ModelTurnReply(
                calls = listOf(ActionCall("talk_to", mapOf("target" to "other resident", "text" to "The rain kept me inside."))),
                text = "",
                finishReason = "STOP",
                rawText = "",
            ),
        )
        val outcome = run(initial, session)

        assertFalse(outcome.failed)
        assertTrue(outcome.consumedSlot)
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, outcome.endReason)
        assertEquals("The rain kept me inside.", outcome.journalEntry?.text)
        assertEquals(1, outcome.attempts.size)
        assertEquals(0, session.retryCount)
    }

    @Test
    fun otherToolCallWithoutTextArgGetsOneRetryThenSavesEmptyEntry() {
        val initial = state()
        val session = PersistentTestSession()
        session.enqueue(
            ModelTurnReply(
                calls = listOf(ActionCall("rest", emptyMap())),
                text = "",
                finishReason = "STOP",
                rawText = "",
            ),
        )
        session.enqueue(
            ModelTurnReply(
                calls = listOf(ActionCall("eat", mapOf("item" to "berries"))),
                text = "",
                finishReason = "STOP",
                rawText = "",
            ),
        )
        val outcome = run(initial, session)

        assertFalse("Garbage journal reply must not fail the run", outcome.failed)
        assertTrue(outcome.consumedSlot)
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, outcome.endReason)
        assertEquals(2, outcome.attempts.size)
        assertEquals(1, session.retryCount)
        assertEquals(listOf(ResidentPrompts.JOURNAL_RETRY_LINE), session.retryPrompts)
        assertNotNull(outcome.journalEntry)
        assertEquals("", outcome.journalEntry!!.text)
        assertTrue(
            "Observer warning logged for empty fallback entry",
            outcome.warnings.any { "empty journal entry" in it },
        )
        assertFalse("Compression proceeds", outcome.state.resident.pendingCompression)
        assertEquals(0, outcome.state.resident.awakeTurnsSinceCompression)
        assertEquals(1, outcome.state.resident.journalCount)
        assertEquals(15, outcome.timeAdvancedMinutes)
        assertEquals("Only the first frame is started; the retry reuses it", 1, session.startCount)
        assertTrue(session.frames.single().text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
    }

    @Test
    fun blankJournalRepliesRetryOnceThenSaveEmptyEntryAndProceed() {
        val initial = state()
        val session = PersistentTestSession()
        repeat(3) {
            session.enqueue(ModelTurnReply(calls = emptyList(), text = "   \n", finishReason = "STOP", rawText = "   \n"))
        }
        val outcome = run(initial, session)

        assertFalse(outcome.failed)
        assertTrue(outcome.consumedSlot)
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, outcome.endReason)
        assertEquals(2, outcome.attempts.size)
        assertEquals(listOf(512, 256), outcome.attempts.map { it.options.thinkingBudgetTokens })
        assertEquals(1, session.retryCount)
        assertEquals(listOf(ResidentPrompts.JOURNAL_RETRY_LINE), session.retryPrompts)
        assertNotNull(outcome.journalEntry)
        assertEquals("", outcome.journalEntry!!.text)
        assertTrue(outcome.warnings.any { "empty journal entry" in it })
        assertFalse(outcome.state.resident.pendingCompression)
        assertEquals(0, outcome.state.resident.awakeTurnsSinceCompression)
    }

    @Test
    fun seedAfterGarbageJournalEndsWithChooseToolLine() {
        val initial = state()
        val session = PersistentTestSession()
        session.enqueue(
            ModelTurnReply(
                calls = listOf(ActionCall("rest", emptyMap())),
                text = "",
                finishReason = "STOP",
                rawText = "",
            ),
        )
        session.enqueue(
            ModelTurnReply(
                calls = listOf(ActionCall("rest", emptyMap())),
                text = "stray partial line",
                finishReason = "STOP",
                rawText = "stray partial line",
            ),
        )
        val journal = run(initial, session)
        assertFalse(journal.failed)
        assertEquals("stray partial line", journal.journalEntry?.text)
        assertTrue(journal.warnings.any { "partial journal entry" in it })

        session.enqueue(ActionCall("do_nothing", emptyMap()))
        val next = run(journal.state, session, TurnKind.ACTION)
        assertFalse(next.failed)
        val seed = session.frames.lastOrNull { it.kind == FrameKind.SEED }
        assertNotNull("Post-compression action turn opens a seed frame", seed)
        assertTrue(
            "Seed after journal ends with the tool choice: ${seed!!.text.takeLast(120)}",
            seed.text.endsWith("Choose a tool to use."),
        )
    }
}
