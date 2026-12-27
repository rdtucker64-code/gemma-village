package com.gemmavillage.core.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldSnapshotGeneratorTest {
    private fun world(seed: Long = 7L): WorldState = WorldGenerator.create("test_world", WorldKind.TEST, seed)

    @Test
    fun snapshotRoundTripPreservesStateAndHashWithJournals() {
        val state = world().copy(slot = 17L, resident = world().resident.copy(energy = 63, hunger = 41, pendingResult = "You rest a while."))
        val journals = listOf(
            JournalEntry(
                id = "j1", worldId = state.worldId, residentId = state.resident.id, day = 1, slot = 12L,
                text = "A quiet entry.", createdAtEpochMs = 0L, x = state.resident.x, y = state.resident.y, place = "in a meadow",
            ),
        )
        val json = WorldSnapshot.encode(state)
        val restored = WorldSnapshot.decode(json)
        assertEquals(state, restored)
        assertEquals(json, WorldSnapshot.encode(restored))
        val hash = WorldSnapshot.stateHash(state, journals)
        assertEquals(hash, WorldSnapshot.stateHash(restored, journals))
        assertNotEquals("Journal change changes the state hash", hash, WorldSnapshot.stateHash(state, emptyList()))
        val changed = state.copy(resident = state.resident.copy(energy = 62))
        assertNotEquals("Body change changes the state hash", hash, WorldSnapshot.stateHash(changed, journals))
        assertEquals("Regression hash is deterministic", hash, WorldSnapshot.stateHash(state, journals))
    }

    @Test
    fun worldGeneratorIsDeterministicForSameSeedAndDiffersForAnotherSeed() {
        val a = world(7L)
        val b = world(7L)
        val c = world(8L)
        assertEquals(a, b)
        assertEquals(WorldGenerator.terrain(7L), WorldGenerator.terrain(7L))
        assertEquals(a.nodes, b.nodes)
        assertNotEquals(WorldGenerator.terrain(7L), WorldGenerator.terrain(8L))
        assertEquals(WorldGenerator.HOME_X, a.homeX)
        assertEquals(WorldGenerator.HOME_Y, a.homeY)
        assertTrue(a.nodes.any { it.id == "berry_bush_1" && it.amount > 0 })
    }

    @Test
    fun snapshotRoundTripWithUnknownFutureFieldStillDecodes() {
        val state = world()
        val json = WorldSnapshot.encode(state)
        val withFuture = json.dropLast(1) + ",\"future_field\":\"ignored\"}"
        val decoded = WorldSnapshot.decode(withFuture)
        assertEquals(state, decoded)
    }
}
