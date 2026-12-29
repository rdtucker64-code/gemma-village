package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompleteSleepTest {
    @Test
    fun completeSleepNeverClaimsWakeWhileAsleepAndZeroRecoveryStillWakes() {
        val base = WorldGenerator.create("test_world", WorldKind.TEST, 7L)
        val collapse = base.copy(
            resident = base.resident.copy(
                energy = 10,
                asleep = true,
                activity = Activity.Sleeping(SleepKind.COLLAPSE, 0, base.slot),
            ),
        )
        val zeroRecovery = collapse.copy(
            body = BodyRuleConfig(longRestEnergyPerTurn = 0),
        )
        val zeroResult = WorldRules.completeSleep(zeroRecovery)
        assertFalse("Zero recovery collapse still wakes instead of looping", zeroResult.state.resident.asleep)
        assertNotNull(zeroResult.wakeReason)
        assertEquals("collapse recovery complete", zeroResult.wakeReason)
        assertTrue(zeroResult.resultText.startsWith("You wake from collapse."))
        assertFalse(zeroResult.resultText.contains("still asleep"))

        val longRest = base.copy(
            resident = base.resident.copy(
                energy = 20,
                asleep = true,
                activity = Activity.Sleeping(SleepKind.LONG_REST, 2, base.slot),
            ),
        )
        val restResult = WorldRules.completeSleep(longRest)
        assertFalse(restResult.state.resident.asleep)
        assertEquals("long rest complete", restResult.wakeReason)
        assertTrue(restResult.resultText.startsWith("You wake from your sleep."))
        assertFalse(restResult.resultText.contains("still asleep"))
    }
}
