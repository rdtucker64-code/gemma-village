package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.BodyRuleToggles
import com.gemmavillage.core.config.Phenomenon

/**
 * Involuntary threshold alerts. They fire only when a sensation crosses a threshold toward a
 * worse band, or when weather touches the skin, darkness falls, or a loud nearby event happens.
 * The text is descriptive only. Alerts are queued on the resident and consumed by the prompt.
 */
object AlertRules {
    private fun energyBand(energy: Int, body: BodyRuleConfig): Int = when {
        energy <= 0 -> 4
        energy <= body.energyVeryHeavyThreshold -> 3
        energy <= body.energyHeavyThreshold -> 2
        energy <= body.energyTiredThreshold -> 1
        else -> 0
    }

    private fun hungerBand(hunger: Int, body: BodyRuleConfig): Int = when {
        hunger >= body.hungerAchingThreshold -> 3
        hunger >= body.hungerEmptyThreshold -> 2
        hunger >= body.hungerHollowThreshold -> 1
        else -> 0
    }

    private fun healthBand(health: Int, body: BodyRuleConfig): Int = when {
        health <= body.healthSoreThreshold -> 3
        health <= body.healthWornThreshold -> 2
        health <= body.healthAchingThreshold -> 1
        else -> 0
    }

    fun bodyAlerts(
        before: ResidentState,
        after: ResidentState,
        body: BodyRuleConfig,
        toggles: BodyRuleToggles,
    ): List<String> {
        val alerts = ArrayList<String>()
        if (toggles.energyEnabled && energyBand(after.energy, body) > energyBand(before.energy, body)) {
            BodySensations.energyLine(after.energy, body, true)?.let { alerts += it }
        }
        if (toggles.hungerEnabled && hungerBand(after.hunger, body) > hungerBand(before.hunger, body)) {
            BodySensations.hungerLine(after.hunger, body, true)?.let { alerts += it }
        }
        if (healthBand(after.health, body) > healthBand(before.health, body)) {
            BodySensations.healthLine(after.health, body)?.let { alerts += it }
        }
        return alerts
    }

    fun weatherAlerts(before: Phenomenon, after: Phenomenon, state: WorldState): List<String> {
        if (before == after) return emptyList()
        val cover = WeatherExposure.cover(state)
        val names = state.config.phenomena
        val rain = names.labelFor(Phenomenon.RAIN).replaceFirstChar { it.uppercase() }
        val snow = names.labelFor(Phenomenon.SNOW).replaceFirstChar { it.uppercase() }
        val cold = names.labelFor(Phenomenon.COLD_NIGHT)
        return when (after) {
            Phenomenon.RAIN -> listOf(
                when (cover) {
                    WeatherExposure.Cover.ROCK_HOLE -> "$rain begins outside the small hole in the rocks, dry."
                    WeatherExposure.Cover.WOODS -> "$rain begins to fall through the branches."
                    WeatherExposure.Cover.OPEN -> "$rain begins to fall on your skin."
                },
            )
            Phenomenon.STORM -> listOf(
                when (cover) {
                    WeatherExposure.Cover.ROCK_HOLE -> "Thunder rumbles nearby."
                    WeatherExposure.Cover.WOODS -> "Thunder rumbles nearby. $rain begins to fall through the branches."
                    WeatherExposure.Cover.OPEN -> "$rain beats on your skin and thunder rumbles nearby."
                },
            )
            Phenomenon.SNOW -> listOf(
                when (cover) {
                    WeatherExposure.Cover.ROCK_HOLE -> "$snow begins to fall outside the small hole in the rocks, dry."
                    WeatherExposure.Cover.WOODS -> "$snow begins to fall through the branches."
                    WeatherExposure.Cover.OPEN -> "$snow begins to settle on your skin."
                },
            )
            Phenomenon.COLD_NIGHT -> if (cover == WeatherExposure.Cover.ROCK_HOLE) emptyList() else listOf("The $cold air bites at you.")
            else -> emptyList()
        }
    }

    /**
     * Cover threshold alert. Entering the dry rock hole or woods during rain or snow stops rain
     * or snow landing on her skin. Leaving cover into rain or snow starts it again. Same-cover
     * moves produce no alert.
     */
    fun coverAlerts(before: WorldState, after: WorldState): List<String> {
        val beforeCover = WeatherExposure.cover(before)
        val afterCover = WeatherExposure.cover(after)
        if (beforeCover == afterCover) return emptyList()
        val weather = WorldWeather.weatherAt(after)
        val names = after.config.phenomena
        val label = when (weather) {
            Phenomenon.RAIN -> names.labelFor(Phenomenon.RAIN)
            Phenomenon.STORM -> names.labelFor(Phenomenon.RAIN)
            Phenomenon.SNOW -> names.labelFor(Phenomenon.SNOW)
            else -> return emptyList()
        }
        val mid = label.replaceFirstChar { it.lowercaseChar() }
        val cap = label.replaceFirstChar { it.uppercase() }
        return if (afterCover != WeatherExposure.Cover.OPEN) {
            listOf("The $mid no longer falls on your skin.")
        } else {
            listOf("$cap falls on your skin.")
        }
    }

    fun darknessAlert(beforeSlot: Long, afterSlot: Long): List<String> {
        val wasDark = WorldClock.isDarkHour(WorldClock.hourOf(beforeSlot))
        val isDark = WorldClock.isDarkHour(WorldClock.hourOf(afterSlot))
        return if (!wasDark && isDark) listOf("Darkness falls.") else emptyList()
    }
}
