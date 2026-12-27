package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon
import kotlin.math.abs
import kotlin.math.max

/**
 * Plain-words place, direction, and perception text for the resident. No raw coordinates and
 * no tile counts in resident-facing lines. Internal node ids appear only as tool argument names
 * ("its name is berry_bush_1").
 */
object PlaceText {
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
            // Close diagonal or straight one-step offset keeps its main axis.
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

    /** Look-result distance band. No tile counts: reach, 2-4, 5-9, 10-15. */
    fun distanceBand(distance: Int): String = when {
        distance <= 1 -> "at your feet"
        distance <= 4 -> "a few steps away"
        distance <= 9 -> "a short distance away"
        else -> "further away"
    }

    /** Direction and look distance for a tile offset, such as "south-east, a short distance away". */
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
        Terrain.MEADOW -> "in a meadow"
        Terrain.WOODS -> "in the woods"
        Terrain.SHORE -> "on the shore"
        Terrain.WATER -> "on the water"
        Terrain.BROKEN_BRIDGE -> "on the broken bridge"
    }

    fun terrainPhrase(state: WorldState, terrain: Terrain): String =
        state.config.generation.terrainPhrase(terrain)

    /** Relation to a tile in plain words, such as "a short walk east". */
    fun relativeTo(from: TilePos, to: TilePos): String {
        val dx = to.x - from.x
        val dy = to.y - from.y
        val distance = max(abs(dx), abs(dy))
        if (distance == 0) return "right here"
        return "${band(distance)} ${directionWord(dx, dy)}"
    }

    /** Relation of the resident to the shelter in plain words, such as "a short walk east of the shelter". */
    fun shelterRelation(state: WorldState): String {
        val dx = state.resident.x - state.homeX
        val dy = state.resident.y - state.homeY
        val distance = max(abs(dx), abs(dy))
        if (distance == 0) return "at the shelter"
        val dir = directionWord(dx, dy)
        val size = when {
            distance <= 2 -> "just"
            distance <= 3 -> "a few steps"
            distance <= 8 -> "a short walk"
            distance <= 16 -> "a walk"
            else -> "a long walk"
        }
        return "$size $dir of the shelter"
    }

    /** One-line statement of where the resident is: place type, home relation, direction. */
    fun whereYouAre(state: WorldState, map: WorldMap): List<String> {
        val resident = state.resident
        val terrain = map.terrainAt(resident.x, resident.y)
        val gen = state.config.generation
        val lines = ArrayList<String>()
        if (state.isAtHome()) {
            lines += "You are in a dry shelter ${gen.terrainPhrase(terrain)}."
        } else {
            lines += "You are ${gen.terrainPhrase(terrain)}, ${shelterRelation(state)}."
        }
        // Nearby terrain landmarks within sight.
        val radius = state.body.sightRadius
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
        val bridgeLabel = gen.terrainLabel(Terrain.BROKEN_BRIDGE)
        nearest[Terrain.WOODS]?.let { (_, pos) ->
            val where = toward(pos.x - resident.x, pos.y - resident.y)
            if (terrain == Terrain.WOODS) lines += "The $woodsLabel open out $where."
            else lines += "${woodsLabel.replaceFirstChar { it.uppercase() }} begin $where."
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
                lines += "${waterLabel.replaceFirstChar { it.uppercase() }} lies $where."
            }
        }
        nearest[Terrain.BROKEN_BRIDGE]?.let { (_, pos) ->
            val where = toward(pos.x - resident.x, pos.y - resident.y)
            lines += "The $bridgeLabel lies $where."
        }
        return lines
    }

    /** Plain-words line for one visible resource node. The name is the tool argument. */
    fun nodeLine(state: WorldState, node: ResourceNode): String {
        val dx = node.x - state.resident.x
        val dy = node.y - state.resident.y
        val distance = max(abs(dx), abs(dy))
        val gen = state.config.generation
        val nodeLabel = gen.nodeLabel(node.kind)
        val article = if (nodeLabel.firstOrNull()?.lowercaseChar() in setOf('a', 'e', 'i', 'o', 'u')) "An" else "A"
        val where = if (distance <= 1) {
            "is at your feet"
        } else {
            "${directionWord(dx, dy)}, ${distanceBand(distance)}"
        }
        return "$article $nodeLabel $where, ${gen.nodeAmountWords(node.kind, node.amount)}. Its name is ${node.id}."
    }

    fun weatherLabel(state: WorldState): String =
        state.config.phenomena.labelFor(WorldWeather.weatherAt(state))

    fun placeForJournal(state: WorldState, map: WorldMap): String =
        state.config.generation.terrainPhrase(map.terrainAt(state.resident.x, state.resident.y))
}
