package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.Activity
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnLoopTest {
    /** Scripted session. Each attempt restarts a fresh conversation and records its options. */
    private class ScriptedSession(
        private val replies: List<ModelTurnReply>,
        private val onSend: (String, RoundOptions) -> Unit = { _, _ -> },
    ) : ResidentModelSession {
        val prompts = ArrayList<String>()
        val sentOptions = ArrayList<RoundOptions>()
        val restartedOptions = ArrayList<RoundOptions>()
        var closed = false
        private var index = 0

        override fun send(prompt: String, options: RoundOptions): ModelTurnReply {
            prompts += prompt
            sentOptions += options
            onSend(prompt, options)
            val reply = replies.getOrElse(index) { ModelTurnReply() }
            index += 1
            return reply
        }

        override fun restart(options: RoundOptions) {
            restartedOptions += options
        }

        override fun close() {
            closed = true
        }
    }

    private fun world(): WorldState = WorldGenerator.create("test_world", WorldKind.TEST, 7L)

    private fun turn(kind: TurnKind = TurnKind.ACTION, id: String = "turn-1"): TurnSpec {
        val w = world()
        return TurnSpec(id, w.worldId, w.resident.id, w.slot, 1, 6, kind)
    }

    private fun reply(
        vararg calls: ActionCall,
        text: String = "",
        thought: String? = null,
        finish: String? = null,
        error: String? = null,
        rawText: String? = null,
        thinkingTokens: Int? = null,
        outputTokens: Int? = null,
    ): ModelTurnReply = ModelTurnReply(
        calls = calls.toList(),
        text = text,
        thought = thought,
        finishReason = finish,
        error = error,
        rawText = rawText,
        thinkingTokens = thinkingTokens,
        outputTokens = outputTokens,
    )

    @Test
    fun oneValidToolCallEndsTheRoundAndExtraCallsAreIgnored() {
        val session = ScriptedSession(
            listOf(
                reply(
                    ActionCall("rest", emptyMap()),
                    ActionCall("check_self", emptyMap()),
                    ActionCall("take", mapOf("target" to "berry_bush_1")),
                    text = "I sit for a while.",
                    thought = "I am tired, so I will rest.",
                ),
            ),
        )
        val outcome = TurnLoop().run(world(), turn(), emptyList(), emptyList(), session)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals(1, outcome.callsAttempted)
        assertEquals(1, outcome.callsApplied)
        assertEquals(1, outcome.attempts.size)
        assertEquals(1, session.prompts.size)
        assertTrue(outcome.consumedSlot)
        assertFalse(outcome.failed)
        assertEquals(Activity.Resting, outcome.state.resident.activity)
        assertEquals(88, outcome.state.resident.energy)
        assertEquals("I sit for a while.", outcome.modelText)
        assertEquals("I am tired, so I will rest.", outcome.thought)
        assertTrue(outcome.warnings.any { it.contains("extra tool calls ignored: 2") })
        assertFalse("Sessions are not closed by the loop", session.closed)
        assertEquals(1, session.restartedOptions.size)
    }

    @Test
    fun aRoundWithNoToolCallIsRetriedWithReducedThenDisabledThinking() {
        val session = ScriptedSession(
            listOf(
                reply(text = "I think I will rest.", thought = "first thought", finish = "STOP"),
                reply(text = "Still thinking about resting.", thought = "second thought", finish = "STOP"),
                reply(ActionCall("rest", emptyMap()), thought = "third thought"),
            ),
        )
        val outcome = TurnLoop().run(world(), turn(), emptyList(), emptyList(), session)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals(3, outcome.attempts.size)
        assertEquals(listOf(512, 256, 0), session.sentOptions.map { it.thinkingBudgetTokens })
        assertEquals(listOf(true, true, false), session.sentOptions.map { it.thinkingEnabled })
        assertEquals(3, session.restartedOptions.size)
        assertEquals(TurnPolicy.END_NO_TOOL_CALL, outcome.attempts[0].endReason)
        assertEquals(TurnPolicy.END_NO_TOOL_CALL, outcome.attempts[1].endReason)
        assertFalse(outcome.attempts[0].validCall)
        assertTrue(outcome.attempts[2].validCall)
        assertTrue(outcome.consumedSlot)
        assertFalse(outcome.failed)
        assertTrue(outcome.warnings.any { it.contains("attempt 1 failed (no_tool_call)") })
        assertTrue(outcome.warnings.any { it.contains("attempt 2 failed (no_tool_call)") })
        assertTrue("Every attempt sends the same fresh prompt", session.prompts.distinct().size == 1)
        assertTrue(session.prompts[0].endsWith("\nWhat do you do?\nCall exactly one tool now."))
    }

    @Test
    fun aRoundStillWithoutAValidCallAfterBoundedRetriesIsFailedAndConsumesNoSlot() {
        val session = ScriptedSession(
            listOf(
                reply(text = "I sit down."),
                reply(text = "I keep sitting."),
                reply(text = "Nothing."),
            ),
        )
        val start = world()
        val outcome = TurnLoop().run(start, turn(), emptyList(), emptyList(), session)
        assertEquals(TurnPolicy.END_NO_TOOL_CALL, outcome.endReason)
        assertTrue(outcome.failed)
        assertFalse("A failed turn must not consume the slot", outcome.consumedSlot)
        assertEquals(0, outcome.callsAttempted)
        assertEquals(0, outcome.callsApplied)
        assertEquals(3, outcome.attempts.size)
        assertEquals(start, outcome.state)
        assertEquals(0, outcome.state.resident.energy - 80)
        assertTrue(outcome.noActionReason!!.contains("without a tool call"))
    }

    @Test
    fun budgetExhaustedRepliesAreRetried() {
        val session = ScriptedSession(
            listOf(
                reply(text = "I should think about what to do next...", thought = "long thought", finish = "MAX_TOKENS"),
                reply(ActionCall("rest", emptyMap())),
            ),
        )
        val outcome = TurnLoop().run(world(), turn(), emptyList(), emptyList(), session)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals(2, outcome.attempts.size)
        assertEquals(TurnPolicy.END_BUDGET_EXHAUSTED, outcome.attempts[0].endReason)
        assertTrue(outcome.attempts[0].warnings.any { it.contains("output budget exhausted") })
        assertFalse(outcome.failed)
    }

    @Test
    fun anInvalidCallIsAFailedAttemptAndIsRetried() {
        val saved = ArrayList<AppliedCall>()
        val session = ScriptedSession(
            listOf(
                reply(ActionCall("take", emptyMap())),
                reply(ActionCall("rest", emptyMap())),
            ),
        )
        val outcome = TurnLoop(onCall = { saved += it }).run(world(), turn(), emptyList(), emptyList(), session)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals(2, outcome.attempts.size)
        assertEquals(TurnPolicy.END_INVALID_CALL, outcome.attempts[0].endReason)
        assertFalse(outcome.attempts[0].validCall)
        assertTrue(outcome.attempts[0].callResult!!.invalid)
        assertEquals(2, saved.size)
        assertFalse(saved[0].result.applied)
        assertEquals(1, outcome.callsApplied)
        assertTrue(outcome.consumedSlot)
    }

    @Test
    fun aRefusedCallIsAValidToolCallAndIsNotRetried() {
        val session = ScriptedSession(
            listOf(reply(ActionCall("take", mapOf("target" to "berry_bush_1", "count" to "0")))),
        )
        val start = world()
        val outcome = TurnLoop().run(start, turn(), emptyList(), emptyList(), session)
        assertEquals(TurnPolicy.END_CALL_REFUSED, outcome.endReason)
        assertEquals(1, outcome.attempts.size)
        assertEquals(0, outcome.callsApplied)
        assertTrue(outcome.noActionReason!!.startsWith("call refused:"))
        assertNotNull(outcome.callResult)
        assertFalse(outcome.callResult!!.applied)
        assertFalse(outcome.failed)
        assertTrue("A valid call spends the hour", outcome.consumedSlot)
        assertEquals(start, outcome.state)
    }

    @Test
    fun nonOfferedToolCallIsRefusedWithAPhysicsFactAndSpendsTheHour() {
        // Empty-handed at home: eat is not offered. Calling it changes nothing.
        val session = ScriptedSession(listOf(reply(ActionCall("eat", mapOf("item" to "berries")))))
        val start = world()
        val outcome = TurnLoop().run(start, turn(), emptyList(), emptyList(), session)
        assertEquals(TurnPolicy.END_CALL_REFUSED, outcome.endReason)
        assertEquals(1, outcome.attempts.size)
        assertEquals(0, outcome.callsApplied)
        assertTrue(outcome.consumedSlot)
        assertFalse(outcome.failed)
        assertEquals(start, outcome.state)
        assertEquals("You are not carrying anything to eat.", outcome.callResult!!.resultText)
        assertFalse(outcome.callResult!!.invalid)
        assertEquals(V1Tools.offeredIn(start, TurnKind.ACTION), session.sentOptions.single().offeredTools)
        assertFalse("eat is not offered empty-handed", "eat" in session.sentOptions.single().offeredTools)
    }

    @Test
    fun journalRoundOffersOnlyWriteJournalInTheSessionOptions() {
        val asleep = WorldRules.apply(
            world().copy(slot = 16L),
            TurnKind.ACTION,
            ActionCall("sleep", emptyMap()),
        ).state
        val session = ScriptedSession(listOf(reply(ActionCall("write_journal", mapOf("entry" to "A quiet night.")))))
        val journalTurn = TurnSpec("turn-j", asleep.worldId, asleep.resident.id, asleep.slot, 1, 22, TurnKind.JOURNAL)
        TurnLoop().run(asleep, journalTurn, emptyList(), emptyList(), session)
        assertEquals(setOf("write_journal"), session.sentOptions.single().offeredTools)
    }

    @Test
    fun journalTurnUsesTheExactQuestionAndEndsAfterWriting() {
        val asleep = WorldRules.apply(
            world().copy(slot = 16L),
            TurnKind.ACTION,
            ActionCall("sleep", emptyMap()),
        ).state
        val marker = "JOURNAL_ENTRY_MARKER_8811"
        val session = ScriptedSession(
            listOf(reply(ActionCall("write_journal", mapOf("entry" to marker)), text = "I write it down.")),
        )
        val journalTurn = TurnSpec("turn-j", asleep.worldId, asleep.resident.id, asleep.slot, 1, 22, TurnKind.JOURNAL)
        val outcome = TurnLoop().run(asleep, journalTurn, emptyList(), emptyList(), session)
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, outcome.endReason)
        assertEquals(marker, outcome.journalEntry!!.text)
        assertEquals(1, outcome.state.resident.journaledDay)
        assertTrue(outcome.consumedSlot)
        assertFalse(outcome.failed)
        assertTrue(
            session.prompts.first().endsWith("\nWhat happened today, and what do you want to remember?\nCall exactly one tool now."),
        )
        assertFalse(outcome.state.events.any { it.text.contains(marker) })
        assertTrue(outcome.state.events.any { it.text == "Resident 1 wrote in the journal." })
        assertEquals("The journal entry is written.", outcome.callResult!!.resultText)
    }

    @Test
    fun aJournalRoundWithNoToolCallIsRetriedUntilWritten() {
        val asleep = WorldRules.apply(
            world().copy(slot = 16L),
            TurnKind.ACTION,
            ActionCall("sleep", emptyMap()),
        ).state
        val marker = "RETRIED_JOURNAL_MARKER_5521"
        val session = ScriptedSession(
            listOf(
                reply(text = "Today was quiet."),
                reply(text = "I am still thinking."),
                reply(ActionCall("write_journal", mapOf("entry" to marker))),
            ),
        )
        val journalTurn = TurnSpec("turn-j2", asleep.worldId, asleep.resident.id, asleep.slot, 1, 22, TurnKind.JOURNAL)
        val outcome = TurnLoop().run(asleep, journalTurn, emptyList(), emptyList(), session)
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, outcome.endReason)
        assertEquals(3, outcome.attempts.size)
        assertEquals(marker, outcome.journalEntry!!.text)
        assertFalse(outcome.failed)
        assertTrue(outcome.consumedSlot)
        assertEquals(listOf(512, 256, 0), session.sentOptions.map { it.thinkingBudgetTokens })
    }

    @Test
    fun historyLayersEnterThePromptWithoutThought() {
        val history = listOf(
            PromptHistoryEntry(1, 6, 0L, TurnKind.ACTION, "rest", "You rest for the hour.", 88, 32, 90),
        )
        val session = ScriptedSession(listOf(reply(ActionCall("rest", emptyMap()), thought = "PRIVATE_THOUGHT_MARKER_5512")))
        val outcome = TurnLoop().run(world(), turn(), emptyList(), history, session)
        val prompt = session.prompts.first()
        assertTrue(prompt.contains("LAST FEW HOURS"))
        assertTrue(prompt.contains("- 06:00 You rest for the hour."))
        assertTrue(prompt.contains("EARLIER TODAY"))
        assertFalse(prompt.contains("PRIVATE_THOUGHT_MARKER_5512"))
        assertEquals("PRIVATE_THOUGHT_MARKER_5512", outcome.thought)
        assertFalse("Thought never enters the public log", outcome.state.events.any { it.text.contains("PRIVATE_THOUGHT") })
        assertFalse("Thought never enters world state", outcome.state.toString().contains("PRIVATE_THOUGHT"))

        // The next round builds a fresh prompt; thoughts are never fed back.
        val next = ScriptedSession(listOf(reply(ActionCall("rest", emptyMap()))))
        TurnLoop().run(outcome.state, turn(id = "turn-2"), emptyList(), history, next)
        assertFalse(next.prompts.first().contains("PRIVATE_THOUGHT_MARKER_5512"))
        assertFalse(next.prompts.first().contains("I sat for a while"))
    }

    @Test
    fun thoughtTokenCountsAndRawOutputAreRecorded() {
        val session = ScriptedSession(
            listOf(
                reply(
                    ActionCall("rest", emptyMap()),
                    text = "I will rest.",
                    thought = "THINK_MARKER",
                    finish = "STOP",
                    rawText = "RAW_OUTPUT_MARKER I will rest.",
                    thinkingTokens = 33,
                    outputTokens = 12,
                ),
            ),
        )
        val outcome = TurnLoop().run(world(), turn(), emptyList(), emptyList(), session)
        assertEquals("RAW_OUTPUT_MARKER I will rest.", outcome.rawOutput)
        assertEquals(33, outcome.thinkingTokens)
        assertEquals(12, outcome.outputTokens)
        assertEquals("STOP", outcome.finishReason)
        assertEquals("THINK_MARKER", outcome.attempts[0].thought)
        assertEquals("RAW_OUTPUT_MARKER I will rest.", outcome.attempts[0].rawOutput)
        assertEquals(33, outcome.attempts[0].thinkingTokens)
        assertEquals(12, outcome.attempts[0].outputTokens)
        assertTrue(outcome.promptLayerTokens.keys.containsAll(listOf("rules", "body", "recent", "today", "journal")))
        assertTrue(outcome.promptTotalTokens > 0)
        assertTrue(outcome.promptVersion.contains("phase1-layered"))
    }

    @Test
    fun stopBeforeTheRoundSendsNoPromptAndStopDuringGenerationDiscardsTheReply() {
        val before = ScriptedSession(listOf(reply(ActionCall("rest", emptyMap()))))
        val stopped = TurnLoop(shouldStopTurn = { true }).run(world(), turn(), emptyList(), emptyList(), before)
        assertEquals(TurnPolicy.END_STOP_TURN, stopped.endReason)
        assertTrue(before.prompts.isEmpty())
        assertEquals(0, stopped.callsAttempted)
        assertFalse(stopped.failed)

        var stop = false
        val during = ScriptedSession(
            listOf(reply(ActionCall("rest", emptyMap()), text = "In-flight narration.", thought = "In-flight thought.")),
            onSend = { _, _ -> stop = true },
        )
        val outcome = TurnLoop(shouldStopTurn = { stop }).run(world(), turn(), emptyList(), emptyList(), during)
        assertEquals(TurnPolicy.END_STOP_TURN, outcome.endReason)
        assertEquals(0, outcome.callsAttempted)
        assertEquals(0, outcome.callsApplied)
        assertEquals("", outcome.modelText)
        assertNull(outcome.thought)
        assertNull(outcome.state.resident.activity)
        assertEquals(80, outcome.state.resident.energy)
    }

    @Test
    fun duplicateCallIsIgnoredAndModelErrorsAreRetriedThenFailed() {
        val duplicate = ScriptedSession(listOf(reply(ActionCall("rest", emptyMap()))))
        val w = world()
        val dupTurn = TurnSpec("t1", w.worldId, w.resident.id, w.slot, 1, 6, TurnKind.ACTION)
        val dup = TurnLoop(alreadyApplied = { it == "t1#1" }).run(w, dupTurn, emptyList(), emptyList(), duplicate)
        assertEquals(TurnPolicy.END_DUPLICATE_CALL, dup.endReason)
        assertEquals(0, dup.callsAttempted)
        assertEquals(0, dup.callsApplied)
        assertEquals(w, dup.state)

        val errors = ScriptedSession(listOf(reply(error = "boom"), reply(error = "boom"), reply(error = "boom")))
        val failed = TurnLoop().run(w, turn(), emptyList(), emptyList(), errors)
        assertEquals(TurnPolicy.END_MODEL_ERROR, failed.endReason)
        assertTrue(failed.failed)
        assertFalse(failed.consumedSlot)
        assertEquals(3, failed.attempts.size)
        assertEquals("model error: boom", failed.noActionReason)
        assertEquals(w, failed.state)
    }

    @Test
    fun wallCapStopsTheRoundWithoutChangingAnything() {
        var now = 0L
        val slow = ScriptedSession(
            listOf(reply(ActionCall("rest", emptyMap()))),
            onSend = { _, _ -> now = 5000L },
        )
        val capped = TurnLoop(clock = { now }, wallCapMs = 1000L)
        val timed = capped.run(world(), turn(), emptyList(), emptyList(), slow)
        assertEquals(TurnPolicy.END_WALL_CAP, timed.endReason)
        assertEquals(0, timed.callsApplied)
        assertTrue(timed.failed)
        assertFalse(timed.consumedSlot)
        assertEquals(world(), timed.state)
    }

    @Test
    fun zeroThinkingSettingsNeverEnableThinkingOnRetry() {
        val session = ScriptedSession(listOf(reply(text = "Thinking..."), reply(ActionCall("rest", emptyMap()))))
        val outcome = TurnLoop().run(
            world(), turn(), emptyList(), emptyList(), session,
            settings = ModelRunSettings(thinkingBudgetTokens = 0),
        )
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals(listOf(false, false), session.sentOptions.map { it.thinkingEnabled })
        assertEquals(listOf(0, 0), session.sentOptions.map { it.thinkingBudgetTokens })
    }
}
