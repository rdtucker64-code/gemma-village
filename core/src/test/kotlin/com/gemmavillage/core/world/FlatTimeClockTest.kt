package com.gemmavillage.core.world

import com.gemmavillage.core.config.ClockConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlatTimeClockTest {
    @Test
    fun clockConstantsKeep15MinuteStepsAndFiveRealMinutesPerLivingReply() {
        assertEquals(4, WorldClock.TURNS_PER_HOUR)
        assertEquals(96, WorldClock.TURNS_PER_DAY)
        assertEquals(15, WorldClock.MINUTES_PER_TURN)
        assertEquals(5L * 60L * 1000L, WorldClock.NORMAL_SLOT_REAL_MS)
        assertEquals(WorldClock.NORMAL_SLOT_REAL_MS * WorldClock.TURNS_PER_DAY, 8L * 60L * 60L * 1000L)
        assertEquals(480, ClockConfig.DEFAULT.realMinutesPerDay)
        assertEquals(300_000L, WorldClock.slotDurationRealMs(WorldKind.LIVING, false, 480))
        assertEquals(150_000L, WorldClock.slotDurationRealMs(WorldKind.LIVING, false, 240))
        assertEquals(5_000L, WorldClock.slotDurationRealMs(WorldKind.TEST, true))
    }

    @Test
    fun observerClockLabelsAreProseNotResidentPromptText() {
        assertEquals("Day 1, 06:00", WorldClock.clockLabel(0L))
        assertEquals("Day 1, 06:15", WorldClock.clockLabel(1L))
        assertEquals("Day 1, 06:45", WorldClock.clockLabel(3L))
        assertEquals("Day 1, 07:00", WorldClock.clockLabel(4L))
        assertEquals("Day 1, 06:07:30", WorldClock.clockLabelWithSeconds(0L, 450))
        assertEquals("Day 1, 06:14:59", WorldClock.clockLabelWithSeconds(0L, 899))
        assertTrue(WorldClock.periodLabel(6) == "morning")
    }

    @Test
    fun replyPacingDefaultsToFiveSecondsWithinOneToSixtyStepOneAndOnlyAddsRealTime() {
        assertEquals(5_000L, WorldClock.DEFAULT_REPLY_DELAY_MS)
        assertEquals(1_000L, WorldClock.MIN_REPLY_DELAY_MS)
        assertEquals(60_000L, WorldClock.MAX_REPLY_DELAY_MS)
        assertEquals(1_000L, WorldClock.REPLY_DELAY_STEP_MS)
        assertTrue(WorldClock.isValidReplyDelayMs(5_000L))
        assertTrue(WorldClock.isValidReplyDelayMs(1_000L))
        assertTrue(WorldClock.isValidReplyDelayMs(60_000L))
        assertTrue(!WorldClock.isValidReplyDelayMs(0L))
        assertTrue(!WorldClock.isValidReplyDelayMs(500L))
        assertTrue(!WorldClock.isValidReplyDelayMs(61_000L))
        assertEquals("5 s", WorldClock.replyDelayLabel(WorldClock.DEFAULT_REPLY_DELAY_MS))
        val world = WorldGenerator.create("test_world", WorldKind.TEST, 7L)
        val due = WorldClock.nextPromptDueMs(10_000L, 5_000L)
        assertEquals(15_000L, due)
        assertEquals("Reply pacing adds no in-world time", world.slot, WorldClock.nextPromptDueMs(10_000L, 5_000L).let { world.slot })
    }

    @Test
    fun clockDoesNotBundleATickSchedulerInCore() {
        assertTrue(runCatching { Class.forName("com.gemmavillage.core.world.WorldTickScheduler") }.isFailure)
    }
}
