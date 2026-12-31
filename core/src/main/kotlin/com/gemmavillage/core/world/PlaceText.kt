package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon
import kotlin.math.abs
import kotlin.math.max

/**
 * Plain-words place, direction, and perception text for the resident. No raw coordinates,
 * tile counts, item counts, or internal ids in resident-facing look lines.
 */
object PlaceText {
    const val START_NAME = "small hole in the rocks, dry"
    const val BRIDGE_REVEAL_TREES_DISTANCE = 8

    /** Eight-way compass direction from a tile offset. North is -y. */
    fun direction(dx: Int, dy: Int): String {
        if (dx == 0 && dy == 0) return "here"
        val ns = when {
            dy <= -2 -> "north"
            dy >= 2 -> "south"
            else -> ""
        }
        val ew = when {
            dx >= 2 -> "east"
            dx <= -2 -> "west"
            else -> ""
        }
        if (ns.isEmpty() && ew.isEmpty()) {
            return when {
                abs(dx) > abs(dy) -> if (dx > 0) "east" else "west"
                abs(dy) > abs(dx) -> if (dy > 0) "south" else "north"
                dx > 0 && dy < 0 -> "north-east"
                dx > 0 && dy > 0 -> "south-east"
                dx < 0 && dy < 0 -> "north-west"
                else -> "south-west"
            }
        }
        return when {
            ns.isNotEmpty() && ew.isNotEmpty() -> "$ns-$ew"
            ns.isNotEmpty() -> ns
            else -> ew
        }
    }

    /** Short direction word for a tile offset. */
    fun directionWord(dx: Int, dy: Int): String {
        if (dx == 0 && dy == 0) return "here"
        val ns = when {
            dy < 0 -> "north"
            dy > 0 -> "south"
            else -> ""
        }
        val ew = when {
            dx < 0 -> "west"
            dx > 0 -> "east"
            else -> ""
        }
        return when {
            ns.isNotEmpty() && ew.isNotEmpty() -> "$ns-$ew"
            ns.isNotEmpty() -> ns
            else -> ew
        }
    }

    private fun band(distance: Int): String = when {
        distance <= 0 -> "right here"
        distance == 1 -> "at your feet"
        distance <= 3 -> "a few steps"
        distance <= 8 -> "a short walk"
        distance <= 16 -> "a walk"
        else -> "a long walk"
    }

    /** Look-result distance band. No tile counts: reach, 2-4, 5-9, 10+. */
    fun distanceBand(distance: Int): String = when {
        distance <= 1 -> "at your feet"
        distance <= 4 -> "a few steps away"
        distance <= 9 -> "a short distance away"
        else -> "further away"
    }

    /** Direction and look distance for a tile offset. */
    fun lookRelation(dx: Int, dy: Int): String {
        val distance = max(abs(dx), abs(dy))
        if (distance <= 1) return "at your feet"
        return "${directionWord(dx, dy)}, ${distanceBand(distance)}"
    }

    private fun toward(dx: Int, dy: Int): String {
        val relation = lookRelation(dx, dy)
        return if (relation == "at your feet") relation else "to the $relation"
    }

    fun terrainPhrase(terrain: Terrain): String = when (terrain) {
        Terrain.MEADOW -> "in a large open grassy area"
        Terrain.WOODS -> "in the dense patch of trees"
        Terrain.SHORE -> "on the sandy area near water edge"
        Terrain.WATER -> "on the water"
        Terrain.STREAM -> "in the stream"
        Terrain.PATH -> "on the worn ground"
        Terrain.CLIFF -> "on the sheer large rocks"
        Terrain.VANTAGE -> "on the upper rocks"
        Terrain.ROCK_HOLE -> "in the small hole in the rocks, dry"
        Terrain.BROKEN_BRIDGE -> "on the platform above the water, missing middle"
    }

    fun terrainPhrase(state: WorldState, terrain: Terrain): String =
        state.config.generation.terrainPhrase(terrain)

    fun relativeTo(from: TilePos, to: TilePos): String {
        val dx = to.x - from.x
        val dy = to.y - from.y
        val distance = max(abs(dx), abs(dy))
        if (distance == 0) return "right here"
        return "${band(distance)} ${directionWord(dx, dy)}"
    }

    fun startRelation(state: WorldState): String {
        val dx = state.resident.x - state.homeX
        val dy = state.resident.y - state.homeY
        val distance = max(abs(dx), abs(dy))
        if (distance == 0) return "at the $START_NAME"
        val dir = directionWord(dx, dy)
        val size = when {
            distance <= 2 -> "just"
            distance <= 3 -> "a few steps"
            distance <= 8 -> "a short walk"
            distance <= 16 -> "a walk"
            else -> "a long walk"
        }
        return "$size $dir of the $START_NAME"
    }

