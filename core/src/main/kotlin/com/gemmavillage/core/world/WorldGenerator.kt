package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.WorldConfig
import java.util.Random
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Deterministic 64x64 island for the TEST slice. Same seed gives the same map and nodes.
 *
 * Layout from the sketch: a large island filling most of the map; sheer large rocks along the
 * east with a dry start hole and a walkable path to the upper rocks vantage; a dense patch of
 * trees in the northwest beside a broken platform above water; a large open grassy area in the
 * center and south; sandy shore along the west and south water edge; and worn ground paths.
 */
object WorldGenerator {
    const val HOME_X = 52
    const val HOME_Y = 32
    /** Second resident's dry hole at the west end of the island. */
    const val HOME2_X = 8
    const val HOME2_Y = 36
    const val START_CLEARANCE_TILES = 5
    const val NODE_SPACING_TILES = 3
    const val VANTAGE_SIGHT_RADIUS = 36
    const val PLATFORM_Y = 22
    const val INLET_Y = 23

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

    /** Deterministic name for the second resident, distinct from [first] when possible. */
    fun secondResidentNameFor(seed: Long, first: String): String {
        val random = Random(seed xor 0x5345434F4EL)
        val start = random.nextInt(RESIDENT_NAMES.size)
        val ordered = RESIDENT_NAMES.drop(start) + RESIDENT_NAMES.take(start)
        return ordered.firstOrNull { !it.equals(first, ignoreCase = true) } ?: ordered.first()
    }

    /** The recorded resident name; old snapshots with the legacy placeholder get the seed name. */
    fun residentName(state: WorldState): String {
        val recorded = state.resident.name.trim()
        return if (recorded.isNotEmpty() && recorded != LEGACY_RESIDENT_NAME) recorded else residentNameFor(state.seed)
    }

    private data class Blob(val x: Double, val y: Double, val r: Double)
    private data class WoodsPlan(val blobs: List<Blob>)

    /** Dense connected tree mass in the northwest, with small seeded shape changes. */
    private fun woodsPlan(seed: Long): WoodsPlan {
        val random = Random(seed xor 0x574F4F44534CL)
        fun jitter(span: Double): Double = (random.nextDouble() * 2.0 - 1.0) * span
        val blobs = listOf(
            Blob(13.0 + jitter(0.6), 12.0 + jitter(0.6), 7.8 + random.nextDouble() * 0.8),
            Blob(20.5 + jitter(0.6), 10.5 + jitter(0.6), 5.2 + random.nextDouble() * 0.7),
            Blob(8.0 + jitter(0.5), 17.5 + jitter(0.5), 4.6 + random.nextDouble() * 0.7),
            Blob(21.0 + jitter(0.6), 17.5 + jitter(0.6), 4.4 + random.nextDouble() * 0.6),
        )
        return WoodsPlan(blobs)
    }

    private fun insideAny(blobs: List<Blob>, x: Int, y: Int): Boolean = blobs.any { blob ->
        val dx = x - blob.x
        val dy = y - blob.y
        dx * dx + dy * dy <= blob.r * blob.r
    }

    private fun inStartHole(x: Int, y: Int): Boolean = x == HOME_X && y == HOME_Y

    /** Second dry hole at the other end of the island. */
    private fun inSecondStartHole(x: Int, y: Int): Boolean = x == HOME2_X && y == HOME2_Y

    private fun inSecondStartClearing(x: Int, y: Int): Boolean =
        max(abs(x - HOME2_X), abs(y - HOME2_Y)) <= 2

    /** Open worn-ground clearing at the mouth of the start hole. */
    private fun inStartClearing(x: Int, y: Int): Boolean =
        max(abs(x - HOME_X), abs(y - HOME_Y)) <= 3

    private fun inWoodsGlade(x: Int, y: Int): Boolean = x == 13 && y == 12

    private fun inVantage(x: Int, y: Int): Boolean {
        val dx = (x - 53.0) / 5.0
        val dy = (y - 19.0) / 3.6
        return dx * dx + dy * dy <= 1.0
    }

