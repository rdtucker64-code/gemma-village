package com.gemmavillage.core.model

import com.gemmavillage.core.turn.TurnPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelRunSettingsTest {
    private val gemma = ModelCatalog.require("gemma4-e2b-abliterated")
    private val qwen = ModelCatalog.require("qwen3-1.7b")
    private val llama = ModelCatalog.require("llama3.2-1b")

    @Test
    fun defaultsUseSamplingThatMakesTemperatureMeaningful() {
        val defaults = ModelRunSettings()
        assertEquals(0.8, defaults.temperature, 0.0)
        assertEquals(0.95, defaults.topP, 0.0)
        assertEquals(40, defaults.topK)
        assertEquals(8192, defaults.contextTokens)
        assertEquals(TurnPolicy.LIVE_THINKING_BUDGET_TOKENS, defaults.thinkingBudgetTokens)
        assertEquals(TurnPolicy.MAX_OUTPUT_TOKENS, defaults.actionMaxOutputTokens)
        assertEquals(TurnPolicy.MAX_OUTPUT_TOKENS_JOURNAL, defaults.journalMaxOutputTokens)
        assertEquals(defaults, defaults.effective(gemma))
        assertTrue(defaults.thinkingEnabled(gemma))
        assertEquals(1024, defaults.maxOutputTokens(false))
        assertEquals(1280, defaults.maxOutputTokens(true))
    }

    @Test
    fun nonThinkingAndSmallContextModelsAreClampedToTheirLimits() {
        val effective = ModelRunSettings(
            temperature = 0.7,
            topP = 0.9,
            topK = 40,
            contextTokens = 16_384,
            thinkingBudgetTokens = 1024,
            actionMaxOutputTokens = 4096,
            journalMaxOutputTokens = 4096,
        ).effective(qwen)
        assertEquals(4096, effective.contextTokens)
        assertEquals(0, effective.thinkingBudgetTokens)
        assertFalse(effective.thinkingEnabled(qwen))
        assertEquals(3072, effective.actionMaxOutputTokens)
        assertEquals(3072, effective.journalMaxOutputTokens)
        assertEquals(0.7, effective.temperature, 0.0)
        assertEquals(0.9, effective.topP, 0.0)
        assertEquals(40, effective.topK)

        val llamaSettings = ModelRunSettings(contextTokens = 8192).effective(llama)
        assertEquals(2048, llamaSettings.contextTokens)
        assertEquals(1024, llamaSettings.actionMaxOutputTokens)
        assertEquals(1024, llamaSettings.journalMaxOutputTokens)
        assertFalse(llamaSettings.thinkingEnabled(llama))
    }

    @Test
    fun thinkingTokensAlwaysLeaveRoomForTheToolCallInsideTheOutputCap() {
        val effective = ModelRunSettings(
            temperature = 5.0,
            topP = 0.0,
            topK = 0,
            contextTokens = 512,
            thinkingBudgetTokens = 4096,
            actionMaxOutputTokens = 64,
            journalMaxOutputTokens = 64,
        ).effective(gemma)
        assertEquals(2.0, effective.temperature, 0.0)
        assertEquals(0.05, effective.topP, 0.0)
        assertEquals(1, effective.topK)
        assertEquals(2048, effective.contextTokens)
        assertEquals(768, effective.thinkingBudgetTokens)
        assertEquals(1024, effective.actionMaxOutputTokens)
        assertEquals(1024, effective.journalMaxOutputTokens)
        assertTrue(effective.thinkingEnabled(gemma))

        val smallThinking = ModelRunSettings(
            thinkingBudgetTokens = 512,
            actionMaxOutputTokens = 512,
            journalMaxOutputTokens = 300,
        ).effective(gemma)
        assertEquals(512, smallThinking.thinkingBudgetTokens)
        assertEquals(768, smallThinking.actionMaxOutputTokens)
        assertEquals(768, smallThinking.journalMaxOutputTokens)

        val zeroThinking = ModelRunSettings(thinkingBudgetTokens = 0).effective(gemma)
        assertEquals(0, zeroThinking.thinkingBudgetTokens)
        assertFalse(zeroThinking.thinkingEnabled(gemma))
    }

    @Test
    fun outputBudgetsAreCappedAtFourThousandNinetySixTokens() {
        val effective = ModelRunSettings(
            contextTokens = 32_768,
            thinkingBudgetTokens = 2048,
            actionMaxOutputTokens = 8000,
            journalMaxOutputTokens = 9000,
        ).effective(gemma)
        assertEquals(32_768, effective.contextTokens)
        assertEquals(2048, effective.thinkingBudgetTokens)
        assertEquals(ModelRunSettings.MAX_OUTPUT_CAP, effective.actionMaxOutputTokens)
        assertEquals(ModelRunSettings.MAX_OUTPUT_CAP, effective.journalMaxOutputTokens)
    }
}
