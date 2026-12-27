package com.gemmavillage.core.config

import kotlinx.serialization.Serializable

/**
 * Stored, versioned body numbers for the hourly clock. The rules read these values; nothing in
 * the engine hardcodes them. Energy and hunger toggles live in [BodyRuleToggles] inside
 * [WorldConfig].
 *
 * Pressure defaults (recalibrated for Phase 1):
 * - hunger rises 2 per awake hour (33 in a usual 16.5-hour day); one berry lowers hunger by 12,
 *   so about 3 berries cover a day and a full 5-berry bush covers nearly two days;
 * - walking costs 1 energy per tile (8 for a full hour of walking), taking costs 2;
 * - an hour of rest restores 8, a daytime nap 15, and night sleep 8 per hour before weather
 *   (rain -2, cold -2 per hour), so a 9-hour night returns about 54 energy instead of a full refill.
 *
 * The sensation thresholds map the stored numbers to descriptive words in the resident prompt.
 * They are stored here and written into every run log header.
 */
@Serializable
data class BodyRuleConfig(
    val configVersion: Int = 2,
    val startEnergy: Int = 80,
    val startHunger: Int = 30,
    val startHealth: Int = 90,
    val healthFloor: Int = 25,
    /** Hunger added at the start of each awake hour. */
    val hungerPerHour: Int = 2,
    /** Energy restored per hour of night sleep before weather and hunger modifiers. */
    val nightSleepEnergyPerHour: Int = 8,
    /** Energy lost per hour of night sleep in rain. */
    val rainSleepEnergyPerHour: Int = 2,
    /** Energy lost per hour of night sleep on a cold night. */
    val coldNightSleepEnergyPerHour: Int = 2,
    /** Health lost per cold night hour slept outside home. The health floor still applies. */
    val coldNightOutsideHealthPerHour: Int = 1,
    /** Energy restored by a one hour nap by day. */
    val napEnergy: Int = 15,
    /** Energy restored by one hour of rest. */
    val restEnergyPerHour: Int = 8,
    /** Tiles walked in one hour slot. */
    val walkTilesPerHour: Int = 8,
    /** Energy cost of walking one tile. A full walking hour costs 8 energy. */
    val walkEnergyPerTile: Int = 1,
    /** Minimum energy cost for any walk that moves at least one tile. */
    val walkMinEnergy: Int = 1,
    /** At or above this hunger, rest, nap, and sleep recovery is halved. */
    val hungerHighThreshold: Int = 90,
    /** Energy cost of one take call. */
    val takeEnergy: Int = 2,
    /** Extra energy added to walk and take in rain. */
    val rainEffortExtra: Int = 1,
    /** Energy cost of trying to eat a non-food item. The item stays. */
    val nonFoodEatEnergy: Int = 2,
    val berryHungerDelta: Int = 12,
    val berryHealthDelta: Int = 1,
    /** Consecutive awake hours at zero energy allowed before health ticks down by one per hour. */
    val zeroEnergyHealthCap: Int = 3,
    /** From this hour on, a sleep call starts night sleep through to the wake hour. */
    val nightSleepStartHour: Int = 21,
    val wakeHour: Int = 6,
    /** Tiles the resident can see and know around their tile. */
    val sightRadius: Int = 4,
    /** Take reaches nodes within this many tiles in each direction. */
    val takeReachTiles: Int = 1,
    val journalMaxChars: Int = 1200,
    /** Newest journal entries that always enter the prompt before the token cap. */
    val journalAlwaysEntries: Int = 2,
    /** Earlier completed hours shown in detail in the prompt. */
    val recentHoursShown: Int = 4,
    // Sensation thresholds (descriptive prompt words only; numbers stay in the observer log).
    val hungerAchingThreshold: Int = 75,
    val hungerEmptyThreshold: Int = 50,
    val hungerHollowThreshold: Int = 25,
    val energyVeryHeavyThreshold: Int = 15,
    val energyHeavyThreshold: Int = 40,
    val energyTiredThreshold: Int = 70,
    val healthSoreThreshold: Int = 30,
    val healthWornThreshold: Int = 55,
    val healthAchingThreshold: Int = 80,
) {
    init {
        require(healthFloor in 0..99) { "Health floor must be below 100." }
        require(nightSleepStartHour in 12..23) { "Night sleep must start in the afternoon or evening." }
        require(wakeHour in 0..11) { "Wake hour must be in the morning." }
        require(walkTilesPerHour > 0) { "Walk speed must be positive." }
        require(sightRadius in 1..16) { "Sight radius out of range." }
        require(journalMaxChars > 0) { "Journal limit must be positive." }
        require(hungerAchingThreshold > hungerEmptyThreshold) { "Hunger thresholds must descend." }
        require(hungerEmptyThreshold > hungerHollowThreshold) { "Hunger thresholds must descend." }
        require(energyVeryHeavyThreshold < energyHeavyThreshold) { "Energy thresholds must ascend." }
        require(energyHeavyThreshold < energyTiredThreshold) { "Energy thresholds must ascend." }
        require(healthSoreThreshold < healthWornThreshold) { "Health thresholds must ascend." }
        require(healthWornThreshold < healthAchingThreshold) { "Health thresholds must ascend." }
    }
}
