package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon

/**
 * Sun, light, and weather-on-skin prose. These lines are shown only in a look_around result,
 * never in the ambient turn prompt. No clock numbers appear. Text changes with the hour and
 * with the seeded weather.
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
        val atHome = state.isAtHome()
        return when (weather) {
            Phenomenon.CLEAR -> listOf("The air feels mild on your skin.")
            Phenomenon.WARM_DAY -> listOf("Warm air touches your skin.")
            Phenomenon.RAIN -> if (atHome) {
                listOf("${label.replaceFirstChar { it.uppercase() }} falls outside the dry shelter.")
            } else {
                listOf("You feel $label on your skin.")
            }
            Phenomenon.STORM -> if (atHome) {
                listOf("Thunder rolls nearby and $label falls outside the dry shelter.")
            } else {
                listOf("Wind and $label beat on your skin.")
            }
            Phenomenon.SNOW -> if (atHome) {
                listOf("${label.replaceFirstChar { it.uppercase() }} falls outside the dry shelter.")
            } else {
                listOf("You feel $label on your skin.")
            }
            Phenomenon.COLD_NIGHT -> if (atHome) {
                listOf("The night air outside the shelter is cold.")
            } else {
                listOf("The $label air bites at your skin.")
            }
        }
    }
}
