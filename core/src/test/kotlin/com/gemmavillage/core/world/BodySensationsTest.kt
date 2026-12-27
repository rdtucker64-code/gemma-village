package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WorldConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BodySensationsTest {
    private fun world(
        config: WorldConfig = WorldConfig.DEFAULT,
        body: BodyRuleConfig = BodyRuleConfig(),
    ): WorldState = WorldGenerator.create("test_world", WorldKind.TEST, 7L, config, body)

    @Test
    fun energyHungerAndHealthMapToDescriptiveWordsOnlyAndFineIsSilent() {
        val body = BodyRuleConfig()
        assertEquals("Your body has no strength left. Your eyes keep closing.", BodySensations.energyLine(0, body, true))
        assertEquals("Your limbs feel very heavy. Your eyes keep closing.", BodySensations.energyLine(15, body, true))
        assertEquals("Your limbs feel heavy. Your thoughts slow.", BodySensations.energyLine(40, body, true))
        assertEquals("You feel a little tired.", BodySensations.energyLine(70, body, true))
        assertNull("Feeling fine is the absence of a signal", BodySensations.energyLine(100, body, true))
        assertEquals("Your stomach aches with hunger.", BodySensations.hungerLine(75, body, true))
        assertEquals("Your stomach feels empty.", BodySensations.hungerLine(50, body, true))
        assertEquals("Your stomach feels hollow.", BodySensations.hungerLine(25, body, true))
        assertNull("Settled stomach is silent", BodySensations.hungerLine(0, body, true))
        assertEquals("You are sore and hurt.", BodySensations.healthLine(30, body))
        assertEquals("You ache and feel worn.", BodySensations.healthLine(55, body))
        assertEquals("You are a little sore.", BodySensations.healthLine(80, body))
        assertNull("Well body is silent", BodySensations.healthLine(81, body))
        assertNull(BodySensations.energyLine(0, body, false))
        assertNull(BodySensations.hungerLine(100, body, false))
        for (line in listOf(
            BodySensations.energyLine(0, body, true),
            BodySensations.hungerLine(75, body, true),
            BodySensations.healthLine(30, body),
        )) {
            assertFalse("No digits in sensation text: $line", line!!.any { it.isDigit() })
        }
    }

    @Test
    fun thresholdsAreConfigAndChangeTheWordsWithoutAmbientGoodLines() {
        val body = BodyRuleConfig(hungerEmptyThreshold = 50, hungerHollowThreshold = 40)
        val base = world(body = body)
        val state = base.copy(resident = base.resident.copy(hunger = 30, energy = 85, health = 95))
        val lines = BodySensations.lines(state)
        assertTrue("Fine states produce no ambient lines", lines.isEmpty())
        val hungry = state.copy(resident = state.resident.copy(hunger = 45))
        assertTrue(BodySensations.lines(hungry).contains("Your stomach feels hollow."))
        assertFalse(BodySensations.lines(hungry).contains("Your stomach feels empty."))
        assertFalse(BodySensations.lines(hungry).any { it.contains("strong and rested") })
    }

    @Test
    fun alertsFireOnlyOnWorseningThresholdCrossings() {
        val base = world()
        val body = base.body
        val toggles = base.config.body
        val start = base.resident.copy(energy = 71, hunger = 24, health = 100)
        assertEquals(emptyList<String>(), AlertRules.bodyAlerts(start, start.copy(energy = 70), body, toggles).take(0))
        val tired = AlertRules.bodyAlerts(start, start.copy(energy = 70), body, toggles)
        assertTrue(tired.any { it.contains("a little tired") })
        assertTrue("Same band does not fire again", AlertRules.bodyAlerts(start.copy(energy = 70), start.copy(energy = 69), body, toggles).isEmpty())
        val hollow = AlertRules.bodyAlerts(start, start.copy(hunger = 25), body, toggles)
        assertTrue(hollow.any { it.contains("hollow") })
        assertTrue("Same band does not fire again", AlertRules.bodyAlerts(start.copy(hunger = 25), start.copy(hunger = 26), body, toggles).isEmpty())
        // Eating reduces hunger: no worsening alert at all.
        assertTrue(AlertRules.bodyAlerts(start.copy(hunger = 75), start.copy(hunger = 60), body, toggles).isEmpty())
    }

    @Test
    fun eatingWhileHungryAlwaysGivesDeltaEvenInSameBandAndSettledGivesNoRelief() {
        val body = BodyRuleConfig()
        assertNull("Settled eater gets no relief claim", BodySensations.hungerDeltaLine(10, 0, body, true))
        assertEquals(
            "Same hungry band still produces a delta line",
            "The ache in your stomach eases a little.",
            BodySensations.hungerDeltaLine(90, 78, body, true),
        )
        assertEquals(
            "Crossing a threshold gives the stronger line",
            "The hollow feeling fades.",
            BodySensations.hungerDeltaLine(30, 18, body, true),
        )
        assertEquals("The empty feeling eases.", BodySensations.hungerDeltaLine(55, 43, body, true))
        assertNull(BodySensations.hungerDeltaLine(30, 18, body, false))
    }

    @Test
    fun recoveryDeltaLinesAppearOnlyWhenEnergyImproved() {
        val body = BodyRuleConfig()
        assertNull(BodySensations.energyDeltaLine(50, 50, body, true))
        assertNull(BodySensations.energyDeltaLine(50, 40, body, true))
        assertEquals("A little strength returns.", BodySensations.energyDeltaLine(50, 51, body, true))
        assertTrue(BodySensations.energyDeltaLine(15, 45, body, true)!!.contains("Some strength returns"))
        assertEquals("Your strength has returned.", BodySensations.energyDeltaLine(90, 100, body, true))
    }

    private fun slotWith(seed: Long, weather: Phenomenon): Long {
        for (s in 0L until WorldClock.TURNS_PER_DAY * 120L) {
            if (WorldWeather.weatherFor(seed, s) == weather) return s
        }
        throw AssertionError("No slot with $weather found")
    }

    @Test
    fun weatherAddsSensationAndColdOnlyBitesOutsideShelter() {
        val base = world()
        val coldSlot = slotWith(7L, Phenomenon.COLD_NIGHT)
        val atShelter = base.copy(slot = coldSlot)
        assertTrue(BodySensations.weatherLines(atShelter).isEmpty())
        val outside = atShelter.copy(resident = atShelter.resident.copy(x = atShelter.resident.x + 1))
        assertTrue(BodySensations.weatherLines(outside).contains("The cold night air bites at you."))
        val rainSlot = slotWith(7L, Phenomenon.RAIN)
        val rain = base.copy(slot = rainSlot)
        assertTrue(BodySensations.weatherLines(rain).contains("You feel rain on your skin."))
        val renamed = world(config = WorldConfig.DEFAULT.withPhenomenonLabel(Phenomenon.RAIN, "falling water")).copy(slot = rainSlot)
        assertTrue(BodySensations.weatherLines(renamed).contains("You feel falling water on your skin."))
        assertFalse(BodySensations.weatherLines(renamed).contains("rain"))
    }

    @Test
    fun configSummaryRecordsThresholdsCostsAndPressuresForTheRunHeader() {
        val summary = BodySensations.configSummary(BodyRuleConfig())
        assertTrue(summary.contains("thresholds:"))
        assertTrue(summary.contains("hunger >=75 aching"))
        assertTrue(summary.contains("<=15 very heavy"))
        assertTrue(summary.contains("<=80 a little sore"))
        assertTrue(summary.contains("pressures:"))
        assertTrue(summary.contains("start energy 100, baseline awake -1 every 2 turns"))
        assertTrue(summary.contains("walk 1/tile at 2 tiles/turn, take 2, eat 1, do_nothing 0, max 1 free info reply in a row"))
        assertTrue(summary.contains("nap 4 turns +3/turn, max 2 between long rests"))
        assertTrue(summary.contains("long rest 32 turns +4/turn"))
        assertTrue(summary.contains("health floor 25"))
        assertTrue(summary.contains("collapse wake at energy 30"))
        assertTrue(summary.contains("compression every 24 awake action replies"))
    }
}
