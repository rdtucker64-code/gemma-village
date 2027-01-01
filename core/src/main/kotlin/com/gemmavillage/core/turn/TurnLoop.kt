package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ConversationFrame
import com.gemmavillage.core.prompt.EnvironmentUpdate
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.prompt.PromptBudget
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.FuzzyActionParser
import com.gemmavillage.core.tools.FuzzyParseResult
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.CallResult
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.RefusalOffer
import com.gemmavillage.core.world.RefusalOffers
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.TimeResult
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
    /** Adapter-level raw response, conversation state, and engine config diagnostic. */
    val generationDiagnostics: GenerationDiagnostics? = null,
)

/** Per-attempt generation overrides. Null fields keep the world's saved settings. */
data class RoundOptions(
    val thinkingEnabled: Boolean? = null,
    val thinkingBudgetTokens: Int? = null,
    val maxOutputTokens: Int? = null,
    /** Stable verbs offered for this round's phase. */
    val offeredTools: Set<String> = emptySet(),
)

/**
 * One persistent conversation per resident (keyed by resident id in the adapter). [start] opens
 * a fresh conversation with the system frame (seed or compression); [send] adds only an
 * environment/tool update and generates the next reply; [retry] regenerates after an invalid
 * output without adding the same update twice.
 */
interface ResidentModelSession {
    fun start(frame: ConversationFrame, options: RoundOptions = RoundOptions()): ModelTurnReply
    fun send(update: EnvironmentUpdate, options: RoundOptions = RoundOptions()): ModelTurnReply
    fun retry(options: RoundOptions = RoundOptions()): ModelTurnReply = ModelTurnReply(error = "retry not supported")
    /** Retry with an optional prompt line appended once to the pending update (native action retries). */
    fun retryWithPrompt(options: RoundOptions = RoundOptions(), promptSuffix: String = ""): ModelTurnReply = retry(options)
    /** Saves a successful plain-text fallback call in the clean transcript. */
    fun commitFallback(text: String, thought: String?, action: ActionCall) {}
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

/** One model reply inside a turn, kept for the run log. */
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
    /** Full adapter diagnostic text for this attempt (raw callbacks, roles, tokens, sampler). */
    val diagnostics: String = "",
    /** Fuzzy-text parse result: parsed action, verb, target, count, confidence, and reason. */
    val fuzzyParse: String = "",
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
    /** True when a valid action call (applied or refused) or a journal write ended the reply. */
    val consumedSlot: Boolean = false,
    /** True when no valid action call was produced after all bounded attempts. */
    val failed: Boolean = false,
    val promptVersion: String = "",
    /** Behavior log: true when a look_around result was obtained in this turn. */
    val lookedAround: Boolean = false,
    /** seed, update, or compression for this reply. */
    val conversationMode: String = "",
    val contextSeedTokens: Int = 0,
    val contextUpdateTokens: Int = 0,
    val contextReplyTokens: Int = 0,
    val contextTotalTokens: Int = 0,
    val windowReplies: Int = 0,
    val timeAdvancedMinutes: Int = 0,
    val wakeReason: String? = null,
    /** Exact seed/compression frame or environment update text delivered to her this round. */
    val promptSentText: String = "",
    /** First tool-role environment payload after a seed/compression frame; empty on update rounds. */
    val triggerText: String = "",
    /** True when this turn would advance one 15-minute step; the round scheduler applies it once. */
    val roundTimeDue: Boolean = false,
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

    /** Consecutive failed rounds (each after its own bounded retries) before the world pauses. */
    const val MAX_CONSECUTIVE_FAILED_ROUNDS = 3

    /** One action tool call per reply. Extra calls in one reply are ignored. */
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
    const val END_INFO_CALL = "info_call"
    const val END_INFO_REFUSED = "info_refused"
    const val END_CONTEXT_BUDGET = "context_budget_exceeded"

    fun maxOutputTokens(journalTurn: Boolean): Int =
        if (journalTurn) MAX_OUTPUT_TOKENS_JOURNAL else MAX_OUTPUT_TOKENS

    fun replyRoomTokens(journalTurn: Boolean): Int =
        maxOutputTokens(journalTurn) - LIVE_THINKING_BUDGET_TOKENS

    fun budgetExhausted(finishReason: String?): Boolean {
        val text = finishReason?.lowercase(Locale.US) ?: return false
        return "max" in text || "length" in text || "budget" in text || "limit" in text
    }

    fun retryable(endReason: String): Boolean = endReason == END_NO_TOOL_CALL ||
        endReason == END_BUDGET_EXHAUSTED ||
        endReason == END_INVALID_CALL ||
        endReason == END_MODEL_ERROR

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
        endReason == END_WALL_CAP ||
        endReason == END_CONTEXT_BUDGET

    /** One shared observer-stop rule for the turn loop, runner, and coordinator. */
    fun isObserverStop(endReason: String?): Boolean = endReason == END_STOP_TURN

    fun isObserverStop(outcome: TurnOutcome?): Boolean = outcome != null && isObserverStop(outcome.endReason)

    fun shouldConsumeSlot(outcome: TurnOutcome): Boolean =
        outcome.consumedSlot && !outcome.failed && !isObserverStop(outcome)

