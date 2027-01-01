package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.world.Activity
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState

/**
 * One explicit sequential inference round for every active resident.
 *
 * Residents act one at a time in canonical order. Each resident replies against the shared
 * world state (so one resident's world change is visible to the next), while prompts, journals,
 * history, perception, and conversations stay per resident. In-world time advances at most once
 * per round, after all residents have replied, and the shared world/animals tick once, not once
 * per resident.
 */
class MultiResidentRoundRunner(
    private val port: TurnPort,
    private val clock: () -> Long = System::currentTimeMillis,
    private val shouldStopTurn: () -> Boolean = { false },
    private val wallCapMs: Long = TurnPolicy.WALL_CAP_MS,
    private val maxAttempts: Int = TurnPolicy.MAX_TURN_ATTEMPTS,
) {
    private val turnRunner = WorldTurnRunner(
        port = port,
        clock = clock,
        shouldStopTurn = shouldStopTurn,
        wallCapMs = wallCapMs,
        maxAttempts = maxAttempts,
    )

    data class RoundRun(
        val state: WorldState,
        val turns: List<TurnRun>,
        val timeAdvancedMinutes: Int,
        val worldTicked: Boolean,
        val failed: Boolean,
        val observerStop: Boolean,
    )

    fun runRound(
        state: WorldState,
        slot: Long,
        sessionFor: (String) -> ResidentModelSession,
        ownJournal: (String) -> List<JournalEntry>,
        history: (String) -> List<PromptHistoryEntry>,
        settings: ModelRunSettings,
        actionFormat: ResidentActionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
        updateVoice: ResidentUpdateVoice = ResidentUpdateVoice.SECOND_PERSON,
        residentIds: List<String>? = null,
    ): RoundRun {
        val primaryId = state.resident.id
        val worldBody = state.body
        val worldConfig = state.config
        var canonical = state
        val turns = ArrayList<TurnRun>()
        var roundTimeDue = false
        var failed = false
        var observerStop = false
        val activeIds = (residentIds ?: canonical.allResidents().map { it.id })
            .filter { id -> canonical.residentById(id)?.paused != true }
        for (rid in activeIds) {
            if (shouldStopTurn()) {
                observerStop = true
                break
            }
            var perspective = canonical.perspective(rid)
            if (perspective.resident.asleep) {
                val wake = WorldRules.completeSleep(perspective)
                canonical = wake.state.restorePrimary(primaryId, worldBody, worldConfig)
                perspective = canonical.perspective(rid)
            }
            val nextUpdateTokens = if (perspective.resident.conversationSeeded && !perspective.resident.asleep) {
                ResidentPrompts.buildEnvironmentUpdate(perspective, updateVoice).totalTokens
            } else {
                0
            }
            val kind = WorldRules.turnKindDue(
                state = perspective,
                contextTokens = settings.contextTokens,
                maxOutputTokens = settings.maxOutputTokens(false),
                nextUpdateTokens = nextUpdateTokens,
            )
            val session = sessionFor(rid)
            val transform: (WorldState) -> WorldState = { s -> s.restorePrimary(primaryId, worldBody, worldConfig) }
            val run = turnRunner.runTurn(
                state = perspective,
                slot = slot,
                kind = kind,
                ownJournal = ownJournal(rid),
                history = history(rid),
                session = session,
                settings = settings,
                actionFormat = actionFormat,
                updateVoice = updateVoice,
                deferTime = true,
                stateTransform = transform,
            )
            turns += run
            canonical = run.state
            if (run.failed) {
                failed = true
                break
            }
            if (TurnPolicy.isObserverStop(run.outcome)) {
                observerStop = true
                break
            }
            if (run.outcome.roundTimeDue) roundTimeDue = true
        }
        if (!failed && !observerStop) {
            canonical = advanceFollowers(canonical, primaryId, worldBody, worldConfig)
        }
        var timeAdvanced = 0
        var worldTicked = false
        if (roundTimeDue && !failed && !observerStop) {
            val before = canonical.slot
            val timeRes = WorldRules.advanceActionTime(canonical)
            canonical = timeRes.state.restorePrimary(primaryId, worldBody, worldConfig)
            if (timeRes.resultText.isNotBlank()) {
                canonical = canonical.updateResident(primaryId) {
                    it.copy(pendingResult = if (it.pendingResult.isBlank()) timeRes.resultText else "${it.pendingResult} ${timeRes.resultText}")
                }
            }
            timeAdvanced = ((canonical.slot - before) * WorldClock.MINUTES_PER_TURN).toInt()
            worldTicked = canonical.slot > before
        }
        return RoundRun(
            state = canonical,
            turns = turns,
            timeAdvancedMinutes = timeAdvanced,
            worldTicked = worldTicked,
            failed = failed,
            observerStop = observerStop,
        )
    }

    fun clearLoopFlags() {
        turnRunner.clearLoopFlags()
    }

    /** Move every resident with a Following activity near their moving target once per round. */
    private fun advanceFollowers(
        state: WorldState,
        primaryId: String,
        worldBody: com.gemmavillage.core.config.BodyRuleConfig,
        worldConfig: com.gemmavillage.core.config.WorldConfig,
    ): WorldState {
        var s = state
        for (rid in s.allResidents().map { it.id }) {
            val resident = s.residentById(rid) ?: continue
            if (resident.paused || resident.asleep) continue
            if (resident.activity !is Activity.Following) continue
            val perspective = s.perspective(rid)
            val advanced = WorldRules.advanceFollowing(perspective)
            s = advanced.restorePrimary(primaryId, worldBody, worldConfig)
        }
        return s
    }
}
