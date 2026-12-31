package com.gemmavillage.core.world

import com.gemmavillage.core.config.ExamineTexts
import com.gemmavillage.core.config.ItemSize
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.ThingNames
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.config.WorldThingCatalog
import com.gemmavillage.core.config.thingCard
import com.gemmavillage.core.config.thingCards
import com.gemmavillage.core.config.thingExamine
import com.gemmavillage.core.config.withThingEdible
import com.gemmavillage.core.config.withThingExamine
import com.gemmavillage.core.config.withThingSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** World builder thing cards: one card per thing, dual entries once, food deltas, examine edits. */
class WorldThingCardsTest {
    @Test
    fun cardCountEqualsThingCount() {
        val cards = WorldConfig.DEFAULT.thingCards()
        assertEquals(WorldThingCatalog.ALL.size, cards.size)
        // 50 items + 2 node-only things + 7 terrain-only things + 6 phenomena + 4 animals + 7 placed-only things.
        assertEquals(76, cards.size)
        assertEquals(50, cards.count { it.itemId != null })
        assertEquals(76, cards.map { it.thing.id }.distinct().size)

        // Size chips read and save the existing item size parameter.
        val berries = cards.first { it.thing.id == "berries" }
        assertEquals(ItemSize.SMALL, berries.size)
        val edited = WorldConfig.DEFAULT.withThingSize(berries.thing, ItemSize.LARGE)
        assertEquals(ItemSize.LARGE, edited.thingCard(berries.thing).size)
        assertEquals(ItemSize.LARGE, edited.generation.sizeOf("berries"))
    }

    @Test
    fun noDuplicateThingCardsAndEverySavedKeyAppearsOnce() {
        val cards = WorldConfig.DEFAULT.thingCards()
        assertEquals(cards.size, cards.map { it.thing.id }.distinct().size)
        assertEquals(cards.size, cards.map { it.name }.distinct().size)

        val examineKeys = cards.flatMap { it.thing.examineKeys }
        assertEquals(examineKeys.size, examineKeys.distinct().size)
        assertEquals(ExamineTexts.EDITABLE.map { it.first }.toSet(), examineKeys.toSet())

        val nameKeys = cards.flatMap { it.thing.nameKeys }
        assertEquals(nameKeys.size, nameKeys.distinct().size)
        assertEquals(ThingNames.EDITABLE_LABELS.map { it.first }.toSet(), nameKeys.toSet())
        assertEquals(Phenomenon.entries.toSet(), cards.mapNotNull { it.thing.phenomenon }.toSet())

        // Node, item, terrain, and placed dual entries appear exactly once with both keys kept.
        val duals = mapOf(
            "berry_bush" to ("node.berry_bush" to "item.berry_bush"),
            "fiber_plant" to ("node.fiber_plant" to "item.fiber_plant"),
            "standing_tree" to ("node.standing_tree" to "item.standing_tree"),
            "boulder" to ("node.boulder" to "item.boulder"),
            "rock" to ("node.rock" to "item.rock"),
            "fallen_log" to ("node.fallen_log" to "item.fallen_log"),
            "broken_bridge" to ("terrain.broken_bridge" to "item.broken_bridge"),
            "stream" to ("terrain.stream" to "item.stream"),
            "shelter" to ("item.shelter" to "terrain.rock_hole"),
        )
        for ((thingId, keys) in duals) {
            val card = cards.filter { it.thing.id == thingId }
            assertEquals("$thingId card count", 1, card.size)
            val single = card.single()
            if (thingId == "shelter") {
                assertTrue("$thingId examine keys", single.thing.examineKeys.containsAll(keys.toList()))
                assertTrue("$thingId placed key", single.thing.examineKeys.contains("placed.shelter_improvement"))
            } else {
                assertTrue("$thingId name keys", single.thing.nameKeys.containsAll(keys.toList()))
                assertTrue("$thingId examine keys", single.thing.examineKeys.containsAll(keys.toList()))
            }
        }
    }

    @Test
    fun edibleToggleRevealsDeltas() {
        val config = WorldConfig.DEFAULT
        val berries = WorldThingCatalog.byId("berries")
        val wood = WorldThingCatalog.byId("fallen_stick")

        val berriesOn = config.thingCard(berries)
        assertTrue(berriesOn.edible)
        assertEquals(12, berriesOn.hungerDelta)
        assertEquals(1, berriesOn.healthDelta)

        val berriesOff = config.withThingEdible(berries, false).thingCard(berries)
        assertFalse(berriesOff.edible)
        assertNull(berriesOff.hungerDelta)
        assertNull(berriesOff.healthDelta)

        val woodOff = config.thingCard(wood)
        assertFalse(woodOff.edible)
        assertNull(woodOff.hungerDelta)
        assertNull(woodOff.healthDelta)

        val woodOn = config.withThingEdible(wood, true).thingCard(wood)
        assertTrue(woodOn.edible)
        assertNotNull(woodOn.hungerDelta)
        assertNotNull(woodOn.healthDelta)
        assertEquals(0, woodOn.hungerDelta)
        assertEquals(0, woodOn.healthDelta)
    }

    @Test
    fun examineEditSavesAndBlankResetsDefault() {
        val bush = WorldThingCatalog.byId("berry_bush")
        val base = WorldConfig.DEFAULT
        assertEquals("The bush has red berries on it.", base.thingExamine(bush))
        assertTrue(base.thingCard(bush).examineIsDefault)

        val edited = base.withThingExamine(bush, "The bush is dense and green.")
        assertEquals("The bush is dense and green.", edited.thingCard(bush).examine)
        assertFalse(edited.thingCard(bush).examineIsDefault)
        // Both saved keys for the dual entry carry the edit; no new fields are added.
        assertEquals("The bush is dense and green.", edited.generation.examine.overrideFor("node.berry_bush"))
        assertEquals("The bush is dense and green.", edited.generation.examine.overrideFor("item.berry_bush"))
        assertEquals("The bush is dense and green.", WorldConfig.fromJson(edited.toJson()).thingExamine(bush))

        val reset = edited.withThingExamine(bush, "   ")
        assertTrue(reset.thingCard(bush).examineIsDefault)
        assertEquals("The bush has red berries on it.", reset.thingExamine(bush))
        assertNull(reset.generation.examine.overrideFor("node.berry_bush"))
        assertNull(reset.generation.examine.overrideFor("item.berry_bush"))

        val rain = WorldThingCatalog.byId("phenomenon.rain")
        val rainEdited = base.withThingExamine(rain, "Rain falls soft and grey.")
        assertEquals("Rain falls soft and grey.", rainEdited.thingExamine(rain))
        assertEquals("Rain falls soft and grey.", rainEdited.generation.examine.overrideFor(ExamineTexts.phenomenonKey(Phenomenon.RAIN)))
        assertEquals(ExamineTexts.defaultFor(ExamineTexts.phenomenonKey(Phenomenon.RAIN)), rainEdited.withThingExamine(rain, "").thingExamine(rain))
    }
}
