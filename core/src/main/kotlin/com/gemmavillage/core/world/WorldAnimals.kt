package com.gemmavillage.core.world

import com.gemmavillage.core.config.AnimalConfig
import com.gemmavillage.core.config.Phenomenon
import kotlin.math.abs
import kotlin.math.max

/**
 * Finite prey animal ecosystem: rabbits (meadow + burrows + tracks), birds (woods/meadow +
 * feathers/eggs), fish (water near shore), and insects (near berry bushes, dormant in winter).
 *
 * All spawning, movement, fleeing, snare catches, and slow population regrowth are deterministic
 * functions of seed, slot, and locked config.
 */
object WorldAnimals {
    private const val SPAWN_SALT = 4201
    private const val MOVE_SALT = 4307
    private const val DROP_SALT = 4409
    private const val SNARE_SALT = 4513
    private const val REGROW_SALT = 4621

    fun spawnInitial(
        seed: Long,
        map: WorldMap,
        nodes: List<ResourceNode>,
        homeX: Int,
        homeY: Int,
        config: AnimalConfig = AnimalConfig(),
        startSeq: Int = 1,
    ): Triple<List<AnimalEntity>, List<PlacedThing>, Int> {
        val animals = ArrayList<AnimalEntity>()
        val burrows = ArrayList<PlacedThing>()
        var seq = startSeq
        val occupied = HashSet<TilePos>()

        fun outsideClearing(x: Int, y: Int): Boolean =
            max(abs(x - homeX), abs(y - homeY)) > 5

        val meadowTiles = ArrayList<TilePos>()
        val woodsTiles = ArrayList<TilePos>()
        val fishTiles = ArrayList<TilePos>()
        for (y in 2 until WORLD_SIZE - 2) {
            for (x in 2 until WORLD_SIZE - 2) {
                val t = map.terrainAt(x, y)
                if (t == Terrain.MEADOW && outsideClearing(x, y)) meadowTiles += TilePos(x, y)
                if (t == Terrain.WOODS && outsideClearing(x, y)) woodsTiles += TilePos(x, y)
                if ((t == Terrain.WATER || t == Terrain.STREAM) && adjacentToShore(map, x, y)) fishTiles += TilePos(x, y)
            }
        }

        fun pickTiles(pool: List<TilePos>, count: Int, kindSalt: Int): List<TilePos> {
            if (pool.isEmpty() || count <= 0) return emptyList()
            val chosen = ArrayList<TilePos>()
            var salt = kindSalt
            var tries = 0
            while (chosen.size < count && tries < pool.size * 3) {
                tries++
                val idx = (hash01(seed, tries.toLong(), salt, SPAWN_SALT) * pool.size).toInt().coerceIn(0, pool.lastIndex)
                val p = pool[idx]
                if (p in occupied) {
                    salt++
                    continue
                }
                if (chosen.any { max(abs(it.x - p.x), abs(it.y - p.y)) < 3 } && tries < pool.size) {
                    salt++
                    continue
                }
                occupied += p
                chosen += p
                salt++
            }
            return chosen
        }

        val rabbitCount = config.effectiveCap(config.rabbitCap)
        for ((i, p) in pickTiles(meadowTiles, rabbitCount, 11).withIndex()) {
            animals += AnimalEntity("rabbit_${i + 1}", AnimalKind.RABBIT, p.x, p.y, p.x, p.y)
            burrows += PlacedThing("burrow_${seq++}", p.x, p.y, PlacedKind.BURROW)
        }

        val birdPool = woodsTiles + meadowTiles
        val birdCount = config.effectiveCap(config.birdCap)
        for ((i, p) in pickTiles(birdPool, birdCount, 29).withIndex()) {
            animals += AnimalEntity("bird_${i + 1}", AnimalKind.BIRD, p.x, p.y, p.x, p.y)
        }

        val fishCount = config.effectiveCap(config.fishCap)
        for ((i, p) in pickTiles(fishTiles, fishCount, 47).withIndex()) {
            animals += AnimalEntity("fish_${i + 1}", AnimalKind.FISH, p.x, p.y, p.x, p.y)
        }

        val bushTiles = nodes.filter { it.kind == NodeKind.BERRY_BUSH }.map { TilePos(it.x, it.y) }
        val insectCount = config.effectiveCap(config.insectCap)
        for ((i, p) in bushTiles.take(insectCount).withIndex()) {
            animals += AnimalEntity("insects_${i + 1}", AnimalKind.INSECTS, p.x, p.y, p.x, p.y)
        }

        return Triple(animals, burrows, seq)
    }

