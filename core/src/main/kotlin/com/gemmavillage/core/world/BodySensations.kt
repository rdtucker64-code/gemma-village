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

    const val KEY_ENERGY_SPENT = "energy.spent"
    const val KEY_ENERGY_VERY_HEAVY = "energy.veryHeavy"
    const val KEY_ENERGY_HEAVY = "energy.heavy"
    const val KEY_ENERGY_TIRED = "energy.tired"
    const val KEY_HUNGER_ACHING = "hunger.aching"
    const val KEY_HUNGER_EMPTY = "hunger.empty"
    const val KEY_HUNGER_HOLLOW = "hunger.hollow"
    const val KEY_HEALTH_SORE = "health.sore"
    const val KEY_HEALTH_WORN = "health.worn"
    const val KEY_HEALTH_ACHING = "health.aching"
    const val KEY_REST_REFUSAL = "refusal.rest"
    const val DEFAULT_REST_REFUSAL = "You have too much energy to rest."

    val EDITABLE_TEXTS: List<Pair<String, String>> = listOf(
        KEY_ENERGY_SPENT to "Your body has no energy left. Your eyes keep closing.",
        KEY_ENERGY_VERY_HEAVY to "Your limbs feel very heavy. Your eyes keep closing.",
        KEY_ENERGY_HEAVY to "Your limbs feel heavy. Your thoughts slow.",
        KEY_ENERGY_TIRED to "You feel a little tired.",
        KEY_HUNGER_ACHING to "Your stomach aches with hunger.",
        KEY_HUNGER_EMPTY to "Your stomach feels empty.",
        KEY_HUNGER_HOLLOW to "Your stomach feels hollow.",
        KEY_HEALTH_SORE to "You are sore and hurt.",
        KEY_HEALTH_WORN to "You ache and feel worn.",
        KEY_HEALTH_ACHING to "You are a little sore.",
    )

    val EDITABLE_REFUSAL_TEXTS: List<Pair<String, String>> = listOf(
        KEY_REST_REFUSAL to DEFAULT_REST_REFUSAL,
    )

    private fun text(texts: Map<String, String>, key: String, default: String): String =
        texts[key]?.trim()?.takeIf { it.isNotEmpty() } ?: default

    fun restRefusalLine(body: BodyRuleConfig): String =
        text(body.sensationTexts, KEY_REST_REFUSAL, DEFAULT_REST_REFUSAL)

    fun energyLine(
        energy: Int,
        body: BodyRuleConfig,
        enabled: Boolean,
        texts: Map<String, String> = body.sensationTexts,
    ): String? {
        if (!enabled) return null
        return when {
            energy <= 0 -> text(texts, KEY_ENERGY_SPENT, "Your body has no energy left. Your eyes keep closing.")
            energy <= body.energyVeryHeavyThreshold ->
                text(texts, KEY_ENERGY_VERY_HEAVY, "Your limbs feel very heavy. Your eyes keep closing.")
            energy <= body.energyHeavyThreshold ->
                text(texts, KEY_ENERGY_HEAVY, "Your limbs feel heavy. Your thoughts slow.")
            energy <= body.energyTiredThreshold -> text(texts, KEY_ENERGY_TIRED, "You feel a little tired.")
            else -> null
        }
    }

    fun hungerLine(
        hunger: Int,
        body: BodyRuleConfig,
        enabled: Boolean,
        texts: Map<String, String> = body.sensationTexts,
    ): String? {
        if (!enabled) return null
        return when {
            hunger >= body.hungerAchingThreshold -> text(texts, KEY_HUNGER_ACHING, "Your stomach aches with hunger.")
            hunger >= body.hungerEmptyThreshold -> text(texts, KEY_HUNGER_EMPTY, "Your stomach feels empty.")
            hunger >= body.hungerHollowThreshold -> text(texts, KEY_HUNGER_HOLLOW, "Your stomach feels hollow.")
            else -> null
        }
    }

    fun healthLine(health: Int, body: BodyRuleConfig, texts: Map<String, String> = body.sensationTexts): String? = when {
        health <= body.healthSoreThreshold -> text(texts, KEY_HEALTH_SORE, "You are sore and hurt.")
        health <= body.healthWornThreshold -> text(texts, KEY_HEALTH_WORN, "You ache and feel worn.")
        health <= body.healthAchingThreshold -> text(texts, KEY_HEALTH_ACHING, "You are a little sore.")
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
            from >= 3 && to <= 1 -> "Some energy returns to your limbs. Your thoughts clear."
            from >= 2 && to <= 1 -> "Some energy returns to your limbs."
            to == 0 -> "Your energy has returned."
            else -> "A little energy returns."
        }
    }

    /** Weather sensations from the current sky. Plain words only; labels come from stored config. */
    fun weatherLines(state: WorldState): List<String> {
        val weather = WorldWeather.weatherAt(state)
        val label = state.config.phenomena.labelFor(weather)
        val rainLabel = state.config.phenomena.labelFor(Phenomenon.RAIN)
        val cover = WeatherExposure.cover(state)
        val lines = ArrayList<String>()
        when (weather) {
            Phenomenon.RAIN -> lines += when (cover) {
                WeatherExposure.Cover.ROCK_HOLE -> "${rainLabel.replaceFirstChar { it.uppercase() }} falls outside the small hole in the rocks, dry."
                WeatherExposure.Cover.WOODS -> "${rainLabel.replaceFirstChar { it.uppercase() }} falls through the branches."
                WeatherExposure.Cover.OPEN -> "You feel $rainLabel on your skin."
            }
            Phenomenon.STORM -> lines += when (cover) {
                WeatherExposure.Cover.ROCK_HOLE -> "Thunder rolls nearby."
                WeatherExposure.Cover.WOODS -> "Thunder rolls nearby. ${rainLabel.replaceFirstChar { it.uppercase() }} falls through the branches."
                WeatherExposure.Cover.OPEN -> "Wind and $rainLabel beat on your skin."
            }
            Phenomenon.SNOW -> lines += when (cover) {
                WeatherExposure.Cover.ROCK_HOLE -> "${label.replaceFirstChar { it.uppercase() }} falls outside the small hole in the rocks, dry."
                WeatherExposure.Cover.WOODS -> "${label.replaceFirstChar { it.uppercase() }} falls through the branches."
                WeatherExposure.Cover.OPEN -> "You feel $label on your skin."
            }
            Phenomenon.COLD_NIGHT -> if (cover != WeatherExposure.Cover.ROCK_HOLE) lines += "The $label air bites at you."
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
    fun configSummary(body: BodyRuleConfig, toggles: com.gemmavillage.core.config.BodyRuleToggles = com.gemmavillage.core.config.BodyRuleToggles()): String {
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
                "walk 1/${body.walkTilesPerEnergyUnit} tiles (min ${body.walkMinEnergy}, max ${body.walkMaxEnergy}, no time), direction = sight radius, take ${body.takeEnergy}, eat ${body.eatEnergy}, " +
                "do_nothing ${body.doNothingEnergyCost}, max ${body.maxConsecutiveFreeInfoReplies} free info reply in a row, " +
                "max ${body.maxConsecutiveFreeRefusals} free refusal in a row | " +
                "take ${body.takeDurationTurns} turn, eat ${body.eatDurationTurns} turn, combine ${body.combineDurationTurns} turns, place ${body.placeDurationTurns} turn | " +
                "rest +${body.restEnergyPerTurn}/turn capped +${body.restMaxEnergyPerAwakePeriod}/awake period | " +
                "rest/sleep refused above energy ${body.restRefusalAboveEnergy} | " +
                "long rest ${body.longRestTurns} turns +${body.longRestEnergyPerTurn}/turn, exposed -${body.sleepExposedPenaltyPerTurn}, " +
                "cold -${body.sleepColdPenaltyPerTurn}, wet -${body.sleepWetPenaltyPerTurn}, hungry >=${body.hungerHighThreshold} halves, " +
                "exposed health -${body.sleepExposedHealthLossPerHour}/hour, health floor ${body.healthFloor} | " +
                "collapse wake at energy ${body.collapseWakeEnergy} | " +
                "spent rest (energy <${body.spentEnergyThreshold}) becomes long rest | " +
                "journal before sleep after ${body.compressionBeforeSleepTurns} awake replies, context guard at ${WorldRules.CONTEXT_GUARD_PERCENT}% of context"
        val extended =
            "start hunger ${body.startHunger}, start health ${body.startHealth} | " +
                "berry health +${body.berryHealthDelta} | walk minimum ${body.walkMinEnergy}, rain extra ${body.rainEffortExtra}, " +
                "non-food eat ${body.nonFoodEatEnergy} | sight radius ${body.sightRadius}, vantage sight ${body.vantageSightRadius}, take reach ${body.takeReachTiles} | " +
                "journal max chars ${body.journalMaxChars}, always entries ${body.journalAlwaysEntries}, event max turns ${body.eventMaxTurns} | " +
                "stat names energy=${body.statName("energy", "Energy")}, hunger=${body.statName("hunger", "Hunger")}, " +
                "health=${body.statName("health", "Health")} | " +
                "toggles energy=${toggles.energyEnabled}, hunger=${toggles.hungerEnabled} | " +
                "sensation texts: " + EDITABLE_TEXTS.joinToString(" ; ") { (key, default) ->
                    "$key=${body.sensationTexts[key]?.trim()?.takeIf { it.isNotEmpty() } ?: default}"
                } +
                " | refusal texts: " + EDITABLE_REFUSAL_TEXTS.joinToString(" ; ") { (key, default) ->
                    "$key=${body.sensationTexts[key]?.trim()?.takeIf { it.isNotEmpty() } ?: default}"
                }
        return "thresholds: $thresholds || pressures: $pressures || extended: $extended"
    }
}
