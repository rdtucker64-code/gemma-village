package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WeatherConfig

/**
 * Seeded weather. Conditions are a pure function of world seed, day, and hour block, so a replay
 * with the same seed and config gives the same weather. Labels in [com.gemmavillage.core.config.PhenomenonNames]
 * change words only, never conditions. The old fixed daily schedule is gone.
 *
 * A day has six 4-hour blocks starting at the wake hour: 06-09, 10-13, 14-17, 18-21, 22-01, 02-05.
 * Blocks 4 and 5 (22:00-05:59) are night blocks. Each block picks one phenomenon from a seeded
 * roll, so weather varies across days and seeds and changes at block boundaries.
 */
object WorldWeather {
    private const val DAY_SALT = 733
    private const val NIGHT_SALT = 911

    /** Weather at the state's current slot. */
    fun weatherAt(state: WorldState): Phenomenon = weatherFor(state.seed, state.slot)

    /** Weather for a seed at a clock slot. */
    fun weatherFor(seed: Long, slot: Long): Phenomenon =
        weatherFor(seed, WorldClock.dayOf(slot), WorldClock.hourOf(slot))

    /** Weather for a seed, world day, and hour of day. */
    fun weatherFor(seed: Long, day: Int, hour: Int): Phenomenon {
        require(day >= 1) { "Day must be at least 1." }
        require(hour in 0..23) { "Hour must be 0..23." }
        val block = blockOf(hour)
        val roll = hash01(seed, day, block, if (block >= nightBlockStart()) NIGHT_SALT else DAY_SALT)
        return if (block >= nightBlockStart()) pickNight(roll) else pickDay(roll)
    }

    /** Hour block index 0..5 for an hour of day, counting from the wake hour. */
    fun blockOf(hour: Int): Int {
        val offset = (hour - WorldClock.WAKE_HOUR + WorldClock.SLOTS_PER_DAY) % WorldClock.SLOTS_PER_DAY
        return offset / WeatherConfig.BLOCK_HOURS
    }

    fun configSummary(config: WeatherConfig = WeatherConfig.CURRENT): String = WeatherConfig.summary(config)

    private fun nightBlockStart(): Int =
        ((22 - WorldClock.WAKE_HOUR + WorldClock.SLOTS_PER_DAY) % WorldClock.SLOTS_PER_DAY) / WeatherConfig.BLOCK_HOURS

    private fun pickDay(roll: Double): Phenomenon = when {
        roll < 0.42 -> Phenomenon.CLEAR
        roll < 0.62 -> Phenomenon.RAIN
        roll < 0.82 -> Phenomenon.WARM_DAY
        roll < 0.91 -> Phenomenon.STORM
        else -> Phenomenon.SNOW
    }

    private fun pickNight(roll: Double): Phenomenon = when {
        roll < 0.34 -> Phenomenon.CLEAR
        roll < 0.66 -> Phenomenon.COLD_NIGHT
        roll < 0.82 -> Phenomenon.RAIN
        roll < 0.92 -> Phenomenon.SNOW
        else -> Phenomenon.STORM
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
