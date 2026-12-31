package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon

/**
 * Sun, light, and weather-on-skin prose. These lines appear in the ambient perception of
 * awake action turns and examine/perception text. No clock numbers appear. Text changes with
 * the hour and with the seeded weather.
 */
object SkyText {
    fun lightLine(state: WorldState): String {
        val hour = WorldClock.hourOf(state.slot)
        val weather = WorldWeather.weatherAt(state)
        val label = state.config.phenomena.labelFor(weather)
        val clear = weather == Phenomenon.CLEAR || weather == Phenomenon.WARM_DAY
        return when (hour) {
            in 6..7 -> if (clear) "The sun is low in the east." else "Dawn light is grey under the $label."
            in 8..11 -> if (clear) "The sun climbs higher." else "Grey daylight shows under the $label."
            in 12..15 -> if (clear) "The sun is high." else "Grey daylight shows under the $label."
            in 16..18 -> if (clear) "The sun is sinking in the west." else "The light fades under the $label."
            in 19..20 -> if (clear) "Dusk is falling." else "Dusk is grey under the $label."
            else -> if (clear) "It is dark." else "It is dark under the $label."
        }
    }

    fun weatherOnSkinLines(state: WorldState): List<String> {
        val weather = WorldWeather.weatherAt(state)
        val label = state.config.phenomena.labelFor(weather)
        val rainLabel = state.config.phenomena.labelFor(Phenomenon.RAIN)
        val cover = WeatherExposure.cover(state)
        fun cap(text: String) = text.replaceFirstChar { it.uppercase() }
        val season = WorldSeasons.seasonAt(state)
        val base = when (weather) {
            Phenomenon.CLEAR -> listOf(WorldSeasons.clearAirLine(season))
            Phenomenon.WARM_DAY -> listOf("Warm air touches your skin.")
            Phenomenon.RAIN -> when (cover) {
                WeatherExposure.Cover.ROCK_HOLE -> listOf("${cap(rainLabel)} falls outside the small hole in the rocks, dry.")
                WeatherExposure.Cover.WOODS -> listOf("${cap(rainLabel)} falls through the branches.")
                WeatherExposure.Cover.OPEN -> listOf("You feel $rainLabel on your skin.")
            }
            Phenomenon.STORM -> when (cover) {
                WeatherExposure.Cover.ROCK_HOLE -> listOf("Thunder rolls nearby. ${cap(rainLabel)} falls outside the small hole in the rocks, dry.")
                WeatherExposure.Cover.WOODS -> listOf("Thunder rolls nearby. ${cap(rainLabel)} falls through the branches.")
                WeatherExposure.Cover.OPEN -> listOf("Wind and $rainLabel beat on your skin.")
            }
            Phenomenon.SNOW -> when (cover) {
                WeatherExposure.Cover.ROCK_HOLE -> listOf("${cap(label)} falls outside the small hole in the rocks, dry.")
                WeatherExposure.Cover.WOODS -> listOf("${cap(label)} falls through the branches.")
                WeatherExposure.Cover.OPEN -> listOf("You feel $label on your skin.")
            }
            Phenomenon.COLD_NIGHT -> if (cover == WeatherExposure.Cover.ROCK_HOLE) {
                listOf("The night air outside the small hole in the rocks, dry, is cold.")
            } else {
                listOf("The $label air bites at your skin.")
            }
        }
        return if (WeatherExposure.hasFireWarmth(state)) {
            base + "Warmth from the fire reaches your skin."
        } else {
            base
        }
    }
}
