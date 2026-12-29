package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.WorldConfig
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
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
    const val SHELTER_CLEARANCE_TILES = 5
    const val NODE_SPACING_TILES = 3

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

    private data class Blob(val x: Double, val y: Double, val r: Double)
    private data class WoodsPlan(val blobs: List<Blob>, val clearings: List<Blob>)

    private val MAIN_WOOD_CENTERS: List<TilePos> = buildList {
        for (y in 0 until WORLD_SIZE) {
            for (x in 0 until WORLD_SIZE) {
                if (x >= 55) continue
                val nx = (x - 26) / 22.0
                val ny = (y - 32) / 22.0
                if (sqrt(nx * nx + ny * ny) > 0.58) continue
                if (max(abs(x - HOME_X), abs(y - HOME_Y)) < 10) continue
                add(TilePos(x, y))
            }
        }
    }

    private val FAR_WOOD_CENTERS: List<TilePos> = buildList {
        for (y in 23..41) {
            for (x in 55..63) {
                val fx = (x - 59) / 4.4
                val fy = (y - 32) / 7.6
                if (sqrt(fx * fx + fy * fy) <= 0.25) add(TilePos(x, y))
            }
        }
    }

    private fun mainWoodsPlan(seed: Long): WoodsPlan {
        val random = Random(seed xor 0x574F4F44534CL)
        val primary = MAIN_WOOD_CENTERS[random.nextInt(MAIN_WOOD_CENTERS.size)]
        val blobs = ArrayList<Blob>()
        blobs += Blob(primary.x.toDouble(), primary.y.toDouble(), 6.5 + random.nextDouble() * 2.0)
        repeat(2 + random.nextInt(2)) {
            val host = blobs[random.nextInt(blobs.size)]
            val angle = random.nextDouble() * PI * 2.0
            val step = 1.0 + random.nextDouble() * minOf(3.2, host.r * 0.45)
            val cx = (host.x + cos(angle) * step).coerceIn(8.0, 44.0)
            val cy = (host.y + sin(angle) * step).coerceIn(12.0, 52.0)
            blobs += Blob(cx, cy, 4.5 + random.nextDouble() * 2.5)
        }
        val clearings = ArrayList<Blob>()
        repeat(1 + random.nextInt(2)) { index ->
            val radius = 1.6 + random.nextDouble() * 0.5
            val host = if (index == 0) blobs[0] else blobs[random.nextInt(blobs.size)]
            var spot: Blob? = null
            var tries = 0
            while (spot == null && tries++ < 40) {
                val maxOffset = (host.r - radius - 1.5).coerceAtLeast(0.0)
                val candidates = MAIN_WOOD_CENTERS.filter { p ->
                    val dx = p.x - host.x
                    val dy = p.y - host.y
                    dx * dx + dy * dy <= maxOffset * maxOffset &&
                        max(abs(p.x - HOME_X), abs(p.y - HOME_Y)) > 9
                }
                if (candidates.isEmpty()) continue
                val center = candidates[random.nextInt(candidates.size)]
                spot = Blob(center.x.toDouble(), center.y.toDouble(), radius)
            }
            spot?.let { clearings += it }
        }
        return WoodsPlan(blobs, clearings)
    }

    private fun farWoodsPlan(seed: Long): WoodsPlan {
        val random = Random(seed xor 0x464152574F4F44L)
        val center = FAR_WOOD_CENTERS[random.nextInt(FAR_WOOD_CENTERS.size)]
        val radius = 1.6 + random.nextDouble() * 0.6
        return WoodsPlan(listOf(Blob(center.x.toDouble(), center.y.toDouble(), radius)), emptyList())
    }

    private fun insideAny(blobs: List<Blob>, x: Int, y: Int): Boolean = blobs.any { blob ->
        val dx = x - blob.x
        val dy = y - blob.y
        dx * dx + dy * dy <= blob.r * blob.r
    }

    fun terrain(seed: Long): String {
        val mainPlan = mainWoodsPlan(seed)
        val farPlan = farWoodsPlan(seed)
        val cells = StringBuilder(WORLD_SIZE * WORLD_SIZE)
        for (y in 0 until WORLD_SIZE) {
            for (x in 0 until WORLD_SIZE) {
                cells.append(tileCode(seed, x, y, mainPlan, farPlan))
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

    private fun tileCode(seed: Long, x: Int, y: Int, mainPlan: WoodsPlan, farPlan: WoodsPlan): Char {
        // Far side island, unreachable until the bridge is repaired in a later phase.
        if (x in 55..63 && y in 23..41) {
            val fx = (x - 59) / 4.4
            val fy = (y - 32) / 7.6
            val d = sqrt(fx * fx + fy * fy) + (hash01(seed, x, y, 11) - 0.5) * 0.04
            return when {
                d > 1.0 -> Terrain.WATER.code
                d > 0.68 -> Terrain.SHORE.code
                insideAny(farPlan.blobs, x, y) && !insideAny(farPlan.clearings, x, y) -> Terrain.WOODS.code
                else -> Terrain.MEADOW.code
            }
        }

        // Broken bridge across the water gap. Visible, never passable in Phase 1.
        if (y == HOME_Y && x in 49..54) return Terrain.BROKEN_BRIDGE.code

        // Main island: smooth shore and meadow zones, with solid seeded woods blobs inside.
        val nx = (x - 26) / 22.0
        val ny = (y - 32) / 22.0
        val d = sqrt(nx * nx + ny * ny) + (hash01(seed, x, y, 1) - 0.5) * 0.04
        if (d > 1.0) return Terrain.WATER.code
        if (d > 0.86) return Terrain.SHORE.code

        // Open shelter clearing around home.
        if (max(abs(x - HOME_X), abs(y - HOME_Y)) <= SHELTER_CLEARANCE_TILES) return Terrain.MEADOW.code

        return if (insideAny(mainPlan.blobs, x, y) && !insideAny(mainPlan.clearings, x, y)) {
            Terrain.WOODS.code
        } else {
            Terrain.MEADOW.code
        }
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
        val (animals, burrows, nextSeq) = WorldAnimals.spawnInitial(
            seed = seed,
            map = map,
            nodes = nodes,
            homeX = HOME_X,
            homeY = HOME_Y,
            config = config.generation.animals,
            startSeq = placed.size + 1,
        )
        return WorldState(
            schemaVersion = 5,
            worldId = worldId,
            kind = kind,
            seed = seed,
            slot = 0L,
            nextEventId = 2,
            events = listOf(PublicEvent(id = 1, slot = 0L, text = "A new day begins.")),
            nodes = nodes,
            placed = placed + burrows,
            animals = animals,
            nextThingSeq = nextSeq,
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

    private data class Spot(val x: Int, val y: Int, val terrain: Terrain)

    private fun placeNodes(seed: Long, map: WorldMap): Pair<List<ResourceNode>, List<PlacedThing>> {
        val nodes = ArrayList<ResourceNode>()
        val placed = ArrayList<PlacedThing>()
        val counters = HashMap<NodeKind, Int>()
        val random = Random(seed xor 0x5EED1234L)

        fun nextId(kind: NodeKind): String {
            val n = (counters[kind] ?: 0) + 1
            counters[kind] = n
            return "${kind.idPrefix}_$n"
        }

        fun add(kind: NodeKind, x: Int, y: Int, amount: Int) {
            val id = nextId(kind)
            if (kind == NodeKind.DEAD_BRANCH) {
                // Fallen sticks are direct ground items at generated resource spots.
                placed.add(PlacedThing(id, x, y, PlacedKind.GROUND_ITEM, "fallen_stick", amount.coerceAtLeast(1)))
            } else {
                nodes.add(ResourceNode(id, kind, x, y, amount))
            }
        }

        val targets = mapOf(
            NodeKind.BERRY_BUSH to 8,
            NodeKind.DEAD_BRANCH to 10,
            NodeKind.FIBER_PLANT to 8,
            NodeKind.LOOSE_STONE to 8,
            NodeKind.SEED_HEADS to 6,
            NodeKind.ROCK to 6,
            NodeKind.FALLEN_LOG to 6,
            NodeKind.BOULDER to 4,
            NodeKind.STANDING_TREE to 6,
        )
        val starterAmounts = mapOf(
            NodeKind.BERRY_BUSH to 8,
            NodeKind.DEAD_BRANCH to 8,
            NodeKind.FIBER_PLANT to 8,
            NodeKind.LOOSE_STONE to 8,
            NodeKind.SEED_HEADS to 6,
            NodeKind.ROCK to 4,
            NodeKind.FALLEN_LOG to 3,
            NodeKind.BOULDER to 4,
            NodeKind.STANDING_TREE to 4,
        )

        // The main island only; the far side stays unreachable until the bridge is repaired.
        val candidates = ArrayList<Spot>()
        for (y in 0 until WORLD_SIZE) {
            for (x in 0 until WORLD_SIZE) {
                if (x >= 55) continue
                val terrain = map.terrainAt(x, y)
                if (!terrain.walkable) continue
                if (max(abs(x - HOME_X), abs(y - HOME_Y)) <= SHELTER_CLEARANCE_TILES) continue
                candidates.add(Spot(x, y, terrain))
            }
        }
        val occupied = ArrayList<TilePos>()
        occupied.add(TilePos(HOME_X, HOME_Y))

        fun preferred(kind: NodeKind, terrain: Terrain): Boolean = when (kind) {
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

        fun spaced(spot: Spot): Boolean = occupied.all { anchor ->
            max(abs(spot.x - anchor.x), abs(spot.y - anchor.y)) >= NODE_SPACING_TILES
        }

        fun chooseSpot(kind: NodeKind): Spot? {
            val preferredSpots = candidates.filter { preferred(kind, it.terrain) && spaced(it) }
            val pool = preferredSpots.ifEmpty { candidates.filter(::spaced) }
            if (pool.isEmpty()) return null
            var bestDistance = -1
            val best = ArrayList<Spot>()
            for (spot in pool) {
                var nearest = Int.MAX_VALUE
                for (anchor in occupied) {
                    val dx = spot.x - anchor.x
                    val dy = spot.y - anchor.y
                    nearest = minOf(nearest, dx * dx + dy * dy)
                }
                if (nearest > bestDistance) {
                    bestDistance = nearest
                    best.clear()
                    best.add(spot)
                } else if (nearest == bestDistance) {
                    best.add(spot)
                }
            }
            return best[random.nextInt(best.size)]
        }

        for (kind in NodeKind.entries) {
            val target = targets.getValue(kind)
            for (index in 0 until target) {
                val spot = checkNotNull(chooseSpot(kind)) { "No room to place ${kind.idPrefix}_${index + 1}." }
                val amount = if (index == 0) {
                    starterAmounts.getValue(kind)
                } else {
                    when (kind) {
                        NodeKind.BOULDER, NodeKind.STANDING_TREE -> 4
                        NodeKind.ROCK -> 3 + random.nextInt(3)
                        NodeKind.FALLEN_LOG -> 2 + random.nextInt(3)
                        NodeKind.SEED_HEADS -> 4 + random.nextInt(3)
                        else -> 3 + random.nextInt(4)
                    }
                }
                add(kind, spot.x, spot.y, amount)
                occupied.add(TilePos(spot.x, spot.y))
            }
        }

        return nodes.sortedWith(compareBy({ it.kind.ordinal }, { it.id })) to placed
    }
}
