package com.gemmavillage.core.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldTickSchedulerTest {
    @Test
    fun clockConstantsGive96TurnsPerDayAndFiveRealMinutesPerLivingTurn() {
        assertEquals(4, WorldClock.TURNS_PER_HOUR)
        assertEquals(96, WorldClock.TURNS_PER_DAY)
        assertEquals(15, WorldClock.MINUTES_PER_TURN)
        assertEquals(5L * 60L * 1000L, WorldClock.NORMAL_SLOT_REAL_MS)
        assertEquals(WorldClock.NORMAL_SLOT_REAL_MS * WorldClock.TURNS_PER_DAY, 8L * 60L * 60L * 1000L)
        assertEquals(480, com.gemmavillage.core.config.ClockConfig.DEFAULT.realMinutesPerDay)
        assertEquals(300_000L, WorldClock.slotDurationRealMs(WorldKind.LIVING, false, 480))
        assertEquals(150_000L, WorldClock.slotDurationRealMs(WorldKind.LIVING, false, 240))
    }

    @Test
    fun tickIsOneSecondAndPromptFiresAtEachTurnStart() {
        val scheduler = WorldTickScheduler(slotDurationMs = 300_000L)
        assertEquals(1000L, scheduler.tickMs)
        assertEquals(1000L, WorldTickScheduler.TICK_MS)

        val firstDue = 1_000L
        scheduler.schedule(firstDue)
        assertFalse(scheduler.isDue(999L))
        assertTrue(scheduler.isDue(firstDue))
        assertEquals(500L, scheduler.msUntilDue(500L))

        val timing = scheduler.finishRound(firstDue, 11_000L)
        assertFalse(timing.overran)
        assertEquals(0, timing.missedSlots)
        assertEquals(301_000L, timing.nextDueMs)
        assertEquals(10_000L, timing.tookMs)
        assertFalse(scheduler.isDue(300_999L))
        assertTrue(scheduler.isDue(301_000L))
        assertFalse("Ticks between boundaries do not fire", scheduler.isDue(300_500L))
    }

    @Test
    fun generationOverrunSkipsMissedTurnStartsAndTheyAreNotReplayed() {
        val scheduler = WorldTickScheduler(slotDurationMs = 300_000L)
        scheduler.schedule(1_000L)
        val timing = scheduler.finishRound(1_000L, 326_000L)
        assertTrue(timing.overran)
        assertEquals(1, timing.missedSlots)
        assertEquals(325_000L, timing.tookMs)
        assertEquals(25_000L, timing.overrunMs)
        assertEquals("Next prompt is at 601 s; the skipped 301 s start is not replayed", 601_000L, timing.nextDueMs)
        assertFalse(scheduler.isDue(600_999L))
        assertTrue(scheduler.isDue(601_000L))

        val long = scheduler.finishRound(601_000L, 1_295_000L)
        assertEquals(2, long.missedSlots) // 901 s and 1201 s
        assertEquals(1_501_000L, long.nextDueMs)
    }

    @Test
    fun roundFinishingExactlyAtTheBoundaryKeepsTheNextTurnDue() {
        val timing = WorldTickScheduler(slotDurationMs = 300_000L).finishRound(0L, 300_000L)
        assertFalse(timing.overran)
        assertEquals(0, timing.missedSlots)
        assertEquals(300_000L, timing.nextDueMs)

        val early = WorldTickScheduler(slotDurationMs = 300_000L).finishRound(0L, 5_000L)
        assertEquals(0, early.missedSlots)
        assertEquals(300_000L, early.nextDueMs)
    }

    @Test
    fun fastClockStartsTheNextTurnAfterTheRoundEndsAndNeverSkipsATurn() {
        val scheduler = WorldTickScheduler(slotDurationMs = WorldClock.FAST_SLOT_REAL_MS)
        scheduler.schedule(1_000L)
        val timing = scheduler.finishRound(1_000L, 46_000L, afterEndDelayMs = WorldTickScheduler.TEST_NEXT_SLOT_DELAY_MS)
        assertTrue(timing.overran)
        assertEquals(0, timing.missedSlots)
        assertEquals(45_000L, timing.tookMs)
        assertEquals(40_000L, timing.overrunMs)
        assertEquals(47_000L, timing.nextDueMs)
        assertFalse(scheduler.isDue(46_999L))
        assertTrue(scheduler.isDue(47_000L))

        val long = scheduler.finishRound(47_000L, 120_000L, afterEndDelayMs = 1_000L)
        assertEquals(0, long.missedSlots)
        assertEquals(121_000L, long.nextDueMs)
    }

    @Test
    fun worldClockAdvancesInSandboxSecondsFromRealTimeAndKeeps15MinuteLabels() {
        // Fast test world: 5 real seconds per 15-minute turn.
        assertEquals(0, WorldTickScheduler.worldSecondInSlot(0L, 0L, 5_000L))
        assertEquals(90, WorldTickScheduler.worldSecondInSlot(0L, 500L, 5_000L))
        assertEquals(450, WorldTickScheduler.worldSecondInSlot(0L, 2_500L, 5_000L))
        assertEquals(899, WorldTickScheduler.worldSecondInSlot(0L, 4_999L, 5_000L))
        assertEquals(899, WorldTickScheduler.worldSecondInSlot(0L, 25_000L, 5_000L))
        assertEquals("Day 1, 06:07:30", WorldClock.clockLabelWithSeconds(0L, 450))
        assertEquals("Day 1, 06:14:59", WorldClock.clockLabelWithSeconds(0L, 899))
        assertEquals("Day 1, 06:15", WorldClock.clockLabel(1L))
        assertEquals("Day 1, 06:45", WorldClock.clockLabel(3L))
        assertEquals("Day 1, 07:00", WorldClock.clockLabel(4L))
        assertEquals(3, WorldTickScheduler.worldSecondInSlot(0L, 1_000L, WorldClock.NORMAL_SLOT_REAL_MS))
        assertEquals(899, WorldClock.worldSecondInTurn(0L, WorldClock.NORMAL_SLOT_REAL_MS, WorldClock.NORMAL_SLOT_REAL_MS))
    }
}
