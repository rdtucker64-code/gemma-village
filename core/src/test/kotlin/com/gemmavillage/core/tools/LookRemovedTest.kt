package com.gemmavillage.core.tools

import com.gemmavillage.core.bench.BenchCases
import com.gemmavillage.core.bench.BenchTools
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LookRemovedTest {
    @Test
    fun lookAroundIsRemovedFromToolsParserAndBench() {
        val state = WorldGenerator.create("test_world", WorldKind.TEST, 7L)
        assertFalse("look_around" in V1Tools.NAMES)
        assertFalse("look_around" in V1Tools.offeredIn(state, TurnKind.ACTION))
        assertFalse("look_around" in V1Tools.offeredIn(state, TurnKind.JOURNAL))
        assertTrue(FuzzyActionParser.SYNONYMS.none { it.second == "look_around" })
        val parsed = FuzzyActionParser.parse("I look around.", state, TurnKind.ACTION)
        assertNull("look around no longer parses to an action", parsed.action)
        assertNull(parsed.verb)
        assertFalse("look_around" in BenchTools.NAMES)
        assertFalse("look_around" in BenchCases.ALL.mapNotNull { it.expectedTool })
        assertEquals("examine", BenchCases.ALL.first { it.id == "check-01" }.expectedTool)
    }

    @Test
    fun removedCheckVerbsAreAbsentFromToolsParserBenchAndPromptText() {
        val state = WorldGenerator.create("test_world", WorldKind.TEST, 7L)
        val removed = listOf("check_" + "body", "check_" + "pack")
        val removedWords = listOf("check " + "body", "check " + "pack")
        for (verb in removed) {
            assertFalse("$verb is gone from the tool catalog", verb in V1Tools.NAMES)
            assertFalse("$verb is gone from offered actions", verb in V1Tools.offeredIn(state, TurnKind.ACTION))
            assertFalse("$verb is gone from offered tools", V1Tools.offeredTools(state, TurnKind.ACTION).any { it.name == verb })
            assertFalse("$verb is gone from fuzzy synonyms", FuzzyActionParser.SYNONYMS.any { it.second == verb })
            assertNull("$verb no longer parses", FuzzyActionParser.parse("I $verb.", state, TurnKind.ACTION).action)
            assertFalse("$verb is gone from bench tools", verb in BenchTools.NAMES)
            assertFalse("$verb is gone from bench cases", verb in BenchCases.ALL.mapNotNull { it.expectedTool })
        }
        for (tool in V1Tools.ALL) {
            val text = tool.description + " " + tool.params.joinToString(" ") { it.description }
            for (word in removedWords + removed) {
                assertFalse("${tool.name} description does not mention removed $word", text.contains(word, ignoreCase = true))
            }
        }
        for (situation in BenchCases.ALL.map { it.situation }) {
            for (word in removedWords + removed) {
                assertFalse("Bench situation does not mention removed $word: $situation", situation.contains(word, ignoreCase = true))
            }
        }
        val seed = com.gemmavillage.core.prompt.ResidentPrompts.buildSeedFrame(
            state,
            emptyList(),
            com.gemmavillage.core.world.ResidentActionFormat.FUZZY_TEXT,
        ).text
        val compression = com.gemmavillage.core.prompt.ResidentPrompts.buildCompressionFrame(state, emptyList()).text
        for (word in removedWords + removed) {
            assertFalse("Seed prompt does not mention removed $word", seed.contains(word, ignoreCase = true))
            assertFalse("Compression prompt does not mention removed $word", compression.contains(word, ignoreCase = true))
        }
        assertTrue("Fuzzy seed lists examine", seed.contains("examine, walk, take"))
    }

}
