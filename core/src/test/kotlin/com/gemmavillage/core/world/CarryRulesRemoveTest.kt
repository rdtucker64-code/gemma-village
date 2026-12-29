package com.gemmavillage.core.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarryRulesRemoveTest {
    @Test
    fun removeCarriedNormalizesPackIdsAndOnlyDecrementsMatchingHandItem() {
        val base = WorldGenerator.create("test_world", WorldKind.TEST, 7L)
        val withHand = base.copy(
            resident = base.resident.copy(
                pack = listOf(ItemStack("Berries", 2)),
                hand = ItemStack("Wood", 1),
            ),
        )

        // Missing pack item keeps the hand tool untouched.
        val (missing, removedMissing) = CarryRules.removeCarried(withHand, "stone", 1)
        assertEquals(0, removedMissing)
        assertEquals(ItemStack("Wood", 1), missing.resident.hand)
        assertEquals(listOf(ItemStack("Berries", 2)), missing.resident.pack)

        // Normalized pack id removes from the pack and leaves the matching-looking hand alone.
        val (fromPack, removedPack) = CarryRules.removeCarried(withHand, "berries", 1)
        assertEquals(1, removedPack)
        assertEquals(listOf(ItemStack("Berries", 1)), fromPack.resident.pack)
        assertEquals("Removing pack berries must not touch the hand item", ItemStack("Wood", 1), fromPack.resident.hand)

        // A non-matching hand item is not decremented when the pack is empty.
        val handOnly = base.copy(resident = base.resident.copy(pack = emptyList(), hand = ItemStack("Wood", 1)))
        val (otherItem, removedOther) = CarryRules.removeCarried(handOnly, "stone", 1)
        assertEquals(0, removedOther)
        assertEquals(ItemStack("Wood", 1), otherItem.resident.hand)

        // A matching hand item is decremented even when its stored id case differs.
        val (matchedHand, removedHand) = CarryRules.removeCarried(handOnly, "wood", 1)
        assertEquals(1, removedHand)
        assertNull(matchedHand.resident.hand)
    }
}
