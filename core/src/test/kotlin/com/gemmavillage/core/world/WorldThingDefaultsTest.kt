package com.gemmavillage.core.world

import com.gemmavillage.core.config.ExamineTexts
import com.gemmavillage.core.config.ItemSize
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.config.WorldThingCatalog
import com.gemmavillage.core.config.WorldThingDefaults
import com.gemmavillage.core.config.thingCard
import com.gemmavillage.core.config.thingDefaults
import com.gemmavillage.core.config.thingExamine
import com.gemmavillage.core.config.withThingDefaults
import com.gemmavillage.core.config.withThingEdible
import com.gemmavillage.core.config.withThingExamine
import com.gemmavillage.core.config.withThingHealth
import com.gemmavillage.core.config.withThingHunger
import com.gemmavillage.core.config.withThingName
import com.gemmavillage.core.config.withThingSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Saved thing-card defaults: persist, restore, and factory reset without touching other fields. */
class WorldThingDefaultsTest {
    private val bush = WorldThingCatalog.byId("berry_bush")
    private val berries = WorldThingCatalog.byId("berries")
    private val rain = WorldThingCatalog.byId("phenomenon.rain")

    @Test
    fun savedThingCatalogRoundTripsAndAppliesToFutureWorlds() {
        val edited = WorldConfig.DEFAULT
            .withThingName(bush, "berry thicket")
            .withThingExamine(bush, "The thicket is dense and green.")
            .withThingName(rain, "grey rain")
            .withThingExamine(rain, "Rain falls soft and grey.")
            .withThingSize(berries, ItemSize.LARGE)
            .withThingEdible(berries, true)
            .withThingHunger(berries, 18)
            .withThingHealth(berries, 2)
            .let { config ->
                config.withGeneration(
                    config.generation.copy(
                        resourceScarcity = 0.4,
                        minutesPerActionReply = 30,
                    ),
                )
            }

        val saved = WorldThingDefaults.fromJsonOrFactory(edited.thingDefaults().toJson())
        val future = WorldConfig.DEFAULT.withThingDefaults(saved)
        val bushCard = future.thingCard(bush)
        val berriesCard = future.thingCard(berries)

        assertEquals("berry thicket", bushCard.name)
        assertEquals("The thicket is dense and green.", bushCard.examine)
        assertFalse(bushCard.examineIsDefault)
        assertEquals("grey rain", future.phenomena.labelFor(Phenomenon.RAIN))
        assertEquals("Rain falls soft and grey.", future.thingExamine(rain))
        assertEquals(ItemSize.LARGE, berriesCard.size)
        assertTrue(berriesCard.edible)
        assertEquals(18, berriesCard.hungerDelta)
        assertEquals(2, berriesCard.healthDelta)

        // Saving and restoring thing cards never changes weather, pacing, or other world fields.
        assertEquals(0.0, future.generation.resourceScarcity, 0.0)
        assertEquals(15, future.generation.minutesPerActionReply)
        assertEquals(WorldConfig.DEFAULT.generation.sizeRules, future.generation.sizeRules)
    }

    @Test
    fun resetRestoresSavedDefaultsAndFactoryResetUsesBuiltInCatalog() {
        val saved = WorldConfig.DEFAULT
            .withThingExamine(bush, "Saved bush text.")
            .withThingExamine(rain, "Saved rain text.")
            .withThingSize(berries, ItemSize.LARGE)
            .withThingEdible(berries, false)
            .thingDefaults()

        val edited = WorldConfig.DEFAULT
            .withThingDefaults(saved)
            .withThingExamine(bush, "Temporary bush text.")
            .withThingExamine(rain, "Temporary rain text.")
            .withThingSize(berries, ItemSize.SMALL)
            .withThingEdible(berries, true)

        val reset = edited.withThingDefaults(saved)
        assertEquals("Saved bush text.", reset.thingExamine(bush))
        assertEquals("Saved rain text.", reset.thingExamine(rain))
        assertEquals(ItemSize.LARGE, reset.thingCard(berries).size)
        assertFalse(reset.thingCard(berries).edible)

        val factory = edited.withThingDefaults(WorldThingDefaults.FACTORY)
        assertEquals(ExamineTexts.defaultFor("node.berry_bush"), factory.thingExamine(bush))
        assertEquals(ExamineTexts.defaultFor("phenomenon.rain"), factory.thingExamine(rain))
        val factoryBerries = factory.thingCard(berries)
        val defaultBerries = WorldConfig.DEFAULT.thingCard(berries)
        assertEquals(defaultBerries.size, factoryBerries.size)
        assertEquals(defaultBerries.edible, factoryBerries.edible)
        assertEquals(defaultBerries.hungerDelta, factoryBerries.hungerDelta)
        assertEquals(defaultBerries.healthDelta, factoryBerries.healthDelta)
    }

    @Test
    fun blankOrBadSavedCatalogFallsBackAndPartialCatalogKeepsCatalogDefaults() {
        assertEquals(WorldThingDefaults.FACTORY, WorldThingDefaults.fromJsonOrFactory(null))
        assertEquals(WorldThingDefaults.FACTORY, WorldThingDefaults.fromJsonOrFactory(""))
        assertEquals(WorldThingDefaults.FACTORY, WorldThingDefaults.fromJsonOrFactory("not json"))
        assertEquals(WorldThingDefaults.FACTORY, WorldThingDefaults.fromJsonOrFactory("{}"))

        val partial = "{\"examine\":{\"overrides\":{\"item.berries\":\"Round and dark.\"}}}"
        val loaded = WorldThingDefaults.fromJsonOrFactory(partial)
        val config = WorldConfig.DEFAULT.withThingDefaults(loaded)
        assertEquals("Round and dark.", config.thingCard(berries).examine)
        assertEquals(WorldConfig.DEFAULT.thingCard(bush).examine, config.thingCard(bush).examine)
        assertEquals(WorldConfig.DEFAULT.thingCard(berries).size, config.thingCard(berries).size)
        assertEquals(WorldConfig.DEFAULT.thingCard(berries).edible, config.thingCard(berries).edible)
    }
}
