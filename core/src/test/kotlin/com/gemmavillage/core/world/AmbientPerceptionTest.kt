package com.gemmavillage.core.world

import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.world.withNearbyBush
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmbientPerceptionTest {
    @Test
    fun awakeSeedAndUpdateCarryAmbientPerceptionWithoutIdsCountsOrTiles() {
        val base = WorldGenerator.create("test_world", WorldKind.TEST, 7L).withNearbyBush()
        val state = base.copy(
            slot = 2L,
            resident = base.resident.copy(
                pendingResult = "You rest a while.",
                pendingAlerts = listOf("Your stomach feels hollow."),
            ),
        )
        val lines = WorldRules.ambientPerceptionLines(state)
        val joined = lines.joinToString("\n")
        assertTrue("Place is in ambient perception: $joined", joined.contains("You are in the small hole in the rocks, dry"))
        assertTrue("Light is in ambient perception: $joined", joined.contains("sun") || joined.contains("light", ignoreCase = true))
        assertTrue("Weather on skin is in ambient perception: $joined", joined.contains("air feels", ignoreCase = true) || joined.contains("weather", ignoreCase = true) || joined.contains("sky", ignoreCase = true))
        assertTrue("Visible things include distance bands: $joined", joined.contains("A bush at your feet."))
        assertFalse("No internal ids in perception: $joined", Regex("[a-z_]+_\\d+").containsMatchIn(joined))
        assertFalse("No counts in perception: $joined", joined.contains("with 8"))
        assertFalse("No tile numbers or digits in perception: $joined", joined.any { it.isDigit() })

        val seed = ResidentPrompts.buildSeedFrame(state, emptyList()).text
        assertTrue(seed.contains("\n\nPerception\n- You are in the small hole in the rocks, dry."))
        assertTrue(seed.contains("- A bush at your feet."))
        assertFalse(Regex("[a-z_]+_\\d+").containsMatchIn(seed))
        val update = ResidentPrompts.buildEnvironmentUpdate(state).text
        assertTrue(update.contains("\n\nPerception\n- You are in the small hole in the rocks, dry."))
        assertTrue(update.contains("- A bush at your feet."))
        assertFalse("No digits in ambient perception update text: $update", update.any { it.isDigit() })
    }

    @Test
    fun sleepingTurnsHaveNoAmbientPerceptionInSeedOrUpdate() {
        val base = WorldGenerator.create("test_world", WorldKind.TEST, 7L).withNearbyBush()
        val sleeping = base.copy(
            resident = base.resident.copy(
                asleep = true,
                activity = Activity.Sleeping(SleepKind.LONG_REST, 2, base.slot),
                pendingResult = "You are asleep.",
            ),
        )
        val seed = ResidentPrompts.buildSeedFrame(sleeping, emptyList())
        assertFalse(seed.text.contains("\nPerception\n"))
        assertFalse(seed.text.contains("A bush at your feet."))
        assertFalse(seed.layerTokens.containsKey("perception"))

        val update = ResidentPrompts.buildEnvironmentUpdate(sleeping)
        assertFalse(update.text.contains("Perception"))
        assertFalse(update.text.contains("A bush at your feet."))
        assertFalse(update.layerTokens.containsKey("perception"))
    }
}