    private fun segmentDistance(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val vx = bx - ax
        val vy = by - ay
        val wx = px - ax
        val wy = py - ay
        val len2 = vx * vx + vy * vy
        val t = if (len2 <= 0.0) 0.0 else ((wx * vx + wy * vy) / len2).coerceIn(0.0, 1.0)
        val cx = ax + vx * t
        val cy = ay + vy * t
        return sqrt((px - cx) * (px - cx) + (py - cy) * (py - cy))
    }

    private val PATH_LINES: List<List<Pair<Int, Int>>> = listOf(
        // Start hole west through the open grass to the sandy west shore.
        listOf(52 to 32, 49 to 32, 43 to 33, 36 to 34, 29 to 35, 22 to 36, 16 to 37, 10 to 39, 7 to 41),
        // Branch south through the open grass.
        listOf(36 to 34, 33 to 39, 32 to 44, 31 to 49),
        // Branch toward the northwest trees and platform.
        listOf(43 to 33, 41 to 28, 37 to 24, 32 to 21, 27 to 20, 24 to 21),
        // Path up through the rocks from the start hole to the upper rocks vantage.
        listOf(52 to 32, 51 to 31, 50 to 30, 50 to 28, 51 to 25, 52 to 22, 53 to 20),
    )

    private fun onPath(x: Int, y: Int): Boolean = PATH_LINES.any { line ->
        for (i in 0 until line.size - 1) {
            val a = line[i]
            val b = line[i + 1]
            if (segmentDistance(x.toDouble(), y.toDouble(), a.first.toDouble(), a.second.toDouble(), b.first.toDouble(), b.second.toDouble()) <= 0.9) {
                return true
            }
        }
        false
    }

    private val STREAM_LINES: List<List<Pair<Int, Int>>> = listOf(
        listOf(20 to 60, 19 to 55, 18 to 51, 16 to 48, 14 to 47),
    )

    private fun onStream(x: Int, y: Int): Boolean = STREAM_LINES.any { line ->
        for (i in 0 until line.size - 1) {
            val a = line[i]
            val b = line[i + 1]
            if (segmentDistance(x.toDouble(), y.toDouble(), a.first.toDouble(), a.second.toDouble(), b.first.toDouble(), b.second.toDouble()) <= 1.05) {
                return true
            }
        }
        false
    }

    private fun isPlatform(x: Int, y: Int): Boolean =
        y == PLATFORM_Y && ((x in 5..8) || (x in 11..14))

    private fun isPlatformGap(x: Int, y: Int): Boolean =
        y == PLATFORM_Y && (x == 9 || x == 10)

    private fun isInlet(x: Int, y: Int): Boolean =
        (y == INLET_Y && x in 2..15) || isPlatformGap(x, y)

    fun terrain(seed: Long): String {
        val woods = woodsPlan(seed)
        val cells = StringBuilder(WORLD_SIZE * WORLD_SIZE)
        for (y in 0 until WORLD_SIZE) {
            for (x in 0 until WORLD_SIZE) {
                cells.append(tileCode(seed, x, y, woods))
            }
        }
        return cells.toString()
    }

    fun map(seed: Long): WorldMap = WorldMap(terrain(seed))

    /** Effective sight radius: upper rocks vantage sees much farther than ground. */
    fun sightRadiusAt(state: WorldState, pos: TilePos, map: WorldMap = map(state.seed)): Int =
        if (map.terrainAt(pos.x, pos.y) == Terrain.VANTAGE) state.body.vantageSightRadius else state.body.sightRadius

    fun sightRadius(state: WorldState, map: WorldMap = map(state.seed)): Int =
        sightRadiusAt(state, state.resident.pos, map)

    private fun hash01(seed: Long, x: Int, y: Int, salt: Int): Double {
        var h = seed * 6364136223846793005L + x * 1442695040888963407L + y * -7046029254386353131L + salt * -4658895280553007687L
        h = (h xor (h ushr 30)) * -4658895280553007687L
        h = h xor (h ushr 27)
        h *= -7723592293110705685L
        h = h xor (h ushr 31)
        return (h ushr 11).toDouble() / (1L shl 53).toDouble()
    }

