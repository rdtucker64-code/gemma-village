package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon

/**
 * Where the resident is relative to rain and snow. The shelter roof and tree cover in the
 * woods keep precipitation off her skin. Open ground gives no cover.
 */
object WeatherExposure {
    enum class Cover { SHELTER, WOODS, OPEN }

    fun cover(state: WorldState, map: WorldMap = WorldGenerator.map(state.seed)): Cover = when {
        state.isAtHome() -> Cover.SHELTER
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
}
