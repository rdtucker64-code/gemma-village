package com.gemmavillage.core.turn

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ConversationFrame
import com.gemmavillage.core.prompt.EnvironmentUpdate
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.FuzzyActionParser
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.BodySensations
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.ResidentVoice
import com.gemmavillage.core.world.SleepKind
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldSnapshot
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.withNearbyBush
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Phase 2A follow-up fix round acceptance tests:
 * - body parameter editing round-trip (safe setters + config/snapshot round-trip);
 * - recalibrated thresholds and editable rest/sleep refusal threshold;
 * - rest/sleep refusal above the threshold, counted as a physics refusal for time;
 * - nap removed from tools, fuzzy synonyms, prompts, parameters;
 * - no ALL-CAPS headers and no "strength" in resident-facing text;
 * - scripted TEST-world run in FIRST_PERSON showing "Earlier you wrote:" and rest refusal.
 */
class Phase2ARoundTest {
    private class ScriptedSession : ResidentModelSession {
        var reply: ModelTurnReply = ModelTurnReply(text = "", finishReason = "STOP", rawText = "")
        val starts = ArrayList<ConversationFrame>()
        val startsByTurn = ArrayList<Pair<Int, ConversationFrame>>()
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

    private fun callReply(replyText: String, call: ActionCall): ModelTurnReply = ModelTurnReply(
        calls = listOf(call),
        text = replyText,
        thought = "scripted thinking",
        finishReason = "STOP",
        rawText = replyText,
        thinkingTokens = 64,
        outputTokens = 16,
    )

