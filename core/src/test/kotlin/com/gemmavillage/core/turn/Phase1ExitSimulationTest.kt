package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.PromptBudget
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.ToolCallTextParser
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.world.BodySensations
import com.gemmavillage.core.world.CallResult
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldMeta
import com.gemmavillage.core.world.WorldRecord
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldSnapshot
import com.gemmavillage.core.world.WorldSpeed
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.WorldTickScheduler
import com.gemmavillage.core.world.WorldWeather
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Phase 1 exit test, run in the JVM on a TEST world only (in-memory store, no phone, no model
 * file). It mirrors the coordinator loop with the fast test clock, a scripted resident that
 * emits text-form tool calls parsed by [ToolCallTextParser], two force-stops with relaunch
 * (mid-turn at Day 1 16:00 and after sleep before the journal at Day 1 21:00), and writes the
 * run log plus the exact resident prompts to core/build/reports/phase1-exit-sim/.
 */
class Phase1ExitSimulationTest {
    private class SimulatedCrash : RuntimeException("simulated force-stop")

    private class SimTurn(
        val spec: TurnSpec,
        var status: String = "RUNNING",
        var endReason: String? = null,
        var outcome: TurnOutcome? = null,
        val calls: MutableList<AppliedCall> = ArrayList(),
        var bodyStats: String = "",
        var perceptionSummary: String = "",
        var warnings: List<String> = emptyList(),
        var durationMs: Long = 0L,
        var createdAtMs: Long = 0L,
        var completedAtMs: Long = 0L,
        var stateAfter: WorldState? = null,
    )

    private class SimStore {
        val worldId = "test_village"
        var state: WorldState = WorldGenerator.create(worldId, WorldKind.TEST, 7L)
        var lastProcessedSlot: Long = -1L
        var nextSlotDueMs: Long = 0L
        var clockMs: Long = 1_000_000L
        val journals = ArrayList<JournalEntry>()
        val turns = ArrayList<SimTurn>()
        val interventions = ArrayList<RunLogIntervention>()
        val trail = ArrayList<Long>()

        fun record(): WorldRecord = WorldRecord(
            state = state,
            stateHash = WorldSnapshot.stateHash(state, journals),
            meta = WorldMeta(
                worldId = worldId,
                kind = WorldKind.TEST,
                speed = WorldSpeed.FAST,
                paused = false,
                stopped = false,
                nextSlotDueMs = nextSlotDueMs,
                lastProcessedSlot = lastProcessedSlot,
                modelId = "simulated-resident",
                modelSha256 = "simulated-no-model-file",
                backend = "SIMULATED",
                actionFormat = "TEXT_FALLBACK_SIM",
                createdAtMs = 0L,
                settings = ModelRunSettings(),
            ),
        )

        /** Mirrors WorldRepository.history: completed ACTION turns with their tool call and body numbers after the round. */
        fun history(residentId: String): List<PromptHistoryEntry> =
            turns
                .filter {
                    it.spec.residentId == residentId && it.spec.kind == TurnKind.ACTION && it.calls.isNotEmpty() &&
                        (it.status == "COMPLETED" || (it.status == "STOPPED" && it.endReason == "crash_mid_turn"))
                }
                .sortedWith(compareBy({ it.spec.slot }, { it.createdAtMs }, { it.spec.turnId }))
                .map { turn ->
                    // Recovered crash turns have no round_logs row, so their body numbers are unknown (-1).
                    val after = if (turn.status == "COMPLETED") turn.stateAfter ?: state else null
                    PromptHistoryEntry(
                        day = turn.spec.day,
                        hour = turn.spec.hour,
                        slot = turn.spec.slot,
                        kind = TurnKind.ACTION,
                        action = turn.calls.last().call.tool,
                        result = turn.calls.last().result.resultText,
                        energy = after?.resident?.energy ?: -1,
                        hunger = after?.resident?.hunger ?: -1,
                        health = after?.resident?.health ?: -1,
                    )
                }

        /** Mirrors WorldRepository.recoverInterruptedTurns. */
        fun recoverInterruptedTurns(nowMs: Long): Int {
            var updated = 0
            for (turn in turns) {
                if (turn.status == "RUNNING") {
                    turn.status = "STOPPED"
                    turn.endReason = "crash_mid_turn"
                    turn.completedAtMs = nowMs
                    turn.warnings = listOf("recovered after force-stop: turn marked STOPPED (crash_mid_turn); its slot is not replayed")
                    updated += 1
                }
            }
            if (updated > 0) lastProcessedSlot = maxOf(state.slot, lastProcessedSlot)
            return updated
        }

