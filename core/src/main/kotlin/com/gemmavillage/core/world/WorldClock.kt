package com.gemmavillage.core.world

import com.gemmavillage.core.config.ClockConfig

/**
 * Fifteen-minute sandbox clock.
 *
 * One world day has 96 turns. Four turns make one in-world hour (15 minutes each). Slot 0 is
 * day 1, 06:00. Day d starts at 06:00; the night from 00:00 to 06:00 still belongs to the day
 * that just ended. The default living-world mapping is one in-world day = 8 real hours
 * (one turn every 5 real minutes) and is configurable through [ClockConfig]. The fast clock is
 * only for separate test worlds.
 *
 * Exact time, day counting, and timestamps stay internal: observer logs, journal metadata,
 * memory retrieval, weather, and body simulation. The resident never sees clock numbers.
 */
object WorldClock {
    const val TURNS_PER_HOUR = 4
    const val TURNS_PER_DAY = 96
    const val MINUTES_PER_TURN = 15
    const val SLOTS_PER_DAY = TURNS_PER_DAY
    const val HOURS_PER_DAY = 24
    const val WAKE_HOUR = 6
    const val DARK_START_HOUR = 21
    const val DEFAULT_REAL_MINUTES_PER_DAY = 8 * 60
    const val FAST_SLOT_REAL_MS = 5L * 1000L
    const val NORMAL_SLOT_REAL_MS =
        DEFAULT_REAL_MINUTES_PER_DAY * 60L * 1000L / TURNS_PER_DAY

    /** Real-time gap between a finished reply and the next prompt. Never advances in-world time. */
    const val DEFAULT_REPLY_DELAY_MS = 5_000L
    const val MIN_REPLY_DELAY_MS = 1_000L
    const val MAX_REPLY_DELAY_MS = 60_000L
    const val REPLY_DELAY_STEP_MS = 1_000L

    /** True when [ms] is inside the allowed pacing range and on the one-second step. */
    fun isValidReplyDelayMs(ms: Long): Boolean =
        ms in MIN_REPLY_DELAY_MS..MAX_REPLY_DELAY_MS && ms % REPLY_DELAY_STEP_MS == 0L

    /** Short label such as "5 s" for logs and observer text. */
    fun replyDelayLabel(ms: Long): String = "${ms / 1000L} s"

    fun dayOf(slot: Long): Int = 1 + (slot / TURNS_PER_DAY).toInt()

    /** Hour of day in 0..23 at the start of the turn. */
    fun hourOf(slot: Long): Int =
        ((WAKE_HOUR + (slot / TURNS_PER_HOUR) % HOURS_PER_DAY) % HOURS_PER_DAY).toInt()

    /** Minute of hour (0, 15, 30, 45) at the start of the turn. */
    fun minuteOf(slot: Long): Int = ((slot % TURNS_PER_HOUR) * MINUTES_PER_TURN).toInt()

    /** Turn index inside the world day, 0..95. */
    fun turnOfDay(slot: Long): Int = (slot % TURNS_PER_DAY).toInt()

    fun slotOf(day: Int, hour: Int, minute: Int = 0): Long {
        require(day >= 1) { "Day must be at least 1." }
        require(hour in 0..23) { "Hour must be 0..23." }
        require(minute in 0..59 && minute % MINUTES_PER_TURN == 0) {
            "Minute must be 0, 15, 30, or 45."
        }
        val hourOffset = (hour - WAKE_HOUR + HOURS_PER_DAY) % HOURS_PER_DAY
        val turnsInHour = minute / MINUTES_PER_TURN
        return (day - 1).toLong() * TURNS_PER_DAY + hourOffset.toLong() * TURNS_PER_HOUR + turnsInHour
    }

    /** First turn of a given day at the wake hour. */
    fun dayStartSlot(day: Int): Long = slotOf(day, WAKE_HOUR, 0)

    fun isWakeSlot(slot: Long): Boolean = slot % TURNS_PER_DAY == 0L

    fun isHourStart(slot: Long): Boolean = slot % TURNS_PER_HOUR == 0L

    fun isNight(hour: Int): Boolean = hour >= DARK_START_HOUR || hour < WAKE_HOUR

    fun isDarkHour(hour: Int): Boolean = hour >= DARK_START_HOUR || hour < WAKE_HOUR

    fun periodLabel(hour: Int): String = when (hour) {
        in 6..11 -> "morning"
        in 12..17 -> "afternoon"
        in 18..20 -> "evening"
        else -> "night"
    }

    fun timeLabel(hour: Int, minute: Int): String =
        String.format("%02d:%02d", hour, minute.coerceIn(0, 59))

    fun timeLabel(slot: Long): String = timeLabel(hourOf(slot), minuteOf(slot))

    fun clockLabel(slot: Long): String = "Day ${dayOf(slot)}, ${timeLabel(slot)}"

    fun shortLabel(slot: Long): String = "Day ${dayOf(slot)} · ${timeLabel(slot)}"

    /** Clock label with sandbox seconds inside the 15-minute turn (0..899). */
    fun clockLabelWithSeconds(slot: Long, secondInTurn: Int): String {
        val inTurn = secondInTurn.coerceIn(0, MINUTES_PER_TURN * 60 - 1)
        val baseMinute = minuteOf(slot) + inTurn / 60
        return String.format(
            "Day %d, %02d:%02d:%02d",
            dayOf(slot),
            hourOf(slot),
            baseMinute,
            inTurn % 60,
        )
    }

    fun hourLabel(hour: Int): String = String.format("%02d:00", hour)

    /** Sandbox seconds inside the turn (0..899) at [nowMs], scaled from real time. */
    fun worldSecondInTurn(slotStartMs: Long, nowMs: Long, slotDurationMs: Long): Int {
        val elapsed = (nowMs - slotStartMs).coerceIn(0L, slotDurationMs)
        val maxSecond = MINUTES_PER_TURN * 60 - 1
        return ((elapsed * (MINUTES_PER_TURN * 60L)) / slotDurationMs).toInt().coerceIn(0, maxSecond)
    }

    /** Real length of one turn. The fast clock exists only for separate test worlds. */
    fun slotDurationRealMs(
        kind: WorldKind,
        fastClock: Boolean,
        realMinutesPerDay: Int = DEFAULT_REAL_MINUTES_PER_DAY,
    ): Long {
        if (fastClock) {
            require(kind == WorldKind.TEST) { "The fast clock is only allowed in test worlds." }
            return FAST_SLOT_REAL_MS
        }
        val minutes = realMinutesPerDay.coerceAtLeast(TURNS_PER_DAY)
        return (minutes * 60_000L) / TURNS_PER_DAY
    }

    fun slotDurationRealMs(kind: WorldKind, fastClock: Boolean, clock: ClockConfig): Long =
        slotDurationRealMs(kind, fastClock, clock.realMinutesPerDay)

    /** Prompt due time after a reply ends, using the locked real-time pacing delay only. */
    fun nextPromptDueMs(replyEndedMs: Long, replyDelayMs: Long): Long = replyEndedMs + replyDelayMs
}