    private fun spec(state: WorldState, kind: TurnKind, index: Int): TurnSpec = TurnSpec(
        turnId = "t_round2a_${state.slot}_${kind.name.lowercase()}_$index",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    private val settings = ModelRunSettings(
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
    )

    private fun run(
        state: WorldState,
        session: ScriptedSession,
        index: Int,
        journals: List<JournalEntry> = emptyList(),
    ): TurnOutcome {
        val kind = WorldRules.turnKindDue(state)
        val outcome = TurnLoop().run(
            state,
            spec(state, kind, index),
            journals,
            emptyList(),
            session,
            settings,
            actionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
            updateVoice = ResidentUpdateVoice.FIRST_PERSON,
        )
        session.starts.lastOrNull()?.let { session.startsByTurn += index to it }
        return outcome
    }

    private fun testWorld(body: BodyRuleConfig = BodyRuleConfig()): WorldState =
        WorldGenerator.create("test_village", WorldKind.TEST, 11L, residentName = "Nova", body = body)

    @Test
    fun bodyParameterEditingRoundTripNeverCrashesAndKeepsOrder() {
        val defaults = BodyRuleConfig()
        assertEquals("Tired starts at energy 50", 50, defaults.energyTiredThreshold)
        assertEquals("Heavy scaled below tired", 28, defaults.energyHeavyThreshold)
        assertEquals("Very heavy scaled below heavy", 10, defaults.energyVeryHeavyThreshold)
        assertTrue("Spent band is the no-energy line", BodySensations.energyLine(0, defaults, true)!!.contains("no energy left"))
        assertEquals("Rest refusal threshold defaults to 50", 50, defaults.restRefusalAboveEnergy)
        assertEquals("Spent threshold unchanged", 20, defaults.spentEnergyThreshold)
        assertEquals("Config version bumped", 4, defaults.configVersion)

        // Old crash path: building a copy with an out-of-order value throws during init.
        try {
            defaults.copy(energyTiredThreshold = 7)
            fail("Raw copy with an out-of-order threshold must be invalid")
        } catch (expected: IllegalArgumentException) {
            // expected: this is why the UI now uses the safe setters below
        }

        // Simulated keystroke edits (backspacing 50 to 7, then retyping) never throw.
        var edited = defaults.withEnergyTiredThreshold(50)
        edited = edited.withEnergyTiredThreshold(7)
        assertEquals("Tired clamps just above heavy", 29, edited.energyTiredThreshold)
        edited = edited.withEnergyTiredThreshold(50)
        edited = edited.withEnergyHeavyThreshold(7)
        assertEquals("Heavy clamps just above very heavy", 11, edited.energyHeavyThreshold)
        edited = edited.withEnergyHeavyThreshold(28)
        edited = edited.withEnergyVeryHeavyThreshold(99)
        assertEquals("Very heavy clamps just below heavy", 27, edited.energyVeryHeavyThreshold)
        edited = edited.withEnergyVeryHeavyThreshold(10)
        edited = edited.withEnergyTiredThreshold(999)
        assertEquals("Tired clamps at 100", 100, edited.energyTiredThreshold)
        edited = edited.withRestRefusalAboveEnergy(65)
        edited = edited.withSpentEnergyThreshold(15)
        edited = edited.withCollapseWakeEnergy(35)
        assertTrue(edited.restRefusalAboveEnergy == 65)
        assertTrue(edited.spentEnergyThreshold == 15)
        assertTrue(edited.collapseWakeEnergy == 35)

        // Hunger and health threshold edits stay ordered too.
        var other = edited
        other = other.withHungerAchingThreshold(0)
        assertEquals(51, other.hungerAchingThreshold)
        other = other.withHungerEmptyThreshold(999)
        assertEquals(other.hungerAchingThreshold - 1, other.hungerEmptyThreshold)
        other = other.withHungerHollowThreshold(99)
        assertEquals(other.hungerEmptyThreshold - 1, other.hungerHollowThreshold)
        other = other.withHealthSoreThreshold(99)
        assertEquals(other.healthWornThreshold - 1, other.healthSoreThreshold)

        // World snapshot round-trip keeps the edited body values (body config is stored on the world).
        val world = WorldGenerator.create(
            "test_village",
            WorldKind.TEST,
            11L,
            config = WorldConfig.DEFAULT,
            body = edited,
            residentName = "Nova",
        )
        val restoredWorld = WorldSnapshot.decode(WorldSnapshot.encode(world))
        assertEquals(edited.energyTiredThreshold, restoredWorld.body.energyTiredThreshold)
        assertEquals(edited.energyHeavyThreshold, restoredWorld.body.energyHeavyThreshold)
        assertEquals(edited.energyVeryHeavyThreshold, restoredWorld.body.energyVeryHeavyThreshold)
        assertEquals(edited.restRefusalAboveEnergy, restoredWorld.body.restRefusalAboveEnergy)
        assertEquals(edited.spentEnergyThreshold, restoredWorld.body.spentEnergyThreshold)
        assertEquals(edited.collapseWakeEnergy, restoredWorld.body.collapseWakeEnergy)
    }

    @Test
    fun restAndSleepAreRefusedAboveTheEditableThresholdAndSpentRestBecomesLongRest() {
        val base = testWorld()
        val high = base.copy(resident = base.resident.copy(energy = 51))
        val refusedRest = WorldRules.apply(high, TurnKind.ACTION, ActionCall("rest", emptyMap()))
        assertFalse(refusedRest.invalid)
        assertFalse(refusedRest.applied)
        assertEquals("You have too much energy to rest.", refusedRest.resultText)
        assertEquals(51, refusedRest.state.resident.energy)
        val refusedSleep = WorldRules.apply(high, TurnKind.ACTION, ActionCall("sleep", emptyMap()))
        assertFalse(refusedSleep.invalid)
        assertFalse(refusedSleep.applied)
        assertEquals("You have too much energy to rest.", refusedSleep.resultText)
        assertEquals("First-person refusal is voiced from the plain sensation",
            "I have too much energy to rest.",
            ResidentVoice.frameText(refusedRest.resultText, ResidentUpdateVoice.FIRST_PERSON))

        // At the threshold itself rest and sleep are allowed.
        val atThreshold = base.copy(resident = base.resident.copy(energy = 50))
        val allowedRest = WorldRules.apply(atThreshold, TurnKind.ACTION, ActionCall("rest", emptyMap()))
        assertTrue(allowedRest.applied)
        assertTrue(allowedRest.resultText.contains("You rest a while."))
        val allowedSleep = WorldRules.apply(atThreshold, TurnKind.ACTION, ActionCall("sleep", emptyMap()))
        assertTrue(allowedSleep.applied)
        assertTrue(allowedSleep.state.resident.asleep)

        // The threshold is a body parameter: raising it to 70 allows rest at energy 60.
        val wide = testWorld(BodyRuleConfig(restRefusalAboveEnergy = 70))
        val energy60 = wide.copy(resident = wide.resident.copy(energy = 60))
        val relaxedRest = WorldRules.apply(energy60, TurnKind.ACTION, ActionCall("rest", emptyMap()))
        assertTrue(relaxedRest.applied)
        val energy71 = wide.copy(resident = wide.resident.copy(energy = 71))
        val refusedAt71 = WorldRules.apply(energy71, TurnKind.ACTION, ActionCall("rest", emptyMap()))
        assertEquals("You have too much energy to rest.", refusedAt71.resultText)

        // A rest when energy is spent becomes a long rest (no nap).
        val spent = base.copy(
            slot = 1L,
            resident = base.resident.copy(
                energy = base.body.spentEnergyThreshold - 1,
                awakeTurnsSinceCompression = 4,
                pendingCompression = false,
                pendingSleep = null,
            ),
        )
        val spentRest = WorldRules.apply(spent, TurnKind.ACTION, ActionCall("rest", emptyMap()))
        assertTrue(spentRest.applied)
        assertFalse(spentRest.state.resident.asleep)
        assertEquals(SleepKind.LONG_REST, spentRest.state.resident.pendingSleep)
    }

    @Test
    fun napIsGoneFromToolsSynonymsPromptsAndParameters() {
        val base = testWorld()
        assertFalse("nap is not a stable tool", "nap" in V1Tools.NAMES)
        assertFalse("nap is not offered", "nap" in V1Tools.offeredIn(base, TurnKind.ACTION))
        assertTrue("rest stays offered", "rest" in V1Tools.offeredIn(base, TurnKind.ACTION))
        assertTrue("sleep stays offered", "sleep" in V1Tools.offeredIn(base, TurnKind.ACTION))
        assertTrue("nap is an excluded legacy verb", "nap" in V1Tools.EXCLUDED)
        assertTrue("nap phrase is rejected by the fuzzy parser",
            FuzzyActionParser.parse("I take a nap.", base, TurnKind.ACTION).action == null)
        assertFalse("No fuzzy synonym maps to nap",
            FuzzyActionParser.SYNONYMS.any { (phrase, verb) -> verb == "nap" || phrase.contains("nap") })
        assertFalse("No action verb is nap", "nap" in PromptConfig.ACTION_VERB_CATALOG)
        assertFalse("No fuzzy word is nap", "nap" in PromptConfig.FUZZY_WORDS)
        assertEquals("Nap phrase stays excluded", false, "nap" in PromptConfig.DEFAULT_ACTION_VERBS)

        val summary = BodySensations.configSummary(base.body)
        assertFalse("No nap parameters in body config summary", summary.contains("nap", ignoreCase = true))
        assertTrue("Summary states the rest refusal threshold", summary.contains("rest/sleep refused above energy 50"))
        assertTrue("Summary states spent rest becomes long rest", summary.contains("spent rest"))

        val seed = ResidentPrompts.buildSeedFrame(base, emptyList(), ResidentActionFormat.NATIVE_TOOL_CALLS).text
        val fuzzy = ResidentPrompts.buildSeedFrame(base, emptyList(), ResidentActionFormat.FUZZY_TEXT).text
        assertFalse("Seed has no nap verb", Regex("\\bnap\\b", RegexOption.IGNORE_CASE).containsMatchIn(seed))
        assertFalse("Fuzzy seed has no nap verb", Regex("\\bnap\\b", RegexOption.IGNORE_CASE).containsMatchIn(fuzzy))
        val napCall = WorldRules.apply(base.copy(resident = base.resident.copy(energy = 20)), TurnKind.ACTION, ActionCall("nap", emptyMap()))
        assertTrue("Old nap call is invalid, not a physics refusal", napCall.invalid)
        assertFalse(napCall.applied)
        assertFalse("Old nap call never starts sleep", napCall.state.resident.asleep)
    }

    @Test
    fun residentFacingTextHasNoAllCapsHeadersAndNoStrengthWording() {
        val base = testWorld()
        val journal = JournalEntry("j1", base.worldId, base.resident.id, 1, 0L, "I gathered berries.")
        val seed = ResidentPrompts.buildSeedFrame(base, listOf(journal), ResidentActionFormat.NATIVE_TOOL_CALLS)
        val fuzzy = ResidentPrompts.buildSeedFrame(base, listOf(journal), ResidentActionFormat.FUZZY_TEXT)
        val compression = ResidentPrompts.buildCompressionFrame(
            base.copy(resident = base.resident.copy(pendingCompression = true)),
            listOf(journal),
            listOf(
                PromptHistoryEntry(
                    day = 1,
                    hour = 6,
                    slot = 0L,
                    kind = TurnKind.ACTION,
                    action = "examine",
                    result = "The bush has red berries on it.",
                    energy = 100,
                    hunger = 30,
                    health = 90,
                ),
            ),
            ResidentActionFormat.NATIVE_TOOL_CALLS,
            ResidentUpdateVoice.SECOND_PERSON,
        )
        val perception = WorldRules.ambientPerceptionLines(base).joinToString("\n")
        val body = WorldRules.bodyPerceptionLine(base)
        val refuse = WorldRules.apply(
            base.copy(resident = base.resident.copy(energy = 80)),
            TurnKind.ACTION,
            ActionCall("rest", emptyMap()),
        ).resultText
        val update = ResidentPrompts.buildEnvironmentUpdate(
            base.copy(resident = base.resident.copy(pendingResult = "You take 2 berries.", pendingAlerts = emptyList())),
            ResidentUpdateVoice.SECOND_PERSON,
        ).text
        val alertUpdate = ResidentPrompts.buildEnvironmentUpdate(
            base.copy(
                resident = base.resident.copy(
                    pendingResult = "You stay still. Nothing happens.",
                    pendingAlerts = listOf("Your stomach feels empty."),
                ),
            ),
            ResidentUpdateVoice.SECOND_PERSON,
        ).text
        val samples = listOf(seed.text, fuzzy.text, compression.text, perception, body, refuse, update, alertUpdate)

        val oldHeaders = listOf(
            "HOW THINGS WORK", "HOW YOU ACT", "WHERE YOU ARE", "WHAT YOU SEE", "SINCE YOU LAST REMEMBERED",
            "OWN JOURNAL", "RESULT", "ALERTS", "NOW",
        )
        for (text in samples) {
            for (header in oldHeaders) {
                assertFalse("All-caps header \"$header\" must be gone: $text", text.contains(header))
            }
            assertFalse("No strength wording in resident-facing text: $text", text.contains("strength", ignoreCase = true))
            val capsLines = text.lines().filter { line ->
                val trimmed = line.trim()
                trimmed.length > 1 && trimmed.any { it.isLetter() } && trimmed == trimmed.uppercase()
            }
            assertTrue("No all-caps lines in resident-facing text: $capsLines", capsLines.isEmpty())
        }
        assertTrue(seed.text.contains("How things work"))
        assertTrue(fuzzy.text.contains("How you act"))
        assertTrue(seed.text.contains("Right now"))
        assertTrue(seed.text.contains("You wrote down (other residents cannot read this)"))
        assertTrue(compression.text.contains("Since you last remembered"))
        assertTrue(perception.contains("You are in the small hole in the rocks, dry"))
        assertTrue("Perception has place, light, weather, and things", perception.lines().size >= 3)
        assertTrue(refuse.contains("You have too much energy to rest."))
        assertTrue(update.startsWith("Result\n"))
        assertTrue("Update has Alerts header when alert exists", alertUpdate.contains("\n\nAlerts\n- Your stomach feels empty."))
    }

    @Test
    fun scriptedFirstPersonTestWorldShowsEarlierYouWroteAndRestRefusalAbove50() {
        val journalText = "I rested in the shelter and felt the cold ease."
        var state = testWorld().withNearbyBush()
        val session = ScriptedSession()
        val journals = ArrayList<JournalEntry>()
        var attempted = 0
        var completed = 0
        var failed = 0

        // Round 1: rest at energy 100 (above default 50) is refused; first refusal is free.
        session.reply = callReply("I rest.", ActionCall("rest", emptyMap()))
        attempted += 1
        val first = run(state, session, attempted - 1, journals)
        assertFalse(first.failed)
        completed += 1
        assertEquals(TurnPolicy.END_CALL_REFUSED, first.endReason)
        assertEquals("First refusal is free", 0, first.timeAdvancedMinutes)
        assertEquals("You have too much energy to rest.", first.state.resident.pendingResult)
        assertEquals(100, first.state.resident.energy)
        val seed = session.starts.first()
        assertEquals(FrameKind.SEED, seed.kind)
        assertEquals("I am awake.", seed.triggerText)
        assertTrue(seed.text.startsWith("My name is Nova."))
        state = first.state

        // Round 2: a second rest refusal in a row advances time like any physics refusal.
        session.reply = callReply("I rest again.", ActionCall("rest", emptyMap()))
        attempted += 1
        val second = run(state, session, attempted - 1, journals)
        assertFalse(second.failed)
        completed += 1
        assertEquals(TurnPolicy.END_CALL_REFUSED, second.endReason)
        assertEquals("Second consecutive refusal advances 15 minutes", 15, second.timeAdvancedMinutes)
        assertEquals(state.slot + 1, second.state.slot)
        assertEquals("You have too much energy to rest.", second.state.resident.pendingResult)
        assertTrue(
            "First-person update carries the plain refusal",
            session.updates.first().startsWith("Result\nI have too much energy to rest."),
        )
        assertFalse("Refusal update sends result only, no perception", session.updates.first().contains("Perception"))
        state = second.state

        // Round 3: the next update repeats the refusal in first person; do_nothing applies.
        session.reply = callReply("I stay still.", ActionCall("do_nothing", emptyMap()))
        attempted += 1
        val third = run(state, session, attempted - 1, journals)
        assertFalse(third.failed)
        completed += 1
        assertTrue(session.updates.last().startsWith("Result\nI have too much energy to rest."))
        state = third.state

        // Round 4: before-sleep journal turn in a TEST world, still first person.
        state = state.copy(
            resident = state.resident.copy(energy = 40, pendingSleep = SleepKind.LONG_REST),
        )
        session.reply = ModelTurnReply(
            calls = emptyList(),
            text = journalText,
            thought = "scripted thinking",
            finishReason = "STOP",
            rawText = journalText,
            thinkingTokens = 64,
            outputTokens = 16,
        )
        attempted += 1
        val journalOutcome = run(state, session, attempted - 1, journals)
        assertFalse(journalOutcome.failed)
        completed += 1
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, journalOutcome.endReason)
        journalOutcome.journalEntry?.let { journals += it }
        assertEquals(listOf(journalText), journals.map { it.text })
        val compression = session.startsByTurn.last().second
        assertEquals(FrameKind.COMPRESSION, compression.kind)
        assertEquals("I am awake.", compression.triggerText)
        assertTrue(compression.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\nWrite what happened, what I noticed, and what I want to do next."))
        assertFalse(compression.text.contains("What happened, and what do you want to remember?"))
        assertTrue(compression.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE))
        state = journalOutcome.state

        // Round 5: the post-journal seed frame returns the entry marked as past.
        session.reply = callReply("I examine the bush.", ActionCall("examine", mapOf("target" to "bush")))
        attempted += 1
        val afterJournal = run(state, session, attempted - 1, journals)
        assertFalse(afterJournal.failed)
        completed += 1
        val postJournalSeed = session.startsByTurn.last().second
        assertEquals(FrameKind.SEED, postJournalSeed.kind)
        assertEquals("I am awake.", postJournalSeed.triggerText)
        val firstPersonHeader = ResidentVoice.frameText(ResidentPrompts.JOURNAL_HEADER, ResidentUpdateVoice.FIRST_PERSON)
        val journalBlock = "$firstPersonHeader\n${ResidentPrompts.EARLIER_WROTE_MARKER}\n- $journalText"
        assertTrue(
            "Post-journal seed marks the entry as past:\n${postJournalSeed.text}",
            postJournalSeed.text.contains(journalBlock),
        )
        assertEquals(
            "Journal layer stays first person with the fixed marker",
            journalBlock,
            postJournalSeed.text.substringAfter("$firstPersonHeader\n").substringBefore("\n\n").let {
                "$firstPersonHeader\n$it"
            },
        )
        state = afterJournal.state

        // Round 6: at energy 40 (at or below 50) rest is applied instead of refused.
        state = state.copy(resident = state.resident.copy(energy = 40, conversationSeeded = true))
        session.starts.clear()
        session.reply = callReply("I rest.", ActionCall("rest", emptyMap()))
        attempted += 1
        val lowRest = run(state, session, attempted - 1, journals)
        assertFalse(lowRest.failed)
        completed += 1
        assertTrue(lowRest.state.resident.pendingResult.startsWith("You rest a while."))
        assertEquals("Rest gain is recorded (not refused)", 1, lowRest.state.resident.restGainUsed)
        assertEquals(15, lowRest.timeAdvancedMinutes)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, lowRest.endReason)
        val lowRestResult = lowRest.state.resident.pendingResult
        state = lowRest.state

