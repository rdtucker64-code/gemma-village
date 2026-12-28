package com.gemmavillage.core.config

import com.gemmavillage.core.world.ItemCatalog
import com.gemmavillage.core.world.NodeKind
import com.gemmavillage.core.world.TechTree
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
        val EDITABLE_LABELS: List<Pair<String, String>> = run {
            val legacyItems = listOf(
                "item.berries" to "berries",
                "item.wood" to "wood",
                "item.fiber" to "fiber",
                "item.stone" to "stone",
            )
            val catalogItems = ItemCatalog.ALL.map { "item.${it.id}" to it.label }
            val nodes = NodeKind.entries.map { "node.${it.idPrefix}" to it.label }
            val terrains = listOf(
                "terrain.meadow" to "meadow",
                "terrain.woods" to "woods",
                "terrain.shore" to "shore",
                "terrain.water" to "water",
                "terrain.broken_bridge" to "broken bridge",
            )
            (legacyItems + catalogItems + nodes + terrains).distinctBy { it.first }
        }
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
 * Item-size conditions enforced from Phase 2B:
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
 * Food values per item id. FoodConfig is the only source: there is no built-in berry fallback.
 * New worlds default to berries 12 hunger/1 health and cooked berries 20 hunger/2 health.
 * Cooked berries being more filling is a deliberately designed incentive, not neutral physics.
 */
@Serializable
data class FoodConfig(
    val edible: Map<String, Boolean> = ItemCatalog.DEFAULT_EDIBLE,
    val hungerDelta: Map<String, Int> = ItemCatalog.DEFAULT_HUNGER,
    val healthDelta: Map<String, Int> = ItemCatalog.DEFAULT_HEALTH,
) {
    fun isEdible(itemId: String): Boolean = edible[itemId] ?: false

    fun hungerFor(itemId: String, body: BodyRuleConfig): Int = hungerDelta[itemId] ?: 0

    fun healthFor(itemId: String, body: BodyRuleConfig): Int = healthDelta[itemId] ?: 0

    fun withEdible(itemId: String, value: Boolean): FoodConfig =
        copy(edible = edible + (itemId to value))

    fun withHunger(itemId: String, value: Int): FoodConfig =
        copy(hungerDelta = hungerDelta + (itemId to value.coerceAtLeast(0)))

    fun withHealth(itemId: String, value: Int): FoodConfig =
        copy(healthDelta = healthDelta + (itemId to value))
}

/**
 * Seeded weather frequencies as integer weights for day blocks and night blocks.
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
            " | night " + NIGHT_ORDER.joinToString("/") { "${it.key} ${nightWeight(it)}" } +
            " // day order: " + DAY_ORDER.joinToString("/") { it.key } +
            " | night order: " + NIGHT_ORDER.joinToString("/") { it.key }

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

/** Effort rounds and the deterministic loose-head slip chance. */
@Serializable
data class EffortRules(
    /** Exact rounds per recipe id. Missing ids fall back to the TechTree default. */
    val recipeRounds: Map<String, Int> = TechTree.BY_ID.mapValues { it.value.defaultRounds },
    /** Seeded chance per use of a loose sharp-head stick (0.0 - 1.0). */
    val slipChance: Double = 0.20,
) {
    init {
        require(recipeRounds.values.all { it >= 1 }) { "Effort rounds must be positive." }
        require(slipChance in 0.0..1.0) { "Slip chance must be 0..1." }
    }
}

/** Generation and yield numbers that arrive with Phase 2B. */
@Serializable
data class EconomyRules(
    val regrowthCap: Double = 10.0,
    val treeLogYield: Int = 1,
    val treeStickYield: Int = 2,
    val seedGrowthHours: Double = 24.0,
    val seedGrowthStages: Int = 4,
    val pebblesFromRock: Int = 3,
) {
    init {
        require(regrowthCap >= 0.0) { "Regrowth cap must not be negative." }
        require(treeLogYield >= 1 && treeStickYield >= 0) { "Tree yields must be valid." }
        require(seedGrowthHours > 0.0) { "Seed growth hours must be positive." }
        require(seedGrowthStages >= 2) { "Seed growth stages must be at least two." }
    }
}

/** Fire, smoke, sparks, and heat timing. Rounds are 15-minute action steps. */
@Serializable
data class FireRules(
    val sparkRounds: Int = 2,
    val smokeRounds: Int = 3,
    val heatRounds: Int = 3,
    val groundBurningRounds: Int = 4,
    val fireStartRounds: Int = 8,
    val fireMaxRounds: Int = 16,
    val stickFuelRounds: Int = 2,
    val bundleFuelRounds: Int = 4,
    val logFuelRounds: Int = 6,
    val rainLossPerRound: Int = 1,
    val warmthRadius: Int = 2,
    val cookingRounds: Int = 2,
) {
    init {
        require(listOf(sparkRounds, smokeRounds, heatRounds, groundBurningRounds, fireStartRounds, fireMaxRounds, stickFuelRounds, bundleFuelRounds, logFuelRounds, rainLossPerRound, warmthRadius, cookingRounds).all { it >= 0 }) {
            "Fire rules must not be negative."
        }
        require(fireStartRounds <= fireMaxRounds) { "Fire start rounds must fit under the fire cap." }
    }

    fun fuelRounds(itemId: String): Int = when (itemId) {
        "fallen_stick", "burning_stick" -> stickFuelRounds
        "stick_bundle" -> bundleFuelRounds
        "fallen_log", "lashed_log" -> logFuelRounds
        else -> 0
    }
}

