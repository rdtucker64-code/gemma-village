package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckBodyAlertTest {
    @Test
    fun checkBodyFineTextIsExactlyTheRequiredSentence() {
        val base = WorldGenerator.create("test_world", WorldKind.TEST, 7L)
        val settled = base.copy(
            resident = base.resident.copy(
                energy = 80,
                hunger = 10,
                health = 90,
                asleep = false,
                activity = null,
            ),
        )
        val result = WorldRules.apply(settled, TurnKind.ACTION, ActionCall("check_body", emptyMap()))
        assertTrue(result.applied)
        assertEquals("You feel fine.", result.resultText)
    }

    @Test
    fun bodyAlertsFireOnlyOnThresholdCrossingOrWorsening() {
        val base = WorldGenerator.create("test_world", WorldKind.TEST, 7L)
        val body = base.body
        val toggles = base.config.body
        fun resident(energy: Int = 80, hunger: Int = 10, health: Int = 90) =
            base.resident.copy(energy = energy, hunger = hunger, health = health)

        val crossedHollow = AlertRules.bodyAlerts(resident(hunger = 24), resident(hunger = 25), body, toggles)
        assertEquals(listOf("Your stomach feels hollow."), crossedHollow)

        val sameBand = AlertRules.bodyAlerts(resident(hunger = 25), resident(hunger = 27), body, toggles)
        assertTrue("No alert when hunger stays inside the hollow band", sameBand.isEmpty())

        val worsened = AlertRules.bodyAlerts(resident(hunger = 49), resident(hunger = 50), body, toggles)
        assertEquals(listOf("Your stomach feels empty."), worsened)
        assertFalse(worsened.contains("Your stomach feels hollow."))

        val improved = AlertRules.bodyAlerts(resident(hunger = 50), resident(hunger = 25), body, toggles)
        assertTrue("Improvement never queues a worsening alert", improved.isEmpty())
        assertTrue("A body that starts fine produces no alert", AlertRules.bodyAlerts(resident(hunger = 10), resident(hunger = 20), body, toggles).isEmpty())
    }
}
