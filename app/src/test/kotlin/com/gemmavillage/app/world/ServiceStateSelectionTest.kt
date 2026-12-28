package com.gemmavillage.app.world

import com.gemmavillage.core.world.WorldKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServiceStateSelectionTest {
    private fun state(kind: WorldKind, paused: Boolean, clock: String) = ServiceState(
        running = true,
        paused = paused,
        notificationText = clock,
        worldKind = kind,
    )

    @Test
    fun runningTestWorldBeatsPausedLivingWorld() {
        val living = state(WorldKind.LIVING, paused = true, clock = "Day 3 · 09:00")
        val test = state(WorldKind.TEST, paused = false, clock = "Day 1 · 06:15")
        assertEquals(test, selectServiceState(living, test, WorldKind.LIVING))
    }

    @Test
    fun runningWorldBeatsPausedWorldInEitherSlot() {
        val living = state(WorldKind.LIVING, paused = false, clock = "Day 3 · 10:00")
        val test = state(WorldKind.TEST, paused = true, clock = "Day 2 · 06:00")
        assertEquals(living, selectServiceState(living, test, WorldKind.TEST))
    }

    @Test
    fun pausedWorldKeepsCurrentOwnerWhenNoneAreRunning() {
        val living = state(WorldKind.LIVING, paused = true, clock = "Day 3 · 09:00")
        val test = state(WorldKind.TEST, paused = true, clock = "Day 1 · 06:15")
        assertEquals(test, selectServiceState(living, test, WorldKind.TEST))
    }

    @Test
    fun noActiveWorldClearsServiceState() {
        assertNull(selectServiceState(ServiceState(), ServiceState(), WorldKind.LIVING))
        assertNull(selectServiceState(null, null, null))
    }
}
