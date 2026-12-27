package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.Phenomenon

/**
 * Maps stored body numbers to descriptive sensations for the resident. Descriptive only:
 * no advice, no goals, and no numbers. The underlying numbers stay in world state and the
 * observer log. Thresholds come from [BodyRuleConfig] and are written into the run log header.
 */
object BodySensations {
    fun energyLine(energy: Int, body: BodyRuleConfig, enabled: Boolean): String? {
        if (!enabled) return null
        return when {
            energy <= 0 -> "Your body has no strength left. Your eyes keep closing."
            energy <= body.energyVeryHeavyThreshold -> "Your limbs feel very heavy. Your eyes keep closing."
            energy <= body.energyHeavyThreshold -> "Your limbs feel heavy. Your thoughts slow."
            energy <= body.energyTiredThreshold -> "You feel a little tired."
            else -> "You feel strong and rested."
        }
    }

    fun hungerLine(hunger: Int, body: BodyRuleConfig, enabled: Boolean): String? {
        if (!enabled) return null
        return when {
            hunger >= body.hungerAchingThreshold -> "Your stomach aches with hunger."
            hunger >= body.hungerEmptyThreshold -> "Your stomach feels empty."
            hunger >= body.hungerHollowThreshold -> "Your stomach feels hollow."
            else -> "Your stomach feels settled."
        }
    }

    fun healthLine(health: Int, body: BodyRuleConfig): String = when {
        health <= body.healthSoreThreshold -> "You are sore and hurt."
        health <= body.healthWornThreshold -> "You ache and feel worn."
        health <= body.healthAchingThreshold -> "You are a little sore."
        else -> "You feel well."
    }

    /** Weather sensations from the current sky. Plain words only; labels come from stored config. */
    fun weatherLines(state: WorldState): List<String> {
        val weather = WorldWeather.weatherAt(state)
        val label = state.config.phenomena.labelFor(weather)
        val lines = ArrayList<String>()
        when (weather) {
            Phenomenon.RAIN -> lines += "You feel $label on your skin."
            Phenomenon.STORM -> lines += "You feel the $label around you."
            Phenomenon.SNOW -> lines += "You feel $label on your skin."
            Phenomenon.COLD_NIGHT -> if (!state.isAtHome()) lines += "The $label air bites at you."
            else -> Unit
        }
        return lines
    }

    /** Current body and sky sensations, one per line. */
    fun lines(state: WorldState): List<String> {
        val body = state.body
        val toggles = state.config.body
        val lines = ArrayList<String>()
        energyLine(state.resident.energy, body, toggles.energyEnabled)?.let { lines += it }
        hungerLine(state.resident.hunger, body, toggles.hungerEnabled)?.let { lines += it }
        lines += healthLine(state.resident.health, body)
        lines += weatherLines(state)
        return lines
    }

    /** Short joined sensation text for a world result or a journal day line. */
    fun short(state: WorldState): String = lines(state).joinToString(" ")

    /** Stored thresholds and pressures for the run log header. */
    fun configSummary(body: BodyRuleConfig): String {
        val thresholds =
            "hunger >=${body.hungerAchingThreshold} aching, >=${body.hungerEmptyThreshold} empty, " +
                ">=${body.hungerHollowThreshold} hollow, else settled | " +
                "energy <=0 spent, <=${body.energyVeryHeavyThreshold} very heavy, " +
                "<=${body.energyHeavyThreshold} heavy, <=${body.energyTiredThreshold} tired, else rested | " +
                "health <=${body.healthSoreThreshold} sore, <=${body.healthWornThreshold} worn, " +
                "<=${body.healthAchingThreshold} a little sore, else well"
        val pressures =
            "start energy ${body.startEnergy}, baseline awake -${body.awakeEnergyDrain} every ${body.awakeEnergyDrainEveryTurns} turns | " +
                "hunger +${body.hungerPerTurn} every ${body.hungerGainEveryTurns} awake turns, berry -${body.berryHungerDelta} | " +
                "walk ${body.walkEnergyPerTile}/tile at ${body.walkTilesPerTurn} tiles/turn, take ${body.takeEnergy}, eat ${body.eatEnergy}, " +
                "take ${body.takeDurationTurns} turn, eat ${body.eatDurationTurns} turn, combine ${body.combineDurationTurns} turns, place ${body.placeDurationTurns} turn | " +
                "rest +${body.restEnergyPerTurn}/turn capped +${body.restMaxEnergyPerAwakePeriod}/awake period | " +
                "nap ${body.napTurns} turns +${body.napEnergyPerTurn}/turn, max ${body.maxNapsBetweenLongRests} between long rests | " +
                "long rest ${body.longRestTurns} turns +${body.longRestEnergyPerTurn}/turn, exposed -${body.sleepExposedPenaltyPerTurn}, " +
                "cold -${body.sleepColdPenaltyPerTurn}, wet -${body.sleepWetPenaltyPerTurn}, hungry >=${body.hungerHighThreshold} halves, " +
                "exposed health -${body.sleepExposedHealthLossPerHour}/hour, health floor ${body.healthFloor} | " +
                "collapse wake at energy ${body.collapseWakeEnergy} | " +
                "compression every ${body.compressionIntervalTurns} awake turns, before sleep after ${body.compressionBeforeSleepTurns} turns"
        return "thresholds: $thresholds || pressures: $pressures"
    }
}
