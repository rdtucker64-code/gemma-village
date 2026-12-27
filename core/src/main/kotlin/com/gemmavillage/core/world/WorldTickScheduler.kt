package com.gemmavillage.core.world

import kotlin.math.max

/**
 * 1 Hz scheduler for the hourly world clock.
 *
 * Living world: real elapsed time drives the clock. A prompt fires at each slot start (every
 * [slotDurationMs]). When a round runs past the next slot start, that start is skipped and not
 * replayed; the next prompt fires at the next slot start after the round ends. Missed slots are
 * counted and logged by the caller.
 *
 * Test world fast clock: pass [afterEndDelayMs] to [finishRound]. The next slot starts a short
 * delay after the previous round ends, so generation overruns never skip an in-world hour.
 */
class WorldTickScheduler(
    val slotDurationMs: Long,
    val tickMs: Long = TICK_MS,
) {
    init {
        require(slotDurationMs > 0L) { "Slot duration must be positive." }
        require(tickMs > 0L) { "Tick must be positive." }
    }

    private var nextDueMs: Long = 0L
    private var scheduled: Boolean = false

    fun schedule(firstDueMs: Long) {
        nextDueMs = firstDueMs
        scheduled = true
    }

    fun nextDueMs(): Long = nextDueMs

    fun isDue(nowMs: Long): Boolean = scheduled && nowMs >= nextDueMs

    fun msUntilDue(nowMs: Long): Long = if (!scheduled) 0L else max(0L, nextDueMs - nowMs)

    /**
     * Call once after the round(s) for the slot that started at [slotStartMs] end at [endedMs].
     * With [afterEndDelayMs] null (living world), slot starts that passed before [endedMs] are
     * skipped and counted in [SlotTiming.missedSlots]. With a delay (test fast clock), no start
     * is skipped: the next slot is [afterEndDelayMs] after [endedMs].
     */
    fun finishRound(slotStartMs: Long, endedMs: Long, afterEndDelayMs: Long? = null): SlotTiming {
        val took = (endedMs - slotStartMs).coerceAtLeast(0L)
        if (afterEndDelayMs != null) {
            val next = endedMs + afterEndDelayMs
            nextDueMs = next
            scheduled = true
            return SlotTiming(
                tookMs = took,
                overran = took > slotDurationMs,
                overrunMs = (took - slotDurationMs).coerceAtLeast(0L),
                missedSlots = 0,
                nextDueMs = next,
            )
        }
        val missed = missedSlotStarts(slotStartMs, endedMs, slotDurationMs)
        val next = slotStartMs + (missed + 1L) * slotDurationMs
        nextDueMs = next
        scheduled = true
        return SlotTiming(
            tookMs = took,
            overran = missed > 0,
            overrunMs = (took - slotDurationMs).coerceAtLeast(0L),
            missedSlots = missed,
            nextDueMs = next,
        )
    }

    data class SlotTiming(
        val tookMs: Long,
        val overran: Boolean,
        val overrunMs: Long,
        val missedSlots: Int,
        val nextDueMs: Long,
    )

    companion object {
        const val TICK_MS = 1000L

        /** Test fast clock: the next in-world hour starts this long after the round ends. */
        const val TEST_NEXT_SLOT_DELAY_MS = 1000L

        /**
         * Slot starts after the current slot start that passed strictly before [endedMs].
         * endedMs == next boundary gives 0: the next slot is still due, not skipped.
         */
        fun missedSlotStarts(slotStartMs: Long, endedMs: Long, slotDurationMs: Long): Int {
            var next = slotStartMs + slotDurationMs
            var missed = 0
            while (next < endedMs) {
                next += slotDurationMs
                missed += 1
            }
            return missed
        }

        /** In-world seconds inside the 15-minute turn (0..899) at [nowMs], scaled from real time. */
        fun worldSecondInSlot(slotStartMs: Long, nowMs: Long, slotDurationMs: Long): Int {
            val elapsed = (nowMs - slotStartMs).coerceIn(0L, slotDurationMs)
            val secondsPerTurn = WorldClock.MINUTES_PER_TURN * 60L
            return ((elapsed * secondsPerTurn) / slotDurationMs).toInt().coerceIn(0, (secondsPerTurn - 1L).toInt())
        }
    }
}
