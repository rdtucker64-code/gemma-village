package com.gemmavillage.core.world

import com.gemmavillage.core.config.ItemSize
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/** A resolved walk destination. */
data class WalkTarget(
    val pos: TilePos,
    val label: String,
    val direction: Boolean = false,
    /** Plain physics line when a known direction or landmark cannot be entered. */
    val blocked: String? = null,
)

/** Resolved resident-visible thing, either a source node or a placed thing. */
data class ThingRef(
    val node: ResourceNode? = null,
    val placed: PlacedThing? = null,
) {
    val x: Int get() = node?.x ?: placed!!.x
    val y: Int get() = node?.y ?: placed!!.y
    val pos: TilePos get() = TilePos(x, y)
    val id: String get() = node?.id ?: placed!!.id
    val isNode: Boolean get() = node != null
}

/**
 * Resolves plain resident-facing names to the nearest matching thing, and resolves compass
 * directions and landmarks for walking. Internal ids work only as hidden input aliases and
 * never appear in output.
 */
object ThingResolver {
    private val NODE_ALIASES: Map<NodeKind, List<String>> = mapOf(
        NodeKind.BERRY_BUSH to listOf("bush", "bushes", "berry bush", "berry bushes", "berries", "berry"),
        NodeKind.DEAD_BRANCH to listOf("pile of wood", "wood pile", "piles of wood", "dead branch", "dead branches", "branches", "branch", "fallen sticks", "stick pile"),
        NodeKind.FIBER_PLANT to listOf("fiber plant", "fiber plants", "fibre plant", "fibre plants", "fiber", "fibre"),
        NodeKind.LOOSE_STONE to listOf("loose stone", "loose stones", "pebbles", "pebble"),
        NodeKind.SEED_HEADS to listOf("seed heads", "seed head", "seeds", "seed"),
        NodeKind.ROCK to listOf("rock", "rocks", "stone", "stones"),
        NodeKind.FALLEN_LOG to listOf("fallen log", "fallen logs", "log", "logs"),
        NodeKind.BOULDER to listOf("boulder", "boulders", "large rock", "large stone"),
        NodeKind.STANDING_TREE to listOf("standing tree", "standing trees", "tree", "trees"),
    )

    private val DIRECTIONS: Map<String, Pair<Int, Int>> = mapOf(
        "north" to (0 to -1), "n" to (0 to -1),
        "south" to (0 to 1), "s" to (0 to 1),
        "east" to (1 to 0), "e" to (1 to 0),
        "west" to (-1 to 0), "w" to (-1 to 0),
        "north-east" to (1 to -1), "northeast" to (1 to -1), "ne" to (1 to -1),
        "north-west" to (-1 to -1), "northwest" to (-1 to -1), "nw" to (-1 to -1),
        "south-east" to (1 to 1), "southeast" to (1 to 1), "se" to (1 to 1),
        "south-west" to (-1 to 1), "southwest" to (-1 to 1), "sw" to (-1 to 1),
    )

    private fun clean(raw: String): String =
        raw.trim().lowercase(Locale.US).removePrefix("the ").removePrefix("a ").removePrefix("an ").trim()

    fun matchesNodeLabel(state: WorldState, kind: NodeKind, raw: String): Boolean {
        val gen = state.config.generation
        val labels = buildList {
            add(gen.nodeLabel(kind))
            add(kind.label)
            addAll(NODE_ALIASES[kind].orEmpty())
        }.map { it.lowercase(Locale.US) }
        return raw in labels || raw.replace("_", " ") in labels
    }

    fun matchesPlacedLabel(state: WorldState, placed: PlacedThing, raw: String): Boolean {
        val gen = state.config.generation
        val base = clean(raw)
        return when (placed.kind) {
            PlacedKind.FIRE -> base in setOf("fire", "burning fire", "campfire")
            PlacedKind.PLATFORM -> base in setOf("platform", "flat platform", "low platform")
            PlacedKind.SHELTER_IMPROVEMENT -> base in setOf("shelter improvement", "improvement")
            PlacedKind.PLANTED_SEEDS -> base in setOf("planted seeds", "seeds", "plant", "shoot", "seedling")
            PlacedKind.BURIED_ITEM -> {
                val itemLabel = gen.itemLabel(placed.itemId.orEmpty()).lowercase(Locale.US)
                base in setOf("buried $itemLabel", itemLabel, "buried item")
            }
            PlacedKind.GROUND_ITEM -> {
                val itemId = placed.itemId.orEmpty()
                base in ItemCatalog.aliasesFor(itemId, gen.itemLabel(itemId))
            }
        }
    }