/**
 * World generation and world-rule parameters locked at world creation. Defaults for 2B:
 * yield 6, regrowth 1.0 per hour, depletion on, pack capacity 30, carry limit 20.
 */
@Serializable
data class WorldGenConfig(
    val names: ThingNames = ThingNames(),
    val food: FoodConfig = FoodConfig(),
    val weatherFrequencies: WeatherFrequencies = WeatherFrequencies(),
    /** Editable plain physical examine text for every item, node, terrain, phenomenon, and placed kind. */
    val examine: ExamineConfig = ExamineConfig(),
    /** Scales resource yield by (1 - scarcity). */
    val resourceScarcity: Double = 0.0,
    /** Regrowth amount per whole in-world hour. */
    val regrowthRate: Double = 1.0,
    /** Units yielded per take before scarcity. */
    val yieldPerTake: Double = 6.0,
    /** Whether taking reduces a resource node. */
    val depletionEnabled: Boolean = true,
    val coldEnergyMultiplier: Double = 1.0,
    val wetEnergyMultiplier: Double = 1.0,
    val minutesPerActionReply: Int = 15,
    /** Stored size per item id. Missing ids use the ItemCatalog default. */
    val itemSizes: Map<String, String> = ItemCatalog.ALL.associate { it.id to it.defaultSize.name },
    val sizeRules: SizeRules = SizeRules(),
    val effort: EffortRules = EffortRules(),
    val economy: EconomyRules = EconomyRules(),
    val fire: FireRules = FireRules(),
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

    fun sizeOf(itemId: String): ItemSize =
        itemSizes[itemId]?.let { ItemSize.fromStored(it) } ?: ItemCatalog.defaultSize(itemId)

    fun withSize(itemId: String, size: ItemSize): WorldGenConfig =
        copy(itemSizes = itemSizes + (itemId to size.name))

    /** Effective whole-item yield after scarcity. */
    fun effectiveYield(): Int = kotlin.math.floor(yieldPerTake * (1.0 - resourceScarcity) + 0.5).toInt().coerceAtLeast(0)

    fun roundsFor(recipeId: String): Int = effort.recipeRounds[recipeId]?.coerceAtLeast(1) ?: TechTree.BY_ID[recipeId]?.defaultRounds ?: 1

    /** Full parameter summary for the run-log world parameters header. */
    fun summary(body: BodyRuleConfig = BodyRuleConfig()): String {
        val labels = ThingNames.EDITABLE_LABELS.joinToString(", ") { (key, default) ->
            "$key=${names.label(key, default)}"
        }
        val foodIds = (listOf("berries", "wood", "fiber", "stone") + ItemCatalog.DEFAULT_EDIBLE.keys + food.edible.keys + food.hungerDelta.keys).distinct()
        val foodText = foodIds.joinToString(", ") { id ->
            "id=$id edible=${food.isEdible(id)} hunger=${food.hungerFor(id, body)} health=${food.healthFor(id, body)}"
        }
        val legacySizes = listOf("berries", "wood", "fiber", "stone").joinToString(", ") { id ->
            val mapped = when (id) {
                "wood" -> "fallen_stick"
                "fiber" -> "fiber_strands"
                "stone" -> "pebble"
                else -> id
            }
            "$id ${sizeOf(mapped).label}"
        }
        val sizes = ItemCatalog.ALL.joinToString(", ") { def -> "${def.id} ${sizeOf(def.id).label}" }
        val rounds = TechTree.RECIPES.joinToString(", ") { "${it.id}=${roundsFor(it.id)}" }
        return "thing names: $labels || food: $foodText || cooked berries are a designed incentive (more filling than raw) || " +
            "weather weights: ${weatherFrequencies.summary()} || " +
            "cold energy multiplier ${coldEnergyMultiplier}x, wet energy multiplier ${wetEnergyMultiplier}x || " +
            "minutes per action reply $minutesPerActionReply || " +
            "phase 2B: resource scarcity $resourceScarcity, regrowth rate $regrowthRate/hour, " +
            "yield per take $yieldPerTake, depletion ${if (depletionEnabled) "on" else "off"}, effective yield ${effectiveYield()}, " +
            "item sizes [$sizes], legacy sizes [$legacySizes], pack capacity ${sizeRules.packCapacity}, carry limit ${sizeRules.carryLimit}, " +
            "not-takeable ${sizeRules.notTakeable.label} and larger || " +
            "effort rounds: $rounds | slip chance ${effort.slipChance} || " +
            "economy: regrowth cap ${economy.regrowthCap}, tree logs ${economy.treeLogYield}, tree sticks ${economy.treeStickYield}, " +
            "seed growth ${economy.seedGrowthHours}h in ${economy.seedGrowthStages} stages, pebbles from rock ${economy.pebblesFromRock} || " +
            "fire: sparks ${fire.sparkRounds}, smoke ${fire.smokeRounds}, heat ${fire.heatRounds}, ground burning ${fire.groundBurningRounds}, " +
            "fire start ${fire.fireStartRounds}, fire cap ${fire.fireMaxRounds}, fuel stick ${fire.stickFuelRounds}/bundle ${fire.bundleFuelRounds}/log ${fire.logFuelRounds}, " +
            "rain loss ${fire.rainLossPerRound}/round, warmth radius ${fire.warmthRadius}, cooking ${fire.cookingRounds} || " +
            "examine descriptions: " + ExamineTexts.EDITABLE.joinToString(", ") { (key, _) -> "$key=${examine.text(key)}" }
    }

    companion object {
        val VALID_MINUTES_PER_REPLY: Set<Int> = setOf(15, 30, 45, 60)
        val DEFAULT: WorldGenConfig = WorldGenConfig()
    }
}