    private fun tileCode(seed: Long, x: Int, y: Int, woods: WoodsPlan): Char {
        // Water inlet and the platform above it, in the northwest near the trees.
        if (isInlet(x, y)) return Terrain.WATER.code
        if (isPlatform(x, y)) return Terrain.BROKEN_BRIDGE.code

        // Large island filling most of the map, with a little seeded edge noise.
        val nx = (x - 31.5) / 30.5
        val ny = (y - 32.0) / 28.0
        val d = sqrt(nx * nx + ny * ny) + (hash01(seed, x, y, 1) - 0.5) * 0.025
        if (d > 1.0) return Terrain.WATER.code

        // Dry start holes at both ends of the island, their small open clearings, and the upper rocks vantage.
        if (inStartHole(x, y)) return Terrain.ROCK_HOLE.code
        if (inStartClearing(x, y)) return Terrain.PATH.code
        if (inSecondStartHole(x, y)) return Terrain.ROCK_HOLE.code
        if (inSecondStartClearing(x, y)) return Terrain.PATH.code
        if (inVantage(x, y)) return Terrain.VANTAGE.code

        // Worn ground paths and the stream.
        if (onPath(x, y)) return Terrain.PATH.code
        if (onStream(x, y)) return Terrain.STREAM.code

        // Eastern side: sheer large rocks, except the start hole and paths carved above.
        if (x >= 46) return Terrain.CLIFF.code

        // Northwest dense patch of trees, solid blobs with a small open glade.
        if (insideAny(woods.blobs, x, y)) {
            return if (inWoodsGlade(x, y)) Terrain.MEADOW.code else Terrain.WOODS.code
        }

        // Sandy shore along the west and south water edge (and the northern coast).
        if (d > 0.86) return Terrain.SHORE.code

        return Terrain.MEADOW.code
    }