        assertEquals(attempted, completed)
        assertEquals(0, failed)
        assertTrue("First-person updates have no second-person leftovers",
            session.updates.all { ResidentVoice.leftoverSecondPerson(it).isEmpty() })

        val report = buildString {
            appendLine("PHASE 2A FOLLOW-UP ROUND - SCRIPTED FIRST-PERSON TEST WORLD SAMPLE")
            appendLine("World: test_village | kind TEST | seed 11 | resident name Nova | update voice FIRST_PERSON | action format NATIVE_TOOL_CALLS")
            appendLine("Body: default thresholds (tired 50, heavy 28, very heavy 10, spent 0; rest/sleep refused above energy 50)")
            appendLine("Script: rest (energy 100, refused) -> rest (energy 100, refused, 15 min) -> do_nothing -> journal plain text (compression) -> examine (post-journal seed) -> rest (energy 40, applied)")
            appendLine("Rounds: attempted $attempted | completed $completed | failed $failed | journal entries ${journals.size}")
            appendLine()
            appendLine("REST REFUSAL ABOVE 50")
            appendLine("Canonical refusal: \"You have too much energy to rest.\" (not invalid; counts as a physics refusal for time)")
            appendLine("First refusal time advanced: 0 min | second consecutive refusal time advanced: 15 min")
            appendLine("First-person voiced update: <<<${session.updates.firstOrNull { it.contains("too much energy to rest") } ?: "Result\\nI have too much energy to rest."}>>>")
            appendLine("Rest at energy 40 (at or below 50): applied, restGainUsed ${lowRest.state.resident.restGainUsed}, pending result: <<<$lowRestResult>>>")
            appendLine()
            appendLine("FIRST-PERSON VOICE")
            appendLine("Seed trigger: ${seed.triggerText}")
            appendLine("Seed starts: ${seed.text.lineSequence().first()}")
            appendLine("Compression trigger: ${compression.triggerText}")
            appendLine("Compression question present: ${compression.text.contains("What happened, and what do I want to remember?")}")
            appendLine("Journal honesty line exact: ${compression.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE)}")
            appendLine("Updates sent: ${session.updates.size}")
            for ((i, update) in session.updates.withIndex()) {
                appendLine("--- update ${i + 1} ---")
                appendLine(update)
            }
            appendLine()
            appendLine("EARLIER YOU WROTE (journal entry returning into the post-journal seed frame)")
            appendLine("Seed kind: ${postJournalSeed.kind} | trigger: ${postJournalSeed.triggerText}")
            appendLine("Journal layer extracted:")
            appendLine(journalBlock)
            appendLine()
            appendLine("FULL POST-JOURNAL SEED FRAME (first person)")
            appendLine(postJournalSeed.text)
            appendLine()
            appendLine("FULL FIRST SEED FRAME (first person, before any journal entry)")
            appendLine(seed.text)
        }
        val file = File("build/reports/phase2a-round-sample.txt")
        file.parentFile.mkdirs()
        file.writeText(report)
        assertTrue("Round sample report written", file.exists() && file.length() > 0)
    }
}
