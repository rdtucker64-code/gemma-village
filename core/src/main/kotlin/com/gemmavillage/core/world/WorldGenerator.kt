package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.WorldConfig
import java.util.Random
import kotlin.math.sqrt

/**
 * Deterministic 64x64 island for the Phase 1 slice. Same seed gives the same map and nodes.
 *
 * Layout: home on a meadow clearing at (28, 32), main island around it, shore ring, water gap,
 * a broken bridge row at y=32 from x=49 to x=54, and an unreachable far side from x=55.
 */
object WorldGenerator {
    const val HOME_X = 28
    const val HOME_Y = 32

    /** Legacy default name in old snapshots; new worlds always get a generated name. */
    const val LEGACY_RESIDENT_NAME = "Resident 1"

    /** Plain English-sounding names: no role, job, or goal. */
    private val RESIDENT_NAMES = listOf(
        "Ada", "Alma", "Bea", "Calla", "Claire", "Cora", "Dawn", "Della", "Edie", "Elsie",
        "Faye", "Flora", "Greta", "Gwen", "Hattie", "Hazel", "Ida", "Iris", "Josie", "June",
        "Kate", "Lila", "Mabel", "Mara", "Nell", "Opal", "Pearl", "Rosa", "Ruth", "Sadie",
        "Tessa", "Vera", "Wren",
    )

    /** Deterministic random English-sounding name for a world seed. */
    fun residentNameFor(seed: Long): String =
        RESIDENT_NAMES[Random(seed xor 0x4E414D45L).nextInt(RESIDENT_NAMES.size)]

    /** The recorded resident name; old snapshots with the legacy placeholder get the seed name. */
    fun residentName(state: WorldState): String {
        val recorded = state.resident.name.trim()
        return if (recorded.isNotEmpty() && recorded != LEGACY_RESIDENT_NAME) recorded else residentNameFor(state.seed)
    }

    fun terrain(seed: Long): String {
        val cells = StringBuilder(WORLD_SIZE * WORLD_SIZE)
        for (y in 0 until WORLD_SIZE) {
            for (x in 0 until WORLD_SIZE) {
                cells.append(tileCode(seed, x, y))
            }
        }
        return cells.toString()
    }

    fun map(seed: Long): WorldMap = WorldMap(terrain(seed))

    private fun hash01(seed: Long, x: Int, y: Int, salt: Int): Double {
        var h = seed * 6364136223846793005L + x * 1442695040888963407L + y * -7046029254386353131L + salt * -4658895280553007687L
        h = (h xor (h ushr 30)) * -4658895280553007687L
        h = h xor (h ushr 27)
        h *= -7723592293110705685L
        h = h xor (h ushr 31)
        return (h ushr 11).toDouble() / (1L shl 53).toDouble()
    }

    private fun tileCode(seed: Long, x: Int, y: Int): Char {
        // Far side island, unreachable until the bridge is repaired in a later phase.
        if (x in 55..63 && y in 23..41) {
            val fx = (x - 59) / 4.4
            val fy = (y - 32) / 7.6
            val d = sqrt(fx * fx + fy * fy) + (hash01(seed, x, y, 11) - 0.5) * 0.08
            return when {
                d <= 0.68 -> if (hash01(seed, x, y, 12) > 0.6) Terrain.WOODS.code else Terrain.MEADOW.code
                d <= 1.0 -> Terrain.SHORE.code
                else -> Terrain.WATER.code
            }
        }

        // Broken bridge across the water gap. Visible, never passable in Phase 1.
        if (y == HOME_Y && x in 49..54) return Terrain.BROKEN_BRIDGE.code

        // Main island.
        val nx = (x - 26) / 22.0
        val ny = (y - 32) / 22.0
        val d = sqrt(nx * nx + ny * ny) + (hash01(seed, x, y, 1) - 0.5) * 0.06
        if (d > 1.0) return Terrain.WATER.code
        if (d > 0.86) return Terrain.SHORE.code

        // Open meadow clearing around home.
        if (x in HOME_X - 2..HOME_X + 2 && y in HOME_Y - 2..HOME_Y + 2) return Terrain.MEADOW.code

        return if (hash01(seed, x, y, 2) > 0.62 && d < 0.78) Terrain.WOODS.code else Terrain.MEADOW.code
    }

    fun create(
        worldId: String,
        kind: WorldKind,
        seed: Long,
        config: WorldConfig = WorldConfig.DEFAULT,
        body: BodyRuleConfig = BodyRuleConfig(),
        residentName: String? = null,
    ): WorldState {
        val map = map(seed)
        check(map.terrainAt(HOME_X, HOME_Y) == Terrain.MEADOW) { "Home must be on the meadow clearing." }

        val resident = ResidentState(
            name = residentName?.trim() ?: residentNameFor(seed),
            x = HOME_X,
            y = HOME_Y,
            energy = body.startEnergy.coerceIn(0, 100),
            hunger = body.startHunger.coerceIn(0, 100),
            health = body.startHealth.coerceIn(body.healthFloor, 100),
            known = revealKnown(HOME_X, HOME_Y, body.sightRadius, emptyList()),
            eventsSeen = 0,
        )
        val (nodes, placed) = placeNodes(seed, map)
        return WorldState(
            worldId = worldId,
            kind = kind,
            seed = seed,
            slot = 0L,
            nextEventId = 2,
            events = listOf(PublicEvent(id = 1, slot = 0L, text = "A new day begins.")),
            nodes = nodes,
            placed = placed,
            resident = resident,
            homeX = HOME_X,
            homeY = HOME_Y,
            config = config,
            body = body,
        )
    }

