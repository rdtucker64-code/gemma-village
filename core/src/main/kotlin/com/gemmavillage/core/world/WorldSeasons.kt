package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.SeasonConfig
import com.gemmavillage.core.config.WeatherFrequencies

/**
 * Deterministic seasonal cycle: SPRING -> SUMMER -> FALL -> WINTER.
 *
 * Season length (default 30 days/season) and starting season are locked at world creation.
 * Weather gating, regrowth multipliers, and ambient perception prose all derive from this
 * module. Ambient perception never states the season name; only explicit `examine` does.
 */
object WorldSeasons {
    private val ORDER: List<Season> = listOf(Season.SPRING, Season.SUMMER, Season.FALL, Season.WINTER)

    /** Current season for a 1-based world day. */
    fun seasonFor(day: Int, config: SeasonConfig = SeasonConfig()): Season {
        val safeDay = day.coerceAtLeast(1)
        val length = config.daysPerSeason.coerceAtLeast(1)
        val startIndex = ORDER.indexOf(config.startingSeason).coerceAtLeast(0)
        val elapsedSeasons = (safeDay - 1) / length
        return ORDER[(startIndex + elapsedSeasons) % ORDER.size]
    }

    fun seasonForSlot(slot: Long, config: SeasonConfig = SeasonConfig()): Season =
        seasonFor(WorldClock.dayOf(slot), config)

    fun seasonAt(state: WorldState): Season =
        seasonForSlot(state.slot, state.config.generation.seasons)

    /** 1-based day index within the current season. */
    fun dayInSeason(day: Int, config: SeasonConfig = SeasonConfig()): Int {
        val safeDay = day.coerceAtLeast(1)
        val length = config.daysPerSeason.coerceAtLeast(1)
        return ((safeDay - 1) % length) + 1
    }

    /**
     * Gate a rolled phenomenon by season without shifting RAIN/STORM roll thresholds:
     * - SNOW only in WINTER (when snowOnlyWinter is on)
     * - COLD_NIGHT only in FALL and WINTER (when coldNightsFallWinter is on)
     * - WARM_DAY only in SUMMER (when warmDaysSummer is on)
     */
    fun gatePhenomenon(
        picked: Phenomenon,
        season: Season,
        config: SeasonConfig = SeasonConfig(),
    ): Phenomenon = when {
        picked == Phenomenon.SNOW && config.snowOnlyWinter && season != Season.WINTER -> Phenomenon.CLEAR
        picked == Phenomenon.COLD_NIGHT && config.coldNightsFallWinter && season != Season.FALL && season != Season.WINTER -> Phenomenon.CLEAR
        picked == Phenomenon.WARM_DAY && config.warmDaysSummer && season != Season.SUMMER -> Phenomenon.CLEAR
        else -> picked
    }

    /**
     * Gate weather frequencies by season:
     * - SNOW only in WINTER (when snowOnlyWinter is on)
     * - COLD_NIGHT only in FALL and WINTER (when coldNightsFallWinter is on)
     * - WARM_DAY only in SUMMER (when warmDaysSummer is on)
     * Ensures day and night totals remain positive by falling back to CLEAR if needed.
     */
    fun effectiveFrequencies(
        base: WeatherFrequencies,
        season: Season,
        config: SeasonConfig = SeasonConfig(),
    ): WeatherFrequencies {
        val day = base.day.toMutableMap()
        val night = base.night.toMutableMap()
        if (config.snowOnlyWinter && season != Season.WINTER) {
            day[Phenomenon.SNOW.key] = 0
            night[Phenomenon.SNOW.key] = 0
        }
        if (config.coldNightsFallWinter && season != Season.FALL && season != Season.WINTER) {
            night[Phenomenon.COLD_NIGHT.key] = 0
        }
        if (config.warmDaysSummer && season != Season.SUMMER) {
            day[Phenomenon.WARM_DAY.key] = 0
        }
        if (day.values.sum() <= 0) day[Phenomenon.CLEAR.key] = 1
        if (night.values.sum() <= 0) night[Phenomenon.CLEAR.key] = 1
        return WeatherFrequencies(day = day, night = night)
    }

