package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon

/**
 * Where the resident is relative to rain and snow. The dry rock hole, the eastern rock
 * overhangs, and tree cover in the dense patch of trees keep precipitation off her skin.
 * Open ground gives no cover.
 */
object WeatherExposure {
    enum class Cover { ROCK_HOLE, WOODS, OPEN }

    fun cover(state: WorldState, map: WorldMap = WorldGenerator.map(state.seed)): Cover = when {
        state.isAtHome() || map.terrainAt(state.resident.x, state.resident.y) == Terrain.ROCK_HOLE -> Cover.ROCK_HOLE
        map.terrainAt(state.resident.x, state.resident.y) == Terrain.WOODS -> Cover.WOODS
        else -> Cover.OPEN
    }

    fun isCovered(state: WorldState, map: WorldMap = WorldGenerator.map(state.seed)): Boolean =
        cover(state, map) != Cover.OPEN

    /** True only when rain falls on her and there is no roof or tree cover over her tile. */
    fun isExposedToRain(state: WorldState, map: WorldMap = WorldGenerator.map(state.seed)): Boolean =
        WorldWeather.weatherAt(state) == Phenomenon.RAIN && cover(state, map) == Cover.OPEN

    /** True for rain, storm, or snow while there is no roof or tree cover over her tile. */
    fun isExposedToWet(state: WorldState, map: WorldMap = WorldGenerator.map(state.seed)): Boolean {
        val weather = WorldWeather.weatherAt(state)
        return (weather == Phenomenon.RAIN || weather == Phenomenon.STORM || weather == Phenomenon.SNOW) &&
            cover(state, map) == Cover.OPEN
    }

    /** True when an active fire or lingering heat lies within the configured warmth radius (D8). */
    fun hasFireWarmth(state: WorldState): Boolean {
        val radius = state.config.generation.fire.warmthRadius
        if (radius <= 0) return false
        val rx = state.resident.x
        val ry = state.resident.y
        val nearFire = state.placed.any { p ->
            p.kind == PlacedKind.FIRE && p.burnRounds > 0 &&
                kotlin.math.max(kotlin.math.abs(p.x - rx), kotlin.math.abs(p.y - ry)) <= radius
        }
        if (nearFire) return true
        return state.effects.any { e ->
            e.kind == EffectKind.HEAT && e.roundsLeft > 0 &&
                kotlin.math.max(kotlin.math.abs(e.x - rx), kotlin.math.abs(e.y - ry)) <= radius
        }
    }

    /** True when the resident carries a passive hide wrap for cold protection (D5). */
    fun hasHideWrap(state: WorldState): Boolean =
        CarryRules.carriedCount(state, "hide_wrap") > 0
}
