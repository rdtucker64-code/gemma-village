package com.gemmavillage.core.config

import kotlinx.serialization.Serializable

/**
 * Renameable thing labels. Keys are stable ids ("item.berries", "node.berry_bush",
 * "terrain.woods"); values are what the resident reads. A blank or missing label uses the
 * built-in default. Phenomenon labels live in [PhenomenonNames] and are edited in the same
 * World parameters section of the creation screen.
 */
@Serializable
data class ThingNames(val overrides: Map<String, String> = emptyMap()) {
    fun label(key: String, default: String): String =
        overrides[key]?.trim()?.takeIf { it.isNotEmpty() } ?: default

    fun withLabel(key: String, label: String): ThingNames {
        val clean = label.trim()
        require(clean.isNotEmpty()) { "A thing label must not be blank." }
        return copy(overrides = overrides + (key to clean))
    }

    fun reset(key: String): ThingNames = copy(overrides = overrides - key)

    companion object {
        /** Stable label keys with their built-in defaults, in screen order. */
        val EDITABLE_LABELS: List<Pair<String, String>> = listOf(
            "item.berries" to "berries",
            "item.wood" to "wood",
            "item.fiber" to "fiber",
            "item.stone" to "stone",
            "node.berry_bush" to "berry bush",
            "node.wood_pile" to "wood pile",
            "node.fiber_plant" to "fiber plant",
            "node.loose_stone" to "loose stone",
            "terrain.meadow" to "meadow",
            "terrain.woods" to "woods",
            "terrain.shore" to "shore",
            "terrain.water" to "water",
            "terrain.broken_bridge" to "broken bridge",
        )
    }
}

@Serializable
enum class ItemSize(val label: String) {
    SMALL("small"),
    MEDIUM("medium"),
    LARGE("large");

    companion object {
        fun fromStored(raw: String?): ItemSize =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: MEDIUM
    }
}

/**
 * Item-size conditions. Stored in Phase 2A, enforced in Phase 2B:
 * - packCapacity: total size units the pack holds;
 * - carryLimit: most items carried at once;
 * - notTakeable: items of this size or larger cannot be taken.
 */
@Serializable
data class SizeRules(
    val packCapacity: Int = 30,
    val carryLimit: Int = 20,
    val notTakeable: ItemSize = ItemSize.LARGE,
) {
    init {
        require(packCapacity >= 0) { "Pack capacity must not be negative." }
        require(carryLimit >= 0) { "Carry limit must not be negative." }
    }
}

/**
 * What is safe to eat and the food values per item id. A missing map entry falls back to the
 * built-in rule: only berries are food, and their hunger/health values come from
 * [BodyRuleConfig.berryHungerDelta] / [BodyRuleConfig.berryHealthDelta]. An explicit map entry
 * overrides that fallback, so a world can mark another item edible or change any food value.
 */
@Serializable
data class FoodConfig(
    val edible: Map<String, Boolean> = mapOf(
        "berries" to true,
        "wood" to false,
        "fiber" to false,
        "stone" to false,
    ),
    val hungerDelta: Map<String, Int> = emptyMap(),
    val healthDelta: Map<String, Int> = emptyMap(),
) {
    fun isEdible(itemId: String): Boolean = edible[itemId] ?: (itemId == "berries")

    fun hungerFor(itemId: String, body: BodyRuleConfig): Int =
        hungerDelta[itemId] ?: if (itemId == "berries") body.berryHungerDelta else 0

    fun healthFor(itemId: String, body: BodyRuleConfig): Int =
        healthDelta[itemId] ?: if (itemId == "berries") body.berryHealthDelta else 0

    fun withEdible(itemId: String, value: Boolean): FoodConfig =
        copy(edible = edible + (itemId to value))

    fun withHunger(itemId: String, value: Int): FoodConfig =
        copy(hungerDelta = hungerDelta + (itemId to value.coerceAtLeast(0)))

    fun withHealth(itemId: String, value: Int): FoodConfig =
        copy(healthDelta = healthDelta + (itemId to value))
}