    /** Known tiles: a circle of [radius] around (x,y), stored as sorted tile indices. */
    fun revealKnown(x: Int, y: Int, radius: Int, known: List<Int>): List<Int> {
        val set = known.toMutableSet()
        for (dy in -radius..radius) {
            for (dx in -radius..radius) {
                if (dx * dx + dy * dy > radius * radius) continue
                val nx = x + dx
                val ny = y + dy
                if (nx !in 0 until WORLD_SIZE || ny !in 0 until WORLD_SIZE) continue
                set.add(ny * WORLD_SIZE + nx)
            }
        }
        return set.sorted()
    }

    private fun placeNodes(seed: Long, map: WorldMap): Pair<List<ResourceNode>, List<PlacedThing>> {
        val nodes = ArrayList<ResourceNode>()
        val placed = ArrayList<PlacedThing>()
        val used = HashSet<Int>()
        val counters = HashMap<NodeKind, Int>()
        val random = Random(seed xor 0x5EED1234L)

        fun nextId(kind: NodeKind): String {
            val n = (counters[kind] ?: 0) + 1
            counters[kind] = n
            return "${kind.idPrefix}_$n"
        }

        fun add(kind: NodeKind, x: Int, y: Int, amount: Int) {
            used.add(y * WORLD_SIZE + x)
            val id = nextId(kind)
            if (kind == NodeKind.DEAD_BRANCH) {
                // Same places and counts as the old wood nodes, now direct fallen stick ground items.
                placed.add(PlacedThing(id, x, y, PlacedKind.GROUND_ITEM, "fallen_stick", amount.coerceAtLeast(1)))
            } else {
                nodes.add(ResourceNode(id, kind, x, y, amount))
            }
        }

        // Starter sources around the shelter clearing: every starting item and rank is reachable.
        add(NodeKind.BERRY_BUSH, HOME_X + 1, HOME_Y, 8)
        add(NodeKind.DEAD_BRANCH, HOME_X - 1, HOME_Y, 8)
        add(NodeKind.FIBER_PLANT, HOME_X, HOME_Y + 1, 8)
        add(NodeKind.LOOSE_STONE, HOME_X, HOME_Y - 1, 8)
        add(NodeKind.SEED_HEADS, HOME_X + 1, HOME_Y + 1, 6)
        add(NodeKind.ROCK, HOME_X - 1, HOME_Y - 1, 4)
        add(NodeKind.FALLEN_LOG, HOME_X - 1, HOME_Y + 1, 3)
        add(NodeKind.BOULDER, HOME_X + 1, HOME_Y - 1, 4)
        add(NodeKind.STANDING_TREE, HOME_X + 2, HOME_Y, 4)

        val extra = mapOf(
            NodeKind.BERRY_BUSH to 7,
            NodeKind.DEAD_BRANCH to 9,
            NodeKind.FIBER_PLANT to 7,
            NodeKind.LOOSE_STONE to 7,
            NodeKind.SEED_HEADS to 5,
            NodeKind.ROCK to 5,
            NodeKind.FALLEN_LOG to 5,
            NodeKind.BOULDER to 3,
            NodeKind.STANDING_TREE to 5,
        )

        for (kind in NodeKind.entries) {
            var placed = 0
            var attempts = 0
            val target = extra.getValue(kind)
            while (placed < target && attempts < 3000) {
                attempts++
                val x = random.nextInt(WORLD_SIZE)
                val y = random.nextInt(WORLD_SIZE)
                if (x == HOME_X && y == HOME_Y) continue
                if (y * WORLD_SIZE + x in used) continue
                val terrain = map.terrainAt(x, y)
                if (!terrain.walkable) continue
                val preferred = when (kind) {
                    NodeKind.BERRY_BUSH -> terrain == Terrain.MEADOW
                    NodeKind.DEAD_BRANCH -> terrain == Terrain.WOODS || terrain == Terrain.MEADOW
                    NodeKind.FIBER_PLANT -> terrain == Terrain.MEADOW
                    NodeKind.LOOSE_STONE -> terrain == Terrain.SHORE || terrain == Terrain.MEADOW
                    NodeKind.SEED_HEADS -> terrain == Terrain.MEADOW
                    NodeKind.ROCK -> terrain == Terrain.SHORE || terrain == Terrain.MEADOW
                    NodeKind.FALLEN_LOG -> terrain == Terrain.WOODS || terrain == Terrain.MEADOW
                    NodeKind.BOULDER -> terrain == Terrain.SHORE || terrain == Terrain.MEADOW
                    NodeKind.STANDING_TREE -> terrain == Terrain.WOODS || terrain == Terrain.MEADOW
                }
                if (!preferred && attempts < 2400) continue
                val amount = when (kind) {
                    NodeKind.BOULDER, NodeKind.STANDING_TREE -> 4
                    NodeKind.ROCK -> 3 + random.nextInt(3)
                    NodeKind.FALLEN_LOG -> 2 + random.nextInt(3)
                    NodeKind.SEED_HEADS -> 4 + random.nextInt(3)
                    else -> 3 + random.nextInt(4)
                }
                add(kind, x, y, amount)
                placed++
            }
        }

        return nodes.sortedWith(compareBy({ it.kind.ordinal }, { it.id })) to placed
    }
}
