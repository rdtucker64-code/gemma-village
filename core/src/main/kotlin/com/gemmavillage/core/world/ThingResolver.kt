package com.gemmavillage.core.world

import com.gemmavillage.core.config.ExamineTexts
import com.gemmavillage.core.config.ItemSize
import com.gemmavillage.core.config.Phenomenon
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

/** Result of one examine call. [tooFar] means the thing is named but out of examine range. */
data class ExamineResult(val text: String, val node: ResourceNode? = null, val tooFar: Boolean = false)

/**
 * Resolves plain resident-facing names to the nearest matching thing, and resolves compass
 * directions and landmarks for walking. Internal ids work only as hidden input aliases and
 * never appear in output.
 */
object ThingResolver {
    private val NODE_ALIASES: Map<NodeKind, List<String>> = mapOf(
        NodeKind.BERRY_BUSH to listOf("bush", "bushes", "berry bush", "berry bushes", "berries", "berry"),
        NodeKind.DEAD_BRANCH to listOf("fallen stick", "fallen sticks", "stick", "sticks"),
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

    /** Examine range includes at feet and the few-steps band (distance 4 or less). */
    const val EXAMINE_RANGE = 4

    private val DISTANCE_SUFFIX = Regex(
        "(?:[,\\s]+)(?:at your feet|right here|a few steps away|a short distance away|further away|" +
            "a few steps|a short walk away|a walk away|a long walk away)[.!?]*$",
        RegexOption.IGNORE_CASE,
    )

    private val DIRECTION_SUFFIX = Regex(
        "(?:[,\\s]+)(?:to\\s+the\\s+)?(?:north[-\\s]?east|north[-\\s]?west|south[-\\s]?east|south[-\\s]?west|" +
            "north|south|east|west|ne|nw|se|sw)[.!?]*$",
        RegexOption.IGNORE_CASE,
    )

    private val IN_EARTH_SUFFIX = Regex("(?:[,\\s]+)in\\s+the\\s+earth[.!?]*$", RegexOption.IGNORE_CASE)

    private val DIRECTION_TOKEN = Regex(
        "\\b(north[-\\s]?east|north[-\\s]?west|south[-\\s]?east|south[-\\s]?west|" +
            "north|south|east|west|ne|nw|se|sw)\\b",
        RegexOption.IGNORE_CASE,
    )

    private val COMPASS = mapOf(
        "north" to (0 to -1), "n" to (0 to -1),
        "south" to (0 to 1), "s" to (0 to 1),
        "east" to (1 to 0), "e" to (1 to 0),
        "west" to (-1 to 0), "w" to (-1 to 0),
        "north-east" to (1 to -1), "northeast" to (1 to -1), "ne" to (1 to -1),
        "north-west" to (-1 to -1), "northwest" to (-1 to -1), "nw" to (-1 to -1),
        "south-east" to (1 to 1), "southeast" to (1 to 1), "se" to (1 to 1),
        "south-west" to (-1 to 1), "southwest" to (-1 to 1), "sw" to (-1 to 1),
    )

    /** Direction word present in a perception phrase, used to pick one of several things. */
    private fun directionHint(raw: String): Pair<Int, Int>? {
        val found = DIRECTION_TOKEN.findAll(raw.lowercase(Locale.US)).lastOrNull() ?: return null
        val key = found.value.replace(' ', '-').replace("northeast", "north-east").replace("northwest", "north-west")
            .replace("southeast", "south-east").replace("southwest", "south-west")
        return COMPASS[key]
    }

    private fun matchesDirection(dx: Int, dy: Int, hint: Pair<Int, Int>): Boolean {
        val (hx, hy) = hint
        return when {
            hx != 0 && hy != 0 -> dx * hx > 0 && dy * hy > 0
            hx != 0 -> dx * hx > 0 && abs(dx) >= abs(dy)
            else -> dy * hy > 0 && abs(dy) >= abs(dx)
        }
    }

    /**
     * Strip the distance and direction suffixes that perception writes after a thing name,
     * such as "at your feet", "east, a few steps away", or "north, further away".
     * Perception language is always valid input language.
     */
    fun stripRelation(raw: String): String {
        var text = raw.trim().trimEnd('.', '!', '?', ',').trim()
        if (text.isEmpty()) return raw.trim()
        var changed = true
        while (changed) {
            changed = false
            for (regex in listOf(DISTANCE_SUFFIX, DIRECTION_SUFFIX, IN_EARTH_SUFFIX)) {
                val match = regex.find(text) ?: continue
                val rest = text.substring(0, match.range.first).trimEnd(',', ' ', '.', '!', '?').trim()
                if (rest.isNotEmpty() && rest != text) {
                    text = rest
                    changed = true
                }
            }
        }
        return text.ifEmpty { raw.trim() }
    }

    private fun clean(raw: String): String =
        stripRelation(raw).trim().lowercase(Locale.US)
            .removePrefix("the ").removePrefix("a ").removePrefix("an ").trim()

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
            PlacedKind.PLANTED_SEEDS -> base in setOf("planted seeds", "seeds", "plant", "shoot", "seedling", "grown plant", "leafy plant")
            PlacedKind.BURIED_ITEM -> {
                val itemLabel = gen.itemLabel(placed.itemId.orEmpty()).lowercase(Locale.US)
                base in setOf("buried $itemLabel", itemLabel, "buried item")
            }
            PlacedKind.GROUND_ITEM -> {
                val itemId = placed.itemId.orEmpty()
                base in ItemCatalog.aliasesFor(itemId, gen.itemLabel(itemId))
            }
            PlacedKind.BURROW -> base in setOf(
                "burrow", "small burrow", "rabbit burrow", "hole", "burrow opening", "burrow openings",
                "small burrow opening", "small burrow openings",
            )
            PlacedKind.SNARE -> base in ItemCatalog.aliasesFor("snare", gen.itemLabel("snare"))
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
        val text = stripRelation(raw).trim()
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

        // Plain names: nearest node or placed thing of any matching kind. A direction word in
        // the perception phrase picks the matching one in that direction.
        val nodeMatches = state.nodes.filter { node -> matchesNodeLabel(state, node.kind, clean) }
        val placedMatches = state.placed.filter { placed -> matchesPlacedLabel(state, placed, text) }
        val candidates = nodeMatches.map { ThingRef(node = it) } + placedMatches.map { ThingRef(placed = it) }
        val hint = directionHint(raw)
        val directed = if (hint == null) candidates else candidates.filter {
            matchesDirection(it.x - resident.x, it.y - resident.y, hint)
        }
        val pool = if (hint != null && directed.isNotEmpty()) directed else candidates
        val within = if (maxDistance == null) pool else pool.filter { distance(it) <= maxDistance }
        return within.minWithOrNull(compareBy<ThingRef> { distance(it) }.thenBy { if (it.node?.amount == 0) 1 else 0 }.thenBy { it.id })
    }

