package com.gemmavillage.core.turn

import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.PromptBudget
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.tools.ToolCallTextParser
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.Activity
import com.gemmavillage.core.world.BodySensations
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.SleepKind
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
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Round 4 exit test on a TEST world only (in-memory store, no phone, no model file).
 *
 * It runs two full in-world days = 192 turns of 15 minutes with the fast sequential clock and a
 * scripted resident. It includes free look calls before an action, a pre-sleep compression and
 * nap, a full long rest, scheduled compressions every 24 awake turns, a generation overrun that
 * must skip zero turns, and writes the run log plus sample prompts/results to
 * core/build/reports/round4-exit-sim/.
 */
class Phase1ExitSimulationTest {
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
                nextSlotDueMs = 0L,
                lastProcessedSlot = lastProcessedSlot,
                modelId = "simulated-resident",
                modelSha256 = "simulated-no-model-file",
                backend = "SIMULATED",
                actionFormat = "TEXT_FALLBACK_SIM",
                createdAtMs = 0L,
                settings = ModelRunSettings(),
            ),
        )

        /** Mirrors repository history: completed ACTION turns with their final action call and body stats. */
        fun history(residentId: String): List<PromptHistoryEntry> =
            turns
                .filter { it.spec.residentId == residentId && it.spec.kind == TurnKind.ACTION && it.calls.any { c -> c.call.tool !in com.gemmavillage.core.tools.V1Tools.INFO_VERBS } && it.status == "COMPLETED" }
                .sortedWith(compareBy({ it.spec.slot }, { it.createdAtMs }, { it.spec.turnId }))
                .map { turn ->
                    val actionCall = turn.calls.last { c -> c.call.tool !in com.gemmavillage.core.tools.V1Tools.INFO_VERBS }
                    val after = turn.stateAfter ?: state
                    PromptHistoryEntry(
                        day = turn.spec.day,
                        hour = turn.spec.hour,
                        slot = turn.spec.slot,
                        kind = TurnKind.ACTION,
                        action = actionCall.call.tool,
                        result = actionCall.result.resultText,
                        energy = after.resident.energy,
                        hunger = after.resident.hunger,
                        health = after.resident.health,
                    )
                }

        fun saveClockState(newState: WorldState, processedSlot: Long) {
            state = newState
            lastProcessedSlot = processedSlot
            trail += processedSlot
        }
    }

    private class SimPort(private val store: SimStore) : TurnPort {
        override fun turnExists(turnId: String): Boolean = store.turns.any { it.spec.turnId == turnId }

        override fun startTurn(turn: TurnSpec, nowMs: Long): Boolean {
            if (turnExists(turn.turnId)) return false
            store.turns += SimTurn(turn, createdAtMs = nowMs)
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

    private class Capture {
        var firstActionPrompt: String? = null
        var firstLookFollowerPrompt: String? = null
        var firstLookResult: String? = null
        var firstCompressionPrompt: String? = null
        val allPrompts = ArrayList<String>()
    }

    /** Scripted resident: decides from internal simulation state, using free look before some actions. */
    private class SimResident(
        private val store: SimStore,
        private val kind: TurnKind,
        private val state: WorldState,
        private val slot: Long,
        private val capture: Capture,
        private val slow: Boolean,
    ) : ResidentModelSession {
        private val queue = ArrayDeque<ModelTurnReply>()
        private var sent = 0

        init {
            if (kind == TurnKind.JOURNAL) {
                queue += reply(ActionCall("write_journal", mapOf("entry" to "I remember what happened since my last entry.")), thought = "I choose what to carry.")
            } else {
                val wantsLook = state.resident.perception == null || slot % 12L == 0L
                if (wantsLook) {
                    queue += reply(ActionCall("look_around", emptyMap()), thought = "I look before I choose.")
                }
                queue += reply(chooseAction(), thought = "I choose one action.")
            }
        }

        private fun chooseAction(): ActionCall {
            val r = state.resident
            val bush = state.nodes.firstOrNull { it.id == "berry_bush_1" }
            val hasBerries = (r.inventory["berries"] ?: 0) > 0
            return when {
                slot == 4L -> ActionCall("nap", emptyMap())
                slot == 60L -> ActionCall("sleep", emptyMap())
                state.isAtHome() && bush != null && bush.amount > 0 && (r.inventory["berries"] ?: 0) < 5L -> {
                    val count = if (bush.amount >= 2) "2" else "1"
                    ActionCall("take", mapOf("target" to "berry_bush_1", "count" to count))
                }
                hasBerries -> ActionCall("eat", mapOf("item" to "berries"))
                else -> ActionCall("rest", emptyMap())
            }
        }

        private fun reply(call: ActionCall, thought: String? = null): ModelTurnReply {
            val raw = "<|tool_call>call:${call.tool}{${
                call.arguments.entries.joinToString(", ") { (k, v) ->
                    if (k == "count") "$k:$v" else "$k:\"$v\""
                }
            }}<|tool_call|>"
            return ModelTurnReply(
                calls = listOf(call),
                text = raw,
                thought = thought,
                finishReason = "STOP",
                rawText = raw,
                thinkingTokens = if (thought != null) 48 else 0,
                outputTokens = (raw.length + 3) / 4,
            )
        }

        override fun send(prompt: String, options: RoundOptions): ModelTurnReply {
            if (sent == 0) capture.allPrompts += prompt
            if (kind == TurnKind.ACTION && sent == 0 && state.resident.perception == null && capture.firstActionPrompt == null) {
                capture.firstActionPrompt = prompt
            }
            if (kind == TurnKind.ACTION && sent == 1 && capture.firstLookFollowerPrompt == null && prompt.contains("WHAT YOU PERCEIVE")) {
                capture.firstLookFollowerPrompt = prompt
            }
            if (kind == TurnKind.JOURNAL && sent == 0 && capture.firstCompressionPrompt == null) {
                capture.firstCompressionPrompt = prompt
            }
            if (slow && sent == 0) store.clockMs += 12_000L else store.clockMs += 400L
            sent += 1
            return queue.removeFirstOrNull() ?: ModelTurnReply(text = "", finishReason = "STOP")
        }
    }

    private class SimRuntime(
        private val store: SimStore,
        private val capture: Capture,
        private val port: SimPort,
    ) {
        private val runner = WorldTurnRunner(port = port, clock = { store.clockMs })
        val timings = ArrayList<WorldTickScheduler.SlotTiming>()

        fun executeTurn(state: WorldState, slot: Long, kind: TurnKind, slow: Boolean): TurnOutcome {
            val session = SimResident(store, kind, state, slot, capture, slow)
            val run = runner.runTurn(
                state = state,
                slot = slot,
                kind = kind,
                ownJournal = store.journals.filter { it.residentId == state.resident.id },
                history = store.history(state.resident.id),
                session = session,
                settings = store.record().meta.settings,
            )
            if (run.failed) fail("Turn failed in the exit simulation: ${run.outcome.endReason} ${run.outcome.noActionReason}")
            return run.outcome
        }

        /** Mirrors WorldCoordinator.processSlot for a fast TEST world. */
        fun step(dueMs: Long, slow: Boolean): WorldTickScheduler.SlotTiming {
            var state = store.state
            val advances = if (state.slot > store.lastProcessedSlot) 0 else 1
            repeat(advances) { state = WorldRules.advanceSlot(state).state }
            val targetSlot = state.slot
            if (!state.resident.asleep) {
                val kind = WorldRules.turnKindDue(state)
                val outcome = executeTurn(state, targetSlot, kind, slow)
                state = outcome.state
                if (capture.firstLookResult == null) {
                    val look = store.turns.lastOrNull()?.calls?.firstOrNull { it.call.tool == "look_around" && it.result.applied }
                    if (look != null) capture.firstLookResult = look.result.resultText
                }
            }
            state = WorldRules.markEventsSeen(state)
            val ended = store.clockMs
            val scheduler = WorldTickScheduler(WorldClock.FAST_SLOT_REAL_MS, WorldTickScheduler.TICK_MS)
            scheduler.schedule(dueMs)
            val timing = scheduler.finishRound(dueMs, ended, WorldTickScheduler.TEST_NEXT_SLOT_DELAY_MS)
            timings += timing
            assertFalse("Fast clock must never mark a turn as missed", timing.missedSlots > 0)
            store.saveClockState(state, targetSlot)
            return timing
        }
    }

    @Test
    fun twoDay15MinuteExitRunOnATestWorldWithCompressionsNapLongRestAndNoSkippedTurns() {
        val store = SimStore()
        val capture = Capture()
        val port = SimPort(store)
        val runtime = SimRuntime(store, capture, port)
        var dueMs = 0L
        var slowOverrun = false
        var guard = 0
        while (store.lastProcessedSlot < 191L && guard++ < 500) {
            if (store.clockMs < dueMs) store.clockMs = dueMs
            val slow = !slowOverrun && store.lastProcessedSlot == 100L
            val timing = runtime.step(dueMs, slow)
            if (slow) slowOverrun = timing.overran
            dueMs = timing.nextDueMs
        }

        assertEquals("Exactly two full days of 15-minute turns", 192, store.trail.size)
        assertEquals((0L..191L).toList(), store.trail)
        assertEquals("No turn saved twice", store.trail.distinct(), store.trail)
        assertEquals(191L, store.state.slot)
        val nextTurn = WorldRules.advanceSlot(store.state).state
        assertEquals(192L, nextTurn.slot)
        assertEquals(3, WorldClock.dayOf(nextTurn.slot))
        assertEquals(6, WorldClock.hourOf(nextTurn.slot))
        assertEquals(0, WorldClock.minuteOf(nextTurn.slot))
        assertTrue("A generation overrun was injected", slowOverrun)
        assertTrue("Overrun was noticed by the scheduler", runtime.timings.any { it.overran })
        assertTrue("Fast clock skipped zero turns", runtime.timings.all { it.missedSlots == 0 })

        val turnsSorted = store.turns.sortedWith(compareBy({ it.spec.slot }, { it.createdAtMs }, { it.spec.turnId }))
        val actionTurns = turnsSorted.filter { it.spec.kind == TurnKind.ACTION }
        val journalTurns = turnsSorted.filter { it.spec.kind == TurnKind.JOURNAL }
        assertTrue("No failed turns", turnsSorted.none { it.status == "FAILED" })
        assertTrue("Journals were written by compression", journalTurns.size >= 6)
        assertTrue("Compression saved entries", store.journals.size == journalTurns.size)
        assertTrue("Nap happened", actionTurns.any { it.calls.any { c -> c.call.tool == "nap" && c.result.applied } })
        assertTrue("Long rest happened", actionTurns.any { it.calls.any { c -> c.call.tool == "sleep" && c.result.applied } })
        assertTrue("Look calls happened before actions", turnsSorted.any { t -> t.calls.any { it.call.tool == "look_around" } && t.calls.any { it.call.tool !in com.gemmavillage.core.tools.V1Tools.INFO_VERBS } })
        assertTrue("All calls applied", turnsSorted.flatMap { it.calls }.all { it.result.applied })

        // The first compression happened before the nap requested at slot 4.
        val firstJournal = journalTurns.first()
        assertEquals(5L, firstJournal.spec.slot)
        assertTrue(firstJournal.calls.single().call.tool == "write_journal")
        assertEquals(SleepKind.NAP, (firstJournal.stateAfter!!.resident.activity as Activity.Sleeping).kind)
        assertEquals(firstJournal.spec.slot, store.journals.first().slot)
        assertEquals("Nap ran 4 turns then woke", 9L, actionTurns.first { it.spec.slot > 5L }.spec.slot)

        // The long rest started at slot 60 and woke 32 sleep turns later at slot 92.
        val sleepCall = actionTurns.first { it.calls.any { c -> c.call.tool == "sleep" && c.result.applied } }
        assertEquals(60L, sleepCall.spec.slot)
        val longRestState = sleepCall.stateAfter!!
        assertEquals(SleepKind.LONG_REST, (longRestState.resident.activity as Activity.Sleeping).kind)
        assertEquals(92L, actionTurns.first { it.spec.slot > 60L }.spec.slot)

        // Scheduled compressions every 24 awake turns: after 24 action turns since the last entry.
        val journalSlots = journalTurns.map { it.spec.slot }
        assertEquals(listOf(5L, 33L, 58L, 114L, 139L, 164L, 189L), journalSlots)

        // Prompt token counts by layer held within budgets for every round.
        for (turn in turnsSorted) {
            val outcome = turn.outcome ?: continue
            assertEquals(setOf("rules", "moment", "perception", "events", "journal"), outcome.promptLayerTokens.keys)
            assertTrue("All rounds log token counts", outcome.promptTotalTokens > 0)
            assertTrue((outcome.promptLayerTokens["rules"] ?: 9999) <= PromptBudget.RULES_TOKENS)
            assertTrue((outcome.promptLayerTokens["moment"] ?: 9999) <= PromptBudget.MOMENT_TOKENS)
            assertTrue((outcome.promptLayerTokens["events"] ?: 9999) <= PromptBudget.EVENTS_TOKENS)
            assertTrue((outcome.promptLayerTokens["journal"] ?: 9999) <= PromptBudget.JOURNAL_TOKENS)
            assertTrue((outcome.promptLayerTokens["perception"] ?: 9999) <= PromptBudget.PERCEPTION_TOKENS)
            assertTrue("Total tokens within budget", outcome.promptTotalTokens <= PromptBudget.TOTAL_TOKENS)
            assertTrue("No prompt budget overflow", outcome.warnings.none { it.startsWith("prompt budget:") })
            val sum = outcome.promptLayerTokens.values.sum()
            assertTrue("Layer sum $sum fits total ${outcome.promptTotalTokens}", sum <= outcome.promptTotalTokens + 8)
        }
        assertTrue("At least one compression prompt has detailed events", journalTurns.any { it.outcome!!.promptLayerTokens["events"]!! > 0 })
        assertTrue("At least one action prompt has perception from a look", actionTurns.any { it.outcome!!.promptLayerTokens["perception"]!! > 0 })
        assertTrue("Some action prompts have no perception layer", actionTurns.any { it.outcome!!.promptLayerTokens["perception"] == 0 })

        // Sample prompts and look result.
        val actionPrompt = capture.firstActionPrompt!!
        val lookResult = capture.firstLookResult!!
        val compressionPrompt = capture.firstCompressionPrompt!!
        assertTrue(actionPrompt.endsWith("What do you do?\nCall exactly one tool now."))
        assertFalse("Sample base action prompt has no surroundings", actionPrompt.contains("You are at home"))
        assertFalse("Sample base action prompt has no inventory", actionPrompt.contains("You are carrying:"))
        assertFalse("Sample base action prompt has no seen things", actionPrompt.contains("berry bush"))
        assertTrue("Look result has place, things, light, weather", lookResult.contains("WHERE YOU ARE") && lookResult.contains("WHAT YOU SEE") && lookResult.contains("The sun") || lookResult.contains("Grey"))
        assertTrue(compressionPrompt.endsWith("What happened, and what do you want to remember?\nCall exactly one tool now."))
        assertTrue(compressionPrompt.contains("SINCE YOU LAST REMEMBERED"))
        assertTrue(compressionPrompt.contains("WHAT YOU PERCEIVE"))
        assertFalse(compressionPrompt.contains("Day 1"))
        assertFalse(Regex("\\b\\d{1,2}:\\d{2}\\b").containsMatchIn(actionPrompt))
        assertFalse(Regex("\\b\\d{1,2}:\\d{2}\\b").containsMatchIn(compressionPrompt))
        assertFalse("Look result contains no clock number", Regex("\\b\\d{1,2}:\\d{2}\\b").containsMatchIn(lookResult))
        assertNotNull(capture.firstLookFollowerPrompt)

        // Build the run log with layer token counts.
        val rounds = turnsSorted.mapIndexed { index, turn ->
            val outcome = turn.outcome
            RunLogRound(
                order = index + 1,
                turnId = turn.spec.turnId,
                createdAtMs = turn.createdAtMs,
                completedAtMs = turn.completedAtMs,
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
                journalEntries = if (turn.spec.kind == TurnKind.JOURNAL) {
                    store.journals.filter { it.slot == turn.spec.slot }.map { "${it.residentId}: ${it.text}" }
                } else {
                    emptyList()
                },
                durationMs = turn.durationMs,
                promptLayerTokens = outcome?.promptLayerTokens ?: emptyMap(),
                promptTotalTokens = outcome?.promptTotalTokens ?: 0,
                attempts = outcome?.attempts.orEmpty().map { a ->
                    "Attempt ${a.attempt}: ${a.endReason} | thinking budget ${a.options.thinkingBudgetTokens ?: -1} | " +
                        "finish ${a.finishReason ?: "(none)"} | valid ${a.validCall}"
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
            clockConfig = com.gemmavillage.core.config.ClockConfig.summary(store.state.config.clock),
            nextSlotRule = "next turn starts after the previous round ends (+${WorldTickScheduler.TEST_NEXT_SLOT_DELAY_MS} ms); every 15-minute turn is sequential with zero skipped turns",
        )
        val log = RunLogExporter.build(
            meta = meta,
            rounds = rounds,
            journals = store.journals.map { RunLogJournal(it.residentId, it.day, it.slot, it.text) },
            interventions = store.interventions,
        )
        assertTrue(log.startsWith("\uFEFF"))
        assertFalse(log.contains("·"))
        assertTrue(log.contains("Turns: 96 per in-world day | 4 per hour | 15 minutes per turn"))
        assertTrue(log.contains("Prompt version: ${PromptBudget.VERSION}"))
        assertTrue(log.contains("Prompt tokens: rules"))
        assertTrue(log.contains("Looked around: yes"))
        assertTrue(log.contains("Looked around: no"))
        assertTrue(log.contains("==== JOURNALS"))
        assertEquals(store.journals.size, Regex("\\[Day \\d \\| slot \\d+\\] resident_1:").findAll(log).count())

        val outDir = File("build/reports/round4-exit-sim").apply { mkdirs() }
        File(outDir, "run-log.txt").writeText(log, Charsets.UTF_8)
        File(outDir, "prompt-action.txt").writeText(actionPrompt, Charsets.UTF_8)
        File(outDir, "prompt-action-after-look.txt").writeText(capture.firstLookFollowerPrompt!!, Charsets.UTF_8)
        File(outDir, "look-result.txt").writeText(lookResult, Charsets.UTF_8)
        File(outDir, "prompt-compression.txt").writeText(compressionPrompt, Charsets.UTF_8)

        // Snapshot round-trip at the end of the two-day run.
        val encoded = WorldSnapshot.encode(store.state)
        assertEquals(store.state, WorldSnapshot.decode(encoded))
        assertEquals(WorldSnapshot.stateHash(store.state, store.journals), WorldSnapshot.stateHash(WorldSnapshot.decode(encoded), store.journals))
        assertTrue(File(outDir, "run-log.txt").length() > 5_000L)
    }
}
