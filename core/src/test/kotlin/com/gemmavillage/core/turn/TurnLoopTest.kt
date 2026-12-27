package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnLoopTest {
    private fun world(): WorldState = WorldGenerator.create("test_world", WorldKind.TEST, 7L)

    private fun spec(state: WorldState, kind: TurnKind = TurnKind.ACTION): TurnSpec = TurnSpec(
        turnId = "t_test_s${state.slot}_${kind.name.lowercase()}",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    private fun reply(call: ActionCall?, text: String = "", thought: String? = null, finish: String = "STOP", error: String? = null): ModelTurnReply =
        ModelTurnReply(
            calls = if (call == null) emptyList() else listOf(call),
            text = text,
            thought = thought,
            finishReason = finish,
            rawText = text,
            error = error,
            thinkingTokens = if (thought != null) 32 else 0,
            outputTokens = 8,
        )

    private class ScriptedSession(
        private val replies: List<(String, RoundOptions) -> ModelTurnReply>,
    ) : ResidentModelSession {
        val prompts = ArrayList<String>()
        val optionsList = ArrayList<RoundOptions>()
        var restarts = 0
        private var index = 0

        override fun restart(options: RoundOptions) {
            restarts += 1
        }

        override fun send(prompt: String, options: RoundOptions): ModelTurnReply {
            prompts += prompt
            optionsList += options
            val fn = replies.getOrNull(index) ?: { _: String, _: RoundOptions -> ModelTurnReply(text = "") }
            index += 1
            return fn(prompt, options)
        }
    }

    private fun settings() = ModelRunSettings(thinkingBudgetTokens = 512, actionMaxOutputTokens = 1024, journalMaxOutputTokens = 1280)

    @Test
    fun lookIsFreeAndItsResultComesBeforeTheActionInTheSameTurn() {
        val state = world()
        val session = ScriptedSession(
            listOf(
                { _, options ->
                    assertFalse("Take is not offered before a look", "take" in options.offeredTools)
                    assertTrue("look_around is offered", "look_around" in options.offeredTools)
                    reply(ActionCall("look_around", emptyMap()), thought = "I want to see.")
                },
                { prompt, options ->
                    assertTrue("Look result reaches the follow-up prompt", prompt.contains("WHAT YOU PERCEIVE"))
                    assertTrue(prompt.contains("Its name is berry_bush_1."))
                    assertTrue("Take is offered after perception", "take" in options.offeredTools)
                    assertTrue("Walk is offered after perception", "walk_to" in options.offeredTools)
                    reply(ActionCall("take", mapOf("target" to "berry_bush_1", "count" to "2")))
                },
            ),
        )
        val loop = TurnLoop()
        val outcome = loop.run(state, spec(state), emptyList(), emptyList(), session, settings())
        assertTrue("Turn succeeds", !outcome.failed)
        assertTrue(outcome.consumedSlot)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals("Info call and action call both recorded as attempts", 2, outcome.attempts.size)
        assertEquals(TurnPolicy.END_INFO_CALL, outcome.attempts[0].endReason)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.attempts[1].endReason)
        assertEquals("The free look does not advance time", state.slot, outcome.state.slot)
        assertEquals("One action call per turn", 1, outcome.callsAttempted)
        assertEquals(1, outcome.callsApplied)
        assertTrue(outcome.lookedAround)
        assertEquals("2 berries taken", 2, outcome.state.resident.inventory["berries"] ?: 0)
        assertTrue(outcome.state.resident.perception != null)
        assertEquals("Fresh conversation for the sequential action", 2, session.restarts)
        assertTrue(outcome.promptLayerTokens.containsKey("perception"))
        assertTrue("Action turn consumed one awake turn", outcome.state.resident.awakeTurnsSinceCompression == 1)
        assertFalse("Chain of thought never enters follow-up prompt", session.prompts[1].contains("I want to see."))
    }

    @Test
    fun secondLookInTheSameTurnIsRefusedWithoutAdvancingTimeAndSheStillActs() {
        val state = world()
        val session = ScriptedSession(
            listOf(
                { _, _ -> reply(ActionCall("look_around", emptyMap())) },
                { _, _ -> reply(ActionCall("look_around", emptyMap())) },
                { prompt, _ ->
                    assertTrue("Refusal is shown to her before the action", prompt.contains("already looked around"))
                    reply(ActionCall("rest", emptyMap()))
                },
            ),
        )
        val outcome = TurnLoop().run(state, spec(state), emptyList(), emptyList(), session, settings())
        assertFalse(outcome.failed)
        assertTrue(outcome.consumedSlot)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals(listOf(TurnPolicy.END_INFO_CALL, TurnPolicy.END_INFO_REFUSED, TurnPolicy.END_ACTION_APPLIED), outcome.attempts.map { it.endReason })
        assertEquals("Second look did not advance time; only the action turn exists", state.slot, outcome.state.slot)
        assertTrue(outcome.state.resident.activity == com.gemmavillage.core.world.Activity.Resting)
        assertTrue(outcome.lookedAround)
    }

    @Test
    fun staleTargetRefusalSpendsTheTurnAndChangesNoWorldContent() {
        val base = world()
        val looked = WorldRules.apply(base, TurnKind.ACTION, ActionCall("look_around", emptyMap())).state
        val moved = looked.copy(resident = looked.resident.copy(x = WorldGenerator.HOME_X + 3, y = WorldGenerator.HOME_Y, infoCallsThisTurn = emptyList()))
        val session = ScriptedSession(listOf({ _, _ -> reply(ActionCall("take", mapOf("target" to "berry_bush_1"))) }))
        val outcome = TurnLoop().run(moved, spec(moved), emptyList(), emptyList(), session, settings())
        assertFalse(outcome.failed)
        assertTrue("A refused valid call spends the turn", outcome.consumedSlot)
        assertEquals(TurnPolicy.END_CALL_REFUSED, outcome.endReason)
        val after = outcome.state
        assertEquals("Position unchanged", moved.resident.pos, after.resident.pos)
        assertEquals("Inventory unchanged", moved.resident.inventory, after.resident.inventory)
        assertEquals("Nodes unchanged", moved.nodes, after.nodes)
        assertEquals("Perception memory unchanged", moved.resident.perception, after.resident.perception)
        assertEquals("Energy unchanged", moved.resident.energy, after.resident.energy)
        assertEquals("Slot unchanged inside TurnLoop", moved.slot, after.slot)
        assertEquals("Turn-spent bookkeeping advances compression counter", 1, after.resident.awakeTurnsSinceCompression)
        assertTrue(outcome.callResult!!.resultText.contains("out of reach"))
    }

    @Test
    fun compressionRoundWritesEntryAndResetsCompressionState() {
        val base = world().copy(resident = world().resident.copy(pendingCompression = true, awakeTurnsSinceCompression = 24))
        val session = ScriptedSession(
            listOf({ prompt, _ ->
                assertTrue(prompt.endsWith("What happened, and what do you want to remember?\nCall exactly one tool now."))
                reply(ActionCall("write_journal", mapOf("entry" to "I remember the berries and the rain.")))
            }),
        )
        val outcome = TurnLoop().run(base, spec(base, TurnKind.JOURNAL), emptyList(), emptyList(), session, settings())
        assertFalse(outcome.failed)
        assertTrue(outcome.consumedSlot)
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, outcome.endReason)
        assertNotNull(outcome.journalEntry)
        assertEquals("I remember the berries and the rain.", outcome.journalEntry!!.text)
        assertEquals(base.slot, outcome.state.resident.lastCompressionSlot)
        assertEquals(0, outcome.state.resident.awakeTurnsSinceCompression)
        assertFalse(outcome.state.resident.pendingCompression)
        assertEquals(1, outcome.state.resident.journalCount)
    }

    private class FakePort : TurnPort {
        val savedCalls = ArrayList<AppliedCall>()
        var lastWarnings: List<String> = emptyList()
        var lastState: WorldState? = null
        var lastConsuming: Boolean? = null
        var lastOutcome: TurnOutcome? = null

        override fun turnExists(turnId: String): Boolean = false
        override fun startTurn(turn: TurnSpec, nowMs: Long): Boolean = true
        override fun callExists(callId: String): Boolean = false
        override fun saveCall(call: AppliedCall, turnId: String, nowMs: Long): Boolean {
            savedCalls += call
            return true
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
            lastWarnings = warnings
            lastState = state
            lastConsuming = consumingSlot
            lastOutcome = outcome
        }
    }

    @Test
    fun failedCompressionRetriesBoundedTimesKeepsDetailedLayerAndLogsFailure() {
        val base = world().copy(
            resident = world().resident.copy(
                pendingCompression = true,
                awakeTurnsSinceCompression = 24,
                lastCompressionSlot = -1L,
            ),
        )
        val thought = "SECRET_CHAIN_OF_THOUGHT"
        val session = ScriptedSession(
            listOf(
                { _, options ->
                    assertEquals(512, options.thinkingBudgetTokens)
                    reply(null, text = "I am thinking.", thought = thought)
                },
                { prompt, options ->
                    assertEquals(256, options.thinkingBudgetTokens)
                    assertFalse("Chain of thought never fed back", prompt.contains(thought))
                    reply(null, text = "Still thinking.", thought = thought)
                },
                { prompt, options ->
                    assertEquals(0, options.thinkingBudgetTokens)
                    assertEquals(false, options.thinkingEnabled)
                    assertFalse("Chain of thought never fed back on retry", prompt.contains(thought))
                    reply(null, text = "No tool call.")
                },
            ),
        )
        val port = FakePort()
        val run = WorldTurnRunner(port = port).runTurn(
            state = base,
            slot = base.slot,
            kind = TurnKind.JOURNAL,
            ownJournal = emptyList(),
            history = listOf(
                PromptHistoryEntry(
                    day = 1, hour = 6, slot = 0L, kind = TurnKind.ACTION, action = "rest",
                    result = "You rested a while.", energy = 99, hunger = 30, health = 90,
                ),
            ),
            session = session,
            settings = settings(),
        )
        assertTrue(run.failed)
        assertEquals(TurnPolicy.END_NO_TOOL_CALL, run.outcome.endReason)
        assertEquals(3, run.outcome.attempts.size)
        assertEquals("Bound: 1 try plus 2 retries", 3, session.prompts.size)
        assertEquals(false, run.outcome.consumedSlot)
        assertTrue("Detailed operations list is retained on failure", run.outcome.failed && run.outcome.state.resident.lastCompressionSlot == base.resident.lastCompressionSlot)
        assertEquals("Compression stays pending", base.resident.pendingCompression, run.state.resident.pendingCompression)
        assertEquals(0, run.state.resident.journalCount)
        assertTrue(port.lastWarnings.any { "compression failed after bounded retries" in it && "detailed events retained" in it })
        assertEquals(false, port.lastConsuming)
        // The events layer was present in the failed compression prompt, showing no silent memory loss.
        assertTrue(session.prompts[0].contains("SINCE YOU LAST REMEMBERED"))
        assertTrue(session.prompts[0].contains("You rested a while."))
    }

    @Test
    fun invalidCallRetriesWithLowerThinkingAndKeepsSeparateReplyHeadroom() {
        val state = world()
        val session = ScriptedSession(
            listOf(
                { _, options ->
                    assertEquals(512, options.thinkingBudgetTokens)
                    assertEquals(1024, options.maxOutputTokens)
                    assertEquals(512, options.maxOutputTokens!! - options.thinkingBudgetTokens!!)
                    reply(ActionCall("walk_to", emptyMap()))
                },
                { prompt, options ->
                    assertEquals(256, options.thinkingBudgetTokens)
                    assertEquals(768, options.maxOutputTokens!! - options.thinkingBudgetTokens!!)
                    assertFalse("Bad call text is not chain of thought", prompt.contains("I will try to walk."))
                    reply(ActionCall("rest", emptyMap()), thought = "I will rest.")
                },
            ),
        )
        val outcome = TurnLoop().run(state, spec(state), emptyList(), emptyList(), session, settings())
        assertFalse(outcome.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals(listOf(TurnPolicy.END_INVALID_CALL, TurnPolicy.END_ACTION_APPLIED), outcome.attempts.map { it.endReason })
        assertEquals(listOf(512, 256), outcome.attempts.map { it.options.thinkingBudgetTokens })
        assertTrue(outcome.attempts.all { it.options.maxOutputTokens!! > it.options.thinkingBudgetTokens!! })
        assertEquals("Journal output cap leaves separate room", 1280 - 512, TurnPolicy.replyRoomTokens(true))
    }

    @Test
    fun exactlyOneActionCallIsAppliedAndExtraCallsAreIgnored() {
        val state = world()
        val session = ScriptedSession(
            listOf({ _, _ ->
                ModelTurnReply(
                    calls = listOf(ActionCall("rest", emptyMap()), ActionCall("look_around", emptyMap())),
                    text = "two calls",
                    finishReason = "STOP",
                )
            }),
        )
        val outcome = TurnLoop().run(state, spec(state), emptyList(), emptyList(), session, settings())
        assertFalse(outcome.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals(1, outcome.callsApplied)
        assertTrue(outcome.state.resident.activity == com.gemmavillage.core.world.Activity.Resting)
        assertTrue("Extra call ignored", outcome.state.resident.perception == null)
        assertTrue(outcome.warnings.any { "extra tool calls ignored" in it })
        assertEquals(1, outcome.attempts.size)
    }

    @Test
    fun noLookIsLoggedAsBehaviorAndModelErrorFailsTurn() {
        val state = world()
        val session = ScriptedSession(listOf({ _, _ -> reply(ActionCall("rest", emptyMap())) }))
        val outcome = TurnLoop().run(state, spec(state), emptyList(), emptyList(), session, settings())
        assertFalse(outcome.lookedAround)
        assertTrue(outcome.consumedSlot)

        val failing = ScriptedSession(List(3) { { _, _ -> reply(null, error = "model down") } })
        val failed = TurnLoop().run(state, spec(state), emptyList(), emptyList(), failing, settings())
        assertTrue(failed.failed)
        assertFalse(failed.consumedSlot)
        assertEquals(3, failed.attempts.size)
        assertEquals(state, failed.state)
    }
}