/**
 * Seeded weather frequencies as integer weights for day blocks and night blocks. Weights must
 * be non-negative and each block must have a positive total. Defaults reproduce the built-in
 * pick order and thresholds exactly (day 42/20/20/9/9, night 34/32/16/10/8).
 */
@Serializable
data class WeatherFrequencies(
    val day: Map<String, Int> = DEFAULT_DAY,
    val night: Map<String, Int> = DEFAULT_NIGHT,
) {
    init {
        require(Phenomenon.entries.all { (day[it.key] ?: 0) >= 0 }) { "Day weather weights must not be negative." }
        require(Phenomenon.entries.all { (night[it.key] ?: 0) >= 0 }) { "Night weather weights must not be negative." }
        require(day.values.sum() > 0) { "Day weather weights must have a positive total." }
        require(night.values.sum() > 0) { "Night weather weights must have a positive total." }
    }

    fun dayWeight(phenomenon: Phenomenon): Int = day[phenomenon.key] ?: 0
    fun nightWeight(phenomenon: Phenomenon): Int = night[phenomenon.key] ?: 0

    fun withDay(phenomenon: Phenomenon, weight: Int): WeatherFrequencies {
        require(weight >= 0) { "Day weather weights must not be negative." }
        return copy(day = day + (phenomenon.key to weight))
    }

    fun withNight(phenomenon: Phenomenon, weight: Int): WeatherFrequencies {
        require(weight >= 0) { "Night weather weights must not be negative." }
        return copy(night = night + (phenomenon.key to weight))
    }

    fun summary(): String =
        "day " + DAY_ORDER.joinToString("/") { "${it.key} ${dayWeight(it)}" } +
            " | night " + NIGHT_ORDER.joinToString("/") { "${it.key} ${nightWeight(it)}" }

    companion object {
        val DEFAULT_DAY: Map<String, Int> = mapOf(
            Phenomenon.CLEAR.key to 42,
            Phenomenon.RAIN.key to 20,
            Phenomenon.WARM_DAY.key to 20,
            Phenomenon.STORM.key to 9,
            Phenomenon.SNOW.key to 9,
        )
        val DEFAULT_NIGHT: Map<String, Int> = mapOf(
            Phenomenon.CLEAR.key to 34,
            Phenomenon.COLD_NIGHT.key to 32,
            Phenomenon.RAIN.key to 16,
            Phenomenon.SNOW.key to 10,
            Phenomenon.STORM.key to 8,
        )
        val DAY_ORDER: List<Phenomenon> =
            listOf(Phenomenon.CLEAR, Phenomenon.RAIN, Phenomenon.WARM_DAY, Phenomenon.STORM, Phenomenon.SNOW)
        val NIGHT_ORDER: List<Phenomenon> =
            listOf(Phenomenon.CLEAR, Phenomenon.COLD_NIGHT, Phenomenon.RAIN, Phenomenon.SNOW, Phenomenon.STORM)
    }
}

/**
 * World generation and world-rule parameters locked at world creation. Defaults equal the
 * values used before Phase 2A, except the new size/yield/depletion/regrowth/scarcity fields,
 * whose systems arrive in Phase 2B; those values are stored now and enforced in 2B.
 */
