package com.gemmavillage.core.turn

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ConversationFrame
import com.gemmavillage.core.prompt.EnvironmentUpdate
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.ResidentVoice
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.withNearbyBush
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2A UI fix round: scripted TEST-world run in FIRST_PERSON voice with a journal entry.
 * Proves first-person voice transforms updates, trigger, and compression question, and that
 * journal entries returning into seed/compression frames are marked as past ("Earlier you
 * wrote:") and are never framed as goals, tasks, or instructions. Writes a sample report.
 */
class Phase2AUiFixTest {
    private data class Intent(val reply: String, val call: ActionCall)

    private fun act(reply: String, tool: String, args: Map<String, String?> = emptyMap()): Intent =
        Intent(reply, ActionCall(tool, args))

    private class ScriptedSession : ResidentModelSession {
        var reply: ModelTurnReply = ModelTurnReply(text = "", finishReason = "STOP", rawText = "")
        val starts = ArrayList<ConversationFrame>()
        val startsByTurn = ArrayList<Pair<Int, ConversationFrame>>()
        val updates = ArrayList<String>()
        var turn = 0

        override fun start(frame: ConversationFrame, options: RoundOptions): ModelTurnReply {
            starts += frame
            startsByTurn += turn to frame
            return reply
        }

        override fun send(update: EnvironmentUpdate, options: RoundOptions): ModelTurnReply {
            updates += update.text
            return reply
        }

        override fun retry(options: RoundOptions): ModelTurnReply = reply
    }

    private val journalText = "Today I looked around and picked two berries. The air felt cold."

    private fun script(): List<Intent> = listOf(
        act("I examine the bush.", "examine", mapOf("target" to "bush")),
        act("I take 2 berries from the berry bush.", "take", mapOf("target" to "berry bush", "count" to "2")),
        act("I do nothing.", "do_nothing"),
        act("I walk to the moon.", "walk_to", mapOf("target" to "moon")),
        act("I eat the berries.", "eat", mapOf("item" to "berries")),
        act("I rest.", "rest"),
        act("I sleep.", "sleep"),
        act(journalText, "write_journal", mapOf("entry" to journalText)),
        act("I examine the bush.", "examine", mapOf("target" to "bush")),
        act("I do nothing.", "do_nothing"),
        act("I rest.", "rest"),
    )

    private fun initialState(): WorldState {
        val base = WorldGenerator.create(
            "test_village",
            WorldKind.TEST,
            11L,
            residentName = "Nova",
            body = BodyRuleConfig(restRefusalAboveEnergy = 100),
        ).withNearbyBush()
        // hunger 49 so one threshold alert fires in the first three updates.
        return base.copy(resident = base.resident.copy(hunger = 49))
    }

    private val firstPersonJournalHeader =
        ResidentVoice.frameText(ResidentPrompts.JOURNAL_HEADER, ResidentUpdateVoice.FIRST_PERSON)

    private fun journalLayer(frameText: String): String {
        val start = frameText.indexOf(firstPersonJournalHeader)
        if (start < 0) return ""
        val rest = frameText.substring(start)
        val end = rest.indexOf("\n\n")
        return if (end < 0) rest else rest.substring(0, end)
    }

    @Test
    fun allThreeUpdateVoicesAreAvailableWithDistinctLabels() {
        assertEquals(
            listOf("Second person", "Name-addressed", "First-person sensation"),
            ResidentUpdateVoice.entries.map { it.label },
        )
    }

    @Test
    fun scriptedFirstPersonTestWorldShowsVoiceUpdatesAndEarlierYouWroteJournalFraming() {
        val intents = script()
        var state = initialState()
        val session = ScriptedSession()
        val loop = TurnLoop()
        val journals = ArrayList<JournalEntry>()
        val settings = ModelRunSettings(thinkingBudgetTokens = 512, actionMaxOutputTokens = 1024, journalMaxOutputTokens = 1280)
        var completed = 0
        var failed = 0
        var refusals = 0
        var infoReplies = 0
        var validActions = 0

        for ((index, intent) in intents.withIndex()) {
            val kind = WorldRules.turnKindDue(state)
            session.turn = index
            session.reply = ModelTurnReply(
                calls = if (kind == TurnKind.JOURNAL) emptyList() else listOf(intent.call),
                text = intent.reply,
                thought = "scripted thinking",
                finishReason = "STOP",
                rawText = intent.reply,
                thinkingTokens = 64,
                outputTokens = 16,
            )
            val spec = TurnSpec(
                turnId = "t_ui_fix_${state.slot}_${kind.name.lowercase()}_$index",
                worldId = state.worldId,
                residentId = state.resident.id,
                slot = state.slot,
                day = WorldClock.dayOf(state.slot),
                hour = WorldClock.hourOf(state.slot),
                kind = kind,
            )
            val outcome = loop.run(
                state,
                spec,
                journals,
                emptyList(),
                session,
                settings,
                actionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
                updateVoice = ResidentUpdateVoice.FIRST_PERSON,
            )
            if (outcome.failed) {
                failed += 1
                continue
            }
            completed += 1
            if (outcome.action != null) validActions += 1
            if (outcome.endReason == TurnPolicy.END_CALL_REFUSED) refusals += 1
            if (outcome.endReason == TurnPolicy.END_INFO_CALL || outcome.endReason == TurnPolicy.END_INFO_REFUSED) infoReplies += 1
            outcome.journalEntry?.let { journals += it }
            state = outcome.state
        }

        assertEquals("All scripted rounds complete", intents.size, completed)
        assertEquals("No failed rounds", 0, failed)
        assertEquals("Journal turn is plain text with no tool call", intents.size - 1, validActions)
        assertEquals(1, refusals)
        assertEquals(2, infoReplies)
        assertEquals(
            "Journal entry text is the scripted journal reply: ${journals.map { "${it.slot}@${it.day}:${it.text}" }}",
            listOf(journalText),
            journals.map { it.text },
        )

        // First seed frame and all session triggers use the first-person voice.
        val firstStart = session.starts.first()
        assertEquals(FrameKind.SEED, firstStart.kind)
        assertEquals("I am awake.", firstStart.triggerText)
        assertTrue(firstStart.text.startsWith("My name is Nova."))
        assertTrue(session.starts.all { it.triggerText == "I am awake." })

        // Updates are first-person sensation text. The first update follows an info round,
        // so it sends the result only with no perception re-append.
        assertTrue(session.updates[0].startsWith("Result\n"))
        assertFalse("Info round sends result only, no perception", session.updates[0].contains("Perception"))
        assertTrue(session.updates[1].startsWith("Result\nI take from the bush. I add 6 berries to my pack."))
        assertTrue(session.updates[2].startsWith("Result\nI stay still. Nothing happens."))
        assertTrue(session.updates[2].contains("- My stomach feels empty."))
        assertTrue(
            "No second-person leftovers in first-person updates",
            session.updates.all { ResidentVoice.leftoverSecondPerson(it).isEmpty() },
        )

        // The compression frame inside the run asks the first-person question.
        val compression = session.starts.firstOrNull { it.kind == FrameKind.COMPRESSION }
        assertTrue("Scripted run includes a compression frame", compression != null)
        assertTrue(compression!!.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\nWrite what happened, what I noticed, and what I want to do next."))
        assertFalse(compression.text.contains("What happened, and what do you want to remember?"))
        assertTrue(compression.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE))
        assertEquals("I am awake.", compression.triggerText)

        // The seed frame after the journal turn returns the journal entry marked as past.
        val afterJournal = session.startsByTurn.filter { it.first > 7 }.map { it.second }
        assertTrue("A new seed frame follows the journal turn", afterJournal.isNotEmpty())
        val postJournalSeed = afterJournal.first { it.kind == FrameKind.SEED }
        val expectedJournalBlock =
            "$firstPersonJournalHeader\n${ResidentPrompts.EARLIER_WROTE_MARKER}\n- $journalText"
        assertTrue(
            "Post-journal seed frame marks the entry as past:\n${postJournalSeed.text}",
            postJournalSeed.text.contains(expectedJournalBlock),
        )
        assertEquals("I am awake.", postJournalSeed.triggerText)

        // Compression frame rebuilt from the final state also frames the journal as past.
        val finalState = state.copy(resident = state.resident.copy(pendingCompression = true))
        val compressionWithJournal = ResidentPrompts.buildCompressionFrame(
            finalState,
            journals,
            emptyList(),
            ResidentActionFormat.NATIVE_TOOL_CALLS,
            ResidentUpdateVoice.FIRST_PERSON,
        )
        assertTrue(compressionWithJournal.text.contains(expectedJournalBlock))
        assertTrue(compressionWithJournal.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\nWrite what happened, what I noticed, and what I want to do next."))
        assertEquals("I am awake.", compressionWithJournal.triggerText)

        // The journal layer labels entries as past only. No goal, task, or instruction wording.
        val banned = listOf(
            "goal", "goals", "task", "tasks", "todo", "to-do", "to do", "instruction", "instructions",
            "should", "must", "need to", "remember to", "don't forget", "objective", "plan", "action item",
        )
        for (frame in listOf(postJournalSeed.text, compressionWithJournal.text)) {
            val layer = journalLayer(frame)
            assertTrue("Journal layer present: $layer", layer.contains(ResidentPrompts.EARLIER_WROTE_MARKER))
            assertTrue(layer.contains(journalText))
            for (word in banned) {
                assertFalse("Journal layer must not use goal/task wording \"$word\": $layer", layer.contains(word, ignoreCase = true))
            }
        }

        // Observer log text is untouched: journal entries in the run log keep the raw text.
        val log = RunLogExporter.build(
            meta = sampleMeta(initialState(), journals),
            rounds = emptyList(),
            journals = listOf(RunLogJournal("resident_test", 1, 12L, journalText)),
            interventions = emptyList(),
        )
        assertTrue("Observer log keeps the journal text verbatim", log.contains(journalText))
        assertFalse("Observer log does not add the prompt-only past marker", log.contains(ResidentPrompts.EARLIER_WROTE_MARKER))

        val report = buildString {
            appendLine("PHASE 2A UI FIX ROUND - SCRIPTED FIRST-PERSON TEST WORLD SAMPLE")
            appendLine("World: test_village | kind TEST | seed 11 | action format NATIVE_TOOL_CALLS | update voice FIRST_PERSON | resident name Nova")
            appendLine("Script: ${intents.joinToString(" -> ") { it.call.tool }}")
            appendLine(
                "Rounds: attempted ${intents.size} | completed $completed | failed $failed | valid actions $validActions | " +
                    "refusals $refusals | info replies $infoReplies | journal entries ${journals.size}",
            )
            appendLine("Final slot ${state.slot} | final energy ${state.resident.energy} | final hunger ${state.resident.hunger}")
            appendLine()
            appendLine("VOICE CHECKS")
            appendLine("First seed trigger: ${firstStart.triggerText}")
            appendLine("All session frame triggers: ${session.starts.map { it.triggerText }.distinct().joinToString(", ")}")
            appendLine("Compression final line: journal shape present=${compression.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\nWrite what happened, what I noticed, and what I want to do next.")}")
            appendLine("Journal honesty line exact: ${compression.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE)}")
            appendLine("First three updates:")
            for ((i, update) in session.updates.take(3).withIndex()) {
                appendLine("--- update ${i + 1} ---")
                appendLine(update)
                appendLine()
            }
            appendLine("POST-JOURNAL SEED FRAME (first-person voice, journal entry marked as past)")
            appendLine(postJournalSeed.text)
            appendLine()
            appendLine("COMPRESSION FRAME FROM FINAL STATE (first-person voice, journal entry marked as past)")
            appendLine(compressionWithJournal.text)
            appendLine()
            appendLine("JOURNAL LAYER (extracted)")
            appendLine(journalLayer(postJournalSeed.text))
            appendLine()
            appendLine("Banned goal/task wording in journal layer ($banned): none")
            appendLine("Observer log keeps journal text verbatim and does not add \"${ResidentPrompts.EARLIER_WROTE_MARKER}\".")
        }
        val file = File("build/reports/phase2a-ui-fix-first-person-sample.txt")
        file.parentFile.mkdirs()
        file.writeText(report)
        assertTrue("Sample report written", file.exists() && file.length() > 0)
    }

    @Test
    fun eachJournalEntryGetsItsOwnEarlierYouWroteMarkerInSeedAndCompressionFrames() {
        val base = initialState()
        val entries = listOf(
            JournalEntry(id = "j1", worldId = base.worldId, residentId = base.resident.id, day = 1, slot = 1L, text = "First memory line."),
            JournalEntry(id = "j2", worldId = base.worldId, residentId = base.resident.id, day = 1, slot = 5L, text = "Second memory line."),
        )
        val seed = ResidentPrompts.buildSeedFrame(base, entries, voice = ResidentUpdateVoice.FIRST_PERSON)
        val due = base.copy(resident = base.resident.copy(pendingCompression = true))
        val compression = ResidentPrompts.buildCompressionFrame(due, entries, voice = ResidentUpdateVoice.FIRST_PERSON)
        val expected = "${ResidentVoice.frameText(ResidentPrompts.JOURNAL_HEADER, ResidentUpdateVoice.FIRST_PERSON)}\n" +
            "${ResidentPrompts.EARLIER_WROTE_MARKER}\n- First memory line.\n" +
            "${ResidentPrompts.EARLIER_WROTE_MARKER}\n- Second memory line."
        assertTrue(seed.text.contains(expected))
        assertTrue(compression.text.contains(expected))
        assertEquals(2, Regex(Regex.escape(ResidentPrompts.EARLIER_WROTE_MARKER)).findAll(seed.text).count())
    }

    private fun sampleMeta(state: WorldState, journals: List<JournalEntry>): RunLogMeta = RunLogMeta(
        worldId = "test_village",
        worldKind = WorldKind.TEST.name,
        seed = 11L,
        modelId = "gemma-4-e2b-official",
        backend = "GPU",
        actionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS.name,
        updateVoice = ResidentUpdateVoice.FIRST_PERSON.name,
        thinkingEnabled = true,
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
        clockSpeed = "FAST",
        tickMs = 1000L,
        worldCreatedAtMs = 1_800_000_000_000L,
        runStartedAtMs = 1_800_000_000_000L,
        runEndedAtMs = 1_800_000_005_000L,
        promptVersion = "test",
        residentName = state.resident.name,
    )
}
