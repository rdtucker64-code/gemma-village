package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.PromptConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AddResidentTest {
    @Test
    fun addResidentGivesOwnIdNameBodyPromptsAndFreeSpawnTile() {
        val base = WorldGenerator.create("sandbox_village", WorldKind.TEST, 7L)
        val body = BodyRuleConfig(
            startEnergy = 77,
            startHunger = 22,
            startHealth = 88,
            sightRadius = 5,
        )
        val prompts = PromptConfig().copy(hiddenVerbs = listOf("take", "follow")).normalized()
        val added = WorldGenerator.addResident(base, "Nova", body, prompts, "my-preset")

        assertEquals("Primary stays primary", base.resident.id, added.resident.id)
        assertEquals(3, added.allResidents().size)
        val nova = added.residentById("resident_3")
        assertNotNull("New resident gets the next resident id", nova)
        assertEquals("Nova", nova!!.name)
        assertEquals("Per-resident body is stored", body, nova.body)
        assertEquals("Per-resident prompt sections are stored", prompts, nova.prompts)
        assertEquals("my-preset", nova.promptPresetId)
        assertEquals(77, nova.energy)
        assertEquals(22, nova.hunger)
        assertEquals(88, nova.health)
        assertEquals("New resident starts with current events seen", base.events.size, nova.eventsSeen)
        val map = WorldGenerator.map(base.seed)
        assertTrue("Spawn tile is walkable", map.isWalkable(nova.x, nova.y))
        assertFalse(
            "Spawn tile is free",
            base.allResidents().any { it.x == nova.x && it.y == nova.y },
        )
        assertTrue(
            "Spawn tile is in the starting sight area",
            WorldGenerator.revealKnown(nova.x, nova.y, body.sightRadius, emptyList()).contains(nova.y * WORLD_SIZE + nova.x),
        )
        assertTrue("Resident known tiles are revealed", nova.known.isNotEmpty())
    }

    @Test
    fun repeatedAddsUseUniqueIdsAndDistinctNamesAndRoundTripInSnapshot() {
        val base = WorldGenerator.create("sandbox_village", WorldKind.TEST, 11L)
        val first = WorldGenerator.addResident(base)
        val second = WorldGenerator.addResident(first)
        val ids = second.allResidents().map { it.id }
        assertEquals(listOf("resident_1", "resident_2", "resident_3", "resident_4"), ids)
        val names = second.allResidents().map { it.name }
        assertEquals("Generated names stay distinct", names.size, names.map { it.lowercase() }.distinct().size)
        assertTrue(names.all { it.isNotBlank() })
        val positions = second.allResidents().map { it.x to it.y }
        assertEquals("Residents do not share a spawn tile", positions.size, positions.distinct().size)

        val renamed = second.updateResident("resident_3") { it.copy(name = "Mira") }
        assertEquals("Mira", renamed.residentById("resident_3")!!.name)
        assertEquals("Other names stay unchanged", second.residentById("resident_4")!!.name, renamed.residentById("resident_4")!!.name)

        val decoded = WorldSnapshot.decodeRaw(WorldSnapshot.encode(renamed))
        assertEquals(4, decoded.allResidents().size)
        assertEquals("Mira", decoded.residentById("resident_3")!!.name)
        assertEquals(second.residentById("resident_4")!!.body, decoded.residentById("resident_4")!!.body)
    }
}
