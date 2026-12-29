package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WeatherConfig
import com.gemmavillage.core.config.WeatherFrequencies

/**
 * Seeded weather. Conditions are a pure function of world seed, day, hour block, and the locked
 * [WeatherFrequencies] weights, so a replay with the same seed and config gives the same weather.
 * Labels in [com.gemmavillage.core.config.PhenomenonNames] change words only, never conditions.
 *
 * A day has six 4-hour blocks starting at the wake hour: 06-09, 10-13, 14-17, 18-21, 22-01, 02-05.
 * Blocks 4 and 5 (22:00-05:59) are night blocks. Each block picks one phenomenon from a seeded
 * roll and the stored day or night weights. Default weights reproduce the earlier picks exactly.
 */
object WorldWeather {
    private const val DAY_SALT = 733
    private const val NIGHT_SALT = 911

    /** Weather at the state's current slot, gated by the world's season config. */
    fun weatherAt(state: WorldState): Phenomenon =
        weatherFor(state.seed, state.slot, state.config.generation.weatherFrequencies, state.config.generation.seasons)

    /** Weather for a seed at a clock slot (optional season gating). */
    fun weatherFor(
        seed: Long,
        slot: Long,
        frequencies: WeatherFrequencies = WeatherFrequencies(),
        seasons: com.gemmavillage.core.config.SeasonConfig? = null,
    ): Phenomenon = weatherFor(seed, WorldClock.dayOf(slot), WorldClock.hourOf(slot), frequencies, seasons)

    /** Weather for a seed, world day, and hour of day (optional season gating). */
    fun weatherFor(
        seed: Long,
        day: Int,
        hour: Int,
        frequencies: WeatherFrequencies = WeatherFrequencies(),
        seasons: com.gemmavillage.core.config.SeasonConfig? = null,
    ): Phenomenon {
        require(day >= 1) { "Day must be at least 1." }
        require(hour in 0..23) { "Hour must be 0..23." }
        val block = blockOf(hour)
        val isNight = block >= nightBlockStart()
        val roll = hash01(seed, day, block, if (isNight) NIGHT_SALT else DAY_SALT)
        val picked = if (isNight) pickNight(roll, frequencies) else pickDay(roll, frequencies)
        return if (seasons != null) {
            WorldSeasons.gatePhenomenon(picked, WorldSeasons.seasonFor(day, seasons), seasons)
        } else {
            picked
        }
    }

    /** Hour block index 0..5 for an hour of day, counting from the wake hour. */
    fun blockOf(hour: Int): Int {
        val offset = (hour - WorldClock.WAKE_HOUR + WorldClock.HOURS_PER_DAY) % WorldClock.HOURS_PER_DAY
        return offset / WeatherConfig.BLOCK_HOURS
    }

    fun configSummary(
        config: WeatherConfig = WeatherConfig.CURRENT,
        frequencies: WeatherFrequencies = WeatherFrequencies(),
    ): String = WeatherConfig.summary(config) + " | frequencies ${frequencies.summary()}"

    private fun nightBlockStart(): Int =
        ((22 - WorldClock.WAKE_HOUR + WorldClock.HOURS_PER_DAY) % WorldClock.HOURS_PER_DAY) / WeatherConfig.BLOCK_HOURS

    private fun pickDay(roll: Double, frequencies: WeatherFrequencies): Phenomenon =
        weightedPick(roll, WeatherFrequencies.DAY_ORDER, frequencies) { frequencies.dayWeight(it) }

    private fun pickNight(roll: Double, frequencies: WeatherFrequencies): Phenomenon =
        weightedPick(roll, WeatherFrequencies.NIGHT_ORDER, frequencies) { frequencies.nightWeight(it) }

    private fun weightedPick(
        roll: Double,
        order: List<Phenomenon>,
        frequencies: WeatherFrequencies,
        weight: (Phenomenon) -> Int,
    ): Phenomenon {
        val total = order.sumOf { weight(it) }
        var threshold = roll * total
        for (phenomenon in order) {
            threshold -= weight(phenomenon)
            if (threshold < 0.0) return phenomenon
        }
        return order.last()
    }

    private fun hash01(seed: Long, x: Int, y: Int, salt: Int): Double {
        var h = seed * 6364136223846793005L +
            x * 1442695040888963407L +
            y * -7046029254386353131L +
            salt * -4658895280553007687L
        h = (h xor (h ushr 30)) * -4658895280553007687L
        h = h xor (h ushr 27)
        h *= -7723592293110705685L
        h = h xor (h ushr 31)
        return (h ushr 11).toDouble() / (1L shl 53).toDouble()
    }
}
