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
        assertEquals("check_body", BenchCases.ALL.first { it.id == "check-01" }.expectedTool)
    }

}