    /** Seasonal regrowth multiplier for harvestable nodes and planted seeds. */
    fun regrowthMultiplier(season: Season, config: SeasonConfig = SeasonConfig()): Double = when (season) {
        Season.SPRING -> config.springRegrowth
        Season.SUMMER -> config.summerRegrowth
        Season.FALL -> config.fallRegrowth
        Season.WINTER -> config.winterRegrowth
    }

    /** Plain physical plant-state line for ambient perception. Never names the season. */
    fun plantStateLine(season: Season, terrain: Terrain): String = when (season) {
        Season.SPRING -> when (terrain) {
            Terrain.WOODS -> "Fresh green buds and small shoots show on the branches."
            Terrain.SHORE, Terrain.WATER, Terrain.STREAM -> "Young green reeds edge the bank."
            Terrain.MEADOW -> "New green grass pushes through the soft earth."
            Terrain.PATH -> "New green grass edges the worn ground."
            Terrain.CLIFF -> "The sheer large rocks are dry and bare."
            Terrain.VANTAGE -> "The upper rocks are dry and bare."
            Terrain.ROCK_HOLE -> "The small hole in the rocks, dry stays dry and bare."
            Terrain.BROKEN_BRIDGE -> "The platform above the water, missing middle is old grey timber."
        }
        Season.SUMMER -> when (terrain) {
            Terrain.WOODS -> "The leaves overhead are thick and dark green."
            Terrain.SHORE, Terrain.WATER, Terrain.STREAM -> "Tall green reeds crowd the water's edge."
            Terrain.MEADOW -> "The grass stands tall and full."
            Terrain.PATH -> "The grass stands tall at the edge of the worn ground."
            Terrain.CLIFF -> "The sheer large rocks are warm and dry."
            Terrain.VANTAGE -> "The upper rocks are warm and dry."
            Terrain.ROCK_HOLE -> "The small hole in the rocks, dry stays dry and cool."
            Terrain.BROKEN_BRIDGE -> "The platform above the water, missing middle is warm old grey timber."
        }
        Season.FALL -> when (terrain) {
            Terrain.WOODS -> "Yellow and brown leaves drift down from the branches."
            Terrain.SHORE, Terrain.WATER, Terrain.STREAM -> "Dry pale reeds rustle along the bank."
            Terrain.MEADOW -> "The grass is dry and turning pale gold."
            Terrain.PATH -> "The grass beside the worn ground is dry and pale gold."
            Terrain.CLIFF -> "The sheer large rocks are cold and bare."
            Terrain.VANTAGE -> "The upper rocks are cold and bare."
            Terrain.ROCK_HOLE -> "The small hole in the rocks, dry stays dry and cool."
            Terrain.BROKEN_BRIDGE -> "The platform above the water, missing middle is old grey timber, dry and cold."
        }
        Season.WINTER -> when (terrain) {
            Terrain.WOODS -> "The branches are bare and dark against the sky."
            Terrain.SHORE, Terrain.WATER, Terrain.STREAM -> "The reeds along the bank are stiff and pale."
            Terrain.MEADOW -> "The grass is flattened and stiff with cold."
            Terrain.PATH -> "The grass beside the worn ground is flattened and stiff with cold."
            Terrain.CLIFF -> "The sheer large rocks are bare and cold."
            Terrain.VANTAGE -> "The upper rocks are bare and cold."
            Terrain.ROCK_HOLE -> "The small hole in the rocks, dry stays dry and cold."
            Terrain.BROKEN_BRIDGE -> "The platform above the water, missing middle is bare old grey timber, cold and pale."
        }
    }

    /** Plain temperature sensation for CLEAR weather, without naming the season. */
    fun clearAirLine(season: Season): String = when (season) {
        Season.SPRING -> "The air feels mild on your skin."
        Season.SUMMER -> "The air feels warm on your skin."
        Season.FALL -> "The air feels crisp and cool on your skin."
        Season.WINTER -> "The air feels sharp and cold on your skin."
    }

    /** Physical seasonal cue appended only when the resident explicitly calls `examine`. */
    fun examineSeasonCue(season: Season): String = when (season) {
        Season.SPRING -> "New growth shows for spring."
        Season.SUMMER -> "Growth is full for summer."
        Season.FALL -> "Leaves and stems are drying for fall."
        Season.WINTER -> "Growth is dormant for winter."
    }
}