    /** Legacy internal name kept for callers; text now always names the start hole. */
    fun shelterRelation(state: WorldState): String = startRelation(state)

    /** True when trees hide the broken platform from this spot. */
    fun bridgeRevealed(state: WorldState, map: WorldMap): Boolean {
        val rx = state.resident.x
        val ry = state.resident.y
        val limit = BRIDGE_REVEAL_TREES_DISTANCE
        for (dy in -limit..limit) {
            for (dx in -limit..limit) {
                val nx = rx + dx
                val ny = ry + dy
                if (nx !in 0 until WORLD_SIZE || ny !in 0 until WORLD_SIZE) continue
                if (map.terrainAt(nx, ny) == Terrain.WOODS) return true
            }
        }
        return false
    }

    /** One-line statement of where the resident is: place type, start relation, landmarks. */
    fun whereYouAre(state: WorldState, map: WorldMap): List<String> {
        val resident = state.resident
        val terrain = map.terrainAt(resident.x, resident.y)
        val gen = state.config.generation
        val lines = ArrayList<String>()
        if (state.isAtHome()) {
            lines += "You are in the $START_NAME."
        } else {
            lines += "You are ${gen.terrainPhrase(terrain)}, ${startRelation(state)}."
        }
        val radius = WorldGenerator.sightRadius(state, map)
        val nearest = LinkedHashMap<Terrain, Pair<Int, TilePos>>()
        for (dy in -radius..radius) {
            for (dx in -radius..radius) {
                if (dx * dx + dy * dy > radius * radius) continue
                val nx = resident.x + dx
                val ny = resident.y + dy
                if (nx !in 0 until WORLD_SIZE || ny !in 0 until WORLD_SIZE) continue
                val t = map.terrainAt(nx, ny)
                if (t == terrain) continue
                val dist = dx * dx + dy * dy
                val previous = nearest[t]
                if (previous == null || dist < previous.first) nearest[t] = dist to TilePos(nx, ny)
            }
        }
        val woodsLabel = gen.terrainLabel(Terrain.WOODS)
        val shoreLabel = gen.terrainLabel(Terrain.SHORE)
        val waterLabel = gen.terrainLabel(Terrain.WATER)
        val streamLabel = gen.terrainLabel(Terrain.STREAM)
        val meadowLabel = gen.terrainLabel(Terrain.MEADOW)
        val pathLabel = gen.terrainLabel(Terrain.PATH)
        val cliffLabel = gen.terrainLabel(Terrain.CLIFF)
        val vantageLabel = gen.terrainLabel(Terrain.VANTAGE)
        val holeLabel = gen.terrainLabel(Terrain.ROCK_HOLE)
        val bridgeLabel = gen.terrainLabel(Terrain.BROKEN_BRIDGE)
        nearest[Terrain.WOODS]?.let { (_, pos) ->
            val where = toward(pos.x - resident.x, pos.y - resident.y)
            if (terrain == Terrain.WOODS) lines += "The $woodsLabel open out $where."
            else lines += "The $woodsLabel begin $where."
        }
        nearest[Terrain.SHORE]?.let { (_, pos) ->
            if (terrain != Terrain.SHORE) {
                val where = toward(pos.x - resident.x, pos.y - resident.y)
                lines += "The $shoreLabel lies $where."
            }
        }
        nearest[Terrain.WATER]?.let { (_, pos) ->
            if (terrain != Terrain.SHORE && terrain != Terrain.WATER) {
                val where = toward(pos.x - resident.x, pos.y - resident.y)
                lines += "The $waterLabel lies $where."
            }
        }
        nearest[Terrain.STREAM]?.let { (_, pos) ->
            if (terrain != Terrain.STREAM) {
                val where = toward(pos.x - resident.x, pos.y - resident.y)
                lines += "The $streamLabel flows $where."
            }
        }
        nearest[Terrain.MEADOW]?.let { (_, pos) ->
            if (terrain != Terrain.MEADOW) {
                val where = toward(pos.x - resident.x, pos.y - resident.y)
                lines += "The $meadowLabel lies $where."
            }
        }
        nearest[Terrain.PATH]?.let { (_, pos) ->
            if (terrain != Terrain.PATH) {
                val where = toward(pos.x - resident.x, pos.y - resident.y)
                lines += "The $pathLabel runs $where."
            }
        }
        nearest[Terrain.CLIFF]?.let { (_, pos) ->
            if (terrain != Terrain.CLIFF && terrain != Terrain.VANTAGE) {
                val where = toward(pos.x - resident.x, pos.y - resident.y)
                lines += "The $cliffLabel rise $where."
            }
        }
        nearest[Terrain.VANTAGE]?.let { (_, pos) ->
            if (terrain != Terrain.VANTAGE) {
                val where = toward(pos.x - resident.x, pos.y - resident.y)
                lines += "The $vantageLabel rise $where."
            }
        }
        nearest[Terrain.ROCK_HOLE]?.let { (_, pos) ->
            if (terrain != Terrain.ROCK_HOLE && !state.isAtHome()) {
                val where = toward(pos.x - resident.x, pos.y - resident.y)
                lines += "The $holeLabel lies $where."
            }
        }
        nearest[Terrain.BROKEN_BRIDGE]?.let { (_, pos) ->
            if (bridgeRevealed(state, map)) {
                val where = toward(pos.x - resident.x, pos.y - resident.y)
                lines += "The $bridgeLabel lies $where."
            }
        }
        return lines
    }