    /** Walking resolution: directions, landmarks, and plain thing names. */
    fun resolveWalk(state: WorldState, raw: String): WalkTarget? {
        val text = stripRelation(raw).trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase(Locale.US)
        val clean = clean(text)
        val gen = state.config.generation
        val map = WorldRules.mapOf(state)
        val from = state.resident.pos

        // The dry start hole, with old internal input aliases kept hidden.
        if (clean in setOf(
                "home", "shelter", "dry shelter", "home shelter", "my home",
                "small hole", "small hole in the rocks", "small hole in the rocks, dry", "small hole in the rocks dry",
                gen.terrainLabel(Terrain.ROCK_HOLE).lowercase(Locale.US),
            )) {
            return WalkTarget(state.home, "the ${PlaceText.START_NAME}")
        }
        // Compass directions walk one sight radius.
        DIRECTIONS[lower]?.let { (dx, dy) ->
            val steps = WorldGenerator.sightRadius(state, map).coerceAtLeast(1)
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
        // Plain thing names: visible or nearest known plain match. Keep the raw phrase so a
        // direction word picks the matching thing.
        val thing = find(state, raw, requirePerceivedId = false)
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
        val stream = terrainLabels[Terrain.STREAM]!!
        val path = terrainLabels[Terrain.PATH]!!
        val cliff = terrainLabels[Terrain.CLIFF]!!
        val vantage = terrainLabels[Terrain.VANTAGE]!!
        val hole = terrainLabels[Terrain.ROCK_HOLE]!!
        val bridge = terrainLabels[Terrain.BROKEN_BRIDGE]!!
        return when {
            clean == "woods" || clean == "wood" || clean == woods || clean == "forest" || clean == "trees" -> {
                val target = nearestReachable(map, from) { x, y -> map.terrainAt(x, y) == Terrain.WOODS } ?: return null
                WalkTarget(target, "the $woods")
            }
            clean == "meadow" || clean == meadow || clean == "clearing" || clean == "grass" || clean == "grassland" -> {
                val target = nearestReachable(map, from) { x, y -> map.terrainAt(x, y) == Terrain.MEADOW && TilePos(x, y) != from }
                    ?: nearestReachable(map, from) { x, y -> map.terrainAt(x, y) == Terrain.MEADOW } ?: return null
                WalkTarget(target, "the $meadow")
            }
            clean == "shore" || clean == shore || clean == "beach" || clean == "bank" || clean == "sand" -> {
                val target = nearestReachable(map, from) { x, y -> map.terrainAt(x, y) == Terrain.SHORE } ?: return null
                WalkTarget(target, "the $shore")
            }
            clean == "stream" || clean == stream || clean == "river" -> {
                val target = nearestReachable(map, from) { x, y -> map.terrainAt(x, y) == Terrain.STREAM }
                    ?: nearestReachable(map, from) { x, y -> adjacentTo(map, x, y) { t -> t == Terrain.WATER } } ?: return null
                WalkTarget(target, "the $stream")
            }
            clean == "water" || clean == water || clean == "lake" -> {
                val target = nearestReachable(map, from) { x, y -> adjacentTo(map, x, y) { t -> t == Terrain.WATER } } ?: return null
                WalkTarget(target, "the $water", blocked = null)
            }
            clean == "worn ground" || clean == path || clean == "path" || clean == "trail" -> {
                val target = nearestReachable(map, from) { x, y -> map.terrainAt(x, y) == Terrain.PATH } ?: return null
                WalkTarget(target, "the $path")
            }
            clean == "upper rocks" || clean == vantage || clean == "vantage" || clean == "higher ground" || clean == "upper rock" -> {
                val target = nearestReachable(map, from) { x, y -> map.terrainAt(x, y) == Terrain.VANTAGE } ?: return null
                WalkTarget(target, "the $vantage")
            }
            clean == "sheer large rocks" || clean == cliff || clean == "cliffs" || clean == "large rocks" || clean == "rocks" -> {
                val target = nearestReachable(map, from) { x, y ->
                    map.terrainAt(x, y) != Terrain.CLIFF && adjacentTo(map, x, y) { it == Terrain.CLIFF }
                } ?: return null
                WalkTarget(target, "the $cliff")
            }
            clean == hole || clean == "small hole in the rocks" || clean == "small hole in the rocks dry" || clean == "rock hole" -> {
                val target = nearestReachable(map, from) { x, y -> map.terrainAt(x, y) == Terrain.ROCK_HOLE } ?: return null
                WalkTarget(target, "the $hole")
            }
            clean == "platform above the water, missing middle" || clean == "platform above the water" ||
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

    /**
     * Resolve one examine call. At feet and a few steps succeed; short distance and further
     * refuse with a get-closer line that names the recognized thing. Carried, held, and
     * placed items resolve by name. Every item, node, terrain, and phenomenon has editable
     * plain physical text with a built-in default.
     */
    fun examine(state: WorldState, raw: String): ExamineResult? {
        val text = stripRelation(raw).trim()
        if (text.isEmpty()) return null
        val base = clean(text)
        val resident = state.resident
        val ref = find(state, raw, requirePerceivedId = false, maxDistance = WorldGenerator.sightRadius(state))
        val distance = ref?.let { max(abs(it.x - resident.x), abs(it.y - resident.y)) }
        if (ref != null && distance != null && distance <= EXAMINE_RANGE) {
            val line = when {
                ref.node != null -> nodeExamineLine(state, ref.node)
                ref.placed != null -> placedExamineLine(state, ref.placed)
                else -> null
            }
            if (line != null) return ExamineResult(line, node = ref.node)
        }
        // Carried and held things are always at hand.
        carriedExamineLine(state, base)?.let { return ExamineResult(it) }
        // Live visible animals can be examined within examine range (4 tiles).
        animalExamine(state, base)?.let { return it }
        if (ref != null) {
            val name = when {
                ref.node != null -> state.config.generation.nodeLabel(ref.node.kind)
                ref.placed != null -> PlaceText.placedName(state, ref.placed)
                else -> "thing"
            }
            return ExamineResult("The $name is too far away. Would you like to walk to it?", tooFar = true)
        }
        terrainExamine(state, base)?.let { return it }
        phenomenonExamine(state, base)?.let { return ExamineResult(it) }
        if (base in setOf("season", "sky", "air", "weather", "plants", "leaves")) {
            val season = WorldSeasons.seasonAt(state)
            val terrain = WorldRules.mapOf(state).terrainAt(state.resident.x, state.resident.y)
            return ExamineResult("${WorldSeasons.plantStateLine(season, terrain)} ${WorldSeasons.examineSeasonCue(season)}")
        }
        return null
    }

    /** Plain physical examine line when the thing is in range, or null when unknown or too far. */
    fun examineLine(state: WorldState, raw: String): String? =
        examine(state, raw)?.takeIf { !it.tooFar }?.text

    private fun animalExamine(state: WorldState, base: String): ExamineResult? {
        val kind = when {
            base in setOf("rabbit", "bunny", "hare") || base.startsWith("rabbit_") -> AnimalKind.RABBIT
            base in setOf("bird") || base.startsWith("bird_") -> AnimalKind.BIRD
            base in setOf("fish") || base.startsWith("fish_") -> AnimalKind.FISH
            base in setOf("insects", "insect", "bugs", "bug") || base.startsWith("insects_") -> AnimalKind.INSECTS
            else -> null
        } ?: return null
        val visible = WorldAnimals.visibleAnimals(state).firstOrNull { it.kind == kind } ?: return null
        val dist = max(abs(visible.x - state.resident.x), abs(visible.y - state.resident.y))
        if (dist > EXAMINE_RANGE) {
            return ExamineResult("The ${kind.label} is too far away. Would you like to walk to it?", tooFar = true)
        }
        return ExamineResult(state.config.generation.examine.text(ExamineTexts.animalKey(kind)))
    }

    private fun nodeExamineLine(state: WorldState, node: ResourceNode): String =
        state.config.generation.examine.text(ExamineTexts.nodeKey(node.kind))

    private fun placedExamineLine(state: WorldState, placed: PlacedThing): String {
        val examine = state.config.generation.examine
        return when (placed.kind) {
            PlacedKind.FIRE -> if (placed.burnRounds > 0) examine.text(ExamineTexts.PLACED_FIRE) else examine.text(ExamineTexts.PLACED_FIRE_OUT)
            PlacedKind.PLATFORM -> examine.text(ExamineTexts.PLACED_PLATFORM)
            PlacedKind.SHELTER_IMPROVEMENT -> examine.text(ExamineTexts.PLACED_SHELTER_IMPROVEMENT)
            PlacedKind.PLANTED_SEEDS -> seedStageLine(placed)
            PlacedKind.BURIED_ITEM -> examine.text(ExamineTexts.PLACED_BURIED_ITEM)
            PlacedKind.BURROW -> examine.text(ExamineTexts.PLACED_BURROW)
            PlacedKind.SNARE -> if (placed.caughtKind != null) examine.text(ExamineTexts.PLACED_SNARE_CAUGHT) else examine.text(ExamineTexts.PLACED_SNARE)
            PlacedKind.GROUND_ITEM -> when (placed.itemId) {
                "twisted_fiber" -> {
                    val smoke = state.effects.any { it.kind == EffectKind.SMOKE && it.roundsLeft > 0 && it.anchorId == placed.id }
                    if (smoke) "A thin thread of smoke rises from the fiber." else itemExamineLine(state, placed.itemId)
                }
                else -> itemExamineLine(state, placed.itemId.orEmpty())
            }
        }
    }

    private fun terrainAliases(state: WorldState, terrain: Terrain): List<String> {
        val base = when (terrain) {
            Terrain.MEADOW -> listOf("meadow", "grass", "grassland", "clearing", "large open grassy area")
            Terrain.WOODS -> listOf("woods", "wood", "forest", "trees", "dense patch of trees")
            Terrain.SHORE -> listOf("shore", "beach", "bank", "sand", "sandy area near water edge")
            Terrain.WATER -> listOf("water", "lake")
            Terrain.STREAM -> listOf("stream", "river")
            Terrain.PATH -> listOf("worn ground", "path", "trail")
            Terrain.CLIFF -> listOf("sheer large rocks", "cliffs", "large rocks", "rocks")
            Terrain.VANTAGE -> listOf("upper rocks", "vantage", "higher ground")
            Terrain.ROCK_HOLE -> listOf("small hole in the rocks, dry", "small hole in the rocks", "rock hole", "small hole")
            Terrain.BROKEN_BRIDGE -> listOf("platform above the water, missing middle", "broken bridge", "bridge")
        }
        return (base + state.config.generation.terrainLabel(terrain).lowercase(Locale.US)).distinct()
    }

    private fun terrainExamine(state: WorldState, base: String): ExamineResult? {
        val terrain = Terrain.entries.firstOrNull { base in terrainAliases(state, it) } ?: return null
        val resident = state.resident
        val radius = WorldGenerator.sightRadius(state)
        val map = WorldRules.mapOf(state)
        var nearest: Int? = null
        if (map.terrainAt(resident.x, resident.y) == terrain) nearest = 0
        else {
            for (dy in -radius..radius) for (dx in -radius..radius) {
                val dist = max(abs(dx), abs(dy))
                if (dist > radius) continue
                val nx = resident.x + dx
                val ny = resident.y + dy
                if (nx !in 0 until WORLD_SIZE || ny !in 0 until WORLD_SIZE) continue
                if (map.terrainAt(nx, ny) == terrain && (nearest == null || dist < nearest)) nearest = dist
            }
        }
        val dist = nearest ?: return null
        val label = state.config.generation.terrainLabel(terrain)
        if (dist <= EXAMINE_RANGE) return ExamineResult(state.config.generation.examine.text(ExamineTexts.terrainKey(terrain)))
        return ExamineResult("The $label is too far away. Would you like to walk to it?", tooFar = true)
    }

    private fun phenomenonExamine(state: WorldState, base: String): String? {
        val match = Phenomenon.entries.firstOrNull { p ->
            base == p.key || base == p.defaultLabel.lowercase(Locale.US) ||
                base == state.config.phenomena.labelFor(p).lowercase(Locale.US)
        } ?: return null
        return state.config.generation.examine.text(ExamineTexts.phenomenonKey(match))
    }

    /** Look at one carried item by its plain name. Appearance only, never a use. */
    private fun carriedExamineLine(state: WorldState, raw: String): String? {
        val gen = state.config.generation
        val base = clean(raw)
        val ids = LinkedHashSet<String>()
        state.resident.hand?.let { if (it.count > 0) ids += ItemCatalog.normalizeId(it.itemId) }
        for (stack in CarryRules.packStacks(state.resident)) {
            if (stack.count > 0) ids += ItemCatalog.normalizeId(stack.itemId)
        }
        for ((key, count) in state.resident.inventory) {
            if (count > 0) ids += ItemCatalog.normalizeId(key)
        }
        val match = ids.firstOrNull { id ->
            val names = ItemCatalog.aliasesFor(id, gen.itemLabel(id))
            base in names || raw.trim().lowercase(Locale.US) in names
        } ?: return null
        return itemExamineLine(state, match)
    }

    /** One item's physical appearance line. Overrides win; otherwise label plus catalog look. */
    private fun itemExamineLine(state: WorldState, itemId: String): String {
        val norm = ItemCatalog.normalizeId(itemId)
        val gen = state.config.generation
        gen.examine.overrideFor(ExamineTexts.itemKey(norm))?.let { return it }
        val label = gen.itemLabel(norm).let { if (it == norm && ItemCatalog.BY_ID[norm] != null) ItemCatalog.defaultLabel(norm) else it }
        val look = ItemCatalog.appearance(norm)
        if (look != null) return "The $label is $look."
        val fallback = gen.examine.text(ExamineTexts.itemKey(norm))
        return fallback.ifBlank { "The $label is coarse and ${ItemCatalog.propertyOf(norm)}." }
    }

    fun seedStageLine(placed: PlacedThing): String = when (placed.growthStage.coerceAtLeast(0)) {
        0 -> "A little broken soil lies here; a shoot is just showing."
        1 -> "A small green shoot stands here."
        2 -> "A young plant stands here with a few leaves."
        else -> "The plant is full grown and thick with leaves."
    }
}
