package com.gemmavillage.core.turn

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ConversationFrame
import com.gemmavillage.core.prompt.EnvironmentUpdate
import com.gemmavillage.core.prompt.PromptBudget
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance sample for the log cleanup round: a 60-round scripted TEST-world run exported with
 * RunLogExporter. Section 4 must print the full prompt at seed/compression reseeds, only the new
 * environment update on later rounds, and one plain line for the failed round. No adapter
 * diagnostics or per-attempt plumbing may appear in the exported log.
 */
class LogCleanupSampleTest {
    private class ScriptedSession : ResidentModelSession {
        var reply: ModelTurnReply = ModelTurnReply(text = "", finishReason = "STOP", rawText = "")
        val starts = ArrayList<ConversationFrame>()
        val updates = ArrayList<String>()

        override fun start(frame: ConversationFrame, options: RoundOptions): ModelTurnReply {
            starts += frame
            return reply
        }

        override fun send(update: EnvironmentUpdate, options: RoundOptions): ModelTurnReply {
            updates += update.text
            return reply
        }

        override fun retry(options: RoundOptions): ModelTurnReply = reply
    }

    private fun spec(state: WorldState, kind: TurnKind, index: Int): TurnSpec = TurnSpec(
        turnId = "t_cleanup_${state.slot}_${kind.name.lowercase()}_$index",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    @Test
    fun sixtyRoundScriptedTestLogIsReadableAndHasNoAdapterDiagnostics() {
        var state = WorldGenerator.create(
            "test_village",
            WorldKind.TEST,
            7L,
            body = BodyRuleConfig(restRefusalAboveEnergy = 100),
        )
        val session = ScriptedSession()
        val loop = TurnLoop()
        val journals = ArrayList<JournalEntry>()
        val rounds = ArrayList<RunLogRound>()
        val settings = ModelRunSettings(thinkingBudgetTokens = 512, actionMaxOutputTokens = 1024, journalMaxOutputTokens = 1280)
        val startedAt = 1_800_000_000_000L
        val totalRounds = 60
        var journalNumber = 0
        var failedRounds = 0

        for (index in 0 until totalRounds) {
            // One journal round in the sample; the token guard replaces the old fixed interval.
            val kind = if (index == 30) TurnKind.JOURNAL else WorldRules.turnKindDue(state)
            val beforeMs = System.nanoTime()
            val failedHere = index == 9 && kind == TurnKind.ACTION
            if (failedHere) {
                session.reply = ModelTurnReply(
                    calls = emptyList(),
                    text = "I hesitate.",
                    thought = "I am not sure what to do.",
                    finishReason = "STOP",
                    rawText = "I hesitate.",
                    thinkingTokens = 9,
                    outputTokens = 3,
                )
            } else if (kind == TurnKind.JOURNAL) {
                journalNumber += 1
                val entry = "Entry $journalNumber: I stayed still and listened to the rain."
                session.reply = ModelTurnReply(
                    calls = listOf(ActionCall("write_journal", mapOf("entry" to entry))),
                    text = entry,
                    thought = "I write down what I remember.",
                    finishReason = "STOP",
                    rawText = entry,
                    thinkingTokens = 14,
                    outputTokens = 8,
                )
            } else {
                session.reply = ModelTurnReply(
                    calls = listOf(ActionCall("do_nothing", emptyMap())),
                    text = "I stay still.",
                    thought = "I keep still and listen.",
                    finishReason = "STOP",
                    rawText = "I stay still.",
                    thinkingTokens = 12,
                    outputTokens = 4,
                )
            }
            val before = state
            val outcome = loop.run(
                before,
                spec(before, kind, index),
                journals,
                emptyList(),
                session,
                settings,
                actionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
                updateVoice = ResidentUpdateVoice.SECOND_PERSON,
            )
            val durationMs = ((System.nanoTime() - beforeMs) / 1_000_000L).coerceAtLeast(1L)
            if (outcome.failed) failedRounds += 1
            outcome.journalEntry?.let { journals += it }
            val call = outcome.action
            val argsJson = if (call == null) {
                "{}"
            } else {
                call.arguments.entries.joinToString(", ", "{", "}") { (k, v) -> "\"$k\":\"$v\"" }
            }
            rounds += RunLogRound(
                order = index + 1,
                turnId = "t_cleanup_${before.slot}_${kind.name.lowercase()}_$index",
                createdAtMs = startedAt + index * 1000L,
                completedAtMs = startedAt + index * 1000L + durationMs,
                slot = before.slot,
                day = WorldClock.dayOf(before.slot),
                hour = WorldClock.hourOf(before.slot),
                kind = kind.name,
                status = if (outcome.failed) "FAILED" else "COMPLETED",
                endReason = outcome.endReason,
                bodyStats = ResidentPrompts.bodyStatsLine(before),
                perceptionSummary = ResidentPrompts.perceptionSummary(before),
                thought = outcome.thought,
                modelText = outcome.modelText,
                calls = if (call == null) {
                    emptyList()
                } else {
                    listOf(
                        RunLogCall(
                            tool = call.tool,
                            argsJson = argsJson,
                            applied = outcome.callResult?.applied == true,
                            resultText = outcome.callResult?.resultText.orEmpty(),
                        ),
                    )
                },
                noActionReason = outcome.noActionReason,
                warnings = outcome.warnings,
                journalEntries = outcome.journalEntry?.let { listOf("${it.residentId}: ${it.text}") }.orEmpty(),
                durationMs = durationMs,
                promptLayerTokens = outcome.promptLayerTokens,
                promptTotalTokens = outcome.promptTotalTokens,
                attempts = outcome.attempts.map { AttemptLogText.block(it) },
                rawOutput = outcome.rawOutput,
                finishReason = outcome.finishReason,
                thinkingTokens = outcome.thinkingTokens,
                outputTokens = outcome.outputTokens,
                conversationMode = outcome.conversationMode,
                contextSeedTokens = outcome.contextSeedTokens,
                contextUpdateTokens = outcome.contextUpdateTokens,
                contextReplyTokens = outcome.contextReplyTokens,
                contextTotalTokens = outcome.contextTotalTokens,
                windowReplies = outcome.windowReplies,
                timeAdvancedMinutes = outcome.timeAdvancedMinutes,
                wakeReason = outcome.wakeReason,
                promptText = outcome.promptSentText,
                triggerText = outcome.triggerText,
            )
            state = outcome.state
        }

        assertEquals(totalRounds, rounds.size)
        assertEquals("Exactly one failed round in the scripted sample", 1, failedRounds)

        val meta = RunLogMeta(
            worldId = "test_village",
            worldKind = WorldKind.TEST.name,
            seed = 7L,
            modelId = "scripted-test-model",
            backend = "SCRIPTED",
            actionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS.name,
            updateVoice = ResidentUpdateVoice.SECOND_PERSON.name,
            thinkingEnabled = true,
            thinkingBudgetTokens = 512,
            actionMaxOutputTokens = 1024,
            journalMaxOutputTokens = 1280,
            clockSpeed = "FAST",
            tickMs = 1000L,
            worldCreatedAtMs = startedAt,
            runStartedAtMs = startedAt,
            runEndedAtMs = startedAt + totalRounds * 1000L,
            promptVersion = PromptBudget.VERSION,
            residentName = state.resident.name,
            minutesPerActionReply = 15,
        )
        val log = RunLogExporter.build(
            meta = meta,
            rounds = rounds,
            journals = journals.map { RunLogJournal(it.residentId, it.day, it.slot, it.text) },
            interventions = emptyList(),
        )
        val lineCount = log.count { it == '\n' }
        val byteCount = log.toByteArray(Charsets.UTF_8).size
        println("LOG_CLEANUP_SAMPLE rounds=${rounds.size} lines=$lineCount bytes=$byteCount")

        val sample = File("build/reports/phase2a-log-cleanup-sample.txt")
        sample.parentFile.mkdirs()
        sample.writeText(log)

        // Diagnostic and per-attempt plumbing must not be in the exported log.
        for (absent in listOf(
            "Adapter diagnostics", "Generation diagnostics", "Attempt 1:", "Attempts:",
            "Raw LiteRT-LM", "Role sequence", "onDone", "thinking tokens", "output tokens",
            "context seed", "context total", "context reply", "window replies", "Message tokens:",
            "Finish reason:", "Tokens: thinking", "Raw model output:", "Raw output:", "Model text:",
            "each Attempt logs", "attempt 1 failed", "retrying with thinking budget",
            "conversation role problem",
        )) {
            assertFalse("Exported log must not contain diagnostic text: $absent", log.contains(absent))
        }
        assertFalse("Header has no context-tail text", log.contains("last ~50 tokens"))
        assertFalse("Header has no sampler dump text", log.contains("sampler/thinking/max-output"))

        // Full exact prompt appears at each seed and compression reseed only.
        val expectedSeedLabels = rounds.count { it.conversationMode == "seed" && it.status != "FAILED" }
        val expectedCompressionLabels = rounds.count { it.conversationMode == "compression" && it.status != "FAILED" }
        val expectedUpdateLabels = rounds.count { it.conversationMode == "update" && it.status != "FAILED" && it.promptText.isNotBlank() }
        assertEquals("Seed prompt printed once per seed frame", expectedSeedLabels, Regex("Prompt sent \\(seed system frame\\):").findAll(log).count())
        assertEquals("Compression prompt printed once per compression frame", expectedCompressionLabels, Regex("Prompt sent \\(compression system frame\\):").findAll(log).count())
        assertEquals("Update text printed once per update round", expectedUpdateLabels, Regex("Prompt sent \\(environment update\\):").findAll(log).count())
        assertTrue("Sample has seed frames", expectedSeedLabels >= 1)
        assertTrue("Sample has compression frames", expectedCompressionLabels >= 1)
        assertTrue("Sample has update rounds", expectedUpdateLabels >= 20)

        val verbose = log.substringAfter("==== 4. VERBOSE TURN LOG")
        for (absent in listOf("role tool", "role user", "Roles:", "Generation diagnostics", "Attempt 1:")) {
            assertFalse("Verbose section has no role/diagnostic text: $absent", verbose.contains(absent))
        }
        val roundSegments = verbose.split(Regex("(?m)^==== ROUND \\d+ ====$")).drop(1)
        assertEquals("Every round has a verbose block", totalRounds, roundSegments.size)

        val updateRound = rounds.first { it.conversationMode == "update" && it.status != "FAILED" && it.promptText.isNotBlank() }
        val updateSegment = roundSegments[updateRound.order - 1]
        assertTrue("Update round prints its new environment text", updateSegment.contains("Prompt sent (environment update):\n${updateRound.promptText}"))
        assertFalse("Update round does not repeat the seed rules", updateSegment.contains("How things work"))
        assertFalse("Update round does not repeat the seed order line", updateSegment.contains("Choose a tool to use."))
        assertFalse("Update round does not repeat journal layer", updateSegment.contains("You wrote down"))
        assertTrue("Update round shows chain of thought", updateSegment.contains("Chain of thought:"))
        assertTrue("Update round shows actual output", updateSegment.contains("Actual output:"))
        assertTrue("Update round shows world change", updateSegment.contains("World-state change / action taken:"))
        assertTrue("Update round shows duration ms", Regex("Duration: \\d+ ms").containsMatchIn(updateSegment))

        val failedRound = rounds.single { it.status == "FAILED" }
        val failedSegment = roundSegments[failedRound.order - 1]
        val failedLines = failedSegment.lines().filter { it.isNotBlank() }
        assertEquals("Failed round is one plain line under its heading", 1, failedLines.size)
        assertTrue("Failed line names what failed and the attempts count: ${failedLines.single()}", failedLines.single().startsWith("Failed: "))
        assertTrue("Failed line includes the attempts count", failedLines.single().contains("| attempts ${failedRound.attempts.size}"))
        assertEquals("Failed fixture used 3 attempts", 3, failedRound.attempts.size)
        assertFalse("Failed round has no prompt dump", failedSegment.contains("Prompt sent"))
        assertFalse("Failed round has no diagnostics", failedSegment.contains("Generation diagnostics"))

        assertTrue("A 60-round readable log is hundreds of lines, not tens of thousands: $lineCount", lineCount in 200..4000)
        assertTrue("Sample has duration ms", Regex("Duration: \\d+ ms").containsMatchIn(verbose))
        assertTrue("Sample has journals", log.contains("==== JOURNALS"))
    }
}
