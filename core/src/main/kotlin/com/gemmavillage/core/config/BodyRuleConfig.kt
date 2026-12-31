package com.gemmavillage.core.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Stored, versioned body numbers for the 15-minute turn clock. The rules read these values;
 * nothing in the engine hardcodes them. Energy and hunger toggles live in [BodyRuleToggles].
 *
 * Energy is sized for a day:
 * - start energy 100;
 * - baseline awake drain 1 energy every 2 awake turns (= 2 per in-world hour, 48 per day);
 * - effort: walk 1 energy per tile (2 tiles per turn, so 2 per walking turn), take 2, eat 1,
 *   rain adds 1 to walking and taking;
 * - plain rest adds at most 2 energy per awake period (1 on each of the first two rest turns,
 *   then 0) so rest-looping cannot replace sleep;
 * - rest and sleep are refused while energy is above [restRefusalAboveEnergy] (default 50),
 *   with a plain editable refusal text (default "You have too much energy to rest.") that
 *   counts as a physics refusal for time;
 * - below [spentEnergyThreshold], a called rest becomes a long sleep instead;
 * - a long rest is 32 turns (8 hours) and restores 4 per turn in good conditions (full from 0
 *   in 25 turns), less outside, in cold or wet weather, or when very hungry;
 * - at zero energy the body collapses into forced sleep until energy reaches the wake threshold
 *   (30) or heat/weather/hunger slows recovery.
 *
 * The sensation thresholds map the stored numbers to descriptive words in the resident prompt.
 * They are stored here and written into every run log header.
 */
