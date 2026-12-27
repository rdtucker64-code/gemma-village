package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.CallResult
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import java.util.Locale

/** One model reply for one round. */
data class ModelTurnReply(
    val calls: List<ActionCall> = emptyList(),
    val text: String = "",
    val thought: String? = null,
    val finishReason: String? = null,
    val error: String? = null,
    /** Full untrimmed model text for the observer log. */
    val rawText: String? = null,
    /** Actual token counts when the engine reports them; estimates are used otherwise. */
    val thinkingTokens: Int? = null,
    val outputTokens: Int? = null,
    val stats: Map<String, String> = emptyMap(),
)

/** Per-attempt generation overrides. Null fields keep the world's saved settings. */
data class RoundOptions(
    val thinkingEnabled: Boolean? = null,
    val thinkingBudgetTokens: Int? = null,
    val maxOutputTokens: Int? = null,
    /** Verbs offered for this round's situation. The model session exposes only these. */
    val offeredTools: Set<String> = emptySet(),
)

/**
 * One model session for a resident turn kind. Each round and each retry opens a fresh
 * conversation (via [restart]) so no chain of thought or old reply is fed back.
 */
interface ResidentModelSession {
    fun send(prompt: String, options: RoundOptions = RoundOptions()): ModelTurnReply
    fun restart(options: RoundOptions = RoundOptions()) {}
    fun close() {}
}

data class TurnSpec(
    val turnId: String,
    val worldId: String,
    val residentId: String,
    val slot: Long,
    val day: Int,
    val hour: Int,
    val kind: TurnKind,
)

data class AppliedCall(
    val callId: String,
    val seq: Int,
    val call: ActionCall,
    val result: CallResult,
)

/** One attempt inside a turn, kept for the run log. */
data class AttemptRecord(
    val attempt: Int,
    val options: RoundOptions,
    val rawOutput: String,
    val thought: String?,
    val modelText: String,
    val finishReason: String?,
    val thinkingTokens: Int,
    val outputTokens: Int,
    val endReason: String,
    val noActionReason: String?,
    val call: ActionCall?,
    val callResult: CallResult?,
    val warnings: List<String>,
    val durationMs: Long,
    val error: String?,
    val validCall: Boolean,
    val engineStats: Map<String, String> = emptyMap(),
)

data class TurnOutcome(
    val state: WorldState,
    val callsAttempted: Int,
    val callsApplied: Int,
    val endReason: String,
    val modelText: String,
    val thought: String?,
    val journalEntry: JournalEntry?,
    val startJournalTurn: Boolean,
    val action: ActionCall? = null,
    val callResult: CallResult? = null,
    val finishReason: String? = null,
    val noActionReason: String? = null,
    val warnings: List<String> = emptyList(),
    val promptLayerTokens: Map<String, Int> = emptyMap(),
    val promptTotalTokens: Int = 0,
    val rawOutput: String = "",
    val thinkingTokens: Int = 0,
    val outputTokens: Int = 0,
    val attempts: List<AttemptRecord> = emptyList(),
    /** True when a valid tool call (applied or refused) or a journal write ended the round. */
    val consumedSlot: Boolean = false,
    /** True when no valid tool call was produced after all bounded attempts. */
    val failed: Boolean = false,
    val promptVersion: String = "",
)

object TurnPolicy {
    /** LiteRT-LM thinking budget per round before retries. Thinking tokens count toward the cap. */
    const val LIVE_THINKING_BUDGET_TOKENS = 512

    /** Room left for the final reply and tool call after thinking. */
    const val MIN_TOOL_CALL_TOKENS = 256

    /** Action round output cap: 512 thinking + 512 reply/call. */
    const val MAX_OUTPUT_TOKENS = 1024

    /** Journal round output cap: 512 thinking + 768 reply so a full 1,200-char entry fits. */
    const val MAX_OUTPUT_TOKENS_JOURNAL = 1280

    /** Initial try plus two retries for any round without a valid tool call. */
    const val MAX_TURN_ATTEMPTS = 3

