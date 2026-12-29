package com.gemmavillage.core.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RefusalDecisionTest {
    @Test
    fun decideMatchesToolAndTargetAndDeclinesDifferentTargets() {
        val base = WorldGenerator.create("test_world", WorldKind.TEST, 7L)
        val state = base.copy(
            nodes = listOf(
                ResourceNode("berry_bush_far", NodeKind.BERRY_BUSH, WorldGenerator.HOME_X + 4, WorldGenerator.HOME_Y, 8),
                ResourceNode("berry_bush_other", NodeKind.BERRY_BUSH, WorldGenerator.HOME_X - 4, WorldGenerator.HOME_Y, 8),
            ),
        )
        val offer = RefusalOffer(
            kind = RefusalOfferKind.WALK_TO_TAKE,
            prompt = "The bush is out of reach. Would you like to walk to it?",
            target = "the bush",
            targetId = "berry_bush_far",
        )

        val sameTarget = RefusalOffers.decide(
            offer,
            listOf(ActionCall("walk_to", mapOf("target" to "berry_bush_far"))),
            "",
            state,
        )
        assertTrue(sameTarget.accepted)
        assertFalse(sameTarget.declined)

        val differentTarget = RefusalOffers.decide(
            offer,
            listOf(ActionCall("walk_to", mapOf("target" to "berry_bush_other"))),
            "",
            state,
        )
        assertTrue("A different target declines the offer", differentTarget.declined)
        assertFalse("A different target is not accepted", differentTarget.accepted)

        val differentTool = RefusalOffers.decide(
            offer,
            listOf(ActionCall("take", mapOf("target" to "berry_bush_far"))),
            "",
            state,
        )
        assertTrue(differentTool.declined)
        assertFalse(differentTool.accepted)
    }
}
