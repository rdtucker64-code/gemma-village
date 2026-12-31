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
        assertEquals("Your body has no energy left. Your eyes keep closing.", BodySensations.energyLine(0, body, true))
        assertEquals("Your limbs feel very heavy. Your eyes keep closing.", BodySensations.energyLine(10, body, true))
        assertEquals("Your limbs feel heavy. Your thoughts slow.", BodySensations.energyLine(28, body, true))
        assertEquals("You feel a little tired.", BodySensations.energyLine(50, body, true))
        assertNull("Feeling fine starts above 50", BodySensations.energyLine(51, body, true))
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
        val start = base.resident.copy(energy = 51, hunger = 24, health = 100)
        val tired = AlertRules.bodyAlerts(start, start.copy(energy = 50), body, toggles)
        assertTrue(tired.any { it.contains("a little tired") })
        assertTrue("Same band does not fire again", AlertRules.bodyAlerts(start.copy(energy = 50), start.copy(energy = 49), body, toggles).isEmpty())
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
        assertEquals("A little energy returns.", BodySensations.energyDeltaLine(40, 45, body, true))
        assertTrue(BodySensations.energyDeltaLine(10, 40, body, true)!!.contains("Some energy returns"))
        assertEquals("Your energy has returned.", BodySensations.energyDeltaLine(90, 100, body, true))
    }

    private fun slotWith(seed: Long, weather: Phenomenon): Long {
        val seasons = com.gemmavillage.core.config.SeasonConfig()
        for (s in 0L until WorldClock.TURNS_PER_DAY * 120L) {
            if (WorldWeather.weatherFor(seed, s, seasons = seasons) == weather) return s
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
        assertTrue(BodySensations.weatherLines(rain).contains("Rain falls outside the small hole in the rocks, dry."))
        val rainOpen = rain.copy(resident = rain.resident.copy(x = rain.resident.x + 1))
        assertTrue(BodySensations.weatherLines(rainOpen).contains("You feel rain on your skin."))
        val renamedBase = world(config = WorldConfig.DEFAULT.withPhenomenonLabel(Phenomenon.RAIN, "falling water")).copy(slot = rainSlot)
        val renamed = renamedBase.copy(resident = renamedBase.resident.copy(x = renamedBase.resident.x + 1))
        assertTrue(BodySensations.weatherLines(renamed).contains("You feel falling water on your skin."))
        assertFalse(BodySensations.weatherLines(renamed).contains("rain"))
    }

    @Test
    fun restRefusalTextDefaultsToPlainLineAndCanBeEdited() {
        val defaults = BodyRuleConfig()
        assertEquals("You have too much energy to rest.", BodySensations.restRefusalLine(defaults))
        assertEquals("I have too much energy to rest.", ResidentVoice.toFirstPerson(BodySensations.restRefusalLine(defaults)))
        val custom = "My legs are too full of energy to rest."
        val edited = defaults.withSensationText(BodySensations.KEY_REST_REFUSAL, custom)
        assertEquals(custom, BodySensations.restRefusalLine(edited))
        val base = world(body = edited)
        val high = base.copy(resident = base.resident.copy(energy = 100))
        val refused = WorldRules.apply(high, TurnKind.ACTION, ActionCall("rest", emptyMap()))
        assertFalse(refused.applied)
        assertEquals(custom, refused.resultText)
        val summary = BodySensations.configSummary(edited)
        assertTrue(summary.contains("refusal texts: refusal.rest=$custom"))
    }

    @Test
    fun savedBodyDefaultsRoundTripSensationAndRefusalTexts() {
        val edited = BodyRuleConfig()
            .withSensationText(BodySensations.KEY_HUNGER_EMPTY, "The belly echoes.")
            .withSensationText(BodySensations.KEY_REST_REFUSAL, "The legs still want to move.")
        val restored = BodyRuleConfig.fromJsonOrFactory(edited.toJson())
        assertEquals(edited.sensationTexts, restored.sensationTexts)
        assertEquals(edited, restored)
        assertEquals(BodyRuleConfig(), BodyRuleConfig.fromJsonOrFactory("not json"))
        assertEquals(BodyRuleConfig(), BodyRuleConfig.fromJsonOrFactory(null))
        val partial = BodyRuleConfig.fromJsonOrFactory("{\"sensationTexts\":{\"refusal.rest\":\"Custom refusal.\"}}")
        assertEquals("Custom refusal.", BodySensations.restRefusalLine(partial))
        assertEquals(100, partial.startEnergy)
    }

    @Test
    fun configSummaryRecordsThresholdsCostsAndPressuresForTheRunHeader() {
        val summary = BodySensations.configSummary(BodyRuleConfig())
        assertTrue(summary.contains("thresholds:"))
        assertTrue(summary.contains("hunger >=75 aching"))
        assertTrue(summary.contains("<=10 very heavy"))
        assertTrue(summary.contains("<=28 heavy"))
        assertTrue(summary.contains("<=50 tired"))
        assertTrue(summary.contains("<=80 a little sore"))
        assertTrue(summary.contains("pressures:"))
        assertTrue(summary.contains("start energy 100, baseline awake -1 every 2 turns"))
        assertTrue(summary.contains("walk 1/5 tiles (min 1, max 3, no time), direction = sight radius, take 2, eat 1, do_nothing 0, max 1 free info reply in a row"))
        assertTrue(summary.contains("rest/sleep refused above energy 50"))
        assertFalse("Nap parameters are gone", summary.contains("nap"))
        assertTrue(summary.contains("long rest 32 turns +4/turn"))
        assertTrue(summary.contains("health floor 25"))
        assertTrue(summary.contains("collapse wake at energy 30"))
        assertTrue(summary.contains("journal before sleep after 4 awake replies"))
        assertTrue(summary.contains("context guard at 70% of context"))
        assertTrue(summary.contains("refusal texts: refusal.rest=You have too much energy to rest."))
    }
}