    const val WALL_CAP_MS = 5L * 60L * 1000L
    const val THOUGHT_MAX_CHARS = 2000
    const val MODEL_TEXT_MAX_CHARS = 4000
    const val RAW_OUTPUT_MAX_CHARS = 8000

    /** One tool call per hourly round. Extra calls in the same reply are ignored. */
    const val MAX_TOOL_CALLS_PER_ROUND = 1

    const val END_ACTION_APPLIED = "action_applied"
    const val END_JOURNAL_WRITTEN = "journal_written"
    const val END_INVALID_CALL = "invalid_call"
    const val END_CALL_REFUSED = "call_refused"
    const val END_DUPLICATE_CALL = "duplicate_call"
    const val END_BUDGET_EXHAUSTED = "budget_exhausted"
    const val END_NO_TOOL_CALL = "no_tool_call"
    const val END_WALL_CAP = "wall_cap"
    const val END_STOP_TURN = "stop_turn"
    const val END_MODEL_ERROR = "model_error"

    fun maxOutputTokens(journalTurn: Boolean): Int =
        if (journalTurn) MAX_OUTPUT_TOKENS_JOURNAL else MAX_OUTPUT_TOKENS

    /** Tokens left for the reply and tool call after the thinking budget. */
    fun replyRoomTokens(journalTurn: Boolean): Int =
        maxOutputTokens(journalTurn) - LIVE_THINKING_BUDGET_TOKENS

    /** True when a LiteRT finish reason shows that the output cap stopped the reply. */
    fun budgetExhausted(finishReason: String?): Boolean {
        val text = finishReason?.lowercase(Locale.US) ?: return false
        return "max" in text || "length" in text || "budget" in text || "limit" in text
    }

    /** A round without a valid tool call is retried with less or no thinking. */
    fun retryable(endReason: String): Boolean = endReason == END_NO_TOOL_CALL ||
        endReason == END_BUDGET_EXHAUSTED ||
        endReason == END_INVALID_CALL ||
        endReason == END_MODEL_ERROR

    /**
     * Attempt 0 uses the saved thinking budget. Attempt 1 halves it, attempt 2 disables thinking,
     * so the reply and tool call have room inside the same output cap.
     */
    fun optionsForAttempt(attempt: Int, settings: ModelRunSettings, journalTurn: Boolean): RoundOptions {
        val baseThinking = settings.thinkingBudgetTokens
        val maxOut = settings.maxOutputTokens(journalTurn)
        if (baseThinking <= 0) {
            return RoundOptions(thinkingEnabled = false, thinkingBudgetTokens = 0, maxOutputTokens = maxOut)
        }
        val thinking = when (attempt) {
            0 -> baseThinking
            1 -> (baseThinking / 2).coerceAtLeast(0)
            else -> 0
        }
        return RoundOptions(
            thinkingEnabled = thinking > 0,
            thinkingBudgetTokens = thinking,
            maxOutputTokens = maxOut,
        )
    }

    fun failed(endReason: String): Boolean = endReason == END_NO_TOOL_CALL ||
        endReason == END_BUDGET_EXHAUSTED ||
        endReason == END_INVALID_CALL ||
        endReason == END_MODEL_ERROR ||
        endReason == END_WALL_CAP
}

/**
 * One hourly turn with bounded retries. The prompt is built fresh from the capped memory layers
 * before the first attempt. Each attempt opens a fresh conversation and sends the same prompt.
 * A valid call is applied once through [WorldRules]. A reply with no valid call fails the attempt
 * and is retried with a smaller thinking budget; after the last attempt the turn is failed and
 * the caller must not advance the clock or consume the slot.
 */
