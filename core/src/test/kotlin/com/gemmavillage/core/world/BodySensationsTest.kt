package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WorldConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BodySensationsTest {
    private fun world(
        config: WorldConfig = WorldConfig.DEFAULT,
        body: BodyRuleConfig = BodyRuleConfig(),
    ): WorldState = WorldGenerator.create("test_world", WorldKind.TEST, 7L, config, body)

    @Test
    fun energyHungerAndHealthMapToDescriptiveWordsOnly() {
        val body = BodyRuleConfig()
        assertEquals("Your body has no strength left. Your eyes keep closing.", BodySensations.energyLine(0, body, true))
        assertEquals("Your limbs feel very heavy. Your eyes keep closing.", BodySensations.energyLine(15, body, true))
        assertEquals("Your limbs feel heavy. Your thoughts slow.", BodySensations.energyLine(40, body, true))
        assertEquals("You feel a little tired.", BodySensations.energyLine(70, body, true))
        assertEquals("You feel strong and rested.", BodySensations.energyLine(100, body, true))
        assertEquals("Your stomach aches with hunger.", BodySensations.hungerLine(75, body, true))
        assertEquals("Your stomach feels empty.", BodySensations.hungerLine(50, body, true))
        assertEquals("Your stomach feels hollow.", BodySensations.hungerLine(25, body, true))
        assertEquals("Your stomach feels settled.", BodySensations.hungerLine(0, body, true))
        assertEquals("You are sore and hurt.", BodySensations.healthLine(30, body))
        assertEquals("You ache and feel worn.", BodySensations.healthLine(55, body))
        assertEquals("You are a little sore.", BodySensations.healthLine(80, body))
        assertEquals("You feel well.", BodySensations.healthLine(81, body))
        assertEquals(null, BodySensations.energyLine(0, body, false))
        assertEquals(null, BodySensations.hungerLine(100, body, false))
    }

    @Test
    fun thresholdsAreConfigAndChangeTheWords() {
        val body = BodyRuleConfig(hungerEmptyThreshold = 50, hungerHollowThreshold = 40)
        val base = world(body = body)
        val state = base.copy(resident = base.resident.copy(hunger = 30, energy = 85, health = 95))
        val lines = BodySensations.lines(state)
        assertTrue(lines.contains("Your stomach feels settled."))
        assertFalse(lines.contains("Your stomach feels empty."))
        assertTrue(lines.contains("You feel strong and rested."))
        assertTrue(lines.contains("You feel well."))
    }

    private fun slotWith(seed: Long, weather: Phenomenon): Long {
        for (s in 0L until WorldClock.TURNS_PER_DAY * 120L) {
            if (WorldWeather.weatherFor(seed, s) == weather) return s
        }
        throw AssertionError("No slot with $weather found")
    }

    @Test
    fun weatherAddsSensationAndColdOnlyBitesOutsideHome() {
        val base = world()
        val coldSlot = slotWith(7L, Phenomenon.COLD_NIGHT)
        val atHome = base.copy(slot = coldSlot)
        assertTrue(BodySensations.weatherLines(atHome).isEmpty())
        val outside = atHome.copy(resident = atHome.resident.copy(x = atHome.resident.x + 1))
        assertTrue(BodySensations.weatherLines(outside).contains("The cold night air bites at you."))
        val rainSlot = slotWith(7L, Phenomenon.RAIN)
        val rain = base.copy(slot = rainSlot)
        assertTrue(BodySensations.weatherLines(rain).contains("You feel rain on your skin."))
        val renamed = world(config = WorldConfig.DEFAULT.withPhenomenonLabel(Phenomenon.RAIN, "falling water")).copy(slot = rainSlot)
        assertTrue(BodySensations.weatherLines(renamed).contains("You feel falling water on your skin."))
        assertFalse(BodySensations.weatherLines(renamed).contains("rain"))
    }

    @Test
    fun configSummaryRecordsThresholdsAndPressuresForTheRunHeader() {
        val summary = BodySensations.configSummary(BodyRuleConfig())
        assertTrue(summary.contains("thresholds:"))
        assertTrue(summary.contains("hunger >=75 aching"))
        assertTrue(summary.contains("<=15 very heavy"))
        assertTrue(summary.contains("<=80 a little sore"))
        assertTrue(summary.contains("pressures:"))
        assertTrue(summary.contains("start energy 100, baseline awake -1 every 2 turns"))
        assertTrue(summary.contains("walk 1/tile at 2 tiles/turn, take 2, eat 1"))
        assertTrue(summary.contains("nap 4 turns +3/turn, max 2 between long rests"))
        assertTrue(summary.contains("long rest 32 turns +4/turn"))
        assertTrue(summary.contains("collapse wake at energy 30"))
        assertTrue(summary.contains("compression every 24 awake turns"))
    }
}
