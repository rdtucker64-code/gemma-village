package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon

/**
 * Hourly sandbox clock.
 *
 * One world day has 24 hourly slots. Slot 0 is day 1, 06:00. Day d starts at 06:00; the night
 * from 00:00 to 06:00 still belongs to the day that just ended. At normal speed one sandbox hour
 * is 30 real seconds, so one world day is 12 real minutes.
 */
object WorldClock {
    const val SLOTS_PER_DAY = 24
    const val NORMAL_SLOT_REAL_MS = 30L * 1000L
    const val FAST_SLOT_REAL_MS = 20L * 1000L
    const val NIGHT_START_HOUR = 21
    const val WAKE_HOUR = 6

    fun dayOf(slot: Long): Int = 1 + (slot / SLOTS_PER_DAY).toInt()

    /** Hour of day in 0..23 at the start of the slot. */
    fun hourOf(slot: Long): Int = ((WAKE_HOUR + (slot % SLOTS_PER_DAY)) % SLOTS_PER_DAY).toInt()

    fun slotOf(day: Int, hour: Int): Long {
        require(day >= 1) { "Day must be at least 1." }
        require(hour in 0..23) { "Hour must be 0..23." }
        val offset = (hour - WAKE_HOUR + SLOTS_PER_DAY) % SLOTS_PER_DAY
        return (day - 1).toLong() * SLOTS_PER_DAY + offset
    }

    /** First slot at the wake hour after [slot]. */
    fun sleepUntilSlot(slot: Long): Long = ((slot / SLOTS_PER_DAY) + 1L) * SLOTS_PER_DAY

    /** True from 21:00 through 05:59: a sleep call then means night sleep. */
    fun isNightSleepHour(hour: Int): Boolean = hour >= NIGHT_START_HOUR || hour < WAKE_HOUR

    fun isWakeSlot(slot: Long): Boolean = slot % SLOTS_PER_DAY == 0L

    fun isNight(hour: Int): Boolean = hour >= 21 || hour < 6

    fun periodLabel(hour: Int): String = when (hour) {
        in 6..11 -> "morning"
        in 12..17 -> "afternoon"
        in 18..20 -> "evening"
        else -> "night"
    }

    fun clockLabel(slot: Long): String = String.format("Day %d, %02d:00", dayOf(slot), hourOf(slot))

    fun shortLabel(slot: Long): String = String.format("Day %d · %02d:00", dayOf(slot), hourOf(slot))

    /** Clock label with sandbox seconds inside the hour slot (0..3599). */
    fun clockLabelWithSeconds(slot: Long, secondInSlot: Int): String {
        val inSlot = secondInSlot.coerceIn(0, 3599)
        return String.format(
            "Day %d, %02d:%02d:%02d",
            dayOf(slot),
            hourOf(slot),
            inSlot / 60,
            inSlot % 60,
        )
    }

    fun hourLabel(hour: Int): String = String.format("%02d:00", hour)

    /** Day 1 weather: clear 06:00-18:00, rain 18:00-22:00, cold night 22:00-06:00. */
    fun weatherFor(hour: Int): Phenomenon = when (hour) {
        in 6..17 -> Phenomenon.CLEAR
        in 18..21 -> Phenomenon.RAIN
        in 22..23, in 0..5 -> Phenomenon.COLD_NIGHT
        else -> Phenomenon.CLEAR
    }

    /** Real length of one slot. The fast clock exists only for separate test worlds. */
    fun slotDurationRealMs(kind: WorldKind, fastClock: Boolean): Long {
        if (fastClock) {
            require(kind == WorldKind.TEST) { "The fast clock is only allowed in test worlds." }
            return FAST_SLOT_REAL_MS
        }
        return NORMAL_SLOT_REAL_MS
    }
}