    fun create(
        worldId: String,
        kind: WorldKind,
        seed: Long,
        config: WorldConfig = WorldConfig.DEFAULT,
        body: BodyRuleConfig = BodyRuleConfig(),
        residentName: String? = null,
        secondPrompts: PromptConfig = config.prompts,
        secondBody: BodyRuleConfig = body,
        promptPresetId: String = "default",
        secondPromptPresetId: String = "default",
    ): WorldState {
        val map = map(seed)
        check(map.terrainAt(HOME_X, HOME_Y) == Terrain.ROCK_HOLE) { "Home must be in the dry rock hole." }

        val firstName = residentName?.trim() ?: residentNameFor(seed)
        val resident = ResidentState(
            id = "resident_1",
            name = firstName,
            x = HOME_X,
            y = HOME_Y,
            energy = body.startEnergy.coerceIn(0, 100),
            hunger = body.startHunger.coerceIn(0, 100),
            health = body.startHealth.coerceIn(body.healthFloor, 100),
            known = revealKnown(HOME_X, HOME_Y, body.sightRadius, emptyList()),
            eventsSeen = 0,
            body = body,
            prompts = config.prompts,
            promptPresetId = promptPresetId.ifBlank { "default" },
            homeX = HOME_X,
            homeY = HOME_Y,
        )
        val second = ResidentState(
            id = "resident_2",
            name = secondResidentNameFor(seed, firstName),
            x = HOME2_X,
            y = HOME2_Y,
            energy = secondBody.startEnergy.coerceIn(0, 100),
            hunger = secondBody.startHunger.coerceIn(0, 100),
            health = secondBody.startHealth.coerceIn(secondBody.healthFloor, 100),
            known = revealKnown(HOME2_X, HOME2_Y, secondBody.sightRadius, emptyList()),
            eventsSeen = 0,
            body = secondBody,
            prompts = secondPrompts.normalized(),
            promptPresetId = secondPromptPresetId.ifBlank { "default" },
            homeX = HOME2_X,
            homeY = HOME2_Y,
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
            schemaVersion = 6,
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
            residents = listOf(second),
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

        // Walkable land outside the start-hole clearing, keeping paths and the vantage clear.
        val candidates = ArrayList<Spot>()
        for (y in 0 until WORLD_SIZE) {
            for (x in 0 until WORLD_SIZE) {
                val terrain = map.terrainAt(x, y)
                if (!terrain.walkable) continue
                if (terrain == Terrain.PATH || terrain == Terrain.ROCK_HOLE || terrain == Terrain.VANTAGE) continue
                if (max(abs(x - HOME_X), abs(y - HOME_Y)) <= START_CLEARANCE_TILES) continue
                if (max(abs(x - HOME2_X), abs(y - HOME2_Y)) <= START_CLEARANCE_TILES) continue
                candidates.add(Spot(x, y, terrain))
            }
        }
        val occupied = ArrayList<TilePos>()
        occupied.add(TilePos(HOME_X, HOME_Y))
        occupied.add(TilePos(HOME2_X, HOME2_Y))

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

    /** Next free resident id, for example resident_3 after the two starting residents. */
    fun nextResidentId(state: WorldState): String {
        val used = state.allResidents().map { it.id }.toSet()
        var n = 2
        while ("resident_${n}" in used) n++
        return "resident_$n"
    }

    /** Deterministic distinct name for a new resident when no name is given. */
    fun nextResidentName(state: WorldState): String {
        val used = state.allResidents().map { it.name.trim().lowercase() }.toSet()
        val start = Random(state.seed xor 0x41444452L xor state.allResidents().size.toLong()).nextInt(RESIDENT_NAMES.size)
        val ordered = RESIDENT_NAMES.drop(start) + RESIDENT_NAMES.take(start)
        return ordered.firstOrNull { it.lowercase() !in used } ?: "Resident ${state.allResidents().size + 1}"
    }

    /** Nearest free walkable tile to the world home, so a new resident does not overlap others. */
    private fun freeSpawnTile(state: WorldState): TilePos {
        val map = map(state.seed)
        val occupied = state.allResidents().map { it.pos }.toSet()
        val start = state.home
        val seen = HashSet<TilePos>()
        val queue = ArrayDeque<TilePos>()
        if (start.inBounds() && map.isWalkable(start.x, start.y)) {
            seen += start
            queue.add(start)
        }
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (cur !in occupied) return cur
            for ((dx, dy) in listOf(0 to 1, 1 to 0, -1 to 0, 0 to -1)) {
                val nx = cur.x + dx
                val ny = cur.y + dy
                val next = TilePos(nx, ny)
                if (!next.inBounds() || next in seen) continue
                if (!map.isWalkable(nx, ny)) continue
                seen += next
                queue.add(next)
            }
        }
        return start
    }

    /**
     * Adds one resident with its own name, body, prompt sections, and preset. The resident is
     * placed on a free walkable tile near the world home, with its own known tiles and fresh
     * event pointer. The primary resident and shared world configuration stay unchanged.
     */
    fun addResident(
        state: WorldState,
        name: String? = null,
        body: BodyRuleConfig = BodyRuleConfig(),
        prompts: PromptConfig = PromptConfig(),
        promptPresetId: String = "default",
    ): WorldState {
        val id = nextResidentId(state)
        val spawn = freeSpawnTile(state)
        val resolvedName = name?.trim().takeUnless { it.isNullOrEmpty() } ?: nextResidentName(state)
        val cleanPrompts = prompts.normalized()
        val resident = ResidentState(
            id = id,
            name = resolvedName,
            x = spawn.x,
            y = spawn.y,
            energy = body.startEnergy.coerceIn(0, 100),
            hunger = body.startHunger.coerceIn(0, 100),
            health = body.startHealth.coerceIn(body.healthFloor, 100),
            known = revealKnown(spawn.x, spawn.y, body.sightRadius, emptyList()),
            eventsSeen = state.events.size,
            body = body,
            prompts = cleanPrompts,
            promptPresetId = promptPresetId.ifBlank { "default" },
            homeX = -1,
            homeY = -1,
        )
        return state.copy(residents = state.residents + resident)
    }
}
