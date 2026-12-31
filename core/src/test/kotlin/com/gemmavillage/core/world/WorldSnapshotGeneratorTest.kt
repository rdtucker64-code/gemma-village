package com.gemmavillage.core.world

import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.FuzzyActionParser
import kotlin.math.abs
import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun generationPlacesFallenStickGroundItemsInsteadOfWoodNodes() {
        val state = world()
        assertTrue("No wood pile nodes are generated", state.nodes.none { it.kind == NodeKind.DEAD_BRANCH })
        val sticks = state.placed.filter { it.kind == PlacedKind.GROUND_ITEM && it.itemId == "fallen_stick" }
        assertEquals("Same stack count as the old wood pile nodes", 10, sticks.size)
        assertEquals(
            (1..10).map { "fallen_stick_$it" }.toSet(),
            sticks.map { it.id }.toSet(),
        )
        val starter = sticks.single { it.id == "fallen_stick_1" }
        assertEquals(8, starter.count)
        assertTrue(sticks.all { it.count > 0 })

        val atStick = state.copy(resident = state.resident.copy(x = starter.x, y = starter.y))
        val looked = WorldRules.ambientPerceptionLines(atStick).joinToString("\n") { "- $it" }
        assertTrue(looked, looked.contains("- A fallen stick at your feet."))
        for (old in listOf("pile of wood", "wood pile", "wood_pile", "dead branch")) {
            assertFalse("Resident-facing perception has no old wording: $old", looked.contains(old, ignoreCase = true))
        }
        assertTrue(ResidentPrompts.perceptionSummary(atStick).contains("fallen stick at your feet"))
    }

    @Test
    fun generatedResourcesRespectShelterClearanceNodeSpacingAndIslandSpread() {
        for (seed in listOf(7L, 11L, 42L, 99L, 2026L)) {
            val state = world(seed)
            val points = state.nodes.map { Triple(it.x, it.y, it.kind.name) } +
                state.placed.filter { it.kind == PlacedKind.GROUND_ITEM && it.itemId == "fallen_stick" }
                    .map { Triple(it.x, it.y, "fallen_stick") }
            assertEquals("Resource count stays the same", 62, points.size)
            for ((x, y, kind) in points) {
                val fromShelter = max(abs(x - WorldGenerator.HOME_X), abs(y - WorldGenerator.HOME_Y))
                assertTrue("$kind at ($x,$y) is within 5 tiles of shelter in seed $seed", fromShelter > 5)
            }
            for (i in points.indices) {
                for (j in i + 1 until points.size) {
                    val (ax, ay, aKind) = points[i]
                    val (bx, by, bKind) = points[j]
                    val spacing = max(abs(ax - bx), abs(ay - by))
                    assertTrue("$aKind and $bKind are closer than 3 tiles in seed $seed", spacing >= 3)
                }
            }
            assertTrue("Resources reach the west side in seed $seed", points.any { it.first <= 12 })
            assertTrue("Resources reach the east side in seed $seed", points.any { it.first >= 40 })
            assertTrue("Resources reach the north side in seed $seed", points.any { it.second <= 18 })
            assertTrue("Resources reach the south side in seed $seed", points.any { it.second >= 46 })
            val quadrants = points.map { (it.first >= 26) to (it.second >= 32) }.toSet()
            assertEquals("Resources spread across all four island quadrants in seed $seed", 4, quadrants.size)
            val outer = points.count { max(abs(it.first - WorldGenerator.HOME_X), abs(it.second - WorldGenerator.HOME_Y)) > 10 }
            assertTrue(
                "Resources are not center-clustered in seed $seed (outer=$outer of ${points.size})",
                outer > points.size / 2,
            )
        }
    }

    private fun componentSizes(points: Set<Int>): List<Int> {
        val remaining = points.toMutableSet()
        val sizes = ArrayList<Int>()
        while (remaining.isNotEmpty()) {
            val start = remaining.first()
            remaining.remove(start)
            val stack = ArrayList<Int>()
            stack.add(start)
            var size = 0
            while (stack.isNotEmpty()) {
                val idx = stack.removeAt(stack.lastIndex)
                size++
                val x = idx % WORLD_SIZE
                val y = idx / WORLD_SIZE
                for ((dx, dy) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 0 until WORLD_SIZE || ny !in 0 until WORLD_SIZE) continue
                    val next = ny * WORLD_SIZE + nx
                    if (remaining.remove(next)) stack.add(next)
                }
            }
            sizes.add(size)
        }
        return sizes
    }

    @Test
    fun generatedTerrainHasSolidContiguousWoodsClearingsAndClearShelter() {
        for (seed in listOf(1L, 7L, 11L, 42L, 99L, 2026L)) {
            val map = WorldGenerator.map(seed)
            val allWoods = HashSet<Int>()
            val mainWoods = HashSet<Int>()
            val terrainCounts = HashMap<Terrain, Int>()
            for (y in 0 until WORLD_SIZE) {
                for (x in 0 until WORLD_SIZE) {
                    val terrain = map.terrainAt(x, y)
                    terrainCounts[terrain] = (terrainCounts[terrain] ?: 0) + 1
                    if (terrain != Terrain.WOODS) continue
                    val idx = y * WORLD_SIZE + x
                    allWoods.add(idx)
                    if (x < 55) mainWoods.add(idx)
                }
            }
            for (terrain in listOf(Terrain.MEADOW, Terrain.WOODS, Terrain.SHORE, Terrain.WATER)) {
                assertTrue("Seed $seed has a $terrain zone", (terrainCounts[terrain] ?: 0) > 0)
            }
            val state = WorldGenerator.create("snapshot", WorldKind.TEST, seed)
            for (dy in -WorldGenerator.START_CLEARANCE_TILES..WorldGenerator.START_CLEARANCE_TILES) {
                for (dx in -WorldGenerator.START_CLEARANCE_TILES..WorldGenerator.START_CLEARANCE_TILES) {
                    if (max(abs(dx), abs(dy)) > WorldGenerator.START_CLEARANCE_TILES) continue
                    val x = WorldGenerator.HOME_X + dx
                    val y = WorldGenerator.HOME_Y + dy
                    assertTrue(
                        "Start-hole clearing has no resource at ($x,$y) in seed $seed",
                        state.nodes.none { it.x == x && it.y == y } && state.placed.none { it.x == x && it.y == y },
                    )
                    if (max(abs(dx), abs(dy)) <= 3) {
                        val expected = if (dx == 0 && dy == 0) Terrain.ROCK_HOLE else Terrain.PATH
                        assertEquals(
                            "Start clearing is worn ground at ($x,$y) in seed $seed",
                            expected,
                            map.terrainAt(x, y),
                        )
                    }
                }
            }
            val mainComponents = componentSizes(mainWoods)
            assertEquals("Main island woods are one solid connected mass in seed $seed: $mainComponents", 1, mainComponents.size)
            val allComponents = componentSizes(allWoods)
            assertTrue("Woods are not scattered single tiles in seed $seed: $allComponents", allComponents.all { it >= 8 })
            assertTrue("Main woods dominate all woods in seed $seed", allComponents.max() >= allWoods.size * 3 / 4)

            var clearingTiles = 0
            for (y in 2 until WORLD_SIZE - 2) {
                for (x in 2 until WORLD_SIZE - 2) {
                    if (map.terrainAt(x, y) != Terrain.MEADOW) continue
                    fun woodsNear(dx: Int, dy: Int): Boolean = (1..3).any { step ->
                        val nx = x + dx * step
                        val ny = y + dy * step
                        nx in 0 until WORLD_SIZE && ny in 0 until WORLD_SIZE && map.terrainAt(nx, ny) == Terrain.WOODS
                    }
                    if (woodsNear(1, 0) && woodsNear(-1, 0) && woodsNear(0, 1) && woodsNear(0, -1)) clearingTiles++
                }
            }
            assertTrue("Seed $seed has a meadow clearing inside woods", clearingTiles > 0)
        }
    }

    @Test
    fun fallenStickGroundItemSupportsDirectExamineTakeAndCombine() {
        val generated = world()
        val starter = generated.placed.single { it.id == "fallen_stick_1" }
        val state = generated.copy(resident = generated.resident.copy(x = starter.x, y = starter.y))
        val examined = WorldRules.apply(
            state,
            TurnKind.ACTION,
            ActionCall("examine", mapOf("target" to "fallen stick at your feet")),
        )
        assertTrue(examined.resultText, examined.applied)
        assertEquals("The fallen stick is brown and dry, snapped at one end.", examined.resultText)

        val taken = WorldRules.apply(
            state,
            TurnKind.ACTION,
            ActionCall("take", mapOf("target" to "fallen stick at your feet", "count" to "2")),
        )
        assertTrue(taken.resultText, taken.applied)
        assertEquals(2, CarryRules.carriedCount(taken.state, "fallen_stick"))
        assertEquals(6, taken.state.placed.single { it.id == "fallen_stick_1" }.count)

        val combined = WorldRules.apply(
            state,
            TurnKind.ACTION,
            ActionCall("combine", mapOf("a" to "fallen stick at your feet", "b" to "fallen stick at your feet")),
        )
        assertTrue(combined.resultText, combined.applied)
        assertEquals(1, CarryRules.carriedCount(combined.state, "stick_bundle"))
        assertEquals(6, combined.state.placed.single { it.id == "fallen_stick_1" }.count)

        val fuzzyTake = FuzzyActionParser.parse("I take the fallen stick at your feet.", state, TurnKind.ACTION)
        assertEquals("take", fuzzyTake.action?.tool)
        assertEquals("fallen stick", fuzzyTake.action?.arguments?.get("target"))
        val fuzzyExamine = FuzzyActionParser.parse("I examine the fallen stick at your feet.", state, TurnKind.ACTION)
        assertEquals("examine", fuzzyExamine.action?.tool)
        assertEquals("fallen stick", fuzzyExamine.action?.arguments?.get("target"))
        val fuzzyCombine = FuzzyActionParser.parse(
            "I combine the fallen stick at your feet with the fallen stick at your feet.",
            state,
            TurnKind.ACTION,
        )
        assertEquals("combine", fuzzyCombine.action?.tool)
        assertEquals("fallen stick", fuzzyCombine.action?.arguments?.get("a"))
        assertEquals("fallen stick", fuzzyCombine.action?.arguments?.get("b"))
    }

    @Test
    fun oldTestWorldsMigrateWoodNodesToFallenStickGroundItems() {
        val base = world()
        val legacyNode = ResourceNode("wood_pile_old", NodeKind.DEAD_BRANCH, WorldGenerator.HOME_X - 2, WorldGenerator.HOME_Y, 6, 6)
        val legacy = base.copy(schemaVersion = 4, kind = WorldKind.TEST, nodes = base.nodes + legacyNode)
        val migrated = WorldSnapshot.decode(WorldSnapshot.encode(legacy))
        assertTrue(migrated.nodes.none { it.kind == NodeKind.DEAD_BRANCH })
        val moved = migrated.placed.single { it.x == WorldGenerator.HOME_X - 2 && it.y == WorldGenerator.HOME_Y && it.itemId == "fallen_stick" }
        assertEquals(PlacedKind.GROUND_ITEM, moved.kind)
        assertEquals(6, moved.count)
        assertEquals(base.placed.size + 1, migrated.placed.size)
        assertTrue(migrated.migrationNote.contains("fallen stick", ignoreCase = true))

        val legacySchema3 = legacy.copy(schemaVersion = 3)
        val migrated3 = WorldSnapshot.decode(WorldSnapshot.encode(legacySchema3))
        assertEquals(6, migrated3.schemaVersion)
        assertTrue(migrated3.nodes.none { it.kind == NodeKind.DEAD_BRANCH })
        assertEquals(
            6,
            migrated3.placed.single { it.x == WorldGenerator.HOME_X - 2 && it.y == WorldGenerator.HOME_Y && it.itemId == "fallen_stick" }.count,
        )

        val living = legacy.copy(schemaVersion = 5, kind = WorldKind.LIVING)
        try {
            WorldSnapshot.decode(WorldSnapshot.encode(living))
            org.junit.Assert.fail("Schema-5 LIVING worlds are blocked from auto-migration")
        } catch (_: WorldMigrationRequiredException) {
            // Expected: the schema-6 migration is TEST only.
        }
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
