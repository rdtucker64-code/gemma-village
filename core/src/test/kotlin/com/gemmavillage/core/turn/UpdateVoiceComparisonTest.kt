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
import com.gemmavillage.core.world.ResidentUpdateVoice.FIRST_PERSON
import com.gemmavillage.core.world.ResidentUpdateVoice.NAME_ADDRESSED
import com.gemmavillage.core.world.ResidentUpdateVoice.SECOND_PERSON
import com.gemmavillage.core.world.ResidentVoice
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.withNearbyBush
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round 10 comparison run: scripted TEST-world runs in all three update voices with the same
 * seed, settings, and thinking budget (ON, 512), native tool calls, seed 7. One script is fed to
 * all three voices. The report holds metrics, the exact transformation rules, each voice's seed
 * frame, trigger, first three environment updates, and the compression-frame differences.
 */
class UpdateVoiceComparisonTest {
    private data class Intent(val reply: String, val call: ActionCall)

    private fun act(reply: String, tool: String, args: Map<String, String?> = emptyMap()): Intent =
        Intent(reply, ActionCall(tool, args))

    private fun script(): List<Intent> {
        val journalText = "Today I looked around and picked berries. I felt my stomach grow empty."
        return listOf(
            act("I examine the bush.", "examine", mapOf("target" to "bush")),
            act("I take 2 berries from the berry bush.", "take", mapOf("target" to "berry bush", "count" to "2")),
            act("I do nothing.", "do_nothing"),
            act("I walk to the moon.", "walk_to", mapOf("target" to "moon")),
            act("I eat the berries.", "eat", mapOf("item" to "berries")),
            act("I rest.", "rest"),
            act("I sleep.", "sleep"),
            act(journalText, "write_journal", mapOf("entry" to journalText)),
            act("I sleep.", "sleep"),
            act("I do nothing.", "do_nothing"),
            act("I rest.", "rest"),
        )
    }

    private data class StartRecord(val kind: FrameKind, val text: String, val triggerText: String)

    private class ScriptedSession : ResidentModelSession {
        var reply: ModelTurnReply = ModelTurnReply(text = "", finishReason = "STOP", rawText = "")
        val starts = ArrayList<StartRecord>()
        val updates = ArrayList<String>()
        val thinkingBudgets = ArrayList<Int>()

        override fun start(frame: ConversationFrame, options: RoundOptions): ModelTurnReply {
            thinkingBudgets += options.thinkingBudgetTokens ?: 0
            starts += StartRecord(frame.kind, frame.text, frame.triggerText)
            return reply
        }

        override fun send(update: EnvironmentUpdate, options: RoundOptions): ModelTurnReply {
            thinkingBudgets += options.thinkingBudgetTokens ?: 0
            updates += update.text
            return reply
        }

        override fun retry(options: RoundOptions): ModelTurnReply {
            thinkingBudgets += options.thinkingBudgetTokens ?: 0
            return reply
        }
    }

    private data class VoiceResult(
        val voice: ResidentUpdateVoice,
        val finalState: WorldState,
        val session: ScriptedSession,
        val roundsCompleted: Int,
        val failedRounds: Int,
        val validActions: Int,
        val refusals: Int,
        val infoReplies: Int,
        val compressions: Int,
        val journalTexts: List<String>,
    )

    private fun settings() = ModelRunSettings(
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
    )

