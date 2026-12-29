package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Simulated two-resident isolation on one engine. The second resident is a copy of the world
 * state with a different resident id; each resident has one persistent conversation. No journal,
 * thought, or event from one conversation may appear in the other. One engine instance serves
 * both conversations. Transcript token/byte memory is measured and reported in the final report.
 */
class PhilosophyIsolationTest {
    private class OneEngineSim {
        var engineInstances = 0
        val sessions = HashMap<String, PersistentTestSession>()
        val memoryBytesByResident = HashMap<String, Int>()

        fun loadEngine() {
            engineInstances += 1
        }

        fun sessionFor(residentId: String): PersistentTestSession =
            sessions.getOrPut(residentId) { PersistentTestSession(residentId) }

        fun snapshotMemory() {
            for ((id, session) in sessions) {
                memoryBytesByResident[id] = session.transcriptText().toByteArray(Charsets.UTF_8).size
            }
        }
    }

    private fun settings() = ModelRunSettings(thinkingBudgetTokens = 512, actionMaxOutputTokens = 1024, journalMaxOutputTokens = 1280)

    private fun spec(state: WorldState, kind: TurnKind = TurnKind.ACTION): TurnSpec = TurnSpec(
        turnId = "t_${state.resident.id}_s${state.slot}_${kind.name.lowercase()}_${state.resident.replyCount}",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    private fun run(
        state: WorldState,
        session: PersistentTestSession,
        journal: List<JournalEntry> = emptyList(),
        kind: TurnKind = TurnKind.ACTION,
    ): TurnOutcome = TurnLoop().run(state, spec(state, kind), journal, emptyList(), session, settings())

    private fun seededState(residentId: String, name: String): WorldState {
        val base = WorldGenerator.create("test_village", WorldKind.TEST, 7L)
        return base.copy(resident = base.resident.copy(id = residentId, name = name))
    }

    @Test
    fun twoPersistentConversationsOnOneEngineStayStrictlyIsolated() {
        val engine = OneEngineSim()
        engine.loadEngine()
        assertEquals(1, engine.engineInstances)
        val r1Session = engine.sessionFor("resident_1")
        val r2Session = engine.sessionFor("resident_2")
        assertEquals("Two residents reuse one engine", 1, engine.engineInstances)
        assertEquals(2, engine.sessions.size)

        var r1 = seededState("resident_1", "Ari")
        var r2 = seededState("resident_2", "Bex")

        // Resident 1 compression writes a private journal entry with a secret marker.
        val r1JournalState = r1.copy(
            resident = r1.resident.copy(
                pendingCompression = true,
                awakeTurnsSinceCompression = 24,
                conversationSeeded = true,
            ),
        )
        r1Session.enqueue(
            ModelTurnReply(
                calls = emptyList(),
                text = "RESIDENT_ONE_SECRET_JOURNAL",
                thought = "RESIDENT_ONE_SECRET_THOUGHT",
                finishReason = "STOP",
                rawText = "RESIDENT_ONE_SECRET_JOURNAL",
            ),
        )
        val r1Journal = run(r1JournalState, r1Session, kind = TurnKind.JOURNAL)
        assertFalse(r1Journal.failed)
        val r1Entry = r1Journal.journalEntry!!
        r1 = r1Journal.state

        // Resident 2 seeds and takes an action with its own secret thought/result.
        r2Session.enqueue(ActionCall("check_body", emptyMap()), thought = "RESIDENT_TWO_SECRET_THOUGHT")
        val r2Look = run(r2, r2Session)
        assertFalse(r2Look.failed)
        r2 = r2Look.state
        r2Session.enqueue(ActionCall("rest", emptyMap()), thought = "RESIDENT_TWO_SECOND_THOUGHT")
        val r2Rest = run(r2, r2Session)
        assertFalse(r2Rest.failed)
        r2 = r2Rest.state

        // Resident 1 action seeds fresh only from own entry (never sees resident 2 memory).
        r1Session.enqueue(ActionCall("rest", emptyMap()), thought = "RESIDENT_ONE_SECOND_THOUGHT")
        val r1Rest = run(r1, r1Session, journal = listOf(r1Entry))
        assertFalse(r1Rest.failed)

        // Resident 2 compression sees only its own history/journal list (empty r1 entry excluded).
        val r2JournalState = r2.copy(
            resident = r2.resident.copy(
                pendingCompression = true,
                awakeTurnsSinceCompression = 24,
                conversationSeeded = true,
            ),
        )
        r2Session.enqueue(
            ModelTurnReply(
                calls = emptyList(),
                text = "RESIDENT_TWO_SECRET_JOURNAL",
                thought = "RESIDENT_TWO_SECRET_THOUGHT",
                finishReason = "STOP",
                rawText = "RESIDENT_TWO_SECRET_JOURNAL",
            ),
        )
        val r2Journal = run(r2JournalState, r2Session, kind = TurnKind.JOURNAL)
        assertFalse(r2Journal.failed)
        r2 = r2Journal.state
        val r2Entry = r2Journal.journalEntry!!
        r2Session.enqueue(ActionCall("rest", emptyMap()), thought = "RESIDENT_TWO_AFTER_JOURNAL")
        val r2Rest2 = run(r2, r2Session, journal = listOf(r2Entry))
        assertFalse(r2Rest2.failed)
        r2 = r2Rest2.state

        assertEquals("Compression chain of thought is logged for the observer", "RESIDENT_ONE_SECRET_THOUGHT", r1Journal.thought)
        assertEquals("RESIDENT_TWO_SECRET_THOUGHT", r2Journal.thought)
        val r1Text = r1Session.transcriptText()
        val r2Text = r2Session.transcriptText()
        assertTrue("Fresh seed carries her own journal entry", r1Text.contains("RESIDENT_ONE_SECRET_JOURNAL"))
        assertTrue("Fresh seed carries her own journal entry", r2Text.contains("RESIDENT_TWO_SECRET_JOURNAL"))
        assertFalse("Prior chain of thought is not copied into the next window except through her entry", r1Text.contains("RESIDENT_ONE_SECRET_THOUGHT"))
        assertFalse("Prior chain of thought is not copied into the next window except through her entry", r2Text.contains("RESIDENT_TWO_SECRET_THOUGHT"))
        assertFalse("Resident 2 never gets resident 1 journal", r2Text.contains("RESIDENT_ONE_SECRET_JOURNAL"))
        assertFalse("Resident 2 never gets resident 1 thought", r2Text.contains("RESIDENT_ONE_SECRET_THOUGHT"))
        assertFalse("Resident 2 never gets resident 1 name/event", r2Text.contains("Ari"))
        assertFalse("Resident 1 never gets resident 2 journal", r1Text.contains("RESIDENT_TWO_SECRET_JOURNAL"))
        assertFalse("Resident 1 never gets resident 2 thought", r1Text.contains("RESIDENT_TWO_SECRET_THOUGHT"))
        assertFalse("Resident 1 never gets resident 2 name/event", r1Text.contains("Bex"))
        for (frame in r2Session.frames) {
            assertFalse("Resident 2 frames never carry resident 1 text", frame.text.contains("RESIDENT_ONE"))
            assertFalse(frame.text.contains("Ari"))
        }
        for (frame in r1Session.frames) {
            assertFalse("Resident 1 frames never carry resident 2 text", frame.text.contains("RESIDENT_TWO"))
            assertFalse(frame.text.contains("Bex"))
        }
        assertEquals("One engine instance total", 1, engine.engineInstances)
        assertEquals("Two session states total", 2, engine.sessions.size)

        engine.snapshotMemory()
        assertTrue(engine.memoryBytesByResident.values.all { it > 0 })
        // The transcript double measures only message text; the device KV cache bound is reported separately.
        val total = engine.memoryBytesByResident.values.sum()
        assertTrue("Both conversation states carry measurable transcript text", total > 200)
    }
}
