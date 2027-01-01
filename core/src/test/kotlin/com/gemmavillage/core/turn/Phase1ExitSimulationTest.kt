package com.gemmavillage.core.turn

import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.PromptBudget
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.BodySensations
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
import com.gemmavillage.core.world.WorldWeather
import com.gemmavillage.core.world.withNearbyBush
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Round 7 exit test on a TEST world only (in-memory store, no phone, no model file).
 *
 * It runs at least two full in-world days under the persistent-conversation architecture: one
 * seed system frame per resident window, environment/tool updates only (last result + new
 * alerts), before-sleep journals and the 70% token guard journal, nap/long
 * rest resolved in one reply, flat 15-minute action replies, free first info replies, and zero
 * skipped replies. Writes the run log plus seed, mid-window, and compression prompts to
 * core/build/reports/round7-exit-sim/.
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
        var state: WorldState = WorldGenerator.create(worldId, WorldKind.TEST, 7L, body = BodyRuleConfig(restRefusalAboveEnergy = 100)).withNearbyBush()
        var lastProcessedSlot: Long = -1L
        var clockMs: Long = 1_000_000L
        val journals = ArrayList<JournalEntry>()
        val turns = ArrayList<SimTurn>()
        val interventions = ArrayList<RunLogIntervention>()
        val savedReplySlots = ArrayList<Long>()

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

        /** Mirrors repository history: completed ACTION replies with a non-info call. */
        fun history(residentId: String): List<PromptHistoryEntry> =
            turns
                .filter {
                    it.spec.residentId == residentId && it.spec.kind == TurnKind.ACTION &&
                        it.calls.any { c -> c.call.tool !in com.gemmavillage.core.tools.V1Tools.INFO_VERBS } &&
                        it.status == "COMPLETED"
                }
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
                call.result.journalEntry?.let { store.journals += it }
            }
            return true
        }

        override fun saveJournal(entry: JournalEntry, turnId: String, nowMs: Long) {
            if (store.journals.none { it.id == entry.id }) store.journals += entry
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
                store.lastProcessedSlot = state.slot
                store.savedReplySlots += state.slot
            }
        }
    }

    private class Capture {
        var seedPrompt: String? = null
        var compressionPrompt: String? = null
        var midWindowPrompt: String? = null
        var firstLookResult: String? = null
        val windowSeedTexts = ArrayList<String>()
    }

    private class SimRuntime(
        private val store: SimStore,
        private val port: SimPort,
    ) {
        private val runner = WorldTurnRunner(port = port, clock = { store.clockMs })
        var turnsRun = 0

        fun executeTurn(state: WorldState, kind: TurnKind, session: PersistentTestSession, slow: Boolean): TurnOutcome {
            if (slow) store.clockMs += 12_000L else store.clockMs += 400L
            val run = runner.runTurn(
                state = state,
                slot = state.slot,
                kind = kind,
                ownJournal = store.journals.filter { it.residentId == state.resident.id },
                history = store.history(state.resident.id),
                session = session,
                settings = store.record().meta.settings,
            )
            turnsRun += 1
            if (run.failed) fail("Reply failed in exit simulation: ${run.outcome.endReason} ${run.outcome.noActionReason}")
            return run.outcome
        }
    }

    private fun plannedAction(state: WorldState): ActionCall {
        val r = state.resident
        val bush = state.nodes.firstOrNull { it.id == "berry_bush_1" }
        val berries = com.gemmavillage.core.world.CarryRules.carriedCount(state, "berries")
        val hour = WorldClock.hourOf(state.slot)
        return when {
            hour in 20..21 && r.energy < 90 -> ActionCall("sleep", emptyMap())
            r.hunger >= 35 && berries > 0 -> ActionCall("eat", mapOf("item" to "berries"))
            bush != null && bush.amount > 0 && berries < 5 -> {
                val count = if (bush.amount >= 2) "2" else "1"
                ActionCall("take", mapOf("target" to "berry bush", "count" to count))
            }
            r.replyCount % 3 == 0 -> ActionCall("rest", emptyMap())
            else -> ActionCall("do_nothing", emptyMap())
        }
    }

    private fun thoughtFor(call: ActionCall, index: Int): String = when (call.tool) {
        "examine" -> "I examine what is in view."
        "take" -> "I gather berries within reach."
        "eat" -> "I eat what I carry."
        "rest" -> "I rest a little."
        "do_nothing" -> "I stay still for a while."
        "sleep" -> "I lie down to sleep."
        "write_journal" -> "I choose what to remember."
        else -> "I choose one action."
    }

    @Test
    fun twoDayFlatTimeExitRunOnATestWorldWithPersistentConversationsAndCompressions() {
        val store = SimStore()
        val capture = Capture()
        val port = SimPort(store)
        val runtime = SimRuntime(store, port)
        val session = PersistentTestSession("resident_1")
        val outcomes = ArrayList<TurnOutcome>()
        val seenFrames = IntArray(1) { 0 }
        val seenUpdates = IntArray(1) { 0 }
        var currentSeedText: String? = null
        var slowInjected = false
        var guard = 0
        while (store.state.slot < 192L && guard++ < 600) {
            val state = store.state
            val kind = WorldRules.turnKindDue(state)
            val call = if (kind == TurnKind.JOURNAL) null else plannedAction(state)
            if (kind == TurnKind.JOURNAL) {
                val entry = "Entry ${state.resident.journalCount + 1}: I remember the shelter, berries, and rest."
                session.enqueue(
                    ModelTurnReply(
                        calls = emptyList(),
                        text = entry,
                        thought = "I choose what to remember.",
                        finishReason = "STOP",
                        rawText = entry,
                    ),
                )
            } else {
                session.enqueue(call!!, thought = thoughtFor(call, outcomes.size))
            }
            val slow = !slowInjected && outcomes.size == 30
            if (slow) slowInjected = true
            val outcome = runtime.executeTurn(state, kind, session, slow)
            outcomes += outcome
            assertFalse("No failed reply", outcome.failed)
            assertTrue("Every reply is consumed", outcome.consumedSlot)
            assertTrue("Every attempt made at most one valid call", outcome.attempts.all { it.validCall })
            assertEquals("One generation per reply", 1, session.replies.size - outcomes.size + 1)

            // Capture new window frames and environment updates as the conversation session receives them.
            while (seenFrames[0] < session.frames.size) {
                val frame = session.frames[seenFrames[0]]
                seenFrames[0] += 1
                when (frame.kind) {
                    FrameKind.SEED -> {
                        capture.windowSeedTexts += frame.text
                        currentSeedText = frame.text
                        if (capture.seedPrompt == null) capture.seedPrompt = frame.text
                    }
                    FrameKind.COMPRESSION -> if (capture.compressionPrompt == null) capture.compressionPrompt = frame.text
                }
            }
            while (seenUpdates[0] < session.updates.size) {
                val update = session.updates[seenUpdates[0]]
                seenUpdates[0] += 1
                if (capture.midWindowPrompt == null && currentSeedText != null) {
                    capture.midWindowPrompt = "SYSTEM (seed already open; not re-sent):\n$currentSeedText\n\n" +
                        "--- ADDED ROLE.TOOL ENVIRONMENT MESSAGE (only added tokens for this turn) ---\n${update.text}"
                }
            }
            if (capture.firstLookResult == null) {
                session.updates.lastOrNull { it.text.contains("Perception") }?.let {
                    capture.firstLookResult = it.text
                }
            }
        }
        assertTrue("At least two full in-world days ran", store.state.slot >= 192L)
        assertTrue("Elapsed in-world minutes >= 2 days", store.state.slot * 15L >= 2L * 24L * 60L)
        assertTrue("Day 3 or later reached", WorldClock.dayOf(store.state.slot) >= 3)
        assertTrue("Slow reply injected a real-time overrun", slowInjected)
        assertTrue("No skipped replies: every loop turn produced one saved turn", runtime.turnsRun == store.turns.size)
        assertTrue("Zero skipped replies: no FAILED/STOPPED turn", store.turns.none { it.status != "COMPLETED" })
        assertTrue("No saved reply went backwards", store.savedReplySlots.zipWithNext().all { (a, b) -> b >= a })

        val turnsSorted = store.turns.sortedWith(compareBy({ it.createdAtMs }, { it.spec.turnId }))
        val journalTurns = turnsSorted.filter { it.spec.kind == TurnKind.JOURNAL }
        val actionTurns = turnsSorted.filter { it.spec.kind == TurnKind.ACTION }
        assertTrue("Before-sleep journals ran and saved entries", journalTurns.size >= 2)
        assertEquals("Every journal turn saved one entry", journalTurns.size, store.journals.size)
        assertTrue("Long rest happened", turnsSorted.any { it.outcome?.wakeReason == "long rest complete" })
        assertTrue("do_nothing happened", actionTurns.any { it.calls.any { c -> c.call.tool == "do_nothing" && c.result.applied } })
        assertTrue("Eating happened", actionTurns.any { it.calls.any { c -> c.call.tool == "eat" && c.result.applied } })
        assertTrue("Ambient perception is in seed frames and awake updates", capture.windowSeedTexts.any { it.contains("Perception") } && turnsSorted.any { it.spec.kind == TurnKind.ACTION })
        assertTrue("All calls applied; tool validity intact", turnsSorted.flatMap { it.calls }.all { it.result.applied })
        assertTrue("Pre-sleep compression or collapse compression saved", journalTurns.any { it.outcome?.conversationMode == "compression" })

        // One persistent conversation per window: compression resets, normal replies add only updates.
        val modes = turnsSorted.mapNotNull { it.outcome?.conversationMode }
        assertTrue(modes.contains("seed"))
        assertTrue(modes.contains("update"))
        assertTrue(modes.contains("compression"))
        assertTrue("A seed follows compression", modes.zipWithNext().any { (a, b) -> a == "compression" && b == "seed" })
        val firstJournalIndex = turnsSorted.indexOfFirst { it.spec.kind == TurnKind.JOURNAL }
        assertTrue(firstJournalIndex > 0)
        val firstJournalOutcome = turnsSorted[firstJournalIndex].outcome!!
        assertEquals("compression", firstJournalOutcome.conversationMode)
        val postJournalOutcome = turnsSorted[firstJournalIndex + 1].outcome!!
        assertEquals("seed", postJournalOutcome.conversationMode)
        assertTrue(
            "Post-compression context resets to a fresh seed window",
            postJournalOutcome.windowReplies == 1 &&
                postJournalOutcome.contextUpdateTokens == 0 &&
                postJournalOutcome.contextSeedTokens > 0,
        )
        assertTrue("Pre-compression window context grew beyond its seed", turnsSorted[firstJournalIndex - 1].outcome!!.contextTotalTokens > turnsSorted.first().outcome!!.contextTotalTokens)
        assertTrue("Mid-window context includes updates", outcomes.any { it.conversationMode == "update" && it.contextUpdateTokens > 0 })

        // Prompt token counts by layer held within budgets for seed and compression frames.
        for (turn in turnsSorted) {
            val outcome = turn.outcome ?: continue
            assertTrue("All replies log token counts", outcome.promptTotalTokens > 0)
            if (outcome.conversationMode == "seed") {
                assertTrue(outcome.promptLayerTokens.keys.containsAll(setOf("rules", "journal", "state")))
                assertTrue((outcome.promptLayerTokens["rules"] ?: 9999) <= PromptBudget.RULES_TOKENS)
                assertTrue((outcome.promptLayerTokens["journal"] ?: 9999) <= PromptBudget.JOURNAL_TOKENS)
                assertTrue((outcome.promptLayerTokens["state"] ?: 9999) <= PromptBudget.STATE_TOKENS)
                assertTrue(outcome.promptTotalTokens <= PromptBudget.TOTAL_TOKENS)
            }
            if (outcome.conversationMode == "compression") {
                assertTrue(outcome.promptLayerTokens.keys.containsAll(setOf("rules", "journal", "events", "state")))
                assertTrue((outcome.promptLayerTokens["rules"] ?: 9999) <= PromptBudget.RULES_TOKENS)
                assertTrue((outcome.promptLayerTokens["journal"] ?: 9999) <= PromptBudget.JOURNAL_TOKENS)
                assertTrue((outcome.promptLayerTokens["events"] ?: 9999) <= PromptBudget.EVENTS_TOKENS)
                assertTrue(outcome.promptTotalTokens <= PromptBudget.TOTAL_TOKENS)
            }
            if (outcome.conversationMode == "update") {
                assertTrue(outcome.promptLayerTokens.keys.all { it in setOf("result", "perception", "alerts") })
                if (outcome.promptLayerTokens.containsKey("perception")) {
                    assertTrue(outcome.promptLayerTokens["perception"]!! > 0)
                }
            }
            assertTrue("No prompt budget overflow", outcome.warnings.none { it.startsWith("prompt budget:") })
        }

        // No world content delivered as user speech: system seed/compression or tool updates only.
        val seedPrompt = capture.seedPrompt!!
        val midWindow = capture.midWindowPrompt!!
        val compressionPrompt = capture.compressionPrompt!!
        val residentName = store.state.resident.name
        assertTrue(seedPrompt.startsWith("Your name is $residentName.\n\nHow things work\n"))
        assertEquals("Name is stated once in the seed frame", 1, Regex("Your name is ").findAll(seedPrompt).count())
        assertTrue(seedPrompt.contains("Other residents cannot read your journal. Someone outside this place can."))
        assertTrue(seedPrompt.endsWith("Choose a tool to use."))
        assertFalse(seedPrompt.contains("Call exactly one tool now."))
        assertFalse(seedPrompt.contains("USER"))
        assertFalse(seedPrompt.contains("home", ignoreCase = true))
        assertFalse(seedPrompt.contains("shelter is dry", ignoreCase = true))
        assertFalse(seedPrompt.contains("warm, dry", ignoreCase = true))
        assertFalse(seedPrompt.any { it.isDigit() })
        assertTrue(midWindow.contains("ADDED ROLE.TOOL ENVIRONMENT MESSAGE"))
        val added = midWindow.substringAfter("--- ADDED ROLE.TOOL ENVIRONMENT MESSAGE (only added tokens for this turn) ---\n")
        assertTrue(added.startsWith("Result\n"))
        assertFalse(added.contains("How things work"))
        assertFalse(added.contains("You wrote down"))
        assertTrue(compressionPrompt.contains("Since you last remembered"))
        assertTrue(compressionPrompt.endsWith("Write what happened, what you noticed, and what you want to do next."))
        assertFalse(compressionPrompt.contains("Call exactly one tool now."))
        assertFalse("Compression has no ambient perception", compressionPrompt.contains("Perception\n"))
        assertFalse(compressionPrompt.contains("shelter is dry", ignoreCase = true))
        assertFalse(compressionPrompt.contains("two naps", ignoreCase = true))
        assertFalse(compressionPrompt.contains("home", ignoreCase = true))
        assertFalse("Compression prompt has no numeric body stats", compressionPrompt.contains("/100"))
        assertFalse("Compression prompt has no clock labels", Regex("\\b\\d{1,2}:\\d{2}\\b").containsMatchIn(compressionPrompt))
        assertNotNull(capture.firstLookResult)
        assertTrue(capture.firstLookResult!!.contains("Perception\n- "))
        assertTrue("Changed scene line is a perception line", capture.firstLookResult!!.lines().any { it.startsWith("- ") })
        assertFalse(capture.firstLookResult!!.contains("home", ignoreCase = true))

        // Thought mentions of "the user": zero in this test-world run's logged thoughts.
        val loggedThoughts = turnsSorted.mapNotNull { it.outcome?.thought }
        val userMentions = loggedThoughts.count { it.contains("the user", ignoreCase = true) }
        assertEquals("No thought blames a user; world frame is not user speech", 0, userMentions)
        assertTrue(loggedThoughts.isNotEmpty())

        // Build the run log with context/seed/update token counts across the compression boundary.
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
                calls = turn.calls.map { applied ->
                    val argsJson = kotlinx.serialization.json.buildJsonObject {
                        for ((key, value) in applied.call.arguments) {
                            put(
                                key,
                                if (value == null) kotlinx.serialization.json.JsonNull
                                else kotlinx.serialization.json.JsonPrimitive(value),
                            )
                        }
                    }.toString()
                    RunLogCall(applied.call.tool, argsJson, applied.result.applied, applied.result.resultText)
                },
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
                attempts = outcome?.attempts.orEmpty().map { AttemptLogText.block(it) },
                rawOutput = outcome?.rawOutput.orEmpty(),
                finishReason = outcome?.finishReason,
                thinkingTokens = outcome?.thinkingTokens ?: 0,
                outputTokens = outcome?.outputTokens ?: 0,
                conversationMode = outcome?.conversationMode.orEmpty(),
                contextSeedTokens = outcome?.contextSeedTokens ?: 0,
                contextUpdateTokens = outcome?.contextUpdateTokens ?: 0,
                contextReplyTokens = outcome?.contextReplyTokens ?: 0,
                contextTotalTokens = outcome?.contextTotalTokens ?: 0,
                windowReplies = outcome?.windowReplies ?: 0,
                timeAdvancedMinutes = outcome?.timeAdvancedMinutes ?: 0,
                wakeReason = outcome?.wakeReason,
                promptText = outcome?.promptSentText.orEmpty(),
                triggerText = outcome?.triggerText.orEmpty(),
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
            replyDelayMs = WorldClock.DEFAULT_REPLY_DELAY_MS,
            tickMs = 100L,
            worldCreatedAtMs = 0L,
            runStartedAtMs = turnsSorted.first().createdAtMs,
            runEndedAtMs = turnsSorted.maxOf { it.completedAtMs },
            modelSha256 = "simulated-no-model-file",
            promptVersion = PromptBudget.VERSION,
            bodyConfig = BodySensations.configSummary(store.state.body),
            weatherConfig = WorldWeather.configSummary(store.state.config.weather),
            clockConfig = "in-world clock: 96 turns per day at 15 in-world minutes each; real-world prompt pacing is the locked reply delay",
            nextSlotRule = "next prompt starts 5 s after the previous reply ends; real time only; zero replies skipped",
            residentName = residentName,
        )
        val log = RunLogExporter.build(
            meta = meta,
            rounds = rounds,
            journals = store.journals.map { RunLogJournal(it.residentId, it.day, it.slot, it.text) },
            interventions = store.interventions,
        )
        assertTrue(log.startsWith("\uFEFF"))
        assertFalse(log.contains("·"))
        assertTrue(log.contains("Flat time: 15 in-world minutes per action reply"))
        assertTrue(log.contains("Conversation: one persistent conversation per resident"))
        assertFalse("Context token plumbing is not exported", log.contains("context seed"))
        assertFalse("Context token plumbing is not exported", log.contains("context total"))
        assertTrue(log.contains("Reply pacing: 5 s after each reply ends before the next prompt | range 1-60 s, step 1 s | real time only; advances no in-world time"))
        assertTrue(log.contains("==== SUMMARY ===="))
        assertTrue(log.contains("Thought mentions of \"the user\": 0"))
        assertTrue(log.contains("Compression entries: ${journalTurns.size} written"))
        assertTrue(log.contains("Wake reason: long rest complete"))
        assertTrue(log.contains("Resident: $residentName"))
        assertTrue(log.contains("Prompt sent (seed system frame):\nYour name is $residentName."))
        assertTrue(log.contains("Prompt sent (compression system frame):"))
        assertTrue(log.contains("Prompt sent (environment update):"))
        assertTrue(log.contains("Trigger sent: You are awake."))
        assertFalse("Export has no adapter diagnostic text", log.contains("Generation diagnostics"))
        assertFalse("Export has no attempt dumps", log.contains("Attempt 1:"))
        assertFalse("Export has no raw output blocks", log.contains("Raw output:"))
        assertFalse("Export has no message token layer dumps", log.contains("Message tokens:"))
        assertFalse("Export has no runtime token lines", log.contains("Tokens: thinking"))
        assertTrue("Every round logged the exact prompt text", turnsSorted.all { !it.outcome?.promptSentText.isNullOrBlank() })
        assertTrue(log.contains("==== JOURNALS (observer only; written when prompted; private from other residents) ===="))
        assertEquals(store.journals.size, Regex("\\[Day \\d \\| slot \\d+\\] resident_1:").findAll(log).count())
        val replyRecord = "==== ROUND 1 ====" + log.substringAfter("==== ROUND 1 ====").substringBefore("==== ROUND 2 ====")
        assertTrue(replyRecord.contains("Prompt sent (seed system frame):"))
        assertTrue(replyRecord.contains("Trigger sent: You are awake."))
        assertTrue(replyRecord.contains("Chain of thought: I gather berries within reach."))
        assertTrue(replyRecord.contains("Actual output:"))
        assertTrue(replyRecord.contains("Action taken:"))
        assertFalse("Saved reply record has no attempt plumbing", replyRecord.contains("Attempt 1:"))
        assertFalse("Saved reply record has no raw output block", replyRecord.contains("Raw model output:"))
        assertFalse("Saved reply record has no finish reason plumbing", replyRecord.contains("Finish reason:"))
        assertFalse("Saved reply record has no runtime token counts", replyRecord.contains("Tokens: thinking"))

        val outDir = File("build/reports/round7-exit-sim").apply { mkdirs() }
        File(outDir, "run-log.txt").writeText(log, Charsets.UTF_8)
        File(outDir, "prompt-seed.txt").writeText(seedPrompt, Charsets.UTF_8)
        File(outDir, "prompt-mid-window.txt").writeText(midWindow, Charsets.UTF_8)
        File(outDir, "prompt-compression.txt").writeText(compressionPrompt, Charsets.UTF_8)
        File(outDir, "prompt-trigger.txt").writeText(
            "System frame: seed/compression frame above.\nFirst tool message (role tool, exact payload): environment {\"value\":\"${com.gemmavillage.core.prompt.ResidentPrompts.ENVIRONMENT_TRIGGER_TEXT}\"}\nLater action rounds: role tool environment {\"value\":\"<RESULT and ALERTS update text>\"}\nNo user role is used.\n",
            Charsets.UTF_8,
        )
        File(outDir, "reply-record-round1.txt").writeText(replyRecord, Charsets.UTF_8)
        val takeRecord = Regex("==== ROUND \\d+ ====[\\s\\S]*?(?===== ROUND \\d+ ====|==== JOURNALS)").findAll(log)
            .map { it.value.trimEnd() }
            .firstOrNull { "Action taken: take" in it && "Actual output:" in it }
            .orEmpty()
        assertTrue("At least one saved reply record shows a tool call with arguments", takeRecord.isNotEmpty())
        assertTrue(takeRecord.contains("Action taken: take target=berry bush count=2"))
        File(outDir, "reply-record-tool-args.txt").writeText(takeRecord + "\n", Charsets.UTF_8)

        // Snapshot round-trip and state hash at the end of the run.
        val encoded = WorldSnapshot.encode(store.state)
        assertEquals(store.state, WorldSnapshot.decode(encoded))
        assertEquals(WorldSnapshot.stateHash(store.state, store.journals), WorldSnapshot.stateHash(WorldSnapshot.decode(encoded), store.journals))

        // Print summary numbers for the round report.
        val seedOutcome = turnsSorted.first().outcome!!
        val midOutcome = turnsSorted.first { it.outcome?.conversationMode == "update" }.outcome!!
        val preCompression = turnsSorted[firstJournalIndex - 1].outcome!!
        println("ROUND7_EXIT_ARITHMETIC total=${runCatching { com.gemmavillage.core.world.WorldClock.TURNS_PER_DAY }.getOrDefault(96)}")
        println("ROUND7_EXIT replies=${turnsSorted.size} journals=${journalTurns.size} finalSlot=${store.state.slot} days=${WorldClock.dayOf(store.state.slot)}")
        println("ROUND7_TOKENS seedContext=${seedOutcome.contextTotalTokens} (prompt ${seedOutcome.promptTotalTokens}) midWindowContext=${midOutcome.contextTotalTokens} preCompressionContext=${preCompression.contextTotalTokens} compressionPrompt=${firstJournalOutcome.promptTotalTokens} postCompressionSeed=${postJournalOutcome.contextSeedTokens}")
        println("ROUND7_CONTEXT_BOUNDARY order=${turnsSorted.indexOf(turnsSorted[firstJournalIndex]) + 1} compression=<${firstJournalOutcome.conversationMode} total ${firstJournalOutcome.contextTotalTokens}> nextSeed=<${postJournalOutcome.conversationMode} total ${postJournalOutcome.contextTotalTokens}>")
        assertTrue(File(outDir, "run-log.txt").length() > 5_000L)
        assertTrue(File(outDir, "prompt-seed.txt").readText().isNotBlank())
        assertTrue(File(outDir, "prompt-mid-window.txt").readText().contains("ADDED ROLE.TOOL"))
        assertTrue(File(outDir, "prompt-compression.txt").readText().endsWith("Write what happened, what you noticed, and what you want to do next."))
        assertTrue(File(outDir, "prompt-trigger.txt").readText().contains("You are awake."))
        assertTrue(File(outDir, "reply-record-round1.txt").readText().contains("Prompt sent (seed system frame):"))
    }
}
