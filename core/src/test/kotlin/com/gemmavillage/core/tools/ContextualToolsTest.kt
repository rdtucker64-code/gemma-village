package com.gemmavillage.core.tools

import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.NodeKind
import com.gemmavillage.core.world.ResourceNode
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WORLD_SIZE
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextualToolsTest {
    private val always = setOf("look_around", "rest", "sleep")

    private fun world(): WorldState = WorldGenerator.create("test_world", WorldKind.TEST, 7L)

    private fun homeTile(): Int = WorldGenerator.HOME_Y * WORLD_SIZE + WorldGenerator.HOME_X

    /** At home, empty-handed, with no things anywhere and only the home tile known. */
    private fun barren(): WorldState {
        val start = world()
        return start.copy(
            nodes = emptyList(),
            resident = start.resident.copy(inventory = emptyMap(), known = listOf(homeTile())),
        )
    }

    @Test
    fun emptyHandedResidentFarFromGrabbableThingsGetsOnlyAlwaysVerbsAndNoDestination() {
        val state = barren()
        assertEquals(always, V1Tools.offeredIn(state, TurnKind.ACTION))
        assertEquals(setOf("write_journal"), V1Tools.offeredIn(state, TurnKind.JOURNAL))
        assertEquals(
            setOf("look_around", "rest", "sleep"),
            V1Tools.offeredTools(state, TurnKind.ACTION).map { it.name }.toSet(),
        )
        // A visible destination far from reach adds walk_to only.
        val farNode = ResourceNode("berry_bush_far", NodeKind.BERRY_BUSH, state.resident.x + 3, state.resident.y, 5)
        val withDestination = state.copy(nodes = listOf(farNode))
        assertEquals(always + "walk_to", V1Tools.offeredIn(withDestination, TurnKind.ACTION))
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
    fun takeAppearsAdjacentToAGrabbableThingAndDisappearsAfterMovingAway() {
        val start = world()
        val onlyBush = start.copy(nodes = start.nodes.filter { it.id == "berry_bush_1" })
        assertTrue("Adjacent bush makes take available", "take" in V1Tools.offeredIn(onlyBush, TurnKind.ACTION))
        val moved = onlyBush.copy(resident = onlyBush.resident.copy(x = WorldGenerator.HOME_X + 3))
        assertFalse("Moving away removes take", "take" in V1Tools.offeredIn(moved, TurnKind.ACTION))
        val picked = onlyBush.copy(nodes = onlyBush.nodes.map { it.copy(amount = 0) })
        assertFalse("A picked-clean thing is not grabbable", "take" in V1Tools.offeredIn(picked, TurnKind.ACTION))
    }

    @Test
    fun callingANonOfferedToolIsRefusedWithAPlainFactAndNoStateChange() {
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
        assertEquals("You are not carrying anything to eat.", eat.resultText)

        val walk = WorldRules.apply(state, TurnKind.ACTION, ActionCall("walk_to", mapOf("target" to "home")))
        assertFalse(walk.applied)
        assertFalse(walk.invalid)
        assertEquals(state, walk.state)
        assertEquals("There is no place you know how to walk to.", walk.resultText)

        val check = WorldRules.apply(state, TurnKind.ACTION, ActionCall("check_self", emptyMap()))
        assertFalse("check_self is not offered in an action turn", check.applied)
        assertFalse(check.invalid)
        assertEquals(state, check.state)

        // The same eat call applies once food is carried, because eat is offered then.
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
        val states = listOf(
            world(),
            world().copy(resident = world().resident.copy(inventory = mapOf("berries" to 1))),
        )
        val offered = (
            states.flatMap { state -> V1Tools.offeredTools(state, TurnKind.ACTION) } +
                V1Tools.offeredTools(world(), TurnKind.JOURNAL)
            ).distinctBy { it.name }
        assertEquals(
            setOf("look_around", "rest", "sleep", "walk_to", "take", "eat", "write_journal"),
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
        }
    }
}
