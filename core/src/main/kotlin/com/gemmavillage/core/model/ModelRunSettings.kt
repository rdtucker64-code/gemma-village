package com.gemmavillage.core.model

import com.gemmavillage.core.turn.TurnPolicy

/**
 * Per-world model settings chosen at world creation: sampler values, context size, thinking
 * budget, and output budgets. [effective] clamps the values to the selected model and to the
 * rule that thinking tokens count toward the output cap, leaving room for the tool call.
 */
data class ModelRunSettings(
    val temperature: Double = DEFAULT_TEMPERATURE,
    val topP: Double = DEFAULT_TOP_P,
    val topK: Int = DEFAULT_TOP_K,
    val contextTokens: Int = DEFAULT_CONTEXT_TOKENS,
    val thinkingBudgetTokens: Int = TurnPolicy.LIVE_THINKING_BUDGET_TOKENS,
    val actionMaxOutputTokens: Int = TurnPolicy.MAX_OUTPUT_TOKENS,
    val journalMaxOutputTokens: Int = TurnPolicy.MAX_OUTPUT_TOKENS_JOURNAL,
) {
    /** Maximum output tokens (thinking + reply) for one round of this kind. */
    fun maxOutputTokens(journalTurn: Boolean): Int =
        if (journalTurn) journalMaxOutputTokens else actionMaxOutputTokens

    /** Clamps values to the model limits and keeps thinking + tool-call room inside the output cap. */
    fun effective(entry: ModelEntry): ModelRunSettings {
        val temperature = temperature.coerceIn(MIN_TEMPERATURE, MAX_TEMPERATURE)
        val topP = topP.coerceIn(MIN_TOP_P, MAX_TOP_P)
        val topK = topK.coerceIn(MIN_TOP_K, MAX_TOP_K)
        val modelContext = entry.contextTokens.coerceAtLeast(MIN_CONTEXT_TOKENS)
        val context = contextTokens.coerceIn(MIN_CONTEXT_TOKENS, modelContext)
        val maxOut = (context - PROMPT_RESERVE_TOKENS).coerceIn(MIN_OUTPUT_CAP, MAX_OUTPUT_CAP)
        val thinkingCap = if (entry.liveThinking) {
            minOf(MAX_THINKING_BUDGET, maxOut - TurnPolicy.MIN_TOOL_CALL_TOKENS).coerceAtLeast(0)
        } else {
            0
        }
        val thinking = thinkingBudgetTokens.coerceIn(0, thinkingCap)
        val minOut = thinking + TurnPolicy.MIN_TOOL_CALL_TOKENS
        val action = actionMaxOutputTokens.coerceIn(minOut, maxOut)
        val journal = journalMaxOutputTokens.coerceIn(minOut, maxOut)
        return ModelRunSettings(
            temperature = temperature,
            topP = topP,
            topK = topK,
            contextTokens = context,
            thinkingBudgetTokens = thinking,
            actionMaxOutputTokens = action,
            journalMaxOutputTokens = journal,
        )
    }

    /** True when this model and these settings enable thinking for live rounds. */
    fun thinkingEnabled(entry: ModelEntry): Boolean = entry.liveThinking && thinkingBudgetTokens > 0

    companion object {
        /**
         * Sampling defaults for Phase 1 live worlds. top_k = 1 would make temperature
         * meaningless, so the test default is temperature 0.8, top_p 0.95, top_k 40.
         */
        const val DEFAULT_TEMPERATURE = 0.8
        const val DEFAULT_TOP_P = 0.95
        const val DEFAULT_TOP_K = 40
        const val DEFAULT_CONTEXT_TOKENS = 8192
        const val MIN_CONTEXT_TOKENS = 2048
        const val PROMPT_RESERVE_TOKENS = 1024
        const val MIN_OUTPUT_CAP = 512
        const val MAX_OUTPUT_CAP = 4096
        const val MAX_THINKING_BUDGET = 2048
        const val MIN_TEMPERATURE = 0.0
        const val MAX_TEMPERATURE = 2.0
        const val MIN_TOP_P = 0.05
        const val MAX_TOP_P = 1.0
        const val MIN_TOP_K = 1
        const val MAX_TOP_K = 128
    }
}
