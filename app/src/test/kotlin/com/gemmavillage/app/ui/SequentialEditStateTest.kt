package com.gemmavillage.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class SequentialEditStateTest {
    private data class WorldSliders(
        val weather: Float = 0f,
        val growth: Float = 0f,
        val recovery: Float = 0f,
    )

    @Test
    fun sequentialSliderEditsDoNotRevertEarlierEdits() {
        val state = SequentialEditState(WorldSliders())

        state.apply { it.copy(weather = 0.25f) }
        state.apply { it.copy(growth = 0.75f) }
        state.apply { it.copy(recovery = 0.5f) }

        assertEquals(
            WorldSliders(weather = 0.25f, growth = 0.75f, recovery = 0.5f),
            state.value,
        )
    }
}
