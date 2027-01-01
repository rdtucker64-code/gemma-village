package com.gemmavillage.core.tools

import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextualToolsTest {
    private val stable = setOf(
        "examine", "walk_to", "take", "eat", "combine",
        "place", "put_in_ground", "rest", "sleep", "do_nothing", "write_journal",
        "talk_to", "follow", "give", "accept", "decline",
    )

    private fun world(): WorldState = WorldGenerator.create("test_world", WorldKind.TEST, 7L)

    private fun barren(): WorldState {
        val start = world()
        return start.copy(
            nodes = emptyList(),
            resident = start.resident.copy(inventory = emptyMap(), perception = null),
        )
    }

    @Test
    fun actionToolListIsStableAndSituationFreeInCurrentPhase() {
        val states = listOf(
            world(),
            barren(),
            world().copy(resident = world().resident.copy(inventory = mapOf("berries" to 3))),
            world().copy(nodes = emptyList(), resident = world().resident.copy(perception = null)),
        )
        for (state in states) {
            assertEquals(stable, V1Tools.offeredIn(state, TurnKind.ACTION))
            assertEquals(stable, V1Tools.offeredTools(state, TurnKind.ACTION).map { it.name }.toSet())
        }
        assertEquals(emptySet<String>(), V1Tools.offeredIn(world(), TurnKind.JOURNAL))
        assertEquals(emptyList<String>(), V1Tools.offeredTools(world(), TurnKind.JOURNAL).map { it.name })
        assertFalse("nap is gone from the offered set", "nap" in V1Tools.offeredIn(world(), TurnKind.ACTION))
        assertFalse("nap is gone from the tool catalog", "nap" in V1Tools.NAMES)
        assertFalse("nap is gone from offered tools", V1Tools.offeredTools(world(), TurnKind.ACTION).map { it.name }.contains("nap"))
        assertTrue("rest stays offered", "rest" in V1Tools.offeredIn(world(), TurnKind.ACTION))
        assertTrue("sleep is a long rest", V1Tools.BY_NAME.getValue("sleep").description.contains("long rest"))
        assertTrue("rest works only when energy is low", V1Tools.BY_NAME.getValue("rest").description.contains("energy is low"))
        assertTrue("sleep works only when energy is low", V1Tools.BY_NAME.getValue("sleep").description.contains("energy is low"))
        assertEquals(stable, V1Tools.PHASE_5_STABLE_VERBS)
    }

    @Test
    fun removedCheckVerbsAreAbsentFromCatalogOfferedDescriptionsAndFuzzyParser() {
        val removed = listOf("check_" + "body", "check_" + "pack")
        val removedWords = listOf("check " + "body", "check " + "pack")
        val state = world()
        for (verb in removed) {
            assertFalse("$verb is gone from the tool catalog", verb in V1Tools.NAMES)
            assertFalse("$verb is gone from offered actions", verb in V1Tools.offeredIn(state, TurnKind.ACTION))
            assertFalse("$verb is gone from offered tools", V1Tools.offeredTools(state, TurnKind.ACTION).any { it.name == verb })
            assertFalse("$verb is gone from fuzzy synonyms", FuzzyActionParser.SYNONYMS.any { it.second == verb })
            assertNull("$verb no longer parses", FuzzyActionParser.parse("I $verb.", state, TurnKind.ACTION).action)
        }
        for (tool in V1Tools.ALL) {
            val text = tool.description + " " + tool.params.joinToString(" ") { it.description }
            for (word in removedWords + removed) {
                assertFalse("${tool.name} description does not mention removed $word", text.contains(word, ignoreCase = true))
            }
        }
        assertNull(FuzzyActionParser.parse("I check " + "my body.", state, TurnKind.ACTION).action)
        assertNull(FuzzyActionParser.parse("I check " + "my pack.", state, TurnKind.ACTION).action)
    }

    @Test
    fun impossibleCallsUsePhysicsFactsAndChangeNoState() {
        val state = barren()
        val take = WorldRules.apply(state, TurnKind.ACTION, ActionCall("take", mapOf("target" to "berry_bush_1")))
        assertFalse(take.applied)
        assertFalse("Refusal is a physics fact, not a malformed call", take.invalid)
        assertEquals(state, take.state)
        assertEquals("Nothing is within reach to take.", take.resultText)

        val eat = WorldRules.apply(state, TurnKind.ACTION, ActionCall("eat", mapOf("item" to "berries")))
        assertFalse(eat.applied)
        assertFalse(eat.invalid)
        assertEquals(state, eat.state)
        assertEquals("You do not carry any berries.", eat.resultText)

        val walk = WorldRules.apply(state, TurnKind.ACTION, ActionCall("walk_to", mapOf("target" to "nowhere_special")))
        assertFalse(walk.applied)
        assertFalse(walk.invalid)
        assertEquals(state, walk.state)
        assertTrue(walk.resultText.contains("do not know"))

        val write = WorldRules.apply(state, TurnKind.ACTION, ActionCall("write_journal", mapOf("entry" to "x")))
        assertTrue("Phase 2B: action-turn journal writing is a normal action", write.applied)
        assertFalse(write.invalid)
        assertEquals("The journal entry is written.", write.resultText)
        assertNull("Action-turn journal writing does not reset compression", write.endTurn.takeIf { it })
    }

    @Test
    fun journalTurnOffersWriteJournalOnlyAndRefusesActionVerbs() {
        val state = world()
        val action = WorldRules.apply(state, TurnKind.JOURNAL, ActionCall("rest", emptyMap()))
        assertFalse(action.applied)
        assertTrue(action.invalid)
        val toolJournal = WorldRules.apply(
            state.copy(resident = state.resident.copy(pendingCompression = true)),
            TurnKind.JOURNAL,
            ActionCall("write_journal", mapOf("entry" to "I remember the berries.")),
        )
        assertFalse("Journal turns are plain text and accept no tool calls", toolJournal.applied)
        assertTrue(toolJournal.invalid)
        val journal = WorldRules.writeCompressionJournal(
            state.copy(resident = state.resident.copy(pendingCompression = true)),
            "I remember the berries.",
            1L,
        )
        assertTrue(journal.applied)
        assertTrue(journal.endTurn)
        assertEquals("I remember the berries.", journal.journalEntry!!.text)
        assertTrue("Journal is logged as prompted writing", journal.event!!.text.contains("prompted journal entry"))
    }

    @Test
    fun walkToShelterResolvesAndNoResidentFacingTextSaysHome() {
        val start = world()
        val away = start.copy(resident = start.resident.copy(x = WorldGenerator.HOME_X + 3, y = WorldGenerator.HOME_Y))
        assertEquals("the small hole in the rocks, dry", WorldRules.resolveWalkTarget(away, "shelter")!!.label)
        assertEquals("the small hole in the rocks, dry", WorldRules.resolveWalkTarget(away, "the shelter")!!.label)
        assertEquals("the small hole in the rocks, dry", WorldRules.resolveWalkTarget(away, "home")!!.label)
        val walk = WorldRules.apply(away, TurnKind.ACTION, ActionCall("walk_to", mapOf("target" to "the shelter")))
        assertTrue(walk.applied)
        assertFalse(walk.resultText.contains("home", ignoreCase = true))
        assertFalse(walk.resultText.contains("shelter", ignoreCase = true))
        assertTrue(walk.resultText.contains("the small hole in the rocks, dry"))
        val lookAt = WorldRules.ambientPerceptionLines(start).joinToString("\n")
        assertTrue(lookAt.contains("You are in the small hole in the rocks, dry"))
        val lookAway = WorldRules.ambientPerceptionLines(away).joinToString("\n")
        assertTrue(lookAway.contains("of the small hole in the rocks, dry"))
        assertFalse(lookAway.contains("home", ignoreCase = true))
        val prompt = com.gemmavillage.core.prompt.ResidentPrompts.buildSeedFrame(start, emptyList()).text
        assertFalse(prompt.contains("home", ignoreCase = true))
        val rulesPart = prompt.substringBefore("\n\nPerception\n")
        assertFalse("Seed rules no longer hand her the shelter", rulesPart.contains("shelter", ignoreCase = true))
        assertTrue("Honest perception text names the start hole", lookAt.contains("You are in the small hole in the rocks, dry"))
        for (tool in V1Tools.ALL) {
            val text = tool.description + " " + tool.params.joinToString(" ") { it.description }
            assertFalse("${tool.name} description mentions home", text.contains("home", ignoreCase = true))
        }
    }

    @Test
    fun toolDescriptionsAreDeSteeredGenericBodyVerbsOnly() {
        assertFalse("Nap is not in the catalog", "nap" in V1Tools.NAMES)
        assertFalse("Rest description does not say call again", V1Tools.BY_NAME.getValue("rest").description.contains("again", ignoreCase = true))
        assertFalse("Walk description does not say call again", V1Tools.BY_NAME.getValue("walk_to").description.contains("again", ignoreCase = true))
        val sleep = V1Tools.BY_NAME.getValue("sleep").description
        assertFalse("Sleep description does not hand shelter", sleep.contains("shelter", ignoreCase = true))
        assertFalse("Sleep description does not hand warmth or dryness", sleep.contains("warm", ignoreCase = true) || sleep.contains("dry", ignoreCase = true))
        val place = V1Tools.BY_NAME.getValue("place").description
        assertFalse("place does not mention repair", place.contains("repair", ignoreCase = true))
        assertFalse("place does not mention the bridge", place.contains("bridge", ignoreCase = true))
        val putInGround = V1Tools.BY_NAME.getValue("put_in_ground").description
        assertFalse("put_in_ground does not suggest seed", putInGround.contains("seed", ignoreCase = true))
        assertFalse("put_in_ground does not suggest post", putInGround.contains("post", ignoreCase = true))
        val combine = V1Tools.BY_NAME.getValue("combine").description
        assertFalse("combine does not mention carving", combine.contains("carving", ignoreCase = true))
        assertFalse("combine does not mention pigment", combine.contains("pigment", ignoreCase = true))
        for (tool in V1Tools.ALL) {
            val text = tool.description + " " + tool.params.joinToString(" ") { it.description }
            assertFalse("${tool.name} has no user-role wording", text.contains("the user", ignoreCase = true))
            assertFalse("${tool.name} has no order line", text.contains("Call exactly one tool", ignoreCase = true))
        }
    }

    @Test
    fun offeredToolDescriptionsHaveNoGoalAdviceNumbersOrPrescriptiveLanguage() {
        val banned = listOf(
            "should", "ought", "you must", "must", "need", "needs", "goal", "goals", "survival",
            "survive", "stay alive", "stay safe", "urgent", "important", "make sure", "recommend",
            "suggest", "it is best", "better to", "good idea", "remember to", "don't forget",
            "purpose", "plan", "try to stay", "keep going",
        )
        val offered = (
            V1Tools.offeredTools(world(), TurnKind.ACTION) +
                V1Tools.offeredTools(world(), TurnKind.JOURNAL)
            ).distinctBy { it.name }
        assertEquals(stable, offered.map { it.name }.toSet())
        for (tool in offered) {
            val text = tool.description + " " + tool.params.joinToString(" ") { it.description }
            for (word in banned) {
                assertFalse(
                    "${tool.name} description uses banned wording \"$word\": $text",
                    text.contains(word, ignoreCase = true),
                )
            }
            assertFalse("${tool.name} description has clock time", Regex("\\b\\d{1,2}:\\d{2}\\b").containsMatchIn(text))
            val withoutExampleIds = text.replace(Regex("[a-z_]+_\\d+"), "thing")
            assertFalse("${tool.name} description has body numbers", withoutExampleIds.contains("/100") || withoutExampleIds.any { it.isDigit() })
        }
        val journal = V1Tools.BY_NAME.getValue("write_journal").description
        assertTrue(journal.contains("Other residents cannot read your journal. Someone outside this place can."))
        assertNotEquals(0, V1Tools.ALL.size)
    }
}
