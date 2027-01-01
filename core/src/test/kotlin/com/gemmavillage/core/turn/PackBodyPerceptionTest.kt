package com.gemmavillage.core.turn

import com.gemmavillage.core.bench.BenchCases
import com.gemmavillage.core.bench.BenchTools
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.FuzzyActionParser
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.CarryRules
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.withNearbyBush
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PackBodyPerceptionTest {
    private fun base(): WorldState =
        WorldGenerator.create("test_world", WorldKind.TEST, 7L).withNearbyBush()

    private fun settings() = ModelRunSettings(
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
    )

    private fun spec(state: WorldState, index: Int): TurnSpec = TurnSpec(
        turnId = "t_pack_body_${state.slot}_$index",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = TurnKind.ACTION,
    )

    private fun run(state: WorldState, call: ActionCall, index: Int): TurnOutcome {
        val session = PersistentTestSession()
        session.enqueue(call, thought = "I act.")
        return TurnLoop().run(
            state,
            spec(state, index),
            emptyList(),
            emptyList(),
            session,
            settings(),
        )
    }

    @Test
    fun removedCheckVerbsAreAbsentFromToolsPromptsFuzzyAndBench() {
        val removedVerbs = listOf("check_" + "body", "check_" + "pack")
        val removedPhrases = listOf("check " + "body", "check " + "pack")
        val state = base()
        val seed = ResidentPrompts.buildSeedFrame(state, emptyList()).text
        val fuzzySeed = ResidentPrompts.buildSeedFrame(state, emptyList(), ResidentActionFormat.FUZZY_TEXT).text
        val compression = ResidentPrompts.buildCompressionFrame(state, emptyList()).text
        val update = ResidentPrompts.buildEnvironmentUpdate(
            state.copy(resident = state.resident.copy(conversationSeeded = true, pendingResult = "You stay still.")),
        ).text
        val promptTexts = listOf(seed, fuzzySeed, compression, update)

        for (verb in removedVerbs) {
            assertFalse("Removed verb is not in V1Tools.ALL: $verb", verb in V1Tools.NAMES)
            assertFalse("Removed verb is not offered: $verb", verb in V1Tools.offeredIn(state, TurnKind.ACTION))
            assertFalse("Removed verb is not in action phase set: $verb", verb in V1Tools.PHASE_5_ACTION_VERBS)
            assertFalse("Removed verb is not always-work: $verb", verb in V1Tools.ALWAYS_WORK_VERBS)
            assertFalse("Removed verb is not an info verb: $verb", verb in V1Tools.INFO_VERBS)
            assertTrue(
                "No tool description names a removed verb: $verb",
                V1Tools.ALL.none { it.name == verb || it.description.contains(verb, ignoreCase = true) },
            )
            assertTrue(
                "Fuzzy synonyms do not map to a removed verb: $verb",
                FuzzyActionParser.SYNONYMS.none { it.second == verb },
            )
            assertTrue("Bench tools do not include a removed verb: $verb", verb !in BenchTools.NAMES)
            assertTrue(
                "Bench cases do not expect a removed verb: $verb",
                BenchCases.ALL.none { it.expectedTool == verb },
            )
            for (text in promptTexts) {
                assertFalse("Prompt text does not name removed verb '$verb': $text", text.contains(verb, ignoreCase = true))
            }
            val direct = WorldRules.apply(state, TurnKind.ACTION, ActionCall(verb, emptyMap()))
            assertTrue("Direct removed call is invalid: $verb", direct.invalid)
            assertFalse("Direct removed call does nothing: $verb", direct.applied)
        }
        for (phrase in removedPhrases) {
            for (text in promptTexts) {
                assertFalse("Prompt text does not name removed phrase '$phrase': $text", text.contains(phrase, ignoreCase = true))
            }
            val parsed = FuzzyActionParser.parse("I $phrase.", state, TurnKind.ACTION)
            assertNull("Fuzzy parse does not resurrect '$phrase'", parsed.action)
            assertNull(parsed.verb)
        }
        assertNull("Fuzzy fallback does not resurrect check how I feel", FuzzyActionParser.parse("I check how I feel.", state, TurnKind.ACTION).action)
        assertNull("Fuzzy fallback does not resurrect look in my pack", FuzzyActionParser.parse("I look in my pack.", state, TurnKind.ACTION).action)
    }

    @Test
    fun seedPerceptionCarriesPlainPackAndBodyLinesWithoutDigits() {
        val base = base().copy(resident = base().resident.copy(energy = 100, hunger = 60, health = 90))
        val carrying = CarryRules.addToPack(base, "berries", 2)
        val seed = ResidentPrompts.buildSeedFrame(carrying, emptyList()).text
        assertTrue("Seed perception has pack line: $seed", seed.contains("- You are carrying: two berries."))
        assertTrue("Seed perception has body line: $seed", seed.contains("- Your stomach feels empty."))
        assertTrue("Perception has no digits", WorldRules.ambientPerceptionLines(carrying).none { line -> line.any { it.isDigit() } })
        assertTrue("Seed pack line is plain words", !WorldRules.packPerceptionLine(carrying).any { it.isDigit() })

        val settled = base.copy(resident = base().resident.copy(energy = 100, hunger = 10, health = 90))
        val settledSeed = ResidentPrompts.buildSeedFrame(settled, emptyList()).text
        assertTrue("Fine body line is plain", settledSeed.contains("- You feel fine."))
        assertTrue("Empty pack line is plain", settledSeed.contains("- You are carrying: nothing."))
        assertEquals("You feel fine.", WorldRules.bodyPerceptionLine(settled))
        assertFalse("Seed contains no digits at all", settledSeed.any { it.isDigit() })
    }

    @Test
    fun unchangedUpdateOmitsPackAndBodyAndChangedLinesAppearAsDelta() {
        val carrying = CarryRules.addToPack(
            base().copy(resident = base().resident.copy(energy = 100, hunger = 20, health = 90)),
            "berries",
            2,
        )
        val known = WorldRules.ambientPerceptionLines(carrying)
        val quiet = carrying.copy(
            resident = carrying.resident.copy(
                conversationSeeded = true,
                pendingResult = "You stay still.",
                lastPerception = known,
            ),
        )
        val quietUpdate = ResidentPrompts.buildEnvironmentUpdate(quiet)
        assertFalse("Unchanged update omits pack line", quietUpdate.text.contains("You are carrying:"))
        assertFalse("Unchanged update omits fine body line", quietUpdate.text.contains("You feel fine."))
        assertFalse("Unchanged update omits sensation body line", quietUpdate.text.contains("Your stomach"))
        assertTrue(quietUpdate.perceptionLines.isEmpty())

        val hungry = quiet.copy(
            resident = quiet.resident.copy(hunger = 60),
        )
        val hungryUpdate = ResidentPrompts.buildEnvironmentUpdate(hungry)
        assertTrue("Threshold crossing sends body delta", hungryUpdate.text.contains("- Your stomach feels empty."))
        assertFalse("Unchanged pack is still omitted on body delta", hungryUpdate.text.contains("You are carrying:"))
        assertFalse("Body delta is not marked full", hungryUpdate.perceptionFull)

        val moreBerries = CarryRules.addToPack(quiet, "berries", 1)
        val packUpdate = ResidentPrompts.buildEnvironmentUpdate(moreBerries)
        assertTrue("Pack change sends pack delta", packUpdate.text.contains("- You are carrying: three berries."))
        assertFalse("Unchanged body is omitted on pack delta", packUpdate.text.contains("- You feel fine."))
    }

    @Test
    fun takeAndEatUpdatePackLineOnNextTurn() {
        var state = base().copy(
            resident = base().resident.copy(
                energy = 100,
                hunger = 5,
                health = 90,
                conversationSeeded = false,
                lastPerception = emptyList(),
                pendingResult = "",
                pendingAlerts = emptyList(),
            ),
        )
        val seed = ResidentPrompts.buildSeedFrame(state, emptyList()).text
        assertTrue(seed.contains("- You are carrying: nothing."))
        assertTrue(seed.contains("- You feel fine."))

        val take = run(state, ActionCall("take", mapOf("target" to "bush", "count" to "1")), 1)
        assertFalse("Take round failed: ${take.noActionReason}", take.failed)
        assertTrue("Take applied", take.callResult?.applied == true)
        assertTrue("Take changed pack", CarryRules.carriedCount(take.state, "berries") > 1)
        val afterTakePack = WorldRules.packPerceptionLine(take.state)
        assertTrue("Pack line after take is plain", !afterTakePack.any { it.isDigit() })
        state = take.state

        val nextAfterTake = run(state, ActionCall("do_nothing", emptyMap()), 2)
        assertFalse("Next round after take failed: ${nextAfterTake.noActionReason}", nextAfterTake.failed)
        assertEquals("update", nextAfterTake.conversationMode)
        assertTrue(
            "Update after take contains changed pack line: ${nextAfterTake.promptSentText}",
            nextAfterTake.promptSentText.contains("- $afterTakePack"),
        )
        assertFalse(
            "Unchanged fine body is omitted in delta update",
            nextAfterTake.promptSentText.contains("- You feel fine."),
        )
        state = nextAfterTake.state

        val unchanged = run(state, ActionCall("do_nothing", emptyMap()), 3)
        assertFalse("Unchanged round failed: ${unchanged.noActionReason}", unchanged.failed)
        assertFalse(
            "Unchanged turn omits pack line",
            unchanged.promptSentText.contains("- You are carrying:"),
        )
        assertFalse(
            "Unchanged turn omits body line",
            unchanged.promptSentText.contains("- You feel fine."),
        )
        state = unchanged.state

        val eat = run(state, ActionCall("eat", mapOf("item" to "berries")), 4)
        assertFalse("Eat round failed: ${eat.noActionReason}", eat.failed)
        assertTrue("Eat applied", eat.callResult?.applied == true)
        val afterEatPack = WorldRules.packPerceptionLine(eat.state)
        assertTrue("Pack line changed after eating", afterEatPack != afterTakePack)
        state = eat.state

        val nextAfterEat = run(state, ActionCall("do_nothing", emptyMap()), 5)
        assertFalse("Next round after eat failed: ${nextAfterEat.noActionReason}", nextAfterEat.failed)
        assertTrue(
            "Update after eat contains changed pack line: ${nextAfterEat.promptSentText}",
            nextAfterEat.promptSentText.contains("- $afterEatPack"),
        )
        assertFalse(
            "Unchanged body remains omitted after eat",
            nextAfterEat.promptSentText.contains("- You feel fine.") ||
                nextAfterEat.promptSentText.contains("- Your stomach"),
        )
    }

    @Test
    fun wakeSendsFullPackAndBodyLinesAgain() {
        val carrying = CarryRules.addToPack(
            base().copy(resident = base().resident.copy(energy = 100, hunger = 10, health = 90)),
            "berries",
            1,
        )
        val seeded = carrying.copy(
            resident = carrying.resident.copy(
                conversationSeeded = true,
                energy = 40,
                lastPerception = WorldRules.ambientPerceptionLines(carrying),
                pendingResult = "You stay still.",
                pendingAlerts = emptyList(),
            ),
        )
        val sleep = run(seeded, ActionCall("sleep", emptyMap()), 1)
        assertFalse("Sleep round failed: ${sleep.noActionReason}", sleep.failed)
        assertTrue("Sleep applied", sleep.callResult?.applied == true)
        assertNotNull("Sleep resolved to wake", sleep.wakeReason)
        assertFalse("Awake after sleep", sleep.state.resident.asleep)
        assertTrue("Wake marks perception dirty", sleep.state.resident.perceptionDirty)

        val afterWake = run(sleep.state, ActionCall("do_nothing", emptyMap()), 2)
        assertFalse("After-wake round failed: ${afterWake.noActionReason}", afterWake.failed)
        assertTrue(
            "Full pack line is sent again after wake: ${afterWake.promptSentText}",
            afterWake.promptSentText.contains("- ${WorldRules.packPerceptionLine(sleep.state)}"),
        )
        assertTrue(
            "Full body line is sent again after wake: ${afterWake.promptSentText}",
            afterWake.promptSentText.contains("- ${WorldRules.bodyPerceptionLine(sleep.state)}"),
        )
    }
}