        fun saveClockState(newState: WorldState, processedSlot: Long, nextDueMs: Long) {
            state = newState
            lastProcessedSlot = processedSlot
            nextSlotDueMs = nextDueMs
            trail += processedSlot
        }
    }

    private class SimPort(
        private val store: SimStore,
        var crashOnSaveCallTurnId: String? = null,
    ) : TurnPort {
        override fun turnExists(turnId: String): Boolean = store.turns.any { it.spec.turnId == turnId }

        override fun startTurn(turn: TurnSpec, nowMs: Long): Boolean {
            if (turnExists(turn.turnId)) return false
            val sim = SimTurn(turn, createdAtMs = nowMs)
            store.turns += sim
            return true
        }

        override fun callExists(callId: String): Boolean =
            store.turns.any { turn -> turn.calls.any { it.callId == callId } }

        override fun saveCall(call: AppliedCall, turnId: String, nowMs: Long): Boolean {
            val turn = store.turns.first { it.spec.turnId == turnId }
            turn.calls += call
            if (call.result.applied) {
                store.state = call.result.state
                call.result.journalEntry?.let { store.journals += it }
            }
            if (crashOnSaveCallTurnId == turnId) {
                crashOnSaveCallTurnId = null
                throw SimulatedCrash()
            }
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
            val sim = store.turns.first { it.spec.turnId == turn.turnId }
            sim.status = when {
                outcome.failed -> "FAILED"
                outcome.endReason == TurnPolicy.END_STOP_TURN -> "STOPPED"
                else -> "COMPLETED"
            }
            sim.endReason = outcome.endReason
            sim.outcome = outcome
            sim.bodyStats = bodyStats
            sim.perceptionSummary = perceptionSummary
            sim.warnings = warnings
            sim.durationMs = durationMs
            sim.completedAtMs = nowMs
            sim.stateAfter = state
            if (consumingSlot) {
                store.state = state
                if (turn.slot > store.lastProcessedSlot) store.lastProcessedSlot = turn.slot
            }
        }
    }

    /** Scripted resident: decides from the prompt, emits text-form tool syntax, and injects bounded failures. */
    private class SimResident(private val store: SimStore, private val kind: TurnKind, private val capture: Capture) : ResidentModelSession {
        private var attempt = 0

        override fun send(prompt: String, options: RoundOptions): ModelTurnReply {
            val currentAttempt = attempt
            attempt += 1
            val clock = Regex("Day (\\d+), (\\d\\d):00 \\(").find(prompt)
            val day = clock?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val hour = clock?.groupValues?.get(2)?.toIntOrNull() ?: 0
            capture.record(prompt, kind, day, hour, currentAttempt)

            val slow = kind == TurnKind.ACTION && day == 2 && hour == 12
            store.clockMs += if (slow && currentAttempt == 0) 25_500L else 400L

            fun replyFromText(raw: String, finish: String = "STOP", withThought: Boolean = true): ModelTurnReply {
                val calls = ToolCallTextParser.parseAll(raw)
                val thought = if (withThought && currentAttempt == 0) "I look at what is around me and choose one thing to do." else null
                return ModelTurnReply(
                    calls = calls,
                    text = raw,
                    thought = thought,
                    finishReason = finish,
                    rawText = raw,
                    thinkingTokens = if (thought != null) 64 else 0,
                    outputTokens = (raw.length + 3) / 4,
                )
            }

            if (kind == TurnKind.JOURNAL) {
                if (currentAttempt == 0) {
                    val prose = "I think back over the day for a moment."
                    return ModelTurnReply(
                        calls = emptyList(),
                        text = prose,
                        thought = "It was a full day; I want to remember the walk and the berries.",
                        finishReason = "STOP",
                        rawText = prose,
                        thinkingTokens = 96,
                        outputTokens = 10,
                    )
                }
                val entry = "I walked between home and the berry bush, gathered and ate berries, rested, and slept at home."
                return replyFromText("<|tool_call>call:write_journal{entry:\"$entry\"}<|tool_call|>")
            }

            // Action rounds: forced retry examples.
            if (day == 1 && hour == 7 && currentAttempt == 0) {
                val prose = "I think about the morning and the berry bush nearby."
                return ModelTurnReply(calls = emptyList(), text = prose, thought = "Where should I go?", finishReason = "STOP", rawText = prose, thinkingTokens = 120, outputTokens = 11)
            }
            if (day == 2 && hour == 10 && currentAttempt == 0) {
                val raw = "I am still thinking about what would be good to do this hour and..."
                return ModelTurnReply(calls = emptyList(), text = raw, thought = "Let me think this through in detail.", finishReason = "MAX_TOKENS", rawText = raw, thinkingTokens = 512, outputTokens = 20)
            }

            val carrying = Regex("You are carrying: ([^.]*)\\.").find(prompt)?.groupValues?.get(1).orEmpty()
            val hasBerries = carrying.contains("berr")
            val bushBerries = Regex("A berry bush is at your feet, with (\\d+) berr").find(prompt)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val action: Pair<String, Map<String, String>> = when (day to hour) {
                (1 to 6) -> "walk_to" to mapOf("target" to "berry_bush_1")
                (1 to 7), (1 to 8) -> if (bushBerries >= 2) "take" to mapOf("target" to "berry_bush_1", "count" to "2") else "rest" to emptyMap()
                (1 to 9), (1 to 18) -> "walk_to" to mapOf("target" to "home")
                (1 to 11), (1 to 16) -> if (hasBerries) "eat" to mapOf("item" to "berries") else "rest" to emptyMap()
                (1 to 13) -> "walk_to" to mapOf("target" to "berry_bush_1")
                (1 to 14) -> if (bushBerries >= 1) "take" to mapOf("target" to "berry_bush_1", "count" to "1") else "rest" to emptyMap()
                (1 to 21), (2 to 21) -> "sleep" to emptyMap()
                (2 to 6) -> "walk_to" to mapOf("target" to "berry_bush_1")
                (2 to 9) -> "walk_to" to mapOf("target" to "home")
                (2 to 8), (2 to 12), (2 to 16) -> if (hasBerries) "eat" to mapOf("item" to "berries") else "rest" to emptyMap()
                else -> "rest" to emptyMap()
            }
            val argText = action.second.entries.joinToString(", ") { (key, value) ->
                if (key == "count") "$key:$value" else "$key:\"$value\""
            }
            val raw = "<|tool_call>call:${action.first}{$argText}<|tool_call|>"
            return replyFromText(raw)
        }
    }

