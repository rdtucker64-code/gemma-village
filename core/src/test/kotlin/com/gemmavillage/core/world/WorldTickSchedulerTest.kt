package com.gemmavillage.core.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldTickSchedulerTest {
    @Test
    fun tickIsOneSecondAndPromptFiresAtEachSlotStart() {
        val scheduler = WorldTickScheduler(slotDurationMs = 20_000L)
        assertEquals(1000L, scheduler.tickMs)
        assertEquals(1000L, WorldTickScheduler.TICK_MS)

        val firstDue = 1_000L
        scheduler.schedule(firstDue)
        assertFalse(scheduler.isDue(999L))
        assertTrue(scheduler.isDue(firstDue))
        assertEquals(500L, scheduler.msUntilDue(500L))

        // The round ends well inside the 20 s slot: the next prompt fires at the next boundary.
        val timing = scheduler.finishRound(firstDue, 11_000L)
        assertFalse(timing.overran)
        assertEquals(0, timing.missedSlots)
        assertEquals(21_000L, timing.nextDueMs)
        assertEquals(10_000L, timing.tookMs)
        assertFalse(scheduler.isDue(20_999L))
        assertTrue(scheduler.isDue(21_000L))
        assertFalse("Ticks between boundaries do not fire", scheduler.isDue(20_500L))
    }

    @Test
    fun generationOverrunSkipsMissedSlotStartsAndTheyAreNotReplayed() {
        val scheduler = WorldTickScheduler(slotDurationMs = 20_000L)
        scheduler.schedule(1_000L)
        // A round started at 1 s and ended at 26 s: the boundaries at 21 s passed during the round.
        val timing = scheduler.finishRound(1_000L, 26_000L)
        assertTrue(timing.overran)
        assertEquals(1, timing.missedSlots)
        assertEquals(25_000L, timing.tookMs)
        assertEquals(5_000L, timing.overrunMs)
        assertEquals("Next prompt is at 41 s; the skipped 21 s start is not replayed", 41_000L, timing.nextDueMs)
        assertFalse(scheduler.isDue(40_999L))
        assertTrue(scheduler.isDue(41_000L))

        // A long round can skip more than one slot start.
        val long = scheduler.finishRound(41_000L, 95_000L)
        assertEquals(2, long.missedSlots) // 61 s and 81 s
        assertEquals(101_000L, long.nextDueMs)
    }

    @Test
    fun roundFinishingExactlyAtTheBoundaryKeepsTheNextSlotDue() {
        val timing = WorldTickScheduler(slotDurationMs = 20_000L).finishRound(0L, 20_000L)
        assertFalse(timing.overran)
        assertEquals(0, timing.missedSlots)
        assertEquals(20_000L, timing.nextDueMs)

        val early = WorldTickScheduler(slotDurationMs = 20_000L).finishRound(0L, 5_000L)
        assertEquals(0, early.missedSlots)
        assertEquals(20_000L, early.nextDueMs)
    }

    @Test
    fun fastClockStartsTheNextSlotAfterTheRoundEndsAndNeverSkipsAnHour() {
        val scheduler = WorldTickScheduler(slotDurationMs = 20_000L)
        scheduler.schedule(1_000L)
        // A slow generation ran 45 s past the 20 s slot. No slot start is skipped: the next one
        // is one small delay after the round ended.
        val timing = scheduler.finishRound(1_000L, 46_000L, afterEndDelayMs = WorldTickScheduler.TEST_NEXT_SLOT_DELAY_MS)
        assertTrue(timing.overran)
        assertEquals(0, timing.missedSlots)
        assertEquals(45_000L, timing.tookMs)
        assertEquals(25_000L, timing.overrunMs)
        assertEquals(47_000L, timing.nextDueMs)
        assertFalse(scheduler.isDue(46_999L))
        assertTrue(scheduler.isDue(47_000L))

        // A round much longer than several slots still skips nothing.
        val long = scheduler.finishRound(47_000L, 120_000L, afterEndDelayMs = 1_000L)
        assertEquals(0, long.missedSlots)
        assertEquals(121_000L, long.nextDueMs)
    }

    @Test
    fun worldClockAdvancesInSandboxSecondsFromRealTime() {
        // Fast test world: 20 real seconds per sandbox hour, so each tick advances 180 sandbox seconds.
        assertEquals(0, WorldTickScheduler.worldSecondInSlot(0L, 0L, 20_000L))
        assertEquals(180, WorldTickScheduler.worldSecondInSlot(0L, 1_000L, 20_000L))
        assertEquals(1800, WorldTickScheduler.worldSecondInSlot(0L, 10_000L, 20_000L))
        assertEquals(3599, WorldTickScheduler.worldSecondInSlot(0L, 19_999L, 20_000L))
        assertEquals(3599, WorldTickScheduler.worldSecondInSlot(0L, 25_000L, 20_000L))
        assertEquals("Day 1, 06:30:00", WorldClock.clockLabelWithSeconds(0L, 1800))
        assertEquals("Day 1, 06:59:59", WorldClock.clockLabelWithSeconds(0L, 3599))
        // Normal world: 30 real seconds per sandbox hour, so one tick is 120 sandbox seconds.
        assertEquals(120, WorldTickScheduler.worldSecondInSlot(0L, 1_000L, WorldClock.NORMAL_SLOT_REAL_MS))
    }
}