    private fun article(label: String): String =
        if (label.firstOrNull()?.lowercaseChar() in setOf('a', 'e', 'i', 'o', 'u')) "An" else "A"

    /** Plain-words line for one visible resource node. No counts and no internal id. */
    fun nodeLine(state: WorldState, node: ResourceNode): String {
        val dx = node.x - state.resident.x
        val dy = node.y - state.resident.y
        val gen = state.config.generation
        val label = gen.nodeLabel(node.kind)
        val where = lookRelation(dx, dy)
        if (label.endsWith("s")) return "${label.replaceFirstChar { it.uppercase() }} $where."
        return "${article(label)} $label $where."
    }

    /** Plain-words line for a placed thing. */
    fun placedName(state: WorldState, placed: PlacedThing): String {
        val gen = state.config.generation
        return when (placed.kind) {
            PlacedKind.FIRE -> "fire"
            PlacedKind.PLATFORM -> "platform"
            PlacedKind.SHELTER_IMPROVEMENT -> "small hole in the rocks"
            PlacedKind.PLANTED_SEEDS -> if (placed.growthStage >= gen.economy.seedGrowthStages - 1) "grown plant" else "planted seeds"
            PlacedKind.BURIED_ITEM -> "buried ${gen.itemLabel(placed.itemId.orEmpty())}"
            PlacedKind.GROUND_ITEM -> gen.itemLabel(placed.itemId.orEmpty())
            PlacedKind.BURROW -> "burrow"
            PlacedKind.SNARE -> gen.itemLabel("snare")
        }
    }

    fun placedLine(state: WorldState, placed: PlacedThing): String {
        val dx = placed.x - state.resident.x
        val dy = placed.y - state.resident.y
        val gen = state.config.generation
        val label = placedName(state, placed)
        val where = lookRelation(dx, dy)
        val descriptor = when (placed.kind) {
            PlacedKind.FIRE -> if (placed.burnRounds > 0) "A fire burns" else "The remains of a fire lie"
            PlacedKind.PLATFORM -> "A low platform rests"
            PlacedKind.SHELTER_IMPROVEMENT -> "The small hole in the rocks looks sturdier"
            PlacedKind.PLANTED_SEEDS -> if (placed.growthStage >= gen.economy.seedGrowthStages - 1) {
                "A full leafy plant with berries grows"
            } else {
                "Planted seeds lie"
            }
            PlacedKind.BURIED_ITEM -> "Something is buried"
            PlacedKind.GROUND_ITEM -> "${article(label)} $label"
            PlacedKind.BURROW -> "A small burrow opens in the earth"
            PlacedKind.SNARE -> if (placed.caughtKind != null) {
                "${article(label)} $label holds a dead ${placed.caughtKind.label}"
            } else {
                "${article(label)} $label rests"
            }
        }
        return when (placed.kind) {
            PlacedKind.SHELTER_IMPROVEMENT -> "$descriptor."
            else -> "$descriptor $where."
        }
    }

    /** Plain-words line for another visible resident. No name until known/introduced. */
    fun residentLine(state: WorldState, other: ResidentState): String {
        val dx = other.x - state.resident.x
        val dy = other.y - state.resident.y
        val where = lookRelation(dx, dy)
        val known = other.id in state.resident.knownResidents
        return if (known) {
            "${other.name} stands $where."
        } else {
            "Another resident stands $where."
        }
    }

    /** Plain-words line for one visible animal, using distance bands and no internal id. */
    fun animalLine(state: WorldState, animal: AnimalEntity): String {
        val dx = animal.x - state.resident.x
        val dy = animal.y - state.resident.y
        val where = lookRelation(dx, dy)
        return when (animal.kind) {
            AnimalKind.RABBIT -> "A rabbit grazes $where."
            AnimalKind.BIRD -> "A bird moves $where."
            AnimalKind.FISH -> "A fish moves in the water $where."
            AnimalKind.INSECTS -> "Small insects hum $where."
        }
    }

    fun weatherLabel(state: WorldState): String =
        state.config.phenomena.labelFor(WorldWeather.weatherAt(state))

    fun placeForJournal(state: WorldState, map: WorldMap): String =
        state.config.generation.terrainPhrase(map.terrainAt(state.resident.x, state.resident.y))
}