class TurnLoop(
    private val clock: () -> Long = System::currentTimeMillis,
    private val shouldStopTurn: () -> Boolean = { false },
    private val alreadyApplied: (String) -> Boolean = { false },
    private val onCall: (AppliedCall) -> Unit = {},
    private val wallCapMs: Long = TurnPolicy.WALL_CAP_MS,
    private val maxAttempts: Int = TurnPolicy.MAX_TURN_ATTEMPTS,
) {
    fun run(
        initialState: WorldState,
        turn: TurnSpec,
        ownJournal: List<JournalEntry>,
        history: List<PromptHistoryEntry> = emptyList(),
        session: ResidentModelSession,
        settings: ModelRunSettings = ModelRunSettings(),
        nowEpochMs: Long = clock(),
    ): TurnOutcome {
        val promptBuild = ResidentPrompts.buildLayered(initialState, ownJournal, turn.kind, history)
        val prompt = promptBuild.text
        val offeredTools = V1Tools.offeredIn(initialState, turn.kind)
        var state = initialState
        val attempts = ArrayList<AttemptRecord>()
        val allWarnings = ArrayList<String>()
        promptBuild.budgetOverflows.forEach { allWarnings += "prompt budget: $it" }

        var finalReason = TurnPolicy.END_NO_TOOL_CALL
        var finalNoAction: String? = null
        var finalCall: ActionCall? = null
        var finalResult: CallResult? = null
        var finalThought: String? = null
        var finalModelText = ""
        var finalFinish: String? = null
        var finalRaw = ""
        var finalThinking = 0
        var finalOutput = 0
        var attempted = 0
        var applied = 0
        var journalEntry: JournalEntry? = null
        var startJournal = false
        var consumed = false
        var failed = false

        val attemptsLimit = maxAttempts.coerceAtLeast(1)
        for (attemptIndex in 0 until attemptsLimit) {
            if (shouldStopTurn()) {
                finalReason = TurnPolicy.END_STOP_TURN
                finalNoAction = "stopped by observer before an action"
                consumed = true
                break
            }
            val options = TurnPolicy.optionsForAttempt(attemptIndex, settings, turn.kind == TurnKind.JOURNAL)
                .copy(offeredTools = offeredTools)
            val attemptStarted = clock()
            runCatching { session.restart(options) }
            val reply = try {
                session.send(prompt, options)
            } catch (t: Throwable) {
                ModelTurnReply(error = t.message ?: t.javaClass.simpleName)
            }
            val attemptEnded = clock()
            val rawText = (reply.rawText ?: reply.text).take(TurnPolicy.RAW_OUTPUT_MAX_CHARS)
            val modelText = reply.text.trim().take(TurnPolicy.MODEL_TEXT_MAX_CHARS)
            val thought = reply.thought?.trim()?.takeIf { it.isNotBlank() }?.take(TurnPolicy.THOUGHT_MAX_CHARS)
            val thinkingTokens = reply.thinkingTokens ?: estimateTokens(thought.orEmpty())
            val outputTokens = reply.outputTokens ?: estimateTokens(rawText)
            finalThought = thought
            finalModelText = modelText
            finalFinish = reply.finishReason
            finalRaw = rawText
            finalThinking = thinkingTokens
            finalOutput = outputTokens

            val attemptWarnings = ArrayList<String>()
            var endReason: String
            var noActionReason: String? = null
            var call: ActionCall? = null
            var callResult: CallResult? = null
            var validCall = false

            if (shouldStopTurn()) {
                endReason = TurnPolicy.END_STOP_TURN
                noActionReason = "stopped by observer before an action"
                finalModelText = ""
                finalThought = null
                consumed = true
            } else if (reply.error != null) {
                endReason = TurnPolicy.END_MODEL_ERROR
                noActionReason = "model error: ${reply.error}"
            } else if (attemptEnded - attemptStarted > wallCapMs) {
                endReason = TurnPolicy.END_WALL_CAP
                noActionReason = "wall-clock cap reached before an action"
            } else {
                val budget = TurnPolicy.budgetExhausted(reply.finishReason)
                if (budget) attemptWarnings += "output budget exhausted (finish reason: ${reply.finishReason})"
                val calls = reply.calls
                if (calls.isEmpty()) {
                    endReason = if (budget) TurnPolicy.END_BUDGET_EXHAUSTED else TurnPolicy.END_NO_TOOL_CALL
                    noActionReason = if (budget) {
                        "output budget exhausted before a tool call"
                    } else {
                        "model replied without a tool call"
                    }
                } else {
                    if (calls.size > TurnPolicy.MAX_TOOL_CALLS_PER_ROUND) {
                        attemptWarnings += "extra tool calls ignored: ${calls.size - TurnPolicy.MAX_TOOL_CALLS_PER_ROUND} (one call per round)"
                    }
                    call = calls.first()
                    val callId = "${turn.turnId}#${attemptIndex + 1}"
                    if (alreadyApplied(callId)) {
                        endReason = TurnPolicy.END_DUPLICATE_CALL
                        noActionReason = "duplicate call ignored"
                        consumed = true
                    } else {
                        attempted = 1
                        val res = WorldRules.apply(state, turn.kind, call, nowEpochMs)
                        callResult = res
                        finalResult = res
                        when {
                            res.invalid -> {
                                onCall(AppliedCall(callId, attemptIndex + 1, call, res))
                                endReason = TurnPolicy.END_INVALID_CALL
                                noActionReason = "invalid call: ${res.resultText}"
                            }
                            else -> {
                                // A valid tool call, applied or refused. A refused call still
                                // spends the hour and returns its physics fact to the resident.
                                onCall(AppliedCall(callId, attemptIndex + 1, call, res))
                                state = res.state
                                validCall = true
                                consumed = true
                                if (res.applied) applied = 1
                                if (res.startJournalTurn) startJournal = true
                                when {
                                    res.endTurn -> {
                                        journalEntry = res.journalEntry
                                        endReason = TurnPolicy.END_JOURNAL_WRITTEN
                                    }
                                    !res.applied -> {
                                        endReason = TurnPolicy.END_CALL_REFUSED
                                        noActionReason = "call refused: ${res.resultText}"
                                    }
                                    else -> endReason = TurnPolicy.END_ACTION_APPLIED
                                }
                            }
                        }
                    }
                }
            }

            attempts += AttemptRecord(
                attempt = attemptIndex + 1,
                options = options,
                rawOutput = rawText,
                thought = thought,
                modelText = modelText,
                finishReason = reply.finishReason,
                thinkingTokens = thinkingTokens,
                outputTokens = outputTokens,
                endReason = endReason,
                noActionReason = noActionReason,
                call = call,
                callResult = callResult,
                warnings = attemptWarnings,
                durationMs = (attemptEnded - attemptStarted).coerceAtLeast(0L),
                error = reply.error,
                validCall = validCall,
                engineStats = reply.stats,
            )
            allWarnings += attemptWarnings
            finalReason = endReason
            finalNoAction = noActionReason
            finalCall = call
            val more = TurnPolicy.retryable(endReason) && attemptIndex < attemptsLimit - 1 && !shouldStopTurn()
            if (!more) {
                failed = TurnPolicy.failed(endReason) && !validCall
                if (endReason == TurnPolicy.END_STOP_TURN || endReason == TurnPolicy.END_DUPLICATE_CALL) failed = false
                break
            }
            val nextBudget = TurnPolicy.optionsForAttempt(attemptIndex + 1, settings, turn.kind == TurnKind.JOURNAL).thinkingBudgetTokens ?: 0
            allWarnings += "attempt ${attemptIndex + 1} failed ($endReason); retrying with thinking budget $nextBudget"
        }

        // If the loop broke before any record (should not happen), keep safe defaults.
        if (attempts.isEmpty()) {
            failed = finalReason != TurnPolicy.END_STOP_TURN
        }
        return TurnOutcome(
            state = state,
            callsAttempted = attempted,
            callsApplied = applied,
            endReason = finalReason,
            modelText = finalModelText,
            thought = finalThought,
            journalEntry = journalEntry,
            startJournalTurn = startJournal,
            action = finalCall,
            callResult = finalResult,
            finishReason = finalFinish,
            noActionReason = finalNoAction,
            warnings = allWarnings.toList(),
            promptLayerTokens = promptBuild.layerTokens,
            promptTotalTokens = promptBuild.totalTokens,
            rawOutput = finalRaw,
            thinkingTokens = finalThinking,
            outputTokens = finalOutput,
            attempts = attempts.toList(),
            consumedSlot = consumed && !failed,
            failed = failed,
            promptVersion = promptBuild.version,
        )
    }

    private fun estimateTokens(text: String): Int =
        if (text.isEmpty()) 0 else (text.length + 3) / 4
}
