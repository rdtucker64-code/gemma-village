package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import java.util.Locale

/** Persistence callbacks the app repository implements. Kept small so a test store can implement it too. */
interface TurnPort {
    fun turnExists(turnId: String): Boolean
    fun startTurn(turn: TurnSpec, nowMs: Long): Boolean
    fun callExists(callId: String): Boolean
    fun saveCall(call: AppliedCall, turnId: String, nowMs: Long): Boolean
    /** Durably saves a plain-text compression journal entry without a tool call. */
    fun saveJournal(entry: JournalEntry, turnId: String, nowMs: Long) {}
    fun finishTurn(
        turn: TurnSpec,
        outcome: TurnOutcome,
        state: WorldState,
        nowMs: Long,
        bodyStats: String,
        perceptionSummary: String,
        warnings: List<String>,
        durationMs: Long,
        consumingSlot: Boolean,
    )
}

data class TurnRun(
    val state: WorldState,
    val outcome: TurnOutcome,
    val turnId: String,
    val failed: Boolean,
    val kind: TurnKind = TurnKind.ACTION,
)

/**
 * Runs one turn for one slot through [TurnLoop] and records it through [TurnPort]. A failed turn
 * (no valid tool call after bounded retries) is recorded as FAILED and does not consume the slot:
 * the port is told not to write world state or the processed slot.
 */
class WorldTurnRunner(
    private val port: TurnPort,
    private val clock: () -> Long = System::currentTimeMillis,
    private val shouldStopTurn: () -> Boolean = { false },
    private val wallCapMs: Long = TurnPolicy.WALL_CAP_MS,
    private val maxAttempts: Int = TurnPolicy.MAX_TURN_ATTEMPTS,
) {
    private val loopStreaks = HashMap<String, Pair<String, Int>>()

    fun runTurn(
        state: WorldState,
        slot: Long,
        kind: TurnKind,
        ownJournal: List<JournalEntry>,
        history: List<PromptHistoryEntry>,
        session: ResidentModelSession,
        settings: ModelRunSettings,
        actionFormat: ResidentActionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
        updateVoice: ResidentUpdateVoice = ResidentUpdateVoice.SECOND_PERSON,
        deferTime: Boolean = false,
        stateTransform: (WorldState) -> WorldState = { it },
    ): TurnRun {
        val multi = state.allResidents().size > 1
        val baseId = if (multi) {
            "t_${state.worldId}_s${slot}_${state.resident.id}_${kind.name.lowercase(Locale.US)}"
        } else {
            "t_${state.worldId}_s${slot}_${kind.name.lowercase(Locale.US)}"
        }
        var turnId = baseId
        var suffix = 2
        while (port.turnExists(turnId)) {
            turnId = "${baseId}_r${suffix++}"
        }
        val turn = TurnSpec(
            turnId = turnId,
            worldId = state.worldId,
            residentId = state.resident.id,
            slot = slot,
            day = WorldClock.dayOf(slot),
            hour = WorldClock.hourOf(slot),
            kind = kind,
        )
        val startedMs = clock()
        port.startTurn(turn, startedMs)
        val bodyStats = ResidentPrompts.bodyStatsLine(state)
        val perception = ResidentPrompts.perceptionSummary(state)
        val warnings = ArrayList<String>()

        val last = loopStreaks[state.resident.id]
        val loop = TurnLoop(
            clock = clock,
            shouldStopTurn = shouldStopTurn,
            alreadyApplied = { callId -> port.callExists(callId) },
            onCall = { applied ->
                val mapped = applied.copy(result = applied.result.copy(state = stateTransform(applied.result.state)))
                port.saveCall(mapped, turnId, clock())
            },
            onJournal = { entry -> port.saveJournal(entry, turnId, clock()) },
            wallCapMs = wallCapMs,
            maxAttempts = maxAttempts,
        )
        val rawOutcome = loop.run(state, turn, ownJournal, history, session, settings, startedMs, actionFormat, updateVoice, deferTime)
        val outcome = rawOutcome.copy(state = stateTransform(rawOutcome.state))
        val endedMs = clock()
        warnings += outcome.warnings
        val call = outcome.action
        if (call != null) {
            val signature = call.tool + "|" + call.arguments.entries.sortedBy { it.key }
                .joinToString(",") { "${it.key}=${it.value}" }
            val count = if (last != null && last.first == signature) last.second + 1 else 1
            loopStreaks[state.resident.id] = signature to count
            if (count >= LOOP_REPEAT_FLAG) {
                warnings += "possible loop: ${call.tool} called $count rounds in a row"
            }
        } else {
            loopStreaks.remove(state.resident.id)
        }

        val failed = outcome.failed
        // Observer stop and failure never mark events seen or consume the slot.
        val seenPerspective = if (TurnPolicy.shouldMarkEventsSeen(rawOutcome)) WorldRules.markEventsSeen(rawOutcome.state) else rawOutcome.state
        val seen = stateTransform(seenPerspective)
        port.finishTurn(
            turn = turn,
            outcome = outcome,
            state = seen,
            nowMs = endedMs,
            bodyStats = bodyStats,
            perceptionSummary = perception,
            warnings = warnings.toList(),
            durationMs = (endedMs - startedMs).coerceAtLeast(0L),
            consumingSlot = TurnPolicy.shouldConsumeSlot(outcome),
        )
        return TurnRun(seen, outcome, turnId, failed, kind)
    }

    fun clearLoopFlags() {
        loopStreaks.clear()
    }

    companion object {
        /** Consecutive identical calls that raise the possible-loop flag in the observer log. */
        const val LOOP_REPEAT_FLAG = 3
    }
}