@Serializable
data class WorldGenConfig(
    val names: ThingNames = ThingNames(),
    val food: FoodConfig = FoodConfig(),
    val weatherFrequencies: WeatherFrequencies = WeatherFrequencies(),
    /** Stored in 2A, enforced in 2B: scales resource yield by (1 - scarcity). */
    val resourceScarcity: Double = 0.0,
    /** Stored in 2A, enforced in 2B: regrowth amount per in-world hour. */
    val regrowthRate: Double = 0.0,
    /** Stored in 2A, enforced in 2B: units yielded per take before scarcity. */
    val yieldPerTake: Double = 1.0,
    /** Stored in 2A, enforced in 2B: whether taking reduces a resource node. */
    val depletionEnabled: Boolean = true,
    /** Energy recovery penalty multiplier in cold weather outside home: 1.0, 1.5, or 2.0. */
    val coldEnergyMultiplier: Double = 1.0,
    /** Energy recovery penalty multiplier in wet weather outside home: 1.0, 1.5, or 2.0. */
    val wetEnergyMultiplier: Double = 1.0,
    /** In-world minutes one action reply advances. Must be 15, 30, 45, or 60. */
    val minutesPerActionReply: Int = 15,
    /** Stored in 2A, enforced in 2B: size per item id. */
    val itemSizes: Map<String, String> = mapOf(
        "berries" to ItemSize.SMALL.name,
        "wood" to ItemSize.MEDIUM.name,
        "fiber" to ItemSize.SMALL.name,
        "stone" to ItemSize.MEDIUM.name,
    ),
    /** Stored in 2A, enforced in 2B: pack capacity, carry limit, and not-takeable size. */
    val sizeRules: SizeRules = SizeRules(),
) {
    init {
        require(resourceScarcity in 0.0..1.0) { "Resource scarcity must be 0..1." }
        require(regrowthRate >= 0.0) { "Regrowth rate must not be negative." }
        require(yieldPerTake >= 0.0) { "Yield per take must not be negative." }
        require(coldEnergyMultiplier in setOf(1.0, 1.5, 2.0)) { "Cold energy multiplier must be 1x, 1.5x, or 2x." }
        require(wetEnergyMultiplier in setOf(1.0, 1.5, 2.0)) { "Wet energy multiplier must be 1x, 1.5x, or 2x." }
        require(minutesPerActionReply in VALID_MINUTES_PER_REPLY) {
            "Minutes per action reply must be 15, 30, 45, or 60."
        }
    }

    fun sizeOf(itemId: String): ItemSize = ItemSize.fromStored(itemSizes[itemId])

    fun withSize(itemId: String, size: ItemSize): WorldGenConfig =
        copy(itemSizes = itemSizes + (itemId to size.name))

    /** Full parameter summary for the run-log world parameters header. */
    fun summary(body: BodyRuleConfig = BodyRuleConfig()): String {
        val labels = ThingNames.EDITABLE_LABELS.joinToString(", ") { (key, default) ->
            "$key=${names.label(key, default)}"
        }
        val foodText = listOf("berries", "wood", "fiber", "stone").joinToString(", ") { id ->
            val h = food.hungerDelta[id] ?: if (id == "berries") body.berryHungerDelta else 0
            val hp = food.healthDelta[id] ?: if (id == "berries") body.berryHealthDelta else 0
            "$id edible=${food.isEdible(id)} hunger=$h health=$hp"
        }
        val sizes = listOf("berries", "wood", "fiber", "stone").joinToString(", ") { id ->
            "$id ${sizeOf(id).label}"
        }
        return "thing names: $labels || food: $foodText || weather weights: ${weatherFrequencies.summary()} || " +
            "cold energy multiplier ${coldEnergyMultiplier}x, wet energy multiplier ${wetEnergyMultiplier}x || " +
            "minutes per action reply $minutesPerActionReply || " +
            "stored for 2B: resource scarcity $resourceScarcity, regrowth rate $regrowthRate/hour, " +
            "yield per take $yieldPerTake, depletion ${if (depletionEnabled) "on" else "off"}, " +
            "item sizes [$sizes], pack capacity ${sizeRules.packCapacity}, carry limit ${sizeRules.carryLimit}, " +
            "not-takeable ${sizeRules.notTakeable.label} and larger"
    }

    companion object {
        val VALID_MINUTES_PER_REPLY: Set<Int> = setOf(15, 30, 45, 60)
        val DEFAULT: WorldGenConfig = WorldGenConfig()
    }
}