    private class Capture {
        var firstActionPrompt: String? = null
        var firstJournalPrompt: String? = null
        var day2ActionPrompt: String? = null
        val all = ArrayList<String>()

        fun record(prompt: String, kind: TurnKind, day: Int, hour: Int, attempt: Int) {
            if (all.isEmpty()) all += prompt
            if (kind == TurnKind.JOURNAL && firstJournalPrompt == null) firstJournalPrompt = prompt
            if (kind == TurnKind.ACTION && day == 1 && hour == 6 && attempt == 0 && firstActionPrompt == null) firstActionPrompt = prompt
            if (kind == TurnKind.ACTION && day == 2 && hour == 9 && attempt == 0 && day2ActionPrompt == null) day2ActionPrompt = prompt
        }
    }

    private class SimRuntime(
        private val store: SimStore,
        private val capture: Capture,
        private val port: SimPort,
        var crashAfterSleepBeforeJournal: Boolean = false,
    ) {
        private val runner = WorldTurnRunner(port = port, clock = { store.clockMs })
        private var crashedAfterSleep = false
        val timings = ArrayList<WorldTickScheduler.SlotTiming>()

        private fun executeTurn(state: WorldState, slot: Long, kind: TurnKind): TurnOutcome {
            val settings = store.record().meta.settings
            val session = SimResident(store, kind, capture)
            val run = runner.runTurn(
                state = state,
                slot = slot,
                kind = kind,
                ownJournal = store.journals.filter { it.residentId == state.resident.id },
                history = store.history(state.resident.id),
                session = session,
                settings = settings,
            )
            if (run.failed) fail("Turn failed in the exit simulation: ${run.outcome.endReason} ${run.outcome.noActionReason}")
            return run.outcome
        }

        /** Mirrors WorldCoordinator.processSlot for a fast TEST world. */
        fun step() {
            var rec = store.record()
            var state = rec.state
            if (state.resident.asleep &&
                state.resident.journaledDay != WorldClock.dayOf(state.slot) &&
                WorldClock.isNightSleepHour(WorldClock.hourOf(state.slot))
            ) {
                // Pending journal at the held slot.
                state = executeTurn(state, state.slot, TurnKind.JOURNAL).state
            }
            val advances = if (state.slot > store.lastProcessedSlot) 0 else 1
            repeat(advances) { state = WorldRules.advanceSlot(state).state }
            val targetSlot = state.slot
            if (!state.resident.asleep) {
                val action = executeTurn(state, targetSlot, TurnKind.ACTION)
                state = action.state
                if (action.startJournalTurn && state.resident.asleep) {
                    if (crashAfterSleepBeforeJournal && !crashedAfterSleep) {
                        crashedAfterSleep = true
                        store.interventions += RunLogIntervention(
                            store.clockMs, "FORCE_STOP_SIMULATED", targetSlot,
                            "force-stop after sleep action committed and before the journal turn (slot $targetSlot); relaunch must finish the pending journal at this slot",
                        )
                        throw SimulatedCrash()
                    }
                    state = executeTurn(state, targetSlot, TurnKind.JOURNAL).state
                }
            }
            state = WorldRules.markEventsSeen(state)
            val ended = store.clockMs
            val due = store.nextSlotDueMs
            val scheduler = WorldTickScheduler(WorldClock.FAST_SLOT_REAL_MS, WorldTickScheduler.TICK_MS)
            scheduler.schedule(due)
            val timing = scheduler.finishRound(due, ended, WorldTickScheduler.TEST_NEXT_SLOT_DELAY_MS)
            timings += timing
            assertFalse("Fast clock must never mark a slot as missed", timing.missedSlots > 0)
            store.saveClockState(state, targetSlot, timing.nextDueMs)
        }
    }