    /** True when a placed twisted-fiber stack exists at or next to the resident (one tile). */
    fun placedFiberHere(state: WorldState, x: Int = state.resident.x, y: Int = state.resident.y): PlacedThing? =
        state.placed
            .filter { it.kind == PlacedKind.GROUND_ITEM && it.itemId == "twisted_fiber" && it.count > 0 }
            .filter { max(abs(it.x - x), abs(it.y - y)) <= state.body.takeReachTiles }
            .minByOrNull { max(abs(it.x - x), abs(it.y - y)) }

    fun smokingFiberHere(state: WorldState, x: Int = state.resident.x, y: Int = state.resident.y): PlacedThing? {
        val fiber = placedFiberHere(state, x, y) ?: return null
        val smoke = state.effects.any { it.kind == EffectKind.SMOKE && it.roundsLeft > 0 && it.anchorId == fiber.id }
        return if (smoke) fiber else null
    }

    /**
     * Resolve one named thing. Internal ids require a prior perception entry when [requirePerceivedId]
     * is true. Plain labels resolve to the nearest live match.
     */
    fun find(state: WorldState, raw: String, requirePerceivedId: Boolean = false, maxDistance: Int? = null): ThingRef? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase(Locale.US)
        val clean = clean(text)
        val perceived = state.resident.perception?.nodes.orEmpty()
        val resident = state.resident
        fun distance(t: ThingRef) = max(abs(t.x - resident.x), abs(t.y - resident.y))

        // Exact internal id: only a hidden input alias, and only when perceived if required.
        val exactNode = state.nodes.firstOrNull { it.id.equals(text, ignoreCase = true) }
        if (exactNode != null) {
            val allowed = if (requirePerceivedId) perceived.any { it.id == exactNode.id } else true
            if (allowed) return ThingRef(node = exactNode).also { if (maxDistance != null && distance(it) > maxDistance) return null }
        }
        val exactPlaced = state.placed.firstOrNull { it.id.equals(text, ignoreCase = true) }
        if (exactPlaced != null) {
            return ThingRef(placed = exactPlaced).also { if (maxDistance != null && distance(it) > maxDistance) return null }
        }
        // "berry bush 2" style index, hidden alias for old scripts.
        val indexed = Regex("^([a-z_ ]+?)\\s+(\\d+)$").matchEntire(lower)
        if (indexed != null) {
            val prefix = indexed.groupValues[1].trim().replace(' ', '_')
            val kind = NodeKind.byIdPrefix(prefix) ?: NodeKind.entries.firstOrNull { kind ->
                matchesNodeLabel(state, kind, clean(indexed.groupValues[1]))
            }
            if (kind != null) {
                val id = "${kind.idPrefix}_${indexed.groupValues[2]}"
                state.nodes.firstOrNull { it.id == id }?.let { node ->
                    if (!requirePerceivedId || perceived.any { it.id == node.id }) return ThingRef(node = node)
                }
            }
        }

