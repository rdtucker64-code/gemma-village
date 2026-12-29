package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.PublicEvent
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObserverStopTest {
    private class StopPort : TurnPort {
        var consumingSlot: Boolean? = null
        var finishedState: WorldState? = null
        var savedCall = false
        var savedJournal: JournalEntry? = null

        override fun turnExists(turnId: String): Boolean = false
        override fun startTurn(turn: TurnSpec, nowMs: Long): Boolean = true
        override fun callExists(callId: String): Boolean = false
        override fun saveCall(call: AppliedCall, turnId: String, nowMs: Long): Boolean {
            savedCall = true
            return true
        }

        override fun saveJournal(entry: JournalEntry, turnId: String, nowMs: Long) {
            savedJournal = entry
        }

        override fun finishTurn(
            turn: TurnSpec,
            outcome: TurnOutcome,
            state: WorldState,
            nowMs: Long,
            bodyStats: String,
            perceptionSummary: String,
            warnings: List<String>,
            durationMs: Long,
            consumingSlot: Boolean,
        ) {
            this.consumingSlot = consumingSlot
            this.finishedState = state
        }
    }

    @Test
    fun observerStopConsumesNoSlotMarksNoEventsAndDoesNotResetFailures() {
        val base = WorldGenerator.create("test_world", WorldKind.TEST, 7L)
        val state = base.copy(
            events = listOf(PublicEvent(1, base.slot, "A public event nobody has seen yet.")),
            nextEventId = 2,
            resident = base.resident.copy(eventsSeen = 0),
        )
        val port = StopPort()
        val session = PersistentTestSession()
        val runner = WorldTurnRunner(port = port, shouldStopTurn = { true })
        val run = runner.runTurn(
            state,
            state.slot,
            TurnKind.ACTION,
            emptyList(),
            emptyList(),
            session,
            ModelRunSettings(thinkingBudgetTokens = 512, actionMaxOutputTokens = 1024, journalMaxOutputTokens = 1280),
        )

        assertEquals(TurnPolicy.END_STOP_TURN, run.outcome.endReason)
        assertFalse(run.failed)
        assertFalse(run.outcome.consumedSlot)
        assertFalse("Stop never consumes the slot", port.consumingSlot ?: true)
        assertEquals("Stop does not mark events seen", 0, run.state.resident.eventsSeen)
        assertEquals("Stop does not mark events seen in the port state", 0, port.finishedState?.resident?.eventsSeen)
        assertEquals(state.slot, run.state.slot)
        assertEquals(0, run.outcome.timeAdvancedMinutes)
        assertEquals(0, session.startCount)
        assertNull(port.savedJournal)
        assertFalse(port.savedCall)
        assertFalse("A stopped turn is not a successful turn for failure tracking", TurnPolicy.shouldResetFailureTracker(run.outcome))
        assertTrue(TurnPolicy.isObserverStop(run.outcome))
    }
}