    fun visibleAnimals(state: WorldState): List<AnimalEntity> {
        val radius = WorldGenerator.sightRadius(state)
        return state.animals
            .filter { animal ->
                animal.alive && !animal.hiding && run {
                    val dx = animal.x - state.resident.x
                    val dy = animal.y - state.resident.y
                    dx * dx + dy * dy <= radius * radius
                }
            }
            .sortedWith(
                compareBy<AnimalEntity> { max(abs(it.x - state.resident.x), abs(it.y - state.resident.y)) }
                    .thenBy { it.id },
            )
    }

    fun insectsNear(state: WorldState, x: Int, y: Int, radius: Int = 2): Boolean =
        state.animals.any { animal ->
            animal.alive && !animal.hiding && animal.kind == AnimalKind.INSECTS &&
                max(abs(animal.x - x), abs(animal.y - y)) <= radius
        }

    /** Advance animal movement, fleeing, traces, bird drops, snare catches, and slow regrowth. */
    fun tickAnimals(state: WorldState, newSlot: Long): WorldState {
        val config = state.config.generation.animals
        val map = WorldGenerator.map(state.seed)
        val season = WorldSeasons.seasonForSlot(newSlot, state.config.generation.seasons)
        val weather = WorldWeather.weatherFor(
            state.seed,
            newSlot,
            state.config.generation.weatherFrequencies,
            state.config.generation.seasons,
        )
        val rx = state.resident.x
        val ry = state.resident.y

        var seq = state.nextThingSeq
        val addedPlaced = ArrayList<PlacedThing>()
        val addedEffects = ArrayList<TimedEffect>()
        val updatedAnimals = ArrayList<AnimalEntity>(state.animals.size)

        val featherCount = state.placed.count { it.kind == PlacedKind.GROUND_ITEM && it.itemId == "feather" }
        val eggCount = state.placed.count { it.kind == PlacedKind.GROUND_ITEM && it.itemId == "egg" }
        var extraFeathers = 0
        var extraEggs = 0

        for ((index, animal) in state.animals.withIndex()) {
            if (!animal.alive) continue
            val dist = max(abs(animal.x - rx), abs(animal.y - ry))
            when (animal.kind) {
                AnimalKind.RABBIT -> {
                    val harsh = weather == Phenomenon.STORM || weather == Phenomenon.SNOW ||
                        (season == Season.WINTER && weather == Phenomenon.COLD_NIGHT)
                    if (harsh && animal.x == animal.homeX && animal.y == animal.homeY) {
                        updatedAnimals += animal.copy(hiding = true, lastMovedSlot = newSlot)
                    } else if (dist <= config.fleeRadiusTiles && !animal.hiding) {
                        val fled = fleeStep(animal, rx, ry, map, setOf(Terrain.MEADOW), state.homeX, state.homeY)
                        if (fled.x == animal.homeX && fled.y == animal.homeY && dist <= 2) {
                            updatedAnimals += fled.copy(hiding = true, lastMovedSlot = newSlot)
                        } else {
                            if (fled.x != animal.x || fled.y != animal.y) {
                                addedEffects += TimedEffect("tracks_${seq++}", EffectKind.TRACKS, animal.x, animal.y, animal.id, 6)
                            }
                            updatedAnimals += fled.copy(hiding = false, lastMovedSlot = newSlot)
                        }
                    } else if (animal.hiding) {
                        val emerge = !harsh && dist > config.fleeRadiusTiles
                        updatedAnimals += animal.copy(hiding = !emerge, lastMovedSlot = newSlot)
                    } else {
                        val moved = wanderStep(animal, state.seed, newSlot, index, map, setOf(Terrain.MEADOW), state.homeX, state.homeY)
                        if ((moved.x != animal.x || moved.y != animal.y) && hash01(state.seed, newSlot, index, DROP_SALT) < 0.25) {
                            addedEffects += TimedEffect("tracks_${seq++}", EffectKind.TRACKS, animal.x, animal.y, animal.id, 5)
                        }
                        updatedAnimals += moved.copy(lastMovedSlot = newSlot)
                    }
                }
                AnimalKind.BIRD -> {
                    val allowed = setOf(Terrain.WOODS, Terrain.MEADOW)
                    val next = if (dist <= config.fleeRadiusTiles) {
                        fleeStep(animal, rx, ry, map, allowed, state.homeX, state.homeY, steps = 2)
                    } else {
                        wanderStep(animal, state.seed, newSlot, index, map, allowed, state.homeX, state.homeY)
                    }
                    val dropRoll = hash01(state.seed, newSlot, index, DROP_SALT)
                    if (dropRoll < 0.04 && featherCount + extraFeathers < 8) {
                        addedPlaced += PlacedThing("thing_${seq++}", animal.x, animal.y, PlacedKind.GROUND_ITEM, "feather", 1)
                        extraFeathers++
                    } else if (season != Season.WINTER && dropRoll > 0.992 && eggCount + extraEggs < 3) {
                        addedPlaced += PlacedThing("thing_${seq++}", animal.x, animal.y, PlacedKind.GROUND_ITEM, "egg", 1)
                        extraEggs++
                    }
                    updatedAnimals += next.copy(hiding = false, lastMovedSlot = newSlot)
                }
                AnimalKind.FISH -> {
                    val next = wanderWaterStep(animal, state.seed, newSlot, index, map)
                    updatedAnimals += next.copy(hiding = false, lastMovedSlot = newSlot)
                }
                AnimalKind.INSECTS -> {
                    val dormant = season == Season.WINTER || weather == Phenomenon.RAIN || weather == Phenomenon.STORM || weather == Phenomenon.SNOW
                    updatedAnimals += animal.copy(hiding = dormant, lastMovedSlot = newSlot)
                }
            }
        }

        // Check armed snares against live rabbits.
        val remainingAnimals = updatedAnimals.toMutableList()
        val updatedPlaced = state.placed.mapIndexed { idx, placed ->
            if (placed.kind == PlacedKind.SNARE && placed.snareArmed && placed.caughtKind == null) {
                val nearbyRabbit = remainingAnimals.indexOfFirst { a ->
                    a.alive && !a.hiding && a.kind == AnimalKind.RABBIT &&
                        max(abs(a.x - placed.x), abs(a.y - placed.y)) <= 6
                }
                val roll = hash01(state.seed, newSlot, idx, SNARE_SALT)
                val stepChance = config.snareCatchChancePerHour / 4.0
                if (nearbyRabbit >= 0 && roll < stepChance) {
                    remainingAnimals.removeAt(nearbyRabbit)
                    placed.copy(snareArmed = false, caughtKind = AnimalKind.RABBIT)
                } else {
                    placed
                }
            } else {
                placed
            }
        }

        var nextState = state.copy(
            animals = remainingAnimals,
            placed = updatedPlaced + addedPlaced,
            effects = state.effects + addedEffects,
            nextThingSeq = seq,
        )

        // Slow finite population regrowth on whole hours.
        if (WorldClock.isHourStart(newSlot)) {
            nextState = regrowAnimals(nextState, newSlot, map, season)
        }
        return nextState
    }

