package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.tools.FuzzyActionParser
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every terrain word used in resident-facing descriptions maps to a physical tile she can walk to and examine. */
class TerrainDescriptionMarkerTest {
    private val descriptions: List<Pair<Terrain, List<String>>> = listOf(
        Terrain.MEADOW to listOf("grassy area", "green grass", "soft earth", "open grass"),
        Terrain.WOODS to listOf("close trees", "dark trunks", "dry leaves", "branches", "green buds", "small shoots"),
        Terrain.SHORE to listOf("pale sand", "small stones", "water edge", "reeds", "bank"),
        Terrain.WATER to listOf("clear water", "cool water", "smooth stones"),
        Terrain.STREAM to listOf("shallow stream", "clear stream", "smooth stones", "reeds"),
        Terrain.PATH to listOf("worn path", "packed earth", "pressed stones"),
        Terrain.CLIFF to listOf("tall grey stone", "rough faces", "rock face"),
        Terrain.VANTAGE to listOf("high level stone", "high stone", "higher ground"),
        Terrain.ROCK_HOLE to listOf("shallow opening", "grey stones", "dry earth", "dry hole"),
        Terrain.BROKEN_BRIDGE to listOf("old grey timber", "wide gap", "broken platform"),
    )

    private fun world(): WorldState =
        WorldGenerator.create("markers", WorldKind.TEST, 7L, body = BodyRuleConfig(sightRadius = 16))

    @Test
    fun everyTerrainDescriptionWordWalksToTheMatchingPhysicalMarkerAndExaminesIt() {
        val start = world()
        for ((terrain, words) in descriptions) {
            for (word in words) {
                val target = ThingResolver.resolveWalk(start, word)
                assertNotNull("Walk must resolve described word '$word' for ${terrain.label}", target)
                assertTrue("Walk target for '$word' must be walkable", WorldRules.mapOf(start).isWalkable(target!!.pos.x, target.pos.y))
                val moved = start.copy(
                    resident = start.resident.copy(x = target.pos.x, y = target.pos.y, energy = 100, hunger = 30, health = 90),
                )
                val result = ThingResolver.examine(moved, word)
                assertNotNull("Examine must resolve described word '$word' for ${terrain.label}", result)
                assertFalse("Examine for '$word' should be in range after walking: ${result!!.text}", result.tooFar)
                val result2 = WorldRules.apply(moved, TurnKind.ACTION, ActionCall("examine", mapOf("target" to word)))
                assertTrue("Examine action for '$word' applies: ${result2.resultText}", result2.applied)
            }
        }
    }

    @Test
    fun fuzzyWalkAndExamineUseTheSameDescribedTerrainNames() {
        val state = world()
        for (word in listOf("grassy area", "green grass", "soft earth", "pale sand", "old grey timber", "smooth stones", "packed earth")) {
            val walk = FuzzyActionParser.parse("I walk to the $word.", state, TurnKind.ACTION, strictTargets = true)
            assertNotNull("Fuzzy walk must parse '$word': ${walk.reason}", walk.action)
            val walkTarget = ThingResolver.resolveWalk(state, walk.action!!.arguments.getValue("target")!!)
            assertNotNull("Fuzzy walk target '$word' must resolve", walkTarget)
            val moved = state.copy(
                resident = state.resident.copy(x = walkTarget!!.pos.x, y = walkTarget.pos.y, energy = 100, hunger = 30, health = 90),
            )
            val examine = FuzzyActionParser.parse("I examine the $word.", moved, TurnKind.ACTION, strictTargets = true)
            assertNotNull("Fuzzy examine must parse '$word': ${examine.reason}", examine.action)
            assertNotNull("Fuzzy examine target '$word' must resolve", ThingResolver.examine(moved, examine.action!!.arguments.getValue("target")!!))
        }
    }
}