    fun shouldMarkEventsSeen(outcome: TurnOutcome): Boolean =
        !outcome.failed && !isObserverStop(outcome)

    fun shouldResetFailureTracker(outcome: TurnOutcome?): Boolean =
        outcome != null && !outcome.failed && !isObserverStop(outcome)

    fun shouldSaveClockAfterTurn(outcome: TurnOutcome?): Boolean =
        outcome == null || !isObserverStop(outcome)
}

/**
 * One reply in a persistent conversation. The seed/compression frame is delivered as the system
 * instruction when a window opens; later replies receive only the last result and new threshold
 * alerts as an environment/tool update. Flat time: action replies advance 15 in-world minutes,
 * the first information-only reply advances 0, a second consecutive information-only reply
 * advances 15, the first physics refusal in a row advances 0 (no effort energy cost), the second
 * consecutive refusal advances 15, and a sleep reply resolves to wake/interruption in one
 * generation. Bounded retries lower thinking; failed compression keeps the detailed events and
 * pending journal ask.
 */
class TurnLoop(
    private val clock: () -> Long = System::currentTimeMillis,
    private val shouldStopTurn: () -> Boolean = { false },
    private val alreadyApplied: (String) -> Boolean = { false },
    private val onCall: (AppliedCall) -> Unit = {},
    private val onJournal: (JournalEntry) -> Unit = {},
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
        actionFormat: ResidentActionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
        updateVoice: ResidentUpdateVoice = ResidentUpdateVoice.SECOND_PERSON,
        deferTime: Boolean = false,
    ): TurnOutcome {
        val journalTurn = turn.kind == TurnKind.JOURNAL
        var roundTimeDue = false
        fun advanceClock(s: WorldState): TimeResult {
            if (deferTime) {
                roundTimeDue = true
                return TimeResult(s, "", null, 0)
            }
            return WorldRules.advanceActionTime(s)
        }
        val fuzzy = actionFormat == ResidentActionFormat.FUZZY_TEXT
        val mode: String
        var frame: ConversationFrame? = null
        var update: EnvironmentUpdate? = null
        val initialSeeded = initialState.resident.conversationSeeded
        if (journalTurn) {
            mode = "compression"
            frame = ResidentPrompts.buildCompressionFrame(initialState, ownJournal, history, actionFormat, updateVoice)
        } else if (!initialSeeded) {
            mode = "seed"
            frame = ResidentPrompts.buildSeedFrame(initialState, ownJournal, actionFormat, updateVoice)
        } else {
            mode = "update"
            update = ResidentPrompts.buildEnvironmentUpdate(initialState, updateVoice)
        }
        val layerTokens = frame?.layerTokens ?: update?.layerTokens ?: emptyMap()
        val promptTokens = frame?.totalTokens ?: update?.totalTokens ?: 0
        val promptSentText = frame?.text ?: update?.text ?: ""
        val triggerText = frame?.triggerText?.ifBlank { ResidentPrompts.ENVIRONMENT_TRIGGER_TEXT } ?: ""
        val allWarnings = ArrayList<String>()
        frame?.budgetOverflows?.forEach { allWarnings += "prompt budget: $it" }
        val priorContextTokens = if (mode == "update") {
            initialState.resident.contextSeedTokens + initialState.resident.contextUpdateTokens + initialState.resident.contextReplyTokens
        } else {
            0
        }
        val projectedPromptTokens = priorContextTokens + promptTokens
        val outputReserve = settings.maxOutputTokens(journalTurn)
        if (settings.contextTokens > 0 && projectedPromptTokens + outputReserve > settings.contextTokens) {
            allWarnings += "context guard: prompt $projectedPromptTokens + output reserve $outputReserve exceeds context ${settings.contextTokens}; round not sent"
            return TurnOutcome(
                state = initialState,
                callsAttempted = 0,
                callsApplied = 0,
                endReason = TurnPolicy.END_CONTEXT_BUDGET,
                modelText = "",
                thought = null,
                journalEntry = null,
                startJournalTurn = false,
                warnings = allWarnings.toList(),
                promptLayerTokens = layerTokens,
                promptTotalTokens = projectedPromptTokens,
                failed = true,
                consumedSlot = false,
                promptVersion = PromptBudget.VERSION,
                conversationMode = mode,
            )
        }
        val perceptionAtStart = if (!initialState.resident.asleep) WorldRules.ambientPerceptionLines(initialState) else emptyList()
        val perceptionSent = when (mode) {
            "seed" -> !initialState.resident.asleep
            "update" -> update?.perceptionLines?.isNotEmpty() == true
            else -> false
        }
        val initialPerception = initialState.resident.lastPerception

        var state = initialState
        val attempts = ArrayList<AttemptRecord>()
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
        var consumed = false
        var failed = false
        var lookedAround = false
        var timeAdvanced = 0
        var wakeReason: String? = null
        var ctxSeed = initialState.resident.contextSeedTokens
        var ctxUpdate = initialState.resident.contextUpdateTokens
        var ctxReply = initialState.resident.contextReplyTokens
        var ctxReplies = initialState.resident.windowReplies
        val deliveredAlertCount = initialState.resident.pendingAlerts.size
        val replyCountBefore = initialState.resident.replyCount
        val priorInfoReplies = initialState.resident.consecutiveInfoReplies
        val maxFreeInfo = initialState.body.maxConsecutiveFreeInfoReplies
        val priorRefusals = initialState.resident.consecutiveRefusals
        val priorOffer = initialState.resident.pendingOffer
        val offerActiveAtStart = priorOffer != null && !journalTurn &&
            initialState.resident.replyCount < priorOffer.expiresAfterReplyCount
        var offerStillAvailable = offerActiveAtStart
        var partialJournalText = ""

        fun completeJournalWrite(res: CallResult): Boolean {
            val entry = res.journalEntry ?: return false
            journalEntry = entry
            consumed = true
            onJournal(entry)
            state = res.state
            if (state.resident.asleep) {
                val sleepRes = WorldRules.completeSleep(state)
                state = sleepRes.state
                wakeReason = sleepRes.wakeReason
                timeAdvanced = sleepRes.minutes
            } else {
                val timeRes = advanceClock(state)
                state = timeRes.state
                wakeReason = timeRes.wakeReason
                timeAdvanced = timeRes.minutes
            }
            val resident = state.resident
            state = state.copy(
                resident = resident.copy(
                    pendingAlerts = resident.pendingAlerts.drop(deliveredAlertCount),
                    pendingResult = "",
                    pendingOffer = null,
                    conversationSeeded = false,
                    consecutiveInfoReplies = 0,
                    consecutiveRefusals = 0,
                    infoCallsThisTurn = emptyList(),
                    replyCount = replyCountBefore + 1,
                    contextSeedTokens = 0,
                    contextUpdateTokens = 0,
                    contextReplyTokens = 0,
                    windowReplies = 0,
                    lastPerception = emptyList(),
                    perceptionDirty = false,
                    resultOnlyNextUpdate = false,
                ),
            )
            ctxSeed = 0
            ctxUpdate = 0
            ctxReply = 0
            ctxReplies = 0
            return true
        }

        val attemptsLimit = maxAttempts.coerceAtLeast(1)
        var actionAttempt = 0
        var replyIndex = 0
        var fallbackToCommit: ActionCall? = null

        while (true) {
            if (shouldStopTurn()) {
                finalReason = TurnPolicy.END_STOP_TURN
                finalNoAction = "stopped by observer before an action"
                consumed = false
                break
            }
            replyIndex += 1
            val options = TurnPolicy.optionsForAttempt(actionAttempt, settings, journalTurn)
                .copy(offeredTools = V1Tools.offeredIn(initialState, turn.kind))
            val attemptStarted = clock()
            val reply = try {
                when {
                    mode == "update" && actionAttempt > 0 -> session.retryWithPrompt(
                        options,
                        if (!journalTurn && actionFormat == ResidentActionFormat.NATIVE_TOOL_CALLS) {
                            ResidentPrompts.CALL_TOOL_LINE
                        } else {
                            ""
                        },
                    )
                    journalTurn && actionAttempt > 0 -> session.retryWithPrompt(
                        options,
                        ResidentPrompts.JOURNAL_RETRY_LINE,
                    )
                    mode == "update" -> session.send(update!!, options)
                    else -> session.start(frame!!, options)
                }
            } catch (t: Throwable) {
                ModelTurnReply(error = t.message ?: t.javaClass.simpleName)
            }
            val attemptEnded = clock()
            // Keep the whole reply verbatim: no truncation of thinking, plain text, or raw output.
            val rawText = reply.rawText?.takeIf { it.isNotBlank() } ?: reply.text
            val modelText = reply.text
            val thought = reply.thought?.takeIf { it.isNotBlank() }
            val thinkingTokens = reply.thinkingTokens ?: estimateTokens(thought.orEmpty())
            val outputTokens = reply.outputTokens ?: estimateTokens(rawText)
            finalThought = thought
            finalModelText = modelText
            finalFinish = reply.finishReason
            finalRaw = rawText
            finalThinking = thinkingTokens
            finalOutput = outputTokens

            val attemptWarnings = ArrayList<String>()
            reply.generationDiagnostics?.roleProblems?.forEach { problem ->
                attemptWarnings += "conversation role problem: $problem"
            }
            var endReason: String
            var noActionReason: String? = null
            var call: ActionCall? = null
            var callResult: CallResult? = null
            var validCall = false
            var fuzzyParseNote = ""
            var nativeFallbackCall: ActionCall? = null

            if (shouldStopTurn()) {
                endReason = TurnPolicy.END_STOP_TURN
                noActionReason = "stopped by observer before an action"
                finalModelText = ""
                finalThought = null
                consumed = false
            } else if (reply.error != null) {
                endReason = TurnPolicy.END_MODEL_ERROR
                noActionReason = "model error: ${reply.error}"
            } else if (attemptEnded - attemptStarted > wallCapMs) {
                endReason = TurnPolicy.END_WALL_CAP
                noActionReason = "wall-clock cap reached before an action"
            } else if (journalTurn) {
                // A journal turn accepts plain text, a write_journal entry, or the text
                // argument of another tool call. No text gets one retry; after that an empty
                // or partial entry is saved so compression always proceeds.
                val calls = reply.calls
                val writeCall = calls.firstOrNull { it.tool == "write_journal" }
                val writeEntry = writeCall?.arguments?.get("entry")?.takeIf { it.isNotBlank() }
                val candidate: String? = when {
                    writeEntry != null -> writeEntry
                    calls.isNotEmpty() -> calls.asSequence()
                        .filter { it.tool != "write_journal" }
                        .mapNotNull { journalTextArgument(it) }
                        .firstOrNull()
                    reply.text.isNotBlank() -> reply.text
                    else -> null
                }
                if (reply.text.isNotBlank()) partialJournalText = reply.text
                if (candidate == null) {
                    endReason = if (calls.isNotEmpty()) {
                        TurnPolicy.END_CALL_REFUSED
                    } else {
                        TurnPolicy.END_NO_TOOL_CALL
                    }
                    noActionReason = when {
                        calls.isNotEmpty() && writeCall != null -> "write_journal call had no entry text"
                        calls.isNotEmpty() -> "tool call refused on journal turn; no journal text found"
                        else -> "compression reply was blank"
                    }
                } else {
                    attempted = 1
                    val res = WorldRules.writeCompressionJournal(state, candidate, nowEpochMs)
                    callResult = res
                    finalResult = res
                    if (completeJournalWrite(res)) {
                        validCall = true
                        endReason = TurnPolicy.END_JOURNAL_WRITTEN
                    } else {
                        endReason = TurnPolicy.END_CALL_REFUSED
                        noActionReason = "compression journal refused: ${res.resultText}"
                    }
                }
            } else {
                val budget = TurnPolicy.budgetExhausted(reply.finishReason)
                if (budget) attemptWarnings += "output budget exhausted (finish reason: ${reply.finishReason})"
                var calls = reply.calls
                var fuzzyResult: FuzzyParseResult? = null
                if (fuzzy) {
                    val parsed = FuzzyActionParser.parse(modelText, state, turn.kind)
                    fuzzyResult = parsed
                    fuzzyParseNote = parsed.logLine()
                    calls = listOfNotNull(parsed.action)
                } else if (reply.calls.isEmpty() && modelText.isNotBlank() && !journalTurn) {
                    // No-tool-call fallback: read plain action text with strict scene targets.
                    val parsed = FuzzyActionParser.parse(modelText, state, turn.kind, strictTargets = true)
                    fuzzyResult = parsed
                    fuzzyParseNote = parsed.logLine()
                    if (parsed.action != null) {
                        calls = listOf(parsed.action)
                        nativeFallbackCall = parsed.action
                    }
                }
                var currentOffer: RefusalOffer? = if (offerStillAvailable) priorOffer else null
                offerStillAvailable = false
                var offerAccepted = false
                var offerDeclineNoAction = false
                if (currentOffer != null) {
                    // Plain text answers count during an offer even in native tool mode.
                    if (calls.isEmpty()) {
                        val parsed = FuzzyActionParser.parse(modelText, state, TurnKind.ACTION)
                        if (parsed.action != null) {
                            calls = listOf(parsed.action)
                            if (fuzzyResult == null) fuzzyResult = parsed
                        }
                    }
                    val decision = RefusalOffers.decide(currentOffer, calls, modelText, state)
                    if (decision.accepted) {
                        offerAccepted = true
                    } else {
                        // Declining or any other reply consumes the offer, even before a retry.
                        state = state.copy(resident = state.resident.copy(pendingOffer = null))
                        offerDeclineNoAction = decision.declineNoAction
                    }
                } else if (state.resident.pendingOffer != null) {
                    state = state.copy(resident = state.resident.copy(pendingOffer = null))
                }
                if (offerAccepted) {
                    attempted = 1
                    val acceptedOffer = currentOffer!!
                    val fallbackCall = RefusalOffers.fallbackCall(acceptedOffer)
                    call = fallbackCall
                    val callId = "${turn.turnId}#${replyIndex}"
                    val res = RefusalOffers.executeFallback(state, acceptedOffer)
                    callResult = res
                    finalResult = res
                    onCall(AppliedCall(callId, replyIndex, fallbackCall, res))
                    if (res.applied) applied = 1
                    validCall = true
                    state = res.state
                    consumed = true
                    var resultText = res.resultText
                    val physicsRefusal = !res.invalid && !res.applied
                    val refusalCharged = physicsRefusal &&
                        priorRefusals >= initialState.body.maxConsecutiveFreeRefusals
                    val walkApplied = res.applied && fallbackCall.tool in setOf("walk_to", "follow")
                    val talkFree = fallbackCall.tool in V1Tools.TALK_VERBS && !res.forceTurn
                    val advanceTime = ((res.applied && !walkApplied && !talkFree) || (refusalCharged && fallbackCall.tool !in V1Tools.TALK_VERBS)) || res.forceTurn
                    if (advanceTime) {
                        val timeRes = advanceClock(state)
                        state = timeRes.state
                        if (timeRes.resultText.isNotBlank()) {
                            resultText = if (resultText.isBlank()) timeRes.resultText else "$resultText ${timeRes.resultText}"
                        }
                        wakeReason = timeRes.wakeReason
                        timeAdvanced = timeRes.minutes
                    } else {
                        wakeReason = null
                        timeAdvanced = 0
                    }
                    val replyTokens = thinkingTokens + outputTokens
                    if (mode == "seed") {
                        ctxSeed = frame!!.totalTokens
                        ctxUpdate = 0
                        ctxReply = replyTokens
                        ctxReplies = 1
                    } else {
                        ctxSeed = initialState.resident.contextSeedTokens
                        ctxUpdate = initialState.resident.contextUpdateTokens + (update?.totalTokens ?: 0)
                        ctxReply = initialState.resident.contextReplyTokens + replyTokens
                        ctxReplies = initialState.resident.windowReplies + 1
                    }
                    val resident = state.resident
                    state = state.copy(
                        resident = resident.copy(
                            pendingAlerts = resident.pendingAlerts.drop(deliveredAlertCount),
                            pendingResult = resultText,
                            pendingOffer = nextOffer(res.offer, replyCountBefore + 1),
                            conversationSeeded = true,
                            consecutiveInfoReplies = 0,
                            consecutiveRefusals = if (physicsRefusal) {
                                (priorRefusals + 1).coerceAtMost(1_000_000)
                            } else {
                                0
                            },
                            awakeTurnsSinceCompression = if (advanceTime) {
                                (resident.awakeTurnsSinceCompression + 1).coerceAtMost(1_000_000)
                            } else {
                                resident.awakeTurnsSinceCompression
                            },
                            infoCallsThisTurn = emptyList(),
                            replyCount = replyCountBefore + 1,
                            contextSeedTokens = ctxSeed,
                            contextUpdateTokens = ctxUpdate,
                            contextReplyTokens = ctxReply,
                            windowReplies = ctxReplies,
                            lastPerception = if (perceptionSent) perceptionAtStart else initialPerception,
                            perceptionDirty = if (wakeReason != null) true else res.applied && fallbackCall.tool in SCENE_CHANGE_TOOLS,
                            resultOnlyNextUpdate = !res.applied,
                        ),
                    )
                    endReason = if (res.applied) TurnPolicy.END_ACTION_APPLIED else TurnPolicy.END_CALL_REFUSED
                    if (!res.applied) noActionReason = "call refused: ${res.resultText}"
                } else if ((fuzzy && calls.isEmpty()) || offerDeclineNoAction) {
                    // Fuzzy mode: no recognized verb or low confidence. The world answers
                    // descriptively and this counts like a refusal for time: first free,
                    // second in a row advances 15 minutes, no effort energy cost, no retry.
                    attempted = 0
                    val noop = CallResult(state = state, applied = false, resultText = FUZZY_NOTHING_HAPPENS, invalid = false)
                    callResult = noop
                    finalResult = noop
                    var resultText = FUZZY_NOTHING_HAPPENS
                    val refusalCharged = priorRefusals >= initialState.body.maxConsecutiveFreeRefusals
                    if (refusalCharged) {
                        val timeRes = advanceClock(state)
                        state = timeRes.state
                        if (timeRes.resultText.isNotBlank()) resultText = "$resultText ${timeRes.resultText}"
                        wakeReason = timeRes.wakeReason
                        timeAdvanced = timeRes.minutes
                    } else {
                        wakeReason = null
                        timeAdvanced = 0
                    }
                    val replyTokens = thinkingTokens + outputTokens
                    if (mode == "seed") {
                        ctxSeed = frame!!.totalTokens
                        ctxUpdate = 0
                        ctxReply = replyTokens
                        ctxReplies = 1
                    } else {
                        ctxSeed = initialState.resident.contextSeedTokens
                        ctxUpdate = initialState.resident.contextUpdateTokens + (update?.totalTokens ?: 0)
                        ctxReply = initialState.resident.contextReplyTokens + replyTokens
                        ctxReplies = initialState.resident.windowReplies + 1
                    }
                    val resident = state.resident
                    state = state.copy(
                        resident = resident.copy(
                            pendingAlerts = resident.pendingAlerts.drop(deliveredAlertCount),
                            pendingResult = resultText,
                            pendingOffer = null,
                            conversationSeeded = if (journalTurn) resident.conversationSeeded else true,
                            consecutiveInfoReplies = 0,
                            consecutiveRefusals = (priorRefusals + 1).coerceAtMost(1_000_000),
                            awakeTurnsSinceCompression = if (refusalCharged) {
                                (resident.awakeTurnsSinceCompression + 1).coerceAtMost(1_000_000)
                            } else {
                                resident.awakeTurnsSinceCompression
                            },
                            infoCallsThisTurn = emptyList(),
                            replyCount = replyCountBefore + 1,
                            contextSeedTokens = ctxSeed,
                            contextUpdateTokens = ctxUpdate,
                            contextReplyTokens = ctxReply,
                            windowReplies = ctxReplies,
                            lastPerception = if (perceptionSent) perceptionAtStart else initialPerception,
                            perceptionDirty = wakeReason != null,
                            resultOnlyNextUpdate = true,
                        ),
                    )
                    consumed = true
                    validCall = false
                    endReason = TurnPolicy.END_CALL_REFUSED
                    val parsed = fuzzyResult
                    noActionReason = if (offerDeclineNoAction) {
                        "declined the offered alternative; nothing happens"
                    } else if (journalTurn) {
                        "fuzzy journal turn: no journal reply text; nothing happens"
                    } else {
                        "fuzzy parse found no confident action: ${parsed?.reason ?: "no reply"} (confidence " +
                            String.format(Locale.US, "%.2f", parsed?.confidence ?: 0.0) + "); nothing happens"
                    }
                } else if (calls.isEmpty()) {
                    endReason = if (budget) TurnPolicy.END_BUDGET_EXHAUSTED else TurnPolicy.END_NO_TOOL_CALL
                    noActionReason = if (budget) {
                        "output budget exhausted before a tool call"
                    } else {
                        "model replied without a tool call"
                    }
                } else {
                    if (calls.size > TurnPolicy.MAX_TOOL_CALLS_PER_ROUND) {
                        attemptWarnings += "extra tool calls ignored: ${calls.size - TurnPolicy.MAX_TOOL_CALLS_PER_ROUND} (one call per reply)"
                    }
                    call = calls.first()
                    val callId = "${turn.turnId}#${replyIndex}"
                    if (alreadyApplied(callId)) {
                        endReason = TurnPolicy.END_DUPLICATE_CALL
                        noActionReason = "duplicate call ignored"
                        consumed = true
                    } else if (!journalTurn && call.tool in V1Tools.INFO_VERBS) {
                        attempted = 1
                        oldAlertsAtAction = deliveredAlertCount
                        val res = WorldRules.apply(state, turn.kind, call, nowEpochMs)
                        callResult = res
                        finalResult = res
                        if (res.invalid) {
                            endReason = TurnPolicy.END_INVALID_CALL
                            noActionReason = "invalid call: ${res.resultText}"
                        } else {
                            onCall(AppliedCall(callId, replyIndex, call, res))
                            if (res.applied) applied = 1
                            validCall = true
                            lookedAround = false
                            val charged = priorInfoReplies >= maxFreeInfo
                            var resultText = res.resultText
                            state = res.state
                            if (charged) {
                                val timeRes = advanceClock(state)
                                state = timeRes.state
                                if (timeRes.resultText.isNotBlank()) resultText = "$resultText ${timeRes.resultText}"
                                timeAdvanced = timeRes.minutes
                                wakeReason = timeRes.wakeReason
                            }
                            val replyTokens = thinkingTokens + outputTokens
                            if (mode == "seed") {
                                ctxSeed = frame!!.totalTokens
                                ctxUpdate = 0
                                ctxReply = replyTokens
                                ctxReplies = 1
                            } else {
                                ctxSeed = initialState.resident.contextSeedTokens
                                ctxUpdate = initialState.resident.contextUpdateTokens + (update?.totalTokens ?: 0)
                                ctxReply = initialState.resident.contextReplyTokens + replyTokens
                                ctxReplies = initialState.resident.windowReplies + 1
                            }
                            val resident = state.resident
                            state = state.copy(
                                resident = resident.copy(
                                    pendingAlerts = resident.pendingAlerts.drop(deliveredAlertCount),
                                    pendingResult = resultText,
                                    pendingOffer = nextOffer(res.offer, replyCountBefore + 1),
                                    conversationSeeded = true,
                                    consecutiveInfoReplies = (priorInfoReplies + 1).coerceAtMost(1_000_000),
                                    consecutiveRefusals = 0,
                                    awakeTurnsSinceCompression = if (charged) {
                                        (resident.awakeTurnsSinceCompression + 1).coerceAtMost(1_000_000)
                                    } else {
                                        resident.awakeTurnsSinceCompression
                                    },
                                    infoCallsThisTurn = emptyList(),
                                    replyCount = replyCountBefore + 1,
                                    contextSeedTokens = ctxSeed,
                                    contextUpdateTokens = ctxUpdate,
                                    contextReplyTokens = ctxReply,
                                    windowReplies = ctxReplies,
                                    lastPerception = if (perceptionSent) perceptionAtStart else initialPerception,
                                    perceptionDirty = wakeReason != null,
                                    resultOnlyNextUpdate = true,
                                ),
                            )
                            consumed = true
                            endReason = if (res.applied) TurnPolicy.END_INFO_CALL else TurnPolicy.END_INFO_REFUSED
                        }
                    } else {
                        attempted = 1
                        val res = WorldRules.apply(state, turn.kind, call, nowEpochMs)
                        callResult = res
                        finalResult = res
                        when {
                            res.invalid -> {
                                endReason = TurnPolicy.END_INVALID_CALL
                                noActionReason = "invalid call: ${res.resultText}"
                            }
                            else -> {
                                onCall(AppliedCall(callId, replyIndex, call, res))
                                validCall = true
                                if (res.applied) applied = 1
                                state = res.state
                                consumed = true
                                var resultText = res.resultText
                                if (journalTurn && res.endTurn) {
                                    journalEntry = res.journalEntry
                                    if (state.resident.asleep) {
                                        val sleepRes = WorldRules.completeSleep(state)
                                        state = sleepRes.state
                                        if (sleepRes.resultText.isNotBlank()) resultText = "$resultText ${sleepRes.resultText}"
                                        wakeReason = sleepRes.wakeReason
                                        timeAdvanced = sleepRes.minutes
                                    } else {
                                        val timeRes = advanceClock(state)
                                        state = timeRes.state
                                        if (timeRes.resultText.isNotBlank()) resultText = "$resultText ${timeRes.resultText}"
                                        wakeReason = timeRes.wakeReason
                                        timeAdvanced = timeRes.minutes
                                    }
                                    val replyTokens = thinkingTokens + outputTokens
                                    val resident = state.resident
                                    state = state.copy(
                                        resident = resident.copy(
                                            pendingAlerts = resident.pendingAlerts.drop(deliveredAlertCount),
                                            pendingResult = "",
                                            pendingOffer = null,
                                            conversationSeeded = false,
                                            consecutiveInfoReplies = 0,
                                            consecutiveRefusals = 0,
                                            infoCallsThisTurn = emptyList(),
                                            replyCount = replyCountBefore + 1,
                                            contextSeedTokens = 0,
                                            contextUpdateTokens = 0,
                                            contextReplyTokens = 0,
                                            windowReplies = 0,
                                            lastPerception = emptyList(),
                                            perceptionDirty = false,
                                            resultOnlyNextUpdate = false,
                                        ),
                                    )
                                    ctxSeed = frame!!.totalTokens
                                    ctxUpdate = 0
                                    ctxReply = replyTokens
                                    ctxReplies = 1
                                    endReason = TurnPolicy.END_JOURNAL_WRITTEN
                                } else {
                                    val physicsRefusal = !journalTurn && !res.invalid && !res.applied
                                    val refusalCharged = physicsRefusal &&
                                        priorRefusals >= initialState.body.maxConsecutiveFreeRefusals
                                    val walkApplied = res.applied && call.tool in setOf("walk_to", "follow")
                                    val talkAttempt = call.tool in V1Tools.TALK_VERBS
                                    val talkFree = talkAttempt && !res.forceTurn
                                    val advanceTime = ((res.applied && !walkApplied && !talkFree) || journalTurn || (refusalCharged && !talkAttempt)) || res.forceTurn
                                    // Sleep and a spent rest start a long rest and resolve in one reply.
                                    val isSleepCall = call.tool == "sleep" || call.tool == "rest"
                                    if (isSleepCall && res.applied && state.resident.asleep) {
                                        val sleepRes = WorldRules.completeSleep(state)
                                        state = sleepRes.state
                                        resultText = sleepRes.resultText
                                        wakeReason = sleepRes.wakeReason
                                        timeAdvanced = sleepRes.minutes
                                    } else if (advanceTime) {
                                        val timeRes = advanceClock(state)
                                        state = timeRes.state
                                        if (timeRes.resultText.isNotBlank()) {
                                            resultText = if (resultText.isBlank()) timeRes.resultText else "$resultText ${timeRes.resultText}"
                                        }
                                        wakeReason = timeRes.wakeReason
                                        timeAdvanced = timeRes.minutes
                                    } else {
                                        wakeReason = null
                                        timeAdvanced = 0
                                    }
                                    val replyTokens = thinkingTokens + outputTokens
                                    if (mode == "seed") {
                                        ctxSeed = frame!!.totalTokens
                                        ctxUpdate = 0
                                        ctxReply = replyTokens
                                        ctxReplies = 1
                                    } else {
                                        ctxSeed = initialState.resident.contextSeedTokens
                                        ctxUpdate = initialState.resident.contextUpdateTokens + (update?.totalTokens ?: 0)
                                        ctxReply = initialState.resident.contextReplyTokens + replyTokens
                                        ctxReplies = initialState.resident.windowReplies + 1
                                    }
                                    val resident = state.resident
                                    state = state.copy(
                                        resident = resident.copy(
                                            pendingAlerts = resident.pendingAlerts.drop(deliveredAlertCount),
                                            pendingResult = resultText,
                                            pendingOffer = nextOffer(res.offer, replyCountBefore + 1),
                                            conversationSeeded = true,
                                            consecutiveInfoReplies = 0,
                                            consecutiveRefusals = if (physicsRefusal) {
                                                (priorRefusals + 1).coerceAtMost(1_000_000)
                                            } else {
                                                0
                                            },
                                            awakeTurnsSinceCompression = if (advanceTime) {
                                                (resident.awakeTurnsSinceCompression + 1).coerceAtMost(1_000_000)
                                            } else {
                                                resident.awakeTurnsSinceCompression
                                            },
                                            infoCallsThisTurn = emptyList(),
                                            replyCount = replyCountBefore + 1,
                                            contextSeedTokens = ctxSeed,
                                            contextUpdateTokens = ctxUpdate,
                                            contextReplyTokens = ctxReply,
                                            windowReplies = ctxReplies,
                                            lastPerception = if (perceptionSent) perceptionAtStart else initialPerception,
                                            perceptionDirty = if (wakeReason != null) true else res.applied && call.tool in SCENE_CHANGE_TOOLS,
                                            resultOnlyNextUpdate = !res.applied,
                                        ),
                                    )
                                    endReason = if (res.applied) TurnPolicy.END_ACTION_APPLIED else TurnPolicy.END_CALL_REFUSED
                                    if (!res.applied) noActionReason = "call refused: ${res.resultText}"
                                }
                            }
                        }
                    }
                }
            }

            attempts += AttemptRecord(
                attempt = replyIndex,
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
                diagnostics = reply.generationDiagnostics?.let { GenerationDiagnosticsText.format(it) }.orEmpty(),
                fuzzyParse = fuzzyParseNote,
            )
            allWarnings += attemptWarnings
            finalReason = endReason
            finalNoAction = noActionReason
            finalCall = call
            if (nativeFallbackCall != null && validCall) fallbackToCommit = nativeFallbackCall

            if (consumed || endReason == TurnPolicy.END_DUPLICATE_CALL) break
            val compressionRefused = journalTurn && (endReason == TurnPolicy.END_CALL_REFUSED || endReason == TurnPolicy.END_NO_TOOL_CALL)
            val retryLimitReached = if (journalTurn) actionAttempt >= 1 else actionAttempt >= attemptsLimit - 1
            val more = (TurnPolicy.retryable(endReason) || compressionRefused) &&
                !retryLimitReached && !shouldStopTurn()
            if (!more) {
                failed = if (journalTurn) {
                    false
                } else {
                    (TurnPolicy.failed(endReason) || compressionRefused) && !validCall
                }
                if (endReason == TurnPolicy.END_STOP_TURN || endReason == TurnPolicy.END_DUPLICATE_CALL) failed = false
                break
            }
            actionAttempt += 1
            val nextBudget = TurnPolicy.optionsForAttempt(actionAttempt, settings, journalTurn)
                .thinkingBudgetTokens ?: 0
            allWarnings += "attempt $replyIndex failed ($endReason); retrying with thinking budget $nextBudget"
        }

        if (journalTurn && journalEntry == null && finalReason != TurnPolicy.END_STOP_TURN) {
            val fallbackText = partialJournalText
            allWarnings += if (fallbackText.isBlank()) {
                "journal turn had no journal text after retries; saved an empty journal entry so compression can proceed"
            } else {
                "journal turn failed after retries; saved a partial journal entry so compression can proceed"
            }
            val res = WorldRules.writeCompressionJournal(state, fallbackText, nowEpochMs, allowBlank = true)
            finalResult = res
            if (completeJournalWrite(res)) {
                attempted = 1
                finalReason = TurnPolicy.END_JOURNAL_WRITTEN
                finalCall = null
                finalNoAction = null
                failed = false
            }
        }

        if (failed) {
            state = initialState.copy(
                resident = initialState.resident.copy(
                    conversationSeeded = initialSeeded,
                    pendingResult = initialState.resident.pendingResult,
                    pendingOffer = null,
                ),
            )
            ctxSeed = initialState.resident.contextSeedTokens
            ctxUpdate = initialState.resident.contextUpdateTokens
            ctxReply = initialState.resident.contextReplyTokens
            ctxReplies = initialState.resident.windowReplies
            timeAdvanced = 0
            wakeReason = null
            roundTimeDue = false
            finalReason = finalReason
        }

        if (!failed && fallbackToCommit != null) {
            session.commitFallback(finalModelText, finalThought, fallbackToCommit!!)
        }
        val contextTotal = ctxSeed + ctxUpdate + ctxReply
        return TurnOutcome(
            state = state,
            callsAttempted = attempted,
            callsApplied = applied,
            endReason = finalReason,
            modelText = finalModelText,
            thought = finalThought,
            journalEntry = journalEntry,
            startJournalTurn = false,
            action = finalCall,
            callResult = finalResult,
            finishReason = finalFinish,
            noActionReason = finalNoAction,
            warnings = allWarnings.toList(),
            promptLayerTokens = layerTokens,
            promptTotalTokens = promptTokens,
            rawOutput = finalRaw,
            thinkingTokens = finalThinking,
            outputTokens = finalOutput,
            attempts = attempts.toList(),
            consumedSlot = consumed && !failed && !TurnPolicy.isObserverStop(finalReason),
            failed = failed,
            promptVersion = PromptBudget.VERSION,
            lookedAround = lookedAround,
            conversationMode = mode,
            contextSeedTokens = ctxSeed,
            contextUpdateTokens = ctxUpdate,
            contextReplyTokens = ctxReply,
            contextTotalTokens = contextTotal,
            windowReplies = ctxReplies,
            timeAdvancedMinutes = timeAdvanced,
            wakeReason = wakeReason,
            promptSentText = promptSentText,
            triggerText = triggerText,
            roundTimeDue = roundTimeDue,
        )
    }


    // Unused placeholder to keep local variable scope explicit for info alert slicing if needed later.
    private var oldAlertsAtAction: Int = 0

    private     fun estimateTokens(text: String): Int =
        if (text.isEmpty()) 0 else (text.length + 3) / 4

    /** Text argument of a non-journal tool call on a journal turn, when present. */
    private fun journalTextArgument(call: ActionCall): String? {
        val value = call.arguments["text"] ?: call.arguments["entry"]
        return value?.takeIf { it.isNotBlank() }
    }

    /** A new offer is valid for one reply only: the reply after the offering turn. */
    private fun nextOffer(offer: RefusalOffer?, replyCountAfterThisTurn: Int): RefusalOffer? =
        offer?.copy(expiresAfterReplyCount = replyCountAfterThisTurn + 1)

    companion object {
        /** Plain descriptive reply for a fuzzy reply with no recognized verb. */
        const val FUZZY_NOTHING_HAPPENS = "Nothing happens."

        /** Actions that change the visible scene: the next update sends full perception. */
        val SCENE_CHANGE_TOOLS = setOf("walk_to", "follow", "give", "place", "put_in_ground")
    }
}