    private fun regrowAnimals(state: WorldState, newSlot: Long, map: WorldMap, season: Season): WorldState {
        val config = state.config.generation.animals
        val seasonalFactor = if (season == Season.WINTER) 0.25 else 1.0
        var progress = state.animalRegrowthProgress + seasonalFactor
        if (progress < config.regrowthHoursPerAnimal) {
            return state.copy(animalRegrowthProgress = progress)
        }
        val caps = listOf(
            AnimalKind.RABBIT to config.effectiveCap(config.rabbitCap),
            AnimalKind.BIRD to config.effectiveCap(config.birdCap),
            AnimalKind.FISH to config.effectiveCap(config.fishCap),
            AnimalKind.INSECTS to config.effectiveCap(config.insectCap),
        )
        val missing = caps.firstOrNull { (kind, cap) ->
            cap > 0 && state.animals.count { it.alive && it.kind == kind } < cap &&
                !(season == Season.WINTER && kind == AnimalKind.INSECTS)
        } ?: return state.copy(animalRegrowthProgress = 0.0)

        progress -= config.regrowthHoursPerAnimal
        val kind = missing.first
        val (fresh, _, _) = spawnInitial(state.seed + newSlot, map, state.nodes, state.homeX, state.homeY, config, state.nextThingSeq)
        val template = fresh.firstOrNull { it.kind == kind } ?: return state.copy(animalRegrowthProgress = progress)
        val id = "${kind.idPrefix}_${state.nextThingSeq}"
        val spawned = template.copy(id = id, lastMovedSlot = newSlot)
        return state.copy(
            animals = state.animals + spawned,
            nextThingSeq = state.nextThingSeq + 1,
            animalRegrowthProgress = progress.coerceAtLeast(0.0),
        )
    }