@Serializable
data class BodyRuleConfig(
    val configVersion: Int = 4,
    val startEnergy: Int = 100,
    val startHunger: Int = 30,
    val startHealth: Int = 90,
    val healthFloor: Int = 25,
    /** Energy lost on a baseline-drain turn while awake. */
    val awakeEnergyDrain: Int = 1,
    /** One baseline drain turn every this many awake turns. 2 turns = 30 real in-world minutes. */
    val awakeEnergyDrainEveryTurns: Int = 2,
    /** Hunger added on a hunger-growth turn while awake. */
    val hungerPerTurn: Int = 1,
    /** One hunger-growth turn every this many awake turns. 2 turns = 1 hunger per 30 in-world minutes. */
    val hungerGainEveryTurns: Int = 2,
    /** Legacy stored walk speed; direction walks now move one sight radius. */
    val walkTilesPerTurn: Int = 2,
    /** Turns one take action takes (config; later multi-turn durations use the same field). */
    val takeDurationTurns: Int = 1,
    /** Turns one eat action takes. */
    val eatDurationTurns: Int = 1,
    /** Later combine duration in turns; stored now so duration is config, not code. */
    val combineDurationTurns: Int = 2,
    /** Later place/put_in_ground duration in turns; stored now. */
    val placeDurationTurns: Int = 1,
    /** Legacy stored per-tile cost; walking now costs 1 energy per [walkTilesPerEnergyUnit] tiles. */
    val walkEnergyPerTile: Int = 1,
    /** Tiles covered by one point of walking energy. */
    val walkTilesPerEnergyUnit: Int = 5,
    /** Most energy one walk can cost. */
    val walkMaxEnergy: Int = 3,
    /** Minimum energy cost for any walk that moves at least one tile. */
    val walkMinEnergy: Int = 1,
    /** Energy cost of one take call. */
    val takeEnergy: Int = 2,
    /** Energy cost of one accepted combine round (ingredients or tools). */
    val combineEnergyPerRound: Int = 2,
    /** Energy cost of one accepted place call. */
    val placeEnergy: Int = 1,
    /** Energy cost of one accepted put_in_ground call. */
    val putInGroundEnergy: Int = 1,
    /** Energy cost of eating a carried item. */
    val eatEnergy: Int = 1,
    /** Extra energy added to walk and take in rain. */
    val rainEffortExtra: Int = 1,
    /** Energy cost of trying to eat a non-food item. The item stays. */
    val nonFoodEatEnergy: Int = 2,
    /** Effort energy cost of do_nothing. Time still drains the small baseline while awake. */
    val doNothingEnergyCost: Int = 0,
    /** Free information replies allowed in a row before the next information-only reply costs time. */
    val maxConsecutiveFreeInfoReplies: Int = 1,
    /** Free physics-refusal replies allowed in a row before the next refusal costs time. */
    val maxConsecutiveFreeRefusals: Int = 1,
    val berryHungerDelta: Int = 12,
    val berryHealthDelta: Int = 1,
    /** Energy restored on one turn of plain rest, before the per-awake-period cap below. */
    val restEnergyPerTurn: Int = 1,
    /** Most energy plain rest can restore between sleeps (diminishing returns: then 0). */
    val restMaxEnergyPerAwakePeriod: Int = 2,
    /** Turns a full long rest lasts (32 turns = 8 in-world hours). */
    val longRestTurns: Int = 32,
    /** Base energy restored per long-rest turn in warm, dry, sheltered conditions. */
    val longRestEnergyPerTurn: Int = 4,
    /** Recovery lost per sleep turn when outside home (exposed). */
    val sleepExposedPenaltyPerTurn: Int = 1,
    /** Recovery lost per sleep turn in cold night weather outside home. */
    val sleepColdPenaltyPerTurn: Int = 2,
    /** Recovery lost per sleep turn in rain, storm, or snow outside home. */
    val sleepWetPenaltyPerTurn: Int = 2,
    /** At or above this hunger, sleep recovery is halved (rounded down, at least 1 if positive). */
    val hungerHighThreshold: Int = 90,
    /** Health lost per in-world hour slept outside home in cold or wet weather. Floor applies. */
    val sleepExposedHealthLossPerHour: Int = 1,
    /** Energy threshold that ends forced collapse sleep. */
    val collapseWakeEnergy: Int = 30,
    /**
     * Below this energy, a called rest becomes the long sleep instead: the body takes
     * the same long rest as sleep, waking by interruption or completion.
     */
    val spentEnergyThreshold: Int = 20,
    /** Rest and sleep are refused while energy is above this value (default 50). */
    val restRefusalAboveEnergy: Int = 50,
    /** Uncompressed awake turns that trigger a compression round (24 turns = 6 hours). */
    val compressionIntervalTurns: Int = 24,
    /** Uncompressed awake turns that ask for compression before sleep or a long rest. */
    val compressionBeforeSleepTurns: Int = 4,
    /** Maximum turns of detailed events kept in the events layer. */
    val eventMaxTurns: Int = 24,
    /** Tiles the resident can see and know around their tile on open ground. Editable; default 15. */
    val sightRadius: Int = 15,
    /** Sight radius while standing on the upper rocks vantage. */
    val vantageSightRadius: Int = 36,
    /** Take reaches nodes within this many tiles in each direction. */
    val takeReachTiles: Int = 1,
    val journalMaxChars: Int = 1200,
    /** Newest journal entries that always enter the prompt before older entries. */
    val journalAlwaysEntries: Int = 2,
    // Sensation thresholds (descriptive prompt words only; numbers stay in the observer log).
    val hungerAchingThreshold: Int = 75,
    val hungerEmptyThreshold: Int = 50,
    val hungerHollowThreshold: Int = 25,
    val energyVeryHeavyThreshold: Int = 10,
    val energyHeavyThreshold: Int = 28,
    val energyTiredThreshold: Int = 50,
    val healthSoreThreshold: Int = 30,
    val healthWornThreshold: Int = 55,
    val healthAchingThreshold: Int = 80,
    /** Renameable body stat labels. Keys: energy, hunger, health; missing = default label. */
    val statNames: Map<String, String> = emptyMap(),
    /**
     * Exact sensation text per threshold band. Keys: energy.spent, energy.veryHeavy, energy.heavy,
     * energy.tired, hunger.aching, hunger.empty, hunger.hollow, health.sore, health.worn,
     * health.aching, refusal.rest. Missing or blank = built-in text.
     */
    val sensationTexts: Map<String, String> = emptyMap(),
) {
    fun statName(key: String, default: String): String =
        statNames[key]?.trim()?.takeIf { it.isNotEmpty() } ?: default

    fun withStatName(key: String, label: String): BodyRuleConfig {
        val clean = label.trim()
        require(clean.isNotEmpty()) { "A body stat name must not be blank." }
        return copy(statNames = statNames + (key to clean))
    }

    fun withSensationText(key: String, text: String): BodyRuleConfig {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "A sensation text must not be blank." }
        return copy(sensationTexts = sensationTexts + (key to clean))
    }

    // Safe edit helpers for the creation screen. Each value is clamped into the valid order so
    // keystroke-by-keystroke edits on the phone can never build an invalid BodyRuleConfig.
    fun withEnergyTiredThreshold(value: Int): BodyRuleConfig =
        copy(energyTiredThreshold = value.coerceIn(energyHeavyThreshold + 1, 100))

    fun withEnergyHeavyThreshold(value: Int): BodyRuleConfig =
        copy(energyHeavyThreshold = value.coerceIn(energyVeryHeavyThreshold + 1, energyTiredThreshold - 1))

    fun withEnergyVeryHeavyThreshold(value: Int): BodyRuleConfig =
        copy(energyVeryHeavyThreshold = value.coerceIn(0, energyHeavyThreshold - 1))

    fun withHungerAchingThreshold(value: Int): BodyRuleConfig =
        copy(hungerAchingThreshold = value.coerceIn(hungerEmptyThreshold + 1, 100))

    fun withHungerEmptyThreshold(value: Int): BodyRuleConfig =
        copy(hungerEmptyThreshold = value.coerceIn(hungerHollowThreshold + 1, hungerAchingThreshold - 1))

    fun withHungerHollowThreshold(value: Int): BodyRuleConfig =
        copy(hungerHollowThreshold = value.coerceIn(0, hungerEmptyThreshold - 1))

    fun withHealthAchingThreshold(value: Int): BodyRuleConfig =
        copy(healthAchingThreshold = value.coerceIn(healthWornThreshold + 1, 100))

    fun withHealthWornThreshold(value: Int): BodyRuleConfig =
        copy(healthWornThreshold = value.coerceIn(healthSoreThreshold + 1, healthAchingThreshold - 1))

    fun withHealthSoreThreshold(value: Int): BodyRuleConfig =
        copy(healthSoreThreshold = value.coerceIn(0, healthWornThreshold - 1))

    fun withHungerHighThreshold(value: Int): BodyRuleConfig =
        copy(hungerHighThreshold = value.coerceIn(0, 100))

    fun withRestRefusalAboveEnergy(value: Int): BodyRuleConfig =
        copy(restRefusalAboveEnergy = value.coerceIn(0, 100))

    fun withSpentEnergyThreshold(value: Int): BodyRuleConfig =
        copy(spentEnergyThreshold = value.coerceIn(1, 100))

    fun withCollapseWakeEnergy(value: Int): BodyRuleConfig =
        copy(collapseWakeEnergy = value.coerceIn(1, 100))

    init {
        require(healthFloor in 0..99) { "Health floor must be below 100." }
        require(startEnergy in 0..100) { "Start energy must be 0..100." }
        require(awakeEnergyDrainEveryTurns > 0) { "Baseline drain interval must be positive." }
        require(hungerGainEveryTurns > 0) { "Hunger interval must be positive." }
        require(walkTilesPerTurn > 0) { "Walk speed must be positive." }
        require(walkTilesPerEnergyUnit > 0) { "Walk energy distance must be positive." }
        require(walkMaxEnergy >= 1 && walkMinEnergy >= 1) { "Walk energy bounds must be positive." }
        require(takeDurationTurns > 0 && eatDurationTurns > 0) { "Take and eat durations must be positive." }
        require(combineDurationTurns > 0 && placeDurationTurns > 0) { "Later durations must be positive." }
        require(longRestTurns > 0) { "Sleep duration must be positive." }
        require(doNothingEnergyCost >= 0) { "do_nothing cost must not be negative." }
        require(maxConsecutiveFreeInfoReplies >= 1) { "At least one free information reply must be allowed." }
        require(maxConsecutiveFreeRefusals >= 1) { "At least one free refusal reply must be allowed." }
        require(collapseWakeEnergy in 1..100) { "Collapse wake energy must be 1..100." }
        require(spentEnergyThreshold in 1..100) { "Spent energy threshold must be 1..100." }
        require(restRefusalAboveEnergy in 0..100) { "Rest refusal threshold must be 0..100." }
        require(compressionIntervalTurns > 0) { "Compression interval must be positive." }
        require(compressionBeforeSleepTurns in 0..compressionIntervalTurns) {
            "Pre-sleep compression threshold must be within the compression interval."
        }
        require(sightRadius in 1..16) { "Sight radius out of range." }
        require(vantageSightRadius in 1..64) { "Vantage sight radius out of range." }
        require(journalMaxChars > 0) { "Journal limit must be positive." }
        require(hungerAchingThreshold > hungerEmptyThreshold) { "Hunger thresholds must descend." }
        require(hungerEmptyThreshold > hungerHollowThreshold) { "Hunger thresholds must descend." }
        require(energyVeryHeavyThreshold < energyHeavyThreshold) { "Energy thresholds must ascend." }
        require(energyHeavyThreshold < energyTiredThreshold) { "Energy thresholds must ascend." }
        require(healthSoreThreshold < healthWornThreshold) { "Health thresholds must ascend." }
        require(healthWornThreshold < healthAchingThreshold) { "Health thresholds must ascend." }
    }

    fun toJson(): String = json.encodeToString(this)

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }

        fun fromJsonOrFactory(text: String?): BodyRuleConfig {
            if (text.isNullOrBlank()) return BodyRuleConfig()
            return runCatching { json.decodeFromString<BodyRuleConfig>(text) }
                .getOrElse { BodyRuleConfig() }
        }
    }
}
