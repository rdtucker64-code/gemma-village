package com.gemmavillage.core.tools

import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.Activity
import com.gemmavillage.core.world.NodeKind
import com.gemmavillage.core.world.PerceivedNode
import com.gemmavillage.core.world.PerceptionMemory
import com.gemmavillage.core.world.ResourceNode
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WORLD_SIZE
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextualToolsTest {
    private val always = setOf("look_around", "check_body", "check_pack", "rest", "nap", "sleep")

    private fun world(): WorldState = WorldGenerator.create("test_world", WorldKind.TEST, 7L)

    private fun homeTile(): Int = WorldGenerator.HOME_Y * WORLD_SIZE + WorldGenerator.HOME_X

    /** At home, empty-handed, no things anywhere, only the home tile known, no look yet. */
    private fun barren(): WorldState {
        val start = world()
        return start.copy(
            nodes = emptyList(),
            resident = start.resident.copy(inventory = emptyMap(), known = listOf(homeTile()), perception = null),
        )
    }

    @Test
    fun emptyHandedResidentWithoutLookGetsOnlyAlwaysVerbsAndNoNearbyDestination() {
        val state = barren()
        assertEquals(always, V1Tools.offeredIn(state, TurnKind.ACTION))
        assertEquals(setOf("write_journal"), V1Tools.offeredIn(state, TurnKind.JOURNAL))
        // At home, home is known, so walk_to is offered for home; take is not.
        val atOtherPlace = state.copy(resident = state.resident.copy(x = WorldGenerator.HOME_X + 3, known = emptyList()))
        assertFalse("Away from known home with nothing perceived, walk_to is absent", "walk_to" in V1Tools.offeredIn(atOtherPlace, TurnKind.ACTION))
        // A live adjacent node alone does not offer take before a look (no proximity sensor).
        val farNode = ResourceNode("berry_bush_far", NodeKind.BERRY_BUSH, state.resident.x + 1, state.resident.y, 5)
        assertFalse("Live adjacent node does not offer take without perception", "take" in V1Tools.offeredIn(state.copy(nodes = listOf(farNode)), TurnKind.ACTION))
    }

    @Test
    fun eatAppearsOnlyWhenCarryingSomethingEdible() {
        val state = barren()
        assertFalse("eat absent with an empty pack", "eat" in V1Tools.offeredIn(state, TurnKind.ACTION))
        val withBerries = state.copy(resident = state.resident.copy(inventory = mapOf("berries" to 1)))
        assertTrue("eat appears when carrying berries", "eat" in V1Tools.offeredIn(withBerries, TurnKind.ACTION))
        val withWood = state.copy(resident = state.resident.copy(inventory = mapOf("wood" to 2)))
        assertFalse("eat absent when carrying only wood", "eat" in V1Tools.offeredIn(withWood, TurnKind.ACTION))
        val emptyBerryEntry = state.copy(resident = state.resident.copy(inventory = mapOf("berries" to 0)))
        assertFalse("eat absent with zero edible count", "eat" in V1Tools.offeredIn(emptyBerryEntry, TurnKind.ACTION))
    }

    @Test
    fun takeFollowsLastLookNotLiveProximityAndStaleKnowledgeRefusesCleanly() {
        val start = world()
        val onlyBush = start.copy(nodes = start.nodes.filter { it.id == "berry_bush_1" })
        assertFalse("No look yet means no take", "take" in V1Tools.offeredIn(onlyBush, TurnKind.ACTION))
        val looked = WorldRules.apply(onlyBush, TurnKind.ACTION, ActionCall("look_around", emptyMap()))
        assertTrue(looked.applied)
        assertTrue("Last look saw the adjacent bush", "take" in V1Tools.offeredIn(looked.state, TurnKind.ACTION))
        // Move away after looking: the tool list still reads the stale snapshot, not live proximity.
        val moved = looked.state.copy(resident = looked.state.resident.copy(x = WorldGenerator.HOME_X + 3))
        assertTrue("Stale look snapshot still offers take", "take" in V1Tools.offeredIn(moved, TurnKind.ACTION))
        val refused = WorldRules.apply(moved, TurnKind.ACTION, ActionCall("take", mapOf("target" to "berry_bush_1")))
        assertFalse("Stale target refuses by physics", refused.applied)
        assertFalse(refused.invalid)
        assertEquals("No world change beyond the spent turn", moved, refused.state)
        assertTrue(refused.resultText.contains("out of reach"))
        // Picked clean: still offered from stale memory, refused by ground truth.
        val picked = onlyBush.copy(nodes = onlyBush.nodes.map { it.copy(amount = 0) })
        val lookedPicked = WorldRules.apply(picked, TurnKind.ACTION, ActionCall("look_around", emptyMap()))
        assertFalse("Picked-clean thing does not offer take", "take" in V1Tools.offeredIn(lookedPicked.state, TurnKind.ACTION))
    }

    @Test
    fun walkAndTakeUsePerceivedTargetsAndNeverGroundTruthNodeIds() {
        val state = barren()
        // Hidden node in ground truth is not walkable or takeable before perception.
        val hidden = ResourceNode("berry_bush_hidden", NodeKind.BERRY_BUSH, state.resident.x + 1, state.resident.y, 5)
        val withHidden = state.copy(nodes = listOf(hidden))
        val walkHidden = WorldRules.apply(withHidden, TurnKind.ACTION, ActionCall("walk_to", mapOf("target" to "berry_bush_hidden")))
        assertFalse(walkHidden.applied)
        assertFalse(walkHidden.invalid)
        assertEquals(withHidden, walkHidden.state)
        assertTrue(walkHidden.resultText.contains("you know"))
        // Look reveals it, then walk_to is offered and resolves the remembered tile.
        val looked = WorldRules.apply(withHidden, TurnKind.ACTION, ActionCall("look_around", emptyMap()))
        assertTrue("take" in V1Tools.offeredIn(looked.state, TurnKind.ACTION))
        assertTrue("walk_to" in V1Tools.offeredIn(looked.state, TurnKind.ACTION))
        val walk = WorldRules.apply(looked.state, TurnKind.ACTION, ActionCall("walk_to", mapOf("target" to "berry_bush_hidden")))
        assertTrue(walk.applied)
        // Perception keys off last look, not known tiles: a known tile with no perceived node gives no node target.
        val staleKnown = barren().copy(resident = barren().resident.copy(known = (0 until 50).toList()))
        assertFalse("walk_to" in V1Tools.offeredIn(staleKnown.copy(resident = staleKnown.resident.copy(x = WorldGenerator.HOME_X + 3)), TurnKind.ACTION))
    }

    @Test
    fun infoCallsAreFreeOnceEachAndDoNotEndActivity() {
        val start = world()
        val resting = WorldRules.apply(start, TurnKind.ACTION, ActionCall("rest", emptyMap()))
        assertTrue(resting.applied)
        assertEquals(Activity.Resting, resting.state.resident.activity)
        val look1 = WorldRules.apply(resting.state, TurnKind.ACTION, ActionCall("look_around", emptyMap()))
        assertTrue(look1.applied)
        assertEquals("Look does not advance time", resting.state.slot, look1.state.slot)
        assertEquals("Look does not end rest", resting.state.resident.activity, look1.state.resident.activity)
        val look2 = WorldRules.apply(look1.state, TurnKind.ACTION, ActionCall("look_around", emptyMap()))
        assertFalse("Second look in same turn refused", look2.applied)
        assertFalse(look2.invalid)
        assertEquals(look1.state, look2.state)
        val body = WorldRules.apply(look1.state, TurnKind.ACTION, ActionCall("check_body", emptyMap()))
        assertTrue(body.applied)
        val pack = WorldRules.apply(body.state, TurnKind.ACTION, ActionCall("check_pack", emptyMap()))
        assertTrue(pack.applied)
        assertEquals(look1.state.slot, pack.state.slot)
    }

    @Test
    fun callingANonOfferedToolIsRefusedWithAPlainFactAndNoStateChange() {
        val state = barren()
        val take = WorldRules.apply(state, TurnKind.ACTION, ActionCall("take", mapOf("target" to "berry_bush_1")))
        assertFalse(take.applied)
        assertFalse("Refusal is a physics fact, not a malformed call", take.invalid)
        assertEquals(state, take.state)
        assertEquals("You have not seen anything within reach to take.", take.resultText)

        val eat = WorldRules.apply(state, TurnKind.ACTION, ActionCall("eat", mapOf("item" to "berries")))
        assertFalse(eat.applied)
        assertFalse(eat.invalid)
        assertEquals(state, eat.state)
        assertEquals("You are not carrying anything to eat.", eat.resultText)

        val away = state.copy(resident = state.resident.copy(x = WorldGenerator.HOME_X + 3, known = emptyList()))
        val walk = WorldRules.apply(away, TurnKind.ACTION, ActionCall("walk_to", mapOf("target" to "home")))
        assertFalse(walk.applied)
        assertFalse(walk.invalid)
        assertEquals(away, walk.state)
        assertEquals("There is no place you know how to walk to.", walk.resultText)

        // write_journal is not active in an action turn.
        val write = WorldRules.apply(state, TurnKind.ACTION, ActionCall("write_journal", mapOf("entry" to "x")))
        assertFalse(write.applied)
        assertTrue(write.invalid)

        // eat applies once food is carried, because eat is offered then.
        val carrying = state.copy(resident = state.resident.copy(inventory = mapOf("berries" to 1)))
        val allowed = WorldRules.apply(carrying, TurnKind.ACTION, ActionCall("eat", mapOf("item" to "berries")))
        assertTrue(allowed.applied)
        assertEquals(0, allowed.state.resident.inventory["berries"] ?: 0)
    }

    @Test
    fun offeredToolDescriptionsHaveNoGoalSurvivalOrPrescriptiveLanguage() {
        val banned = listOf(
            "should", "ought", "you must", "must", "need", "needs", "goal", "goals", "survival",
            "survive", "stay alive", "stay safe", "urgent", "important", "make sure", "recommend",
            "suggest", "it is best", "better to", "good idea", "remember to", "don't forget",
            "purpose", "plan", "try to stay", "keep going",
        )
        val looked = WorldRules.apply(world(), TurnKind.ACTION, ActionCall("look_around", emptyMap())).state
        val states = listOf(
            world(),
            world().copy(resident = world().resident.copy(inventory = mapOf("berries" to 1))),
            looked,
        )
        val offered = (
            states.flatMap { state -> V1Tools.offeredTools(state, TurnKind.ACTION) } +
                V1Tools.offeredTools(world(), TurnKind.JOURNAL)
            ).distinctBy { it.name }
        assertEquals(
            setOf("look_around", "check_body", "check_pack", "rest", "nap", "sleep", "walk_to", "take", "eat", "write_journal"),
            offered.map { it.name }.toSet(),
        )
        for (tool in offered) {
            val text = tool.description + " " + tool.params.joinToString(" ") { it.description }
            for (word in banned) {
                assertFalse(
                    "${tool.name} description uses banned wording \"$word\": $text",
                    text.contains(word, ignoreCase = true),
                )
            }
            assertFalse("${tool.name} description mentions a clock time", Regex("\\b\\d{1,2}:\\d{2}\\b").containsMatchIn(text))
        }
        assertNotEquals(0, V1Tools.ALL.size)
    }
}
