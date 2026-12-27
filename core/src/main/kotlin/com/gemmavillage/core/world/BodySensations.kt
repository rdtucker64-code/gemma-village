package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.Phenomenon

/**
 * Maps stored body numbers to descriptive sensations for the resident. Feeling fine is the
 * absence of a signal: settled/well/rested produce no line. Descriptive only: no advice, no
 * goals, and no numbers. The underlying numbers stay in world state and the observer log.
 */
object BodySensations {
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

    fun energyLine(energy: Int, body: BodyRuleConfig, enabled: Boolean): String? {
        if (!enabled) return null
        return when {
            energy <= 0 -> "Your body has no strength left. Your eyes keep closing."
            energy <= body.energyVeryHeavyThreshold -> "Your limbs feel very heavy. Your eyes keep closing."
            energy <= body.energyHeavyThreshold -> "Your limbs feel heavy. Your thoughts slow."
            energy <= body.energyTiredThreshold -> "You feel a little tired."
            else -> null
        }
    }

    fun hungerLine(hunger: Int, body: BodyRuleConfig, enabled: Boolean): String? {
        if (!enabled) return null
        return when {
            hunger >= body.hungerAchingThreshold -> "Your stomach aches with hunger."
            hunger >= body.hungerEmptyThreshold -> "Your stomach feels empty."
            hunger >= body.hungerHollowThreshold -> "Your stomach feels hollow."
            else -> null
        }
    }

    fun healthLine(health: Int, body: BodyRuleConfig): String? = when {
        health <= body.healthSoreThreshold -> "You are sore and hurt."
        health <= body.healthWornThreshold -> "You ache and feel worn."
        health <= body.healthAchingThreshold -> "You are a little sore."
        else -> null
    }

    /**
     * Plain-words change after eating reduces hunger. A hungry resident always gets a delta line,
     * even inside the same band; crossing into a better band gives a stronger line. A settled
     * resident gets no relief claim.
     */
    fun hungerDeltaLine(before: Int, after: Int, body: BodyRuleConfig, enabled: Boolean): String? {
        if (!enabled || after >= before) return null
        val from = hungerBand(before, body)
        val to = hungerBand(after, body)
        if (from == 0) return null
        return if (to < from) {
            when (from) {
                3 -> if (to == 0) "The ache in your stomach fades." else "The ache in your stomach eases."
                2 -> if (to == 0) "The empty feeling fades." else "The empty feeling eases."
                else -> "The hollow feeling fades."
            }
        } else {
            when (from) {
                3 -> "The ache in your stomach eases a little."
                2 -> "The empty feeling eases a little."
                else -> "The hollow feeling eases a little."
            }
        }
    }

    /** Plain-words change when rest or sleep restores energy. No line when nothing changed. */
    fun energyDeltaLine(before: Int, after: Int, body: BodyRuleConfig, enabled: Boolean): String? {
        if (!enabled || after <= before) return null
        val from = energyBand(before, body)
        val to = energyBand(after, body)
        return when {
            from >= 3 && to <= 1 -> "Some strength returns to your limbs. Your thoughts clear."
            from >= 2 && to <= 1 -> "Some strength returns to your limbs."
            to == 0 -> "Your strength has returned."
            else -> "A little strength returns."
        }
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

    /** Current threshold sensations only. Empty means nothing feels wrong. */
    fun lines(state: WorldState): List<String> {
        val body = state.body
        val toggles = state.config.body
        val lines = ArrayList<String>()
        energyLine(state.resident.energy, body, toggles.energyEnabled)?.let { lines += it }
        hungerLine(state.resident.hunger, body, toggles.hungerEnabled)?.let { lines += it }
        healthLine(state.resident.health, body)?.let { lines += it }
        return lines
    }

    /** Short joined sensation text for a world result, or empty when nothing feels wrong. */
    fun short(state: WorldState): String = lines(state).joinToString(" ")

    /** Stored thresholds and pressures for the run log header. */
    fun configSummary(body: BodyRuleConfig): String {
        val thresholds =
            "hunger >=${body.hungerAchingThreshold} aching, >=${body.hungerEmptyThreshold} empty, " +
                ">=${body.hungerHollowThreshold} hollow, else settled (no line) | " +
                "energy <=0 spent, <=${body.energyVeryHeavyThreshold} very heavy, " +
                "<=${body.energyHeavyThreshold} heavy, <=${body.energyTiredThreshold} tired, else rested (no line) | " +
                "health <=${body.healthSoreThreshold} sore, <=${body.healthWornThreshold} worn, " +
                "<=${body.healthAchingThreshold} a little sore, else well (no line)"
        val pressures =
            "start energy ${body.startEnergy}, baseline awake -${body.awakeEnergyDrain} every ${body.awakeEnergyDrainEveryTurns} turns | " +
                "hunger +${body.hungerPerTurn} every ${body.hungerGainEveryTurns} awake turns, berry -${body.berryHungerDelta} | " +
                "walk ${body.walkEnergyPerTile}/tile at ${body.walkTilesPerTurn} tiles/turn, take ${body.takeEnergy}, eat ${body.eatEnergy}, " +
                "do_nothing ${body.doNothingEnergyCost}, max ${body.maxConsecutiveFreeInfoReplies} free info reply in a row, " +
                "max ${body.maxConsecutiveFreeRefusals} free refusal in a row | " +
                "take ${body.takeDurationTurns} turn, eat ${body.eatDurationTurns} turn, combine ${body.combineDurationTurns} turns, place ${body.placeDurationTurns} turn | " +
                "rest +${body.restEnergyPerTurn}/turn capped +${body.restMaxEnergyPerAwakePeriod}/awake period | " +
                "nap ${body.napTurns} turns +${body.napEnergyPerTurn}/turn, max ${body.maxNapsBetweenLongRests} between long rests | " +
                "long rest ${body.longRestTurns} turns +${body.longRestEnergyPerTurn}/turn, exposed -${body.sleepExposedPenaltyPerTurn}, " +
                "cold -${body.sleepColdPenaltyPerTurn}, wet -${body.sleepWetPenaltyPerTurn}, hungry >=${body.hungerHighThreshold} halves, " +
                "exposed health -${body.sleepExposedHealthLossPerHour}/hour, health floor ${body.healthFloor} | " +
                "collapse wake at energy ${body.collapseWakeEnergy} | " +
                "spent nap/rest (energy <${body.spentEnergyThreshold}) becomes long rest | " +
                "compression every ${body.compressionIntervalTurns} awake action replies, before sleep after ${body.compressionBeforeSleepTurns} replies"
        return "thresholds: $thresholds || pressures: $pressures"
    }
}