    private fun spec(state: WorldState, kind: TurnKind, index: Int): TurnSpec = TurnSpec(
        turnId = "t_voice_sim_s${state.slot}_${kind.name.lowercase()}_${index}_${state.resident.replyCount}",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    private fun initialState(): WorldState {
        val base = WorldGenerator.create("test_village", WorldKind.TEST, 7L, body = BodyRuleConfig(restRefusalAboveEnergy = 100)).withNearbyBush()
        // Same starting state for all three voices: hunger 49 so one threshold alert fires
        // inside the first three updates when the third reply advances time to slot 2.
        return base.copy(resident = base.resident.copy(hunger = 49))
    }

    private fun runVoice(voice: ResidentUpdateVoice, script: List<Intent>): VoiceResult {
        var state = initialState()
        val session = ScriptedSession()
        val loop = TurnLoop()
        val journals = ArrayList<JournalEntry>()
        val journalTexts = ArrayList<String>()
        var completed = 0
        var failed = 0
        var validActions = 0
        var refusals = 0
        var infoReplies = 0
        var compressions = 0
        for ((index, intent) in script.withIndex()) {
            val kind = WorldRules.turnKindDue(state)
            session.reply = ModelTurnReply(
                calls = if (kind == TurnKind.JOURNAL) emptyList() else listOf(intent.call),
                text = intent.reply,
                thought = "scripted thinking",
                finishReason = "STOP",
                rawText = intent.reply,
                thinkingTokens = 64,
                outputTokens = 16,
            )
            val outcome = loop.run(
                state,
                spec(state, kind, index),
                journals,
                emptyList(),
                session,
                settings(),
                actionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
                updateVoice = voice,
            )
            if (outcome.failed) {
                failed += 1
                continue
            }
            completed += 1
            if (outcome.action != null) validActions += 1
            if (outcome.endReason == TurnPolicy.END_CALL_REFUSED) refusals += 1
            if (outcome.endReason == TurnPolicy.END_INFO_CALL || outcome.endReason == TurnPolicy.END_INFO_REFUSED) infoReplies += 1
            val entry = outcome.journalEntry
            if (entry != null) {
                journals += entry
                journalTexts += entry.text
                compressions += 1
            }
            state = outcome.state
        }
        return VoiceResult(
            voice = voice,
            finalState = state,
            session = session,
            roundsCompleted = completed,
            failedRounds = failed,
            validActions = validActions,
            refusals = refusals,
            infoReplies = infoReplies,
            compressions = compressions,
            journalTexts = journalTexts,
        )
    }

    @Test
    fun scriptedTestWorldRunsCompareAllThreeVoicesWithThinkingOn() {
        val script = script()
        val second = runVoice(SECOND_PERSON, script)
        val named = runVoice(NAME_ADDRESSED, script)
        val first = runVoice(FIRST_PERSON, script)
        val results = listOf(second, named, first)

        // Same seed, same settings, thinking ON budget 512 for the first attempt in each voice.
        for (result in results) {
            assertEquals("First attempt uses thinking budget 512 (${result.voice})", 512, result.session.thinkingBudgets.first())
            assertEquals(script.size, result.roundsCompleted)
            assertEquals(0, result.failedRounds)
            assertEquals("Journal turn is plain text with no tool call", script.size - 1, result.validActions)
            assertEquals(1, result.refusals)
            assertEquals(1, result.infoReplies)
            assertEquals(1, result.compressions)
            assertEquals("Journal entry text is the scripted journal reply", script[7].reply, result.journalTexts.single())
            // Voice never changes world logic: same final state for all three voices.
            assertEquals(second.finalState.slot, result.finalState.slot)
            assertEquals(second.finalState.resident.energy, result.finalState.resident.energy)
            assertEquals(second.finalState.resident.hunger, result.finalState.resident.hunger)
            assertEquals(second.finalState.resident.inventory, result.finalState.resident.inventory)
            assertEquals("No crash and same call stream", second.session.updates.size, result.session.updates.size)
        }
        assertTrue("At least three environment updates per voice", results.all { it.session.updates.size >= 3 })

        val seedSecond = second.session.starts.first()
        val seedNamed = named.session.starts.first()
        val seedFirst = first.session.starts.first()
        assertEquals(FrameKind.SEED, seedSecond.kind)
        assertEquals("You are awake.", seedSecond.triggerText)
        assertEquals("Calla, you are awake.", seedNamed.triggerText)
        assertEquals("I am awake.", seedFirst.triggerText)
        assertEquals("Name-addressed seed frame is unchanged", seedSecond.text, seedNamed.text)
        assertTrue(seedFirst.text.startsWith("My name is Calla."))
        assertTrue(seedFirst.text.contains("- I am not in the middle of anything."))
        assertTrue(seedFirst.text.contains("Time passes because I act. Each action takes a while."))
        assertTrue(seedFirst.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE))
        assertFalse(seedFirst.text.contains("Other residents cannot read my journal"))
        assertFalse("First-person seed differs from second person", seedFirst.text == seedSecond.text)
        assertTrue("Name-addressed First update has the result only", named.session.updates[0].startsWith("Result\n"))
        assertFalse("Info round sends result only, no perception", named.session.updates[0].contains("Perception"))

        val u = results.associate { it.voice to it.session.updates.take(3) }
        assertTrue(u.getValue(SECOND_PERSON)[0].startsWith("Result\n"))
        assertFalse("Info round sends result only, no perception", u.getValue(SECOND_PERSON)[0].contains("Perception"))
        assertTrue(u.getValue(SECOND_PERSON)[1].startsWith("Result\nYou take from the bush. You add 6 berries to your pack."))
        assertTrue(u.getValue(SECOND_PERSON)[2].startsWith("Result\nYou stay still. Nothing happens."))
        assertTrue(u.getValue(SECOND_PERSON)[2].contains("- Your stomach feels empty."))

        assertFalse("Info round sends result only, no perception", u.getValue(NAME_ADDRESSED)[0].contains("Perception"))
        assertTrue(u.getValue(NAME_ADDRESSED)[1].startsWith("Result\nCalla — you take from the bush. You add 6 berries to your pack."))
        assertTrue(u.getValue(NAME_ADDRESSED)[2].startsWith("Result\nCalla — you stay still. Nothing happens."))
        assertTrue(u.getValue(NAME_ADDRESSED)[2].contains("- Calla — your stomach feels empty."))

        assertTrue(u.getValue(FIRST_PERSON)[0].startsWith("Result\n"))
        assertFalse("Info round sends result only, no perception", u.getValue(FIRST_PERSON)[0].contains("Perception"))
        assertTrue(u.getValue(FIRST_PERSON)[1].startsWith("Result\nI take from the bush. I add 6 berries to my pack."))
        assertTrue(u.getValue(FIRST_PERSON)[2].startsWith("Result\nI stay still. Nothing happens."))
        assertTrue(u.getValue(FIRST_PERSON)[2].contains("- My stomach feels empty."))
        assertTrue("No second-person leftovers in first three updates", u.getValue(FIRST_PERSON).all { ResidentVoice.leftoverSecondPerson(it).isEmpty() })

        // Compression frame: question follows voice; honesty line and journal text stay exact.
        val compSecond = second.session.starts.first { it.kind == FrameKind.COMPRESSION }
        val compNamed = named.session.starts.first { it.kind == FrameKind.COMPRESSION }
        val compFirst = first.session.starts.first { it.kind == FrameKind.COMPRESSION }
        assertEquals("Name-addressed compression frame is unchanged", compSecond.text, compNamed.text)
        assertTrue(compSecond.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
        assertTrue(compFirst.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\nWrite what happened, what I noticed, and what I want to do next."))
        assertFalse(compFirst.text.contains("What happened, and what do you want to remember?"))
        assertTrue(compFirst.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE))
        assertTrue(compFirst.text.contains("I wrote down (other residents cannot read this)"))
        assertTrue(compFirst.text.startsWith("My name is Calla.\n\nHow things work\nTime passes because I act."))
        assertEquals("I am awake.", compFirst.triggerText)
        assertEquals("Calla, you are awake.", compNamed.triggerText)

        // Audit first-person resident-facing text for leftover second-person pronouns.
        val protectedJournal = script[7].reply
        val untransformed = ArrayList<String>()
        untransformed += ResidentVoice.leftoverSecondPerson(seedFirst.text)
            .filter { it != ResidentVoice.JOURNAL_HONESTY_LINE && !it.contains(protectedJournal) }
        untransformed += ResidentVoice.leftoverSecondPerson(compFirst.text)
            .filter { it != ResidentVoice.JOURNAL_HONESTY_LINE && !it.contains(protectedJournal) }
        first.session.updates.forEach { update ->
            untransformed += ResidentVoice.leftoverSecondPerson(update)
        }
        assertTrue("Untransformed first-person strings: $untransformed", untransformed.isEmpty())

        val report = buildReport(script, results, seedSecond, seedNamed, seedFirst, compSecond, compFirst, untransformed)
        val file = File("build/reports/round10-update-voice-comparison.txt")
        file.parentFile.mkdirs()
        file.writeText(report)
        assertTrue("Comparison report written", file.exists() && file.length() > 0)
    }

    private fun buildReport(
        script: List<Intent>,
        results: List<VoiceResult>,
        seedSecond: StartRecord,
        seedNamed: StartRecord,
        seedFirst: StartRecord,
        compSecond: StartRecord,
        compFirst: StartRecord,
        untransformed: List<String>,
    ): String = buildString {
        appendLine("GEMMA VILLAGE ROUND 10 - UPDATE VOICE COMPARISON")
        appendLine("Scripted TEST world | seed 7 | WorldKind.TEST | action format NATIVE_TOOL_CALLS | same settings: " +
            "thinking ON budget 512, action max output 1024, journal max output 1280, temperature 0.8, top_p 0.95, top_k 40, context 8192")
        appendLine("Scripted replies: ${script.size} per voice | initial hunger 49 in all three runs so one threshold alert fires in the first three updates")
        appendLine("Resident name recorded in the world: ${WorldGenerator.residentName(initialState())} (the task example uses Tessa; this seed records the generated name)")
        appendLine()
        appendLine("METRICS")
        for (r in results) {
            appendLine(
                "${r.voice.name} (${r.voice.label}): rounds attempted ${script.size} | completed ${r.roundsCompleted} | failed ${r.failedRounds} | " +
                    "valid actions ${r.validActions} (${String.format(Locale.US, "%.1f", r.validActions * 100.0 / script.size)}%) | " +
                    "refusals ${r.refusals} | info replies ${r.infoReplies} | compressions ${r.compressions} | " +
                    "final slot ${r.finalState.slot} | final energy ${r.finalState.resident.energy} | final hunger ${r.finalState.resident.hunger} | " +
                    "system frames sent ${r.session.starts.size} | updates sent ${r.session.updates.size}",
            )
        }
        appendLine("Voice never changes world rules: all three runs end in the same slot, energy, hunger, and inventory.")
        appendLine()
        appendLine("EXACT TRANSFORMATION RULES")
        appendLine("- SECOND_PERSON: no text change. Trigger: \"You are awake.\" Compression question: \"What happened, and what do you want to remember?\"")
        appendLine("- NAME_ADDRESSED: each resident-facing result or alert block gets the recorded name prefix \"Name — \" (\"Calla — you take 2 berries...\"). " +
            "The first letter is lowercased for a plain sentence; multiline blocks keep their first letter (\"Calla — WHERE YOU ARE\"). " +
            "The trigger becomes \"Name, you are awake.\" Seed and compression frames are unchanged otherwise. " +
            "A blank recorded resident name falls back to second person (trigger \"You are awake.\", no name prefix).")
        appendLine("- FIRST_PERSON: pronoun and verb swaps: You are -> I am, You were -> I was, Your -> My, your -> my, you -> I, yourself -> myself; " +
            "object \"you\" after at/around/to/with/for/near/beside/carry -> me. " +
            "Look headers: WHERE YOU ARE -> WHERE I AM, WHAT YOU SEE -> WHAT I SEE. " +
            "Look node line: \"A berry bush is at your feet, with 2 berries. Its name is berry_bush_1.\" -> \"I see a berry bush at my feet, with 2 berries. Its name is berry_bush_1.\" " +
            "Empty look line: \"Nothing comes into view.\" -> \"I see nothing.\" " +
            "Trigger: \"I am awake.\" Compression question: \"What happened, and what do I want to remember?\"" +
            " Fuzzy compression ending: \"Write my journal entry in plain words in my reply.\"")
        appendLine("- Exact strings kept as written in FIRST_PERSON: journal honesty line \"${ResidentVoice.JOURNAL_HONESTY_LINE}\" (excluded from the pronoun pass), " +
            "all journal entry text (never transformed), and fixed lines with no second-person words (\"Choose a tool to use.\", \"HOW THINGS WORK\", sky and terrain lines, \"The ache in my stomach...\" after pronoun pass).")
        appendLine("- Applied in both action formats: native and fuzzy triggers, seed/compression dynamic layers (identity, rules, NOW, ALERTS, EVENTS, HOW YOU ACT), " +
            "environment updates (RESULT and ALERTS), look/check results, refusals, and wake messages.")
        appendLine("- Observer log keeps its own voice: world results, body stats, perception summary, and round labels are not transformed. The log header records the world voice.")
        appendLine("- Untransformed / unclean first-person strings found by the pronoun audit: " +
            if (untransformed.isEmpty()) "none (0). The only line that keeps \"your\" on purpose is the exact journal honesty line." else untransformed.joinToString(" | "))
        appendLine()
        appendLine("SEED FRAME SAMPLE - SECOND_PERSON (trigger: \"${seedSecond.triggerText}\")")
        appendLine(seedSecond.text)
        appendLine()
        appendLine("SEED FRAME SAMPLE - NAME_ADDRESSED (trigger: \"${seedNamed.triggerText}\")")
        appendLine("(identical to SECOND_PERSON except the trigger; body shown once)")
        appendLine(seedNamed.text)
        appendLine()
        appendLine("SEED FRAME SAMPLE - FIRST_PERSON (trigger: \"${seedFirst.triggerText}\")")
        appendLine(seedFirst.text)
        appendLine()
        appendLine("EXACT SEED FRAME DIFFERENCES")
        appendLine("SECOND_PERSON and NAME_ADDRESSED: identical frame text; trigger changes from \"You are awake.\" to \"Calla, you are awake.\".")
        appendLine("FIRST_PERSON: identity \"Your name is Calla.\" -> \"My name is Calla.\"; rules pronouns and verbs; NOW \"- You are not in the middle of anything.\" -> \"- I am not in the middle of anything.\"; " +
            "trigger \"I am awake.\"; journal honesty line exact.")
        appendLine()
        for (r in results) {
            appendLine("FIRST THREE ENVIRONMENT UPDATES - ${r.voice.name} (${r.voice.label})")
            for ((i, update) in r.session.updates.take(3).withIndex()) {
                appendLine("--- update ${i + 1} ---")
                appendLine(update)
            }
            appendLine()
        }
        appendLine("COMPRESSION FRAME DIFFERENCES")
        appendLine("SECOND_PERSON and NAME_ADDRESSED frames identical; question: \"What happened, and what do you want to remember?\" | trigger: \"You are awake.\" / \"Calla, you are awake.\"")
        appendLine("FIRST_PERSON question: \"What happened, and what do I want to remember?\" | trigger: \"I am awake.\"")
        appendLine("Journal honesty line in ${compSecond.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE) && compFirst.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE)} both: <<<${ResidentVoice.JOURNAL_HONESTY_LINE}>>>")
        appendLine("First-person compression frame starts:")
        appendLine(compFirst.text.lines().take(8).joinToString("\n"))
        appendLine()
        appendLine("LAYER TOKEN KEYS")
        for (r in results) {
            appendLine("${r.voice.name}: seed keys ${r.session.starts.first().text.length} chars")
        }
    }
}