    fun fleeStep(
        animal: AnimalEntity,
        fromX: Int,
        fromY: Int,
        map: WorldMap,
        allowed: Set<Terrain>,
        homeX: Int,
        homeY: Int,
        steps: Int = 1,
    ): AnimalEntity {
        var curX = animal.x
        var curY = animal.y
        repeat(steps) {
            var bestX = curX
            var bestY = curY
            var bestDist = (curX - fromX) * (curX - fromX) + (curY - fromY) * (curY - fromY)
            for (dy in -1..1) {
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = curX + dx
                    val ny = curY + dy
                    if (nx !in 2 until WORLD_SIZE - 2 || ny !in 2 until WORLD_SIZE - 2) continue
                    if (map.terrainAt(nx, ny) !in allowed) continue
                    if (max(abs(nx - homeX), abs(ny - homeY)) <= 4) continue
                    val d = (nx - fromX) * (nx - fromX) + (ny - fromY) * (ny - fromY)
                    if (d > bestDist) {
                        bestDist = d
                        bestX = nx
                        bestY = ny
                    }
                }
            }
            curX = bestX
            curY = bestY
        }
        return animal.copy(x = curX, y = curY)
    }

    private fun wanderStep(
        animal: AnimalEntity,
        seed: Long,
        slot: Long,
        index: Int,
        map: WorldMap,
        allowed: Set<Terrain>,
        homeX: Int,
        homeY: Int,
    ): AnimalEntity {
        val roll = hash01(seed, slot, index, MOVE_SALT)
        if (roll < 0.40) return animal
        val dirs = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1, -1 to -1, 1 to -1, -1 to 1, 1 to 1)
        val start = ((roll * 1000).toInt() % dirs.size)
        for (i in dirs.indices) {
            val (dx, dy) = dirs[(start + i) % dirs.size]
            val nx = animal.x + dx
            val ny = animal.y + dy
            if (nx !in 2 until WORLD_SIZE - 2 || ny !in 2 until WORLD_SIZE - 2) continue
            if (map.terrainAt(nx, ny) !in allowed) continue
            if (max(abs(nx - homeX), abs(ny - homeY)) <= 4) continue
            if (max(abs(nx - animal.homeX), abs(ny - animal.homeY)) > 10) continue
            return animal.copy(x = nx, y = ny)
        }
        return animal
    }

    private fun wanderWaterStep(
        animal: AnimalEntity,
        seed: Long,
        slot: Long,
        index: Int,
        map: WorldMap,
    ): AnimalEntity {
        val roll = hash01(seed, slot, index, MOVE_SALT)
        if (roll < 0.45) return animal
        val dirs = listOf(-1 to 0, 1 to 0, 0 to -1, 0 to 1)
        val start = ((roll * 1000).toInt() % dirs.size)
        for (i in dirs.indices) {
            val (dx, dy) = dirs[(start + i) % dirs.size]
            val nx = animal.x + dx
            val ny = animal.y + dy
            if (nx !in 2 until WORLD_SIZE - 2 || ny !in 2 until WORLD_SIZE - 2) continue
            if (map.terrainAt(nx, ny) != Terrain.WATER) continue
            if (!adjacentToShore(map, nx, ny)) continue
            return animal.copy(x = nx, y = ny)
        }
        return animal
    }

    fun adjacentToShore(map: WorldMap, x: Int, y: Int): Boolean {
        for (dy in -1..1) {
            for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val nx = x + dx
                val ny = y + dy
                if (nx in 0 until WORLD_SIZE && ny in 0 until WORLD_SIZE && map.terrainAt(nx, ny) == Terrain.SHORE) {
                    return true
                }
            }
        }
        return false
    }

    fun carcassIdFor(kind: AnimalKind): String = when (kind) {
        AnimalKind.RABBIT -> "dead_rabbit"
        AnimalKind.BIRD -> "dead_bird"
        AnimalKind.FISH -> "dead_fish"
        AnimalKind.INSECTS -> "dead_bird"
    }

    fun hash01(seed: Long, a: Long, b: Int, salt: Int): Double {
        var h = seed * 6364136223846793005L +
            a * 1442695040888963407L +
            b * -7046029254386353131L +
            salt * -4658895280553007687L
        h = (h xor (h ushr 30)) * -4658895280553007687L
        h = h xor (h ushr 27)
        h *= -7723592293110705685L
        h = h xor (h ushr 31)
        return (h ushr 11).toDouble() / (1L shl 53).toDouble()
    }
}
