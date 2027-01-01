package com.gemmavillage.app.ui

import com.gemmavillage.app.world.TurnRecord
import org.junit.Assert.assertEquals
import org.junit.Test

class ObserverTurnAppendTest {
    private fun turn(id: String, residentId: String = "resident_1", slot: Long = 0L) = TurnRecord(
        turnId = id,
        residentId = residentId,
        day = 1,
        hour = 0,
        slot = slot,
        kind = "ACTION",
        status = "DONE",
        endReason = null,
        modelText = "",
        thought = null,
        createdAtMs = slot + 1L,
    )

    @Test
    fun newTurnAppendsBelowWithoutMovingExistingTurns() {
        val first = turn("t1", slot = 1L)
        val second = turn("t2", slot = 2L)
        val before = listOf(first, second)
        val after = before + turn("t3", slot = 3L)

        val visibleBefore = observerVisibleTurns(before, null)
        val visibleAfter = observerVisibleTurns(after, null)

        assertEquals(listOf("t1", "t2"), visibleBefore.map { it.turnId })
        assertEquals("Existing turns keep their order and position", visibleBefore, visibleAfter.take(visibleBefore.size))
        assertEquals("New turn is the last item", "t3", visibleAfter.last().turnId)
        assertEquals("Item keys stay unique", visibleAfter.size, visibleAfter.map { it.turnId }.distinct().size)
    }

    @Test
    fun residentFilterPreservesChronologicalAppend() {
        val before = listOf(
            turn("a1", residentId = "resident_1", slot = 1L),
            turn("b1", residentId = "resident_2", slot = 2L),
        )
        val after = before + turn("a2", residentId = "resident_1", slot = 3L)

        val visibleBefore = observerVisibleTurns(before, "resident_1")
        val visibleAfter = observerVisibleTurns(after, "resident_1")

        assertEquals(listOf("a1"), visibleBefore.map { it.turnId })
        assertEquals(listOf("a1", "a2"), visibleAfter.map { it.turnId })
        assertEquals(visibleBefore, visibleAfter.take(visibleBefore.size))
    }
}