    @Test
    fun twoDayExitTestOnATestWorldWithRetriesTextToolsAndForceStops() {
        val store = SimStore()
        val capture = Capture()
        val crashTurnId = "t_test_village_s10_action"
        val port1 = SimPort(store, crashOnSaveCallTurnId = crashTurnId)
        val runtime1 = SimRuntime(store, capture, port1)

        val allTimings = ArrayList<WorldTickScheduler.SlotTiming>()
        var crashes = 0

        fun fastForwardClock() {
            if (store.clockMs < store.nextSlotDueMs) store.clockMs = store.nextSlotDueMs
        }

        // Phase A: run until the mid-day mid-turn force-stop at slot 10 (Day 1, 16:00).
        try {
            var guard = 0
            while (store.lastProcessedSlot < 47 && guard++ < 100) {
                fastForwardClock()
                runtime1.step()
            }
        } catch (crash: SimulatedCrash) {
            crashes += 1
            allTimings += runtime1.timings
            store.interventions += RunLogIntervention(
                store.clockMs, "FORCE_STOP_SIMULATED", store.state.slot,
                "force-stop during the action at slot ${store.state.slot} after its call was saved; snapshot holds the applied action, turn left RUNNING",
            )
        }
        assertEquals("Crash A must trigger", 1, crashes)
        assertEquals("Snapshot holds slot 10 after the applied call", 10L, store.state.slot)
        val runningAfterCrash = store.turns.count { it.status == "RUNNING" }
        assertEquals("One turn is left RUNNING by the force-stop", 1, runningAfterCrash)
        val inventoryAtCrash = store.state.resident.inventory["berries"] ?: 0
        val recoveredA = store.recoverInterruptedTurns(store.clockMs)
        assertEquals(1, recoveredA)
        assertEquals(10L, store.lastProcessedSlot)
        store.nextSlotDueMs = store.clockMs

        // Relaunch 1: the crashed slot 10 is not replayed and not skipped; slot 11 comes next.
        // Phase B runs until the second force-stop right after the Day 1 sleep action, before the journal.
        val port2 = SimPort(store)
        val runtime2 = SimRuntime(store, capture, port2, crashAfterSleepBeforeJournal = true)
        var crashBSlot: Long? = null
        try {
            var guard = 0
            while (store.lastProcessedSlot < 47 && guard++ < 100) {
                fastForwardClock()
                runtime2.step()
            }
        } catch (crash: SimulatedCrash) {
            crashes += 1
            crashBSlot = store.lastProcessedSlot
            allTimings += runtime2.timings
            store.interventions += RunLogIntervention(
                store.clockMs, "FORCE_STOP_SIMULATED", store.lastProcessedSlot,
                "force-stop after the sleep action at slot ${store.lastProcessedSlot}; journal turn not started yet",
            )
        }
        assertEquals("Crash B must trigger", 2, crashes)
        assertEquals(15L, crashBSlot)
        assertTrue("Asleep with no journal yet", store.state.resident.asleep)
        assertEquals(0, store.state.resident.journaledDay)
        assertEquals("No journal written before the relaunch", 0, store.journals.size)
        val inventoryAtSleepCrash = store.state.resident.inventory["berries"] ?: 0
        assertEquals(inventoryAtCrash, inventoryAtSleepCrash)

        // Relaunch 2: the pending journal is finished at the held slot before the clock moves on.
        val port3 = SimPort(store)
        val runtime3 = SimRuntime(store, capture, port3)
        fastForwardClock()
        runtime3.step()
        assertEquals("Pending journal finished at slot 15", 1, store.journals.size)
        assertEquals(15L, store.journals.first().slot)
        assertEquals(1, store.state.resident.journaledDay)
        assertEquals("The pending journal step advanced one slot only", 16L, store.state.slot)

        var guard = 0
        while (store.lastProcessedSlot < 47 && guard++ < 100) {
            fastForwardClock()
            runtime3.step()
        }
        allTimings += runtime3.timings

        // ----- Exit criteria -----
        val turnsSorted = store.turns.sortedWith(compareBy({ it.spec.slot }, { it.createdAtMs }, { it.spec.turnId }))
        assertEquals("Last hour of Day 2 processed (slot 47 = Day 2, 05:00)", 47L, store.state.slot)
        assertEquals(2, WorldClock.dayOf(store.state.slot))
        assertEquals(5, WorldClock.hourOf(store.state.slot))
        assertTrue("Still asleep until 06:00, two full days complete", store.state.resident.asleep)
        assertEquals(47L, store.lastProcessedSlot)

        // 1. Both journals saved.
        assertEquals(2, store.journals.size)
        assertEquals(listOf(1, 2), store.journals.map { it.day })
        assertTrue(store.journals.all { it.text == "I walked between home and the berry bush, gathered and ate berries, rested, and slept at home." })
        assertTrue(store.journals.all { it.x >= 0 && it.y >= 0 && it.place.isNotBlank() })
        val journalTurns = turnsSorted.filter { it.spec.kind == TurnKind.JOURNAL }
        assertEquals(2, journalTurns.size)
        assertEquals(listOf(15L, 39L), journalTurns.map { it.spec.slot })
        assertTrue(journalTurns.all { it.status == "COMPLETED" && it.endReason == TurnPolicy.END_JOURNAL_WRITTEN })
        assertEquals(15L, WorldClock.slotOf(1, 21))
        assertEquals("Journal was written at the 21:00 slot with a text-form tool call", 15L, store.journals[0].slot)

        // 2. Zero skipped hours: every awake hour has one action turn, every night hour advanced asleep.
        val actionTurns = turnsSorted.filter { it.spec.kind == TurnKind.ACTION }
        assertEquals(32, actionTurns.size)
        val expectedAwake = (0L..15L).toList() + (24L..39L).toList()
        assertEquals(expectedAwake, actionTurns.map { it.spec.slot })
        assertEquals("No action turn runs during the night hours 22:00-05:00", 0, actionTurns.count { it.spec.hour in 0..5 })
        assertEquals("The 21:00 turns are the sleep actions", 2, actionTurns.count { it.spec.hour == 21 && it.calls.single().call.tool == "sleep" })
        assertTrue("Slot 10 was covered by the crashed turn", actionTurns.any { it.spec.slot == 10L && it.status == "STOPPED" && it.calls.single().result.applied })
        assertTrue("Slots after sleep begin at 22:00 for the held slot", actionTurns.first { it.spec.slot > 15L }.spec.slot == 24L)
        val sortedTrail = store.trail.sorted()
        assertEquals("No slot saved twice", sortedTrail.distinct(), sortedTrail)
        // Slot 10 was saved by the crashed turn's call; slot 15 was saved by the sleep turn. Neither
        // slot ran saveClockState because the force-stop came before it. Every other slot was saved once.
        val expectedTrail = (0L..9L).toList() + (11L..14L).toList() + (16L..47L).toList()
        assertEquals("Every slot except the two force-stop slots saved once", expectedTrail, sortedTrail)

        // 3. Walk refusals near zero: all calls applied, no refused or invalid calls, walk takes target names only.
        val allCalls = turnsSorted.flatMap { turn -> turn.calls.map { turn to it } }
        assertTrue("Expected valid calls only", allCalls.isNotEmpty())
        assertTrue("Every stored call applied; refused calls: ${allCalls.count { !it.second.result.applied }}", allCalls.all { it.second.result.applied })
        val walkCalls = allCalls.filter { it.second.call.tool == "walk_to" }
        assertTrue("Walks happened in the sim", walkCalls.size >= 6)
        assertTrue(walkCalls.all { it.second.call.arguments.keys == setOf("target") })
        assertTrue(walkCalls.all { it.second.call.arguments["target"] in setOf("home", "berry_bush_1") })
        assertTrue("No refused walk results", allCalls.none { it.second.result.resultText.contains("no path", true) || it.second.result.resultText.contains("no place called", true) })
        assertTrue("No coordinate arguments anywhere", allCalls.none { "x" in it.second.call.arguments.keys || "y" in it.second.call.arguments.keys })

        // 4. No round without a tool call is ever completed.
        assertEquals("No FAILED turns", 0, turnsSorted.count { it.status == "FAILED" })
        assertEquals("No TURN_FAILED interventions", 0, store.interventions.count { it.kind == "TURN_FAILED" })
        for (turn in turnsSorted) {
            if (turn.status == "COMPLETED") {
                assertTrue("Completed ${turn.spec.kind} turn at slot ${turn.spec.slot} must carry a valid tool call", turn.calls.isNotEmpty())
                assertTrue(turn.calls.single().result.applied)
                assertTrue(turn.endReason == TurnPolicy.END_ACTION_APPLIED || turn.endReason == TurnPolicy.END_JOURNAL_WRITTEN)
                assertEquals(1, turn.calls.size)
            }
            assertTrue("No turn ends as no_tool_call/invalid_call/budget_exhausted", turn.endReason !in setOf(TurnPolicy.END_NO_TOOL_CALL, TurnPolicy.END_INVALID_CALL, TurnPolicy.END_BUDGET_EXHAUSTED, TurnPolicy.END_MODEL_ERROR))
        }
        val retriedNoCall = turnsSorted.filter { turn -> turn.outcome?.attempts?.size ?: 0 >= 2 }
        assertTrue("Retries happened for no-tool-call and budget-exhausted replies", retriedNoCall.size >= 4)
        val day1Hour7 = actionTurns.first { it.spec.slot == 1L }
        assertEquals(listOf(TurnPolicy.END_NO_TOOL_CALL, TurnPolicy.END_ACTION_APPLIED), day1Hour7.outcome!!.attempts.map { it.endReason })
        assertEquals(listOf(512, 256), day1Hour7.outcome!!.attempts.map { it.options.thinkingBudgetTokens })
        assertEquals(listOf(true, true), day1Hour7.outcome!!.attempts.map { it.options.thinkingEnabled })
        val day2Hour10 = actionTurns.first { it.spec.slot == 28L }
        assertEquals(listOf(TurnPolicy.END_BUDGET_EXHAUSTED, TurnPolicy.END_ACTION_APPLIED), day2Hour10.outcome!!.attempts.map { it.endReason })
        assertEquals(listOf(512, 256), day2Hour10.outcome!!.attempts.map { it.options.thinkingBudgetTokens })
        assertFalse("Thinking is reduced on retry", day2Hour10.outcome!!.attempts[1].options.thinkingEnabled!! && day2Hour10.outcome!!.attempts[1].options.thinkingBudgetTokens == 512)
        for (journal in journalTurns) {
            assertEquals(listOf(TurnPolicy.END_NO_TOOL_CALL, TurnPolicy.END_JOURNAL_WRITTEN), journal.outcome!!.attempts.map { it.endReason })
            assertEquals(listOf(512, 256), journal.outcome!!.attempts.map { it.options.thinkingBudgetTokens })
        }

        // 5. Force-stop/relaunch recovery proven: inventory and journals intact, no replay, slot 10 not re-run.
        val crashedTurn = turnsSorted.single { it.spec.slot == 10L }
        assertEquals("STOPPED", crashedTurn.status)
        assertEquals("crash_mid_turn", crashedTurn.endReason)
        assertTrue(crashedTurn.calls.single().result.applied)
        assertEquals("The crashed slot is not replayed under a new turn id", 1, turnsSorted.count { it.spec.slot == 10L })
        val firstAfterCrash = actionTurns.first { it.spec.slot == 11L }
        assertEquals("Next turn after relaunch is slot 11", 11L, firstAfterCrash.spec.slot)
        // Inventory: took 5 berries over Day 1 (2+2+1) and ate 2 on Day 1, 3 on Day 2 -> 0 left.
        assertEquals(0, store.state.resident.inventory["berries"] ?: 0)
        assertTrue("Carried berries at mid-day crash", inventoryAtCrash > 0)
        assertTrue("Journal is not duplicated by the relaunch", store.journals.map { it.day }.distinct().size == 2)

        // 6. Every round logs prompt layer token counts, raw output, finish reason, thinking and output tokens.
        for (turn in turnsSorted) {
            val outcome = turn.outcome ?: continue
            assertEquals(setOf("rules", "body", "recent", "today", "journal"), outcome.promptLayerTokens.keys)
            assertTrue("Total prompt tokens for ${turn.spec.turnId}", outcome.promptTotalTokens > 0)
            val sum = outcome.promptLayerTokens.values.sum()
            assertTrue("Layer sum ($sum) fits within total (${outcome.promptTotalTokens})", sum <= outcome.promptTotalTokens + 8)
            assertTrue(outcome.attempts.isNotEmpty())
            assertTrue(outcome.rawOutput.isNotBlank())
            assertNotNull(outcome.finishReason)
            assertTrue(outcome.attempts.all { it.options.thinkingBudgetTokens != null && it.options.maxOutputTokens != null })
        }
        assertTrue("At least one slow round overran the 20 s slot without skipping an hour", allTimings.any { it.overran && it.missedSlots == 0 })
        assertTrue(allTimings.all { it.missedSlots == 0 })

        // 7. Prompts captured: exact first action, first journal, and a Day 2 action prompt with the Day 1 journal.
        val firstActionPrompt = capture.firstActionPrompt!!
        val firstJournalPrompt = capture.firstJournalPrompt!!
        val day2ActionPrompt = capture.day2ActionPrompt!!
        val fresh = WorldGenerator.create("test_village", WorldKind.TEST, 7L)
        assertEquals("First action prompt is the fresh layered prompt", ResidentPrompts.build(fresh, emptyList(), TurnKind.ACTION), firstActionPrompt)
        assertTrue(firstActionPrompt.endsWith("\nWhat do you do?\nCall exactly one tool now."))
        assertTrue(firstActionPrompt.contains("You are at home, a dry shelter in a meadow."))
        assertFalse("No numeric body stats in the resident prompt", firstActionPrompt.contains("/100"))
        assertTrue(firstJournalPrompt.contains("EARLIER TODAY"))
        assertTrue(firstJournalPrompt.contains("You took 2 berries from the berry bush."))
        assertTrue("The action saved by the crashed turn at 16:00 is remembered in the day's events", firstJournalPrompt.contains("16:00 You ate the berries."))
        val expectedWeatherLines = (1L..15L)
            .filter { WorldWeather.weatherFor(7L, it) != WorldWeather.weatherFor(7L, it - 1) }
            .map { slot ->
                val hour = String.format(java.util.Locale.US, "%02d:00", WorldClock.hourOf(slot))
                val label = WorldConfig.DEFAULT.phenomena.labelFor(WorldWeather.weatherFor(7L, slot))
                "- $hour The weather changed to $label."
            }
        assertTrue("Seeded weather changes appear in the journal prompt", expectedWeatherLines.isNotEmpty())
        for (line in expectedWeatherLines) assertTrue("Missing seeded weather line: $line", firstJournalPrompt.contains(line))
        assertTrue(firstJournalPrompt.contains("OWN JOURNAL (other residents cannot read this)\n(none)"))
        assertTrue(firstJournalPrompt.endsWith("\nWhat happened today, and what do you want to remember?\nCall exactly one tool now."))
        assertTrue(day2ActionPrompt.contains("OWN JOURNAL (other residents cannot read this)"))
        assertTrue("Day 2 prompt carries the Day 1 journal", day2ActionPrompt.contains("- Day 1: I walked between home and the berry bush"))
        assertTrue(day2ActionPrompt.contains("LAST FEW HOURS"))
        assertTrue(day2ActionPrompt.contains("EARLIER TODAY"))
        assertFalse(day2ActionPrompt.contains("/100"))

        // ----- Artifacts: run log and exact prompts -----
        val outDir = File("build/reports/phase1-exit-sim").apply { mkdirs() }
        val rounds = turnsSorted.mapIndexed { index, turn ->
            val outcome = turn.outcome
            RunLogRound(
                order = index + 1,
                turnId = turn.spec.turnId,
                createdAtMs = turn.createdAtMs,
                completedAtMs = if (turn.completedAtMs > 0L) turn.completedAtMs else null,
                slot = turn.spec.slot,
                day = turn.spec.day,
                hour = turn.spec.hour,
                kind = turn.spec.kind.name,
                status = turn.status,
                endReason = turn.endReason,
                bodyStats = turn.bodyStats,
                perceptionSummary = turn.perceptionSummary,
                thought = outcome?.thought,
                modelText = outcome?.modelText.orEmpty(),
                calls = turn.calls.map { RunLogCall(it.call.tool, it.call.arguments.toString(), it.result.applied, it.result.resultText) },
                noActionReason = outcome?.noActionReason,
                warnings = turn.warnings,
                journalEntries = if (turn.spec.kind == TurnKind.JOURNAL && turn.status == "COMPLETED") {
                    store.journals.filter { it.slot == turn.spec.slot }.map { "${it.residentId}: ${it.text}" }
                } else {
                    emptyList()
                },
                durationMs = turn.durationMs,
                promptLayerTokens = outcome?.promptLayerTokens ?: emptyMap(),
                promptTotalTokens = outcome?.promptTotalTokens ?: 0,
                attempts = outcome?.attempts.orEmpty().map { attempt ->
                    "Attempt ${attempt.attempt}: ${attempt.endReason} | thinking budget ${attempt.options.thinkingBudgetTokens ?: -1} | " +
                        "finish ${attempt.finishReason ?: "(none)"} | thinking tokens ${attempt.thinkingTokens} | output tokens ${attempt.outputTokens} | valid ${attempt.validCall}"
                },
                rawOutput = outcome?.rawOutput.orEmpty(),
                finishReason = outcome?.finishReason,
                thinkingTokens = outcome?.thinkingTokens ?: 0,
                outputTokens = outcome?.outputTokens ?: 0,
            )
        }
        val meta = RunLogMeta(
            worldId = "test_village",
            worldKind = "TEST (core JVM simulation; no phone, no model file)",
            seed = 7L,
            modelId = "simulated-resident scripted text-form model",
            backend = "SIMULATED",
            actionFormat = "TEXT_FALLBACK_SIM",
            thinkingEnabled = true,
            thinkingBudgetTokens = 512,
            actionMaxOutputTokens = 1024,
            journalMaxOutputTokens = 1280,
            temperature = 0.8,
            topP = 0.95,
            topK = 40,
            contextTokens = 8192,
            clockSpeed = "FAST",
            slotDurationMs = WorldClock.FAST_SLOT_REAL_MS,
            tickMs = WorldTickScheduler.TICK_MS,
            worldCreatedAtMs = 0L,
            runStartedAtMs = turnsSorted.first().createdAtMs,
            runEndedAtMs = turnsSorted.maxOf { it.completedAtMs },
            modelSha256 = "simulated-no-model-file",
            promptVersion = PromptBudget.VERSION,
            bodyConfig = BodySensations.configSummary(store.state.body),
            weatherConfig = WorldWeather.configSummary(store.state.config.weather),
            nextSlotRule = "next slot starts after the previous round ends (+${WorldTickScheduler.TEST_NEXT_SLOT_DELAY_MS} ms); every in-world hour gets a turn",
        )
        val log = RunLogExporter.build(
            meta = meta,
            rounds = rounds,
            journals = store.journals.map { RunLogJournal(it.residentId, it.day, it.slot, it.text) },
            interventions = store.interventions,
        )
        assertTrue(log.startsWith("\uFEFF"))
        assertFalse(log.contains("·"))
        assertTrue(log.contains("Prompt tokens: rules"))
        assertTrue(log.contains("Raw model output:"))
        assertTrue(log.contains("Finish reason:"))
        assertTrue(log.contains("Tokens: thinking"))
        assertTrue(log.contains("Seed: 7"))
        assertTrue(log.contains("Sampling: temperature 0.80 | top_p 0.95 | top_k 40"))
        assertTrue(log.contains("Context: 8192 tokens"))
        assertTrue(log.contains("Prompt version: ${PromptBudget.VERSION}"))
        assertTrue(log.contains("Weather config: ${WorldWeather.configSummary()}"))
        assertTrue(log.contains("==== JOURNALS"))
        assertTrue(log.contains("[Day 1 | slot 15] resident_1: I walked between home and the berry bush"))
        assertTrue(log.contains("[Day 2 | slot 39] resident_1: I walked between home and the berry bush"))
        assertEquals(2, Regex("\\[Day \\d \\| slot \\d+\\] resident_1:").findAll(log).count())

        File(outDir, "run-log.txt").writeText(log, Charsets.UTF_8)
        File(outDir, "prompt-action-day1-0600.txt").writeText(firstActionPrompt, Charsets.UTF_8)
        File(outDir, "prompt-journal-day1-2100.txt").writeText(firstJournalPrompt, Charsets.UTF_8)
        File(outDir, "prompt-action-day2-0600.txt").writeText(day2ActionPrompt, Charsets.UTF_8)

        // Round-trip snapshot proof: the final state survives encode/decode with journals.
        val encoded = WorldSnapshot.encode(store.state)
        assertEquals(store.state, WorldSnapshot.decode(encoded))
        assertEquals(WorldSnapshot.stateHash(store.state, store.journals), WorldSnapshot.stateHash(WorldSnapshot.decode(encoded), store.journals))
        assertTrue(File(outDir, "run-log.txt").length() > 5_000L)
    }
}