        // Plain names: nearest node of any matching kind.
        val nodeMatches = state.nodes.filter { node -> matchesNodeLabel(state, node.kind, clean) }
        val placedMatches = state.placed.filter { placed -> matchesPlacedLabel(state, placed, text) }
        val candidates = nodeMatches.map { ThingRef(node = it) } + placedMatches.map { ThingRef(placed = it) }
        val within = if (maxDistance == null) candidates else candidates.filter { distance(it) <= maxDistance }
        return within.minWithOrNull(compareBy<ThingRef> { distance(it) }.thenBy { if (it.node?.amount == 0) 1 else 0 }.thenBy { it.id })
    }

    /** Walking resolution: directions, landmarks, and plain thing names. */
    fun resolveWalk(state: WorldState, raw: String): WalkTarget? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase(Locale.US)
        val clean = clean(text)
        val gen = state.config.generation
        val map = WorldRules.mapOf(state)
        val from = state.resident.pos

        // Shelter and old home alias.
        if (clean in setOf("home", "shelter", "dry shelter", "home shelter", "my home")) {
            return WalkTarget(state.home, "the shelter")
        }
        // Compass directions.
        DIRECTIONS[lower]?.let { (dx, dy) ->
            val steps = state.body.walkTilesPerTurn.coerceAtLeast(1)
            var last = from
            for (i in 1..steps) {
                val nx = last.x + dx
                val ny = last.y + dy
                if (!map.isWalkable(nx, ny)) break
                last = TilePos(nx, ny)
            }
            if (last == from) {
                return WalkTarget(from, directionLabel(lower), direction = true, blocked = "The way ${directionLabel(lower)} is blocked.")
            }
            return WalkTarget(last, directionLabel(lower), direction = true)
        }
        // Terrain and landmark names, including configured labels.
        val landmark = landmarkTarget(state, map, clean)
        if (landmark != null) return landmark

        // Internal node ids are hidden aliases and need a prior look.
        val exactId = state.nodes.firstOrNull { it.id.equals(text, ignoreCase = true) }
        if (exactId != null) {
            val seen = state.resident.perception?.nodes.orEmpty().any { it.id == exactId.id }
            if (!seen) return null
            return WalkTarget(exactId.pos, "the ${gen.nodeLabel(exactId.kind)}")
        }
        // Plain thing names: visible or nearest known plain match.
        val thing = find(state, text, requirePerceivedId = false)
        if (thing != null) {
            val label = when {
                thing.node != null -> "the ${gen.nodeLabel(thing.node.kind)}"
                thing.placed != null -> "the ${PlaceText.placedName(state, thing.placed)}"
                else -> "it"
            }
            return WalkTarget(thing.pos, label)
        }
        return null
    }

    private fun directionLabel(lower: String): String = when (lower) {
        "n" -> "north"
        "s" -> "south"
        "e" -> "east"
        "w" -> "west"
        "ne", "northeast" -> "north-east"
        "nw", "northwest" -> "north-west"
        "se", "southeast" -> "south-east"
        "sw", "southwest" -> "south-west"
        else -> lower
    }

    private fun landmarkTarget(state: WorldState, map: WorldMap, clean: String): WalkTarget? {
        val gen = state.config.generation
        val terrainLabels = Terrain.entries.associate { terrain ->
            terrain to gen.terrainLabel(terrain).lowercase(Locale.US)
        }
        val from = state.resident.pos
        val reach = state.body.takeReachTiles

        fun bankTarget(label: String, blocked: String, predicate: (Int, Int) -> Boolean, near: (Int, Int) -> Boolean): WalkTarget? {
            val bank = nearestReachable(map, from) { x, y -> predicate(x, y) } ?: return null
            return WalkTarget(bank, label, blocked = if (isAdjacent(bank, near, reach + 1, map)) null else blocked)
        }
        val woods = terrainLabels[Terrain.WOODS]!!
        val meadow = terrainLabels[Terrain.MEADOW]!!
        val shore = terrainLabels[Terrain.SHORE]!!
        val water = terrainLabels[Terrain.WATER]!!
        val bridge = terrainLabels[Terrain.BROKEN_BRIDGE]!!
        return when {
            clean == "woods" || clean == "wood" || clean == woods || clean == "forest" || clean == "trees" -> {
                val target = nearestReachable(map, from) { x, y -> map.terrainAt(x, y) == Terrain.WOODS } ?: return null
                WalkTarget(target, "the $woods")
            }
            clean == "meadow" || clean == meadow || clean == "clearing" || clean == "grass" -> {
                val target = nearestReachable(map, from) { x, y -> map.terrainAt(x, y) == Terrain.MEADOW && TilePos(x, y) != from }
                    ?: nearestReachable(map, from) { x, y -> map.terrainAt(x, y) == Terrain.MEADOW } ?: return null
                WalkTarget(target, "the $meadow")
            }
            clean == "shore" || clean == shore || clean == "beach" || clean == "bank" -> {
                val target = nearestReachable(map, from) { x, y -> map.terrainAt(x, y) == Terrain.SHORE } ?: return null
                WalkTarget(target, "the $shore")
            }
            clean == "stream" || clean == "water" || clean == water || clean == "river" || clean == "lake" -> {
                val target = nearestReachable(map, from) { x, y -> adjacentTo(map, x, y) { t -> t == Terrain.WATER } } ?: return null
                WalkTarget(target, "the $water", blocked = null)
            }
            clean == "broken bridge" || clean == "bridge" || clean == bridge -> {
                val target = nearestReachable(map, from) { x, y -> adjacentTo(map, x, y) { t -> t == Terrain.BROKEN_BRIDGE } } ?: return null
                WalkTarget(target, "the $bridge")
            }
            else -> null
        }
    }

    private fun adjacentTo(map: WorldMap, x: Int, y: Int, predicate: (Terrain) -> Boolean): Boolean {
        for ((dx, dy) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
            val nx = x + dx
            val ny = y + dy
            if (nx !in 0 until WORLD_SIZE || ny !in 0 until WORLD_SIZE) continue
            if (predicate(map.terrainAt(nx, ny))) return true
        }
        return false
    }

    private fun isAdjacent(pos: TilePos, near: (Int, Int) -> Boolean, radius: Int, map: WorldMap): Boolean {
        for (dy in -radius..radius) for (dx in -radius..radius) {
            if (near(pos.x + dx, pos.y + dy)) return true
        }
        return false
    }

    /** Breadth-first search from [from] for the nearest reachable tile matching [predicate]. */
    private fun nearestReachable(map: WorldMap, from: TilePos, predicate: (Int, Int) -> Boolean): TilePos? {
        val seen = BooleanArray(WORLD_SIZE * WORLD_SIZE)
        val queue = ArrayDeque<TilePos>()
        seen[from.y * WORLD_SIZE + from.x] = true
        queue.add(from)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (predicate(cur.x, cur.y)) return cur
            for ((dx, dy) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                val nx = cur.x + dx
                val ny = cur.y + dy
                if (nx !in 0 until WORLD_SIZE || ny !in 0 until WORLD_SIZE) continue
                val idx = ny * WORLD_SIZE + nx
                if (seen[idx] || !map.isWalkable(nx, ny)) continue
                seen[idx] = true
                queue.add(TilePos(nx, ny))
            }
        }
        return null
    }

    /** Plain physical detail for examine. No counts, ids, or purpose hints. */
    fun examineLine(state: WorldState, raw: String): String? {
        val ref = find(state, raw, requirePerceivedId = false, maxDistance = state.body.sightRadius) ?: return null
        val node = ref.node
        if (node != null) {
            val gen = state.config.generation
            val label = gen.nodeLabel(node.kind)
            return when (node.kind) {
                NodeKind.BERRY_BUSH -> if (node.amount > 0) "The $label has red berries on it." else "The $label has no berries on it."
                NodeKind.DEAD_BRANCH -> "The $label is a heap of dry fallen sticks."
                NodeKind.FIBER_PLANT -> if (node.amount > 0) "The $label has long dry stems." else "The $label is picked clean."
                NodeKind.LOOSE_STONE -> "The $label is small and rough."
                NodeKind.SEED_HEADS -> if (node.amount > 0) "The $label carry small dry seeds." else "The $label are bare."
                NodeKind.ROCK -> "The rock is rough and grey."
                NodeKind.FALLEN_LOG -> "The fallen log is rough-barked and solid."
                NodeKind.BOULDER -> "The boulder is large and heavy, with rough faces."
                NodeKind.STANDING_TREE -> "The standing tree is tall with rough bark."
            }
        }
        val placed = ref.placed ?: return null
        return when (placed.kind) {
            PlacedKind.FIRE -> if (placed.burnRounds > 0) "Flames move over the fuel." else "The fire has gone out."
            PlacedKind.PLATFORM -> "The platform is low and level."
            PlacedKind.SHELTER_IMPROVEMENT -> "The shelter looks sturdier."
            PlacedKind.PLANTED_SEEDS -> seedStageLine(placed)
            PlacedKind.BURIED_ITEM -> "The ground is loose here, with something just under the surface."
            PlacedKind.GROUND_ITEM -> when (placed.itemId) {
                "twisted_fiber" -> {
                    val smoke = state.effects.any { it.kind == EffectKind.SMOKE && it.roundsLeft > 0 && it.anchorId == placed.id }
                    if (smoke) "A thin thread of smoke rises from the fiber." else "A knot of twisted fiber lies here."
                }
                "burning_stick" -> "The end of the stick glows." 
                else -> "The ${state.config.generation.itemLabel(placed.itemId.orEmpty())} is coarse and solid."
            }
        }
    }

    fun seedStageLine(placed: PlacedThing): String = when (placed.growthStage.coerceAtLeast(0)) {
        0 -> "A little broken soil lies here; a shoot is just showing."
        1 -> "A small green shoot stands here."
        2 -> "A young plant stands here with a few leaves."
        else -> "The plant is full grown and thick with leaves."
    }
}
