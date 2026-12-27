package com.gemmavillage.app.world

import android.content.Context
import com.gemmavillage.app.shelf.ShelfRepository
import com.gemmavillage.core.bench.ActionFormat
import com.gemmavillage.core.model.BackendKind
import com.gemmavillage.core.model.ModelCatalog
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.PromptBudget
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.turn.AppliedCall
import com.gemmavillage.core.turn.RunLogCall
import com.gemmavillage.core.turn.RunLogExporter
import com.gemmavillage.core.turn.RunLogIntervention
import com.gemmavillage.core.turn.RunLogJournal
import com.gemmavillage.core.turn.RunLogMeta
import com.gemmavillage.core.turn.RunLogRound
import com.gemmavillage.core.turn.TurnOutcome
import com.gemmavillage.core.turn.TurnPort
import com.gemmavillage.core.turn.TurnSpec
import com.gemmavillage.core.turn.WorldTurnRunner
import com.gemmavillage.core.world.BodySensations
import com.gemmavillage.core.world.InterventionKind
import com.gemmavillage.core.world.InterventionRecord
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.TurnKind as CoreTurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRecord
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldSpeed
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.WorldTickScheduler
import com.gemmavillage.core.world.WorldWeather
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

data class WorldUiState(
    val kind: WorldKind,
    val worldId: String,
    val record: WorldRecord? = null,
    val journals: List<JournalEntry> = emptyList(),
    val turns: List<TurnRecord> = emptyList(),
    val interventions: List<InterventionRecord> = emptyList(),
    val activeTurnId: String? = null,
    val error: String? = null,
    val notice: String? = null,
) {
    val hasWorld: Boolean get() = record != null
    val running: Boolean get() = record?.meta?.stopped == false
    val paused: Boolean get() = record?.meta?.paused == true
    val stopped: Boolean get() = record?.meta?.stopped ?: true
}

/**
 * Runs one world's clock for one repository (living or debug test).
 *
 * Every hourly slot runs one fresh layered prompt. A round with no valid tool call is a FAILED
 * turn: it does not advance the clock or consume the slot, it is retried with less or no thinking
 * inside the turn runner, and after the last retry the world pauses at that slot with the failure
 * logged. The journal turn is retried the same way and a night is never left without its journal.
 *
 * Living world clock: missed slot starts are skipped, logged, and not replayed. Test world fast
 * clock: the next slot starts a short delay after the previous round ends, so no in-world hour is
 * skipped when generation runs long. Pause, stop turn, stop simulation, resume, clock gaps, slot
 * overruns, and failed turns are recorded with a reason.
 */
class WorldCoordinator(
    private val context: Context,
    val repo: WorldRepository,
    private val shelf: ShelfRepository,
    private val cacheDir: File,
    private val onServiceStateChanged: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loopJob: Job? = null
    private var model: LiveResidentModel? = null
    private var modelKey: String? = null

    /** Slot starts skipped by a previous living-world overrun; the next prompt advances past them. */
    @Volatile private var pendingSkippedSlots = 0

    @Volatile private var stopTurnFlag = false
    @Volatile private var stopSimFlag = false
    @Volatile private var activeTurnId: String? = null

    private val turnRunner by lazy {
        WorldTurnRunner(
            port = AppTurnPort(),
            clock = { System.currentTimeMillis() },
            shouldStopTurn = { stopTurnFlag || stopSimFlag },
        )
    }

    private val _ui = MutableStateFlow(WorldUiState(kind = repo.kind, worldId = repo.worldId))
    val ui: StateFlow<WorldUiState> = _ui.asStateFlow()

    private inner class AppTurnPort : TurnPort {
        override fun turnExists(turnId: String): Boolean = repo.turnExists(turnId)

        override fun startTurn(turn: TurnSpec, nowMs: Long): Boolean = repo.startTurn(turn, nowMs)

        override fun callExists(callId: String): Boolean = repo.callExists(callId)

        override fun saveCall(call: AppliedCall, turnId: String, nowMs: Long): Boolean {
            val saved = repo.saveCall(call, turnId, nowMs)
            refresh()
            return saved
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
            repo.finishTurn(
                turn = turn,
                outcome = outcome,
                stateWithEventsSeen = state,
                nowMs = nowMs,
                bodyStats = bodyStats,
                perceptionSummary = perceptionSummary,
                warnings = warnings,
                durationMs = durationMs,
                consumingSlot = consumingSlot,
            )
            refresh()
        }
    }

    /** Called once when the app starts: recover a crashed turn and publish current state. */
    fun init() {
        scope.launch {
            runCatching {
                val recovered = repo.recoverInterruptedTurns(System.currentTimeMillis())
                refresh()
                if (recovered > 0) {
                    setNotice("Recovered from an interrupted turn at the last saved action. That slot was not replayed.")
                }
            }.onFailure { setError("Could not open the ${repo.kind.name.lowercase(Locale.US)} world: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    /** Called when the app comes to the foreground. An active simulation resumes its queue. */
    fun onAppForeground() {
        scope.launch {
            runCatching {
                val rec = repo.record()
                refresh()
                if (rec != null && !rec.meta.stopped && !rec.meta.paused) ensureLoop()
            }.onFailure { setError("Could not resume the world clock: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    fun refresh() {
        val rec = runCatching { repo.record() }.getOrNull()
        val journals = if (rec == null) emptyList() else runCatching { repo.journals() }.getOrDefault(emptyList())
        val turns = if (rec == null) emptyList() else runCatching { repo.turns() }.getOrDefault(emptyList())
        val interventions = if (rec == null) emptyList() else runCatching { repo.interventions() }.getOrDefault(emptyList())
        _ui.update { current ->
            current.copy(
                record = rec,
                journals = journals,
                turns = turns,
                interventions = interventions,
                activeTurnId = activeTurnId,
            )
        }
        onServiceStateChanged()
    }

    /** What the foreground service should show for this world, or null when it is not running. */
    fun serviceSnapshot(): ServiceState? {
        val rec = runCatching { repo.record() }.getOrNull() ?: return null
        if (rec.meta.stopped) return null
        return ServiceState(
            running = true,
            paused = rec.meta.paused,
            notificationText = WorldClock.shortLabel(rec.state.slot),
        )
    }

    /** Creates this repository's world. The living world can be created once; test worlds can be reset. */
    fun createWorld(
        seed: Long,
        modelId: String,
        backend: BackendKind,
        settings: ModelRunSettings = ModelRunSettings(),
    ) {
        scope.launch {
            runCatching {
                if (repo.kind == WorldKind.LIVING && repo.exists()) {
                    setError("The living world already exists. It cannot be reset from here.")
                    return@launch
                }
                val entry = ModelCatalog.byId(modelId)
                if (entry == null) {
                    setError("Pick an installed model first.")
                    refresh()
                    return@launch
                }
                if (shelf.installedFile(entry.id) == null) {
                    setError("Install ${entry.displayName} on the Model Shelf first.")
                    refresh()
                    return@launch
                }
                val chosenBackend = if (entry.backends.contains(backend)) backend else entry.backends.first()
                val effective = settings.effective(entry)
                val speed = if (repo.kind == WorldKind.TEST) WorldSpeed.FAST else WorldSpeed.NORMAL
                repo.createWorld(seed, entry, chosenBackend, ActionFormat.NATIVE_TOOL_CALLS, speed, System.currentTimeMillis(), effective)
                closeModel()
                stopSimFlag = false
                stopTurnFlag = false
                pendingSkippedSlots = 0
                setNotice(
                    if (repo.kind == WorldKind.TEST) {
                        "Test world created with ${entry.displayName} in its own database. Fast clock: 20 seconds per slot, 1-second tick, next slot starts right after each round, 8 minutes per day."
                    } else {
                        "Living world created with ${entry.displayName}. Press Start simulation to begin. The clock is 30 seconds per hour slot with a 1-second tick."
                    },
                )
                refresh()
            }.onFailure { setError("Could not create the world: ${it.message ?: it.javaClass.simpleName}"); refresh() }
        }
    }

    /** First start of a fresh world. Later starts after a stop or pause need Resume with a reason. */
    fun startFresh() {
        scope.launch {
            runCatching {
                val rec = repo.record() ?: run { setError("Create a world first."); return@launch }
                if (!rec.meta.stopped) return@launch
                if (rec.meta.lastProcessedSlot >= 0L) {
                    setError("Use Resume in the Observer tab with a reason to restart a stopped world.")
                    return@launch
                }
                stopSimFlag = false
                stopTurnFlag = false
                pendingSkippedSlots = 0
                repo.setControl(paused = false, stopped = false, nextSlotDueMs = System.currentTimeMillis())
                setNotice("Simulation started. The first round runs now; then one round per sandbox hour while awake.")
                refresh()
                ensureLoop()
            }.onFailure { setError("Could not start: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    fun pause(reason: String) {
        if (!requireReason(reason)) return
        scope.launch {
            runCatching {
                val rec = repo.record() ?: run { setError("No world exists."); return@launch }
                if (rec.meta.stopped) {
                    setError("The simulation is stopped, not running.")
                    refresh()
                    return@launch
                }
                if (rec.meta.paused) {
                    setError("The world is already paused.")
                    refresh()
                    return@launch
                }
                val slot = rec.state.slot
                repo.addIntervention(
                    InterventionKind.PAUSE, reason.trim(), activeTurnId, slot,
                    WorldClock.dayOf(slot), WorldClock.hourOf(slot), System.currentTimeMillis(),
                )
                repo.setControl(paused = true, stopped = false, nextSlotDueMs = rec.meta.nextSlotDueMs)
                setNotice("World paused. The current round, if any, finishes; the clock and the next slot are blocked.")
                refresh()
            }.onFailure { setError("Pause failed: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    fun stopTurn(reason: String) {
        if (!requireReason(reason)) return
        val turnId = activeTurnId
        if (turnId != null) stopTurnFlag = true
        scope.launch {
            runCatching {
                val rec = repo.record() ?: run { setError("No world exists."); return@launch }
                val slot = rec.state.slot
                repo.addIntervention(
                    InterventionKind.STOP_TURN, reason.trim(), turnId, slot,
                    WorldClock.dayOf(slot), WorldClock.hourOf(slot), System.currentTimeMillis(),
                )
                setNotice(
                    if (turnId != null) {
                        "Stop requested. The round ends at the last valid action; the in-flight model reply is discarded."
                    } else {
                        "No round was running. The stop request was recorded."
                    },
                )
                refresh()
            }.onFailure { setError("Stop turn failed: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    fun stopSimulation(reason: String) {
        if (!requireReason(reason)) return
        val turnId = activeTurnId
        if (turnId != null) {
            stopSimFlag = true
            stopTurnFlag = true
        }
        scope.launch {
            runCatching {
                val rec = repo.record() ?: run { setError("No world exists."); return@launch }
                if (rec.meta.stopped) {
                    setError("The simulation is already stopped.")
                    refresh()
                    return@launch
                }
                val slot = rec.state.slot
                repo.addIntervention(
                    InterventionKind.STOP_SIMULATION, reason.trim(), turnId, slot,
                    WorldClock.dayOf(slot), WorldClock.hourOf(slot), System.currentTimeMillis(),
                )
                if (turnId == null) {
                    stopSimFlag = false
                    stopTurnFlag = false
                    haltNow()
                    setNotice("Simulation stopped. The clock and queue are halted.")
                } else {
                    setNotice("Stop requested. The active round ends at the last valid action, then the clock and queue halt.")
                }
                refresh()
            }.onFailure { setError("Stop simulation failed: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    fun resume(reason: String) {
        if (!requireReason(reason)) return
        scope.launch {
            runCatching {
                val rec = repo.record() ?: run { setError("No world exists."); return@launch }
                if (!rec.meta.stopped && !rec.meta.paused) {
                    setError("The simulation is already running.")
                    refresh()
                    return@launch
                }
                val now = System.currentTimeMillis()
                val slot = rec.state.slot
                val duration = WorldClock.slotDurationRealMs(repo.kind, rec.meta.speed == WorldSpeed.FAST)
                repo.addIntervention(
                    InterventionKind.RESUME, reason.trim(), null, slot,
                    WorldClock.dayOf(slot), WorldClock.hourOf(slot), now,
                )
                stopSimFlag = false
                stopTurnFlag = false
                pendingSkippedSlots = 0
                repo.setControl(paused = false, stopped = false, nextSlotDueMs = now + duration)
                setNotice("Resumed. The next slot is ${durationText(duration)} away. Missed slots are not replayed.")
                refresh()
                ensureLoop()
            }.onFailure { setError("Resume failed: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    /** One tap export: full plain-text run log (metadata, every round, journals, interventions). */
    fun exportRunLog(): String {
        val rec = repo.record() ?: return "(no world)"
        val turns = repo.turns()
        val journals = repo.journals()
        val interventions = repo.interventions()
        val meta = rec.meta
        val state = rec.state
        val entry = ModelCatalog.byId(meta.modelId)
        val journalsBySlot: Map<Long, List<String>> = journals.groupBy { it.slot }
            .mapValues { (_, list) -> list.map { "${it.residentId}: ${it.text}" } }
        val rounds = turns.mapIndexed { index, turn ->
            RunLogRound(
                order = index + 1,
                turnId = turn.turnId,
                createdAtMs = turn.createdAtMs,
                completedAtMs = turn.completedAtMs.takeIf { it > 0L },
                slot = turn.slot,
                day = turn.day,
                hour = turn.hour,
                kind = turn.kind,
                status = turn.status,
                endReason = turn.endReason,
                bodyStats = turn.bodyStats,
                perceptionSummary = turn.perceptionSummary,
                thought = turn.thought,
                modelText = turn.modelText,
                calls = turn.calls.map { RunLogCall(it.tool, it.argsJson, it.applied, it.resultText) },
                noActionReason = turn.noActionReason,
                warnings = turn.warnings,
                journalEntries = if (turn.kind == CoreTurnKind.JOURNAL.name) journalsBySlot[turn.slot].orEmpty() else emptyList(),
                durationMs = turn.durationMs,
                promptLayerTokens = turn.promptLayerTokens,
                promptTotalTokens = turn.promptTotalTokens,
                attempts = turn.attempts,
                rawOutput = turn.rawOutput,
                finishReason = turn.finishReason,
                thinkingTokens = turn.thinkingTokens,
                outputTokens = turn.outputTokens,
            )
        }
        val effective = if (entry != null) meta.settings.effective(entry) else meta.settings
        val thinkingEnabled = entry != null && effective.thinkingEnabled(entry)
        val isFast = meta.speed == WorldSpeed.FAST && meta.kind == WorldKind.TEST
        val logMeta = RunLogMeta(
            worldId = meta.worldId,
            worldKind = meta.kind.name,
            seed = state.seed,
            modelId = meta.modelId,
            backend = meta.backend,
            actionFormat = meta.actionFormat,
            thinkingEnabled = thinkingEnabled,
            thinkingBudgetTokens = if (thinkingEnabled) effective.thinkingBudgetTokens else 0,
            actionMaxOutputTokens = effective.actionMaxOutputTokens,
            journalMaxOutputTokens = effective.journalMaxOutputTokens,
            temperature = effective.temperature,
            topP = effective.topP,
            topK = effective.topK,
            contextTokens = effective.contextTokens,
            clockSpeed = meta.speed.name,
            slotDurationMs = WorldClock.slotDurationRealMs(meta.kind, isFast),
            tickMs = WorldTickScheduler.TICK_MS,
            worldCreatedAtMs = meta.createdAtMs,
            runStartedAtMs = turns.firstOrNull()?.createdAtMs,
            runEndedAtMs = turns.lastOrNull()?.completedAtMs?.takeIf { it > 0L },
            modelSha256 = meta.modelSha256,
            promptVersion = PromptBudget.VERSION,
            bodyConfig = BodySensations.configSummary(state.body),
            weatherConfig = WorldWeather.configSummary(state.config.weather),
            nextSlotRule = if (isFast) {
                "next slot starts after the previous round ends (+${WorldTickScheduler.TEST_NEXT_SLOT_DELAY_MS} ms); every in-world hour gets a turn"
            } else {
                "missed slot starts are skipped, logged, and not replayed"
            },
        )
        return RunLogExporter.build(
            meta = logMeta,
            rounds = rounds,
            journals = journals.map { RunLogJournal(it.residentId, it.day, it.slot, it.text) },
            interventions = interventions.map { RunLogIntervention(it.atEpochMs, it.kind.name, it.slot, it.reason) },
        )
    }

    /** Basic off-device backup of the world state, journals, and metadata as JSON text. */
    fun exportBackup(): String = repo.backupJson(System.currentTimeMillis()) ?: "{}"

    private fun ensureLoop() {
        if (loopJob?.isActive == true) return
        WorldService.start(context)
        loopJob = scope.launch {
            try {
                while (isActive) {
                    val rec = runCatching { repo.record() }.getOrNull() ?: break
                    val meta = rec.meta
                    if (meta.stopped) break
                    if (meta.paused) {
                        delay(WorldTickScheduler.TICK_MS)
                        continue
                    }
                    val now = System.currentTimeMillis()
                    val isFastTest = repo.kind == WorldKind.TEST && meta.speed == WorldSpeed.FAST
                    val duration = WorldClock.slotDurationRealMs(repo.kind, meta.speed == WorldSpeed.FAST)
                    var due = meta.nextSlotDueMs
                    if (now - due > duration) {
                        // No catch-up for missed wall-clock time after an app gap. The next logical
                        // hour is the next slot after the last processed one: no replay, no skip.
                        pendingSkippedSlots = 0
                        val slot = rec.state.slot
                        repo.addIntervention(
                            InterventionKind.CLOCK_RESUMED_AFTER_GAP,
                            "World clock resumed after a gap; missed wall-clock time was not replayed.",
                            null, slot, WorldClock.dayOf(slot), WorldClock.hourOf(slot), now,
                        )
                        repo.setNextSlotDue(now)
                        due = now
                        refresh()
                    }
                    val scheduler = WorldTickScheduler(duration, WorldTickScheduler.TICK_MS)
                    scheduler.schedule(due)
                    if (!scheduler.isDue(now)) {
                        delay(scheduler.msUntilDue(now).coerceIn(1L, WorldTickScheduler.TICK_MS))
                        continue
                    }
                    val skipped = if (isFastTest) 0 else pendingSkippedSlots
                    pendingSkippedSlots = 0
                    val processed = processSlot(rec, due, duration, skipped)
                    if (processed.blocked) {
                        // A failed turn paused the world at this slot. Do not advance the clock.
                        refresh()
                        break
                    }
                    val ended = System.currentTimeMillis()
                    val timing = if (isFastTest) {
                        scheduler.finishRound(due, ended, WorldTickScheduler.TEST_NEXT_SLOT_DELAY_MS)
                    } else {
                        scheduler.finishRound(due, ended)
                    }
                    if (!isFastTest) pendingSkippedSlots = timing.missedSlots
                    repo.saveClockState(processed.state, processed.targetSlot, timing.nextDueMs, ended)
                    if (!isFastTest && timing.missedSlots > 0) {
                        val slot = processed.targetSlot
                        repo.addIntervention(
                            InterventionKind.SLOT_OVERRUN,
                            "Slot overrun: generation took ${timing.tookMs / 1000L}s; ${timing.missedSlots} slot start(s) skipped and not replayed.",
                            processed.lastTurnId, slot, WorldClock.dayOf(slot), WorldClock.hourOf(slot), ended,
                        )
                    }
                    if (stopSimFlag) {
                        stopSimFlag = false
                        stopTurnFlag = false
                        haltNow()
                        setNotice("Simulation stopped at the last valid action.")
                        refresh()
                        break
                    }
                    refresh()
                }
            } finally {
                loopJob = null
                refresh()
            }
        }
    }

    private data class SlotFinished(
        val state: WorldState,
        val targetSlot: Long,
        val lastTurnId: String?,
        val blocked: Boolean,
    )

    private suspend fun processSlot(rec: WorldRecord, dueMs: Long, durationMs: Long, skippedSlots: Int): SlotFinished {
        var state = rec.state
        val meta = rec.meta
        var lastTurnId: String? = null
        val startedMs = System.currentTimeMillis()

        // A pending night journal (failed earlier or interrupted by a stop) is finished at the
        // same slot before the clock moves on. A night never advances without its journal.
        if (state.resident.asleep &&
            state.resident.journaledDay != WorldClock.dayOf(state.slot) &&
            WorldClock.isNightSleepHour(WorldClock.hourOf(state.slot))
        ) {
            val journal = executeTurn(state, state.slot, CoreTurnKind.JOURNAL, startedMs, dueMs, durationMs)
            state = journal.state
            lastTurnId = journal.turnId
            if (journal.blocked) return SlotFinished(state, state.slot, lastTurnId, blocked = true)
        }

        val advances = if (state.slot > meta.lastProcessedSlot) 0 else 1 + skippedSlots
        repeat(advances) { state = WorldRules.advanceSlot(state).state }
        val targetSlot = state.slot
        if (!state.resident.asleep && !stopSimFlag && !stopTurnFlag) {
            val action = executeTurn(state, targetSlot, CoreTurnKind.ACTION, startedMs, dueMs, durationMs)
            state = action.state
            lastTurnId = action.turnId
            if (action.blocked) return SlotFinished(state, targetSlot, lastTurnId, blocked = true)
            if (action.startJournalTurn && state.resident.asleep && !stopSimFlag && !stopTurnFlag) {
                val journal = executeTurn(state, targetSlot, CoreTurnKind.JOURNAL, System.currentTimeMillis(), dueMs, durationMs)
                state = journal.state
                lastTurnId = journal.turnId
                if (journal.blocked) return SlotFinished(state, targetSlot, lastTurnId, blocked = true)
            }
        }
        val seen = WorldRules.markEventsSeen(state)
        return SlotFinished(seen, targetSlot, lastTurnId, blocked = false)
    }

    private data class Executed(
        val state: WorldState,
        val startJournalTurn: Boolean,
        val outcome: TurnOutcome?,
        val turnId: String?,
        val blocked: Boolean,
    )

    private suspend fun executeTurn(
        stateIn: WorldState,
        slot: Long,
        kind: CoreTurnKind,
        startedMs: Long,
        slotStartMs: Long,
        slotDurationMs: Long,
    ): Executed {
        val current = runCatching { repo.record() }.getOrNull()
        if (current == null || current.meta.stopped || current.meta.paused) {
            return Executed(stateIn, false, null, null, true)
        }

        val modelError = ensureModel(current.meta)
        if (modelError != null) {
            repo.setControl(paused = false, stopped = true, nextSlotDueMs = current.meta.nextSlotDueMs)
            closeModel()
            setError(modelError)
            refresh()
            return Executed(stateIn, false, null, null, true)
        }

        val activeModel = model
        if (activeModel == null) {
            return Executed(stateIn, false, null, null, true)
        }
        val entry = ModelCatalog.byId(current.meta.modelId)
        val settings = if (entry != null) current.meta.settings.effective(entry) else current.meta.settings
        activeTurnId = "t_${repo.worldId}_s${slot}_${kind.name.lowercase(Locale.US)}"
        refresh()
        val session = try {
            activeModel.sessionFor(kind == CoreTurnKind.JOURNAL)
        } catch (t: Throwable) {
            activeTurnId = null
            setError("Could not open the model conversation: ${t.message ?: t.javaClass.simpleName}")
            refresh()
            return Executed(stateIn, false, null, null, true)
        }

        val run = try {
            turnRunner.runTurn(
                state = stateIn,
                slot = slot,
                kind = kind,
                ownJournal = repo.journals(stateIn.resident.id),
                history = repo.history(stateIn.resident.id),
                session = session,
                settings = settings,
            )
        } catch (t: Throwable) {
            activeTurnId = null
            if (!stopSimFlag) stopTurnFlag = false
            setError("Turn error: ${t.message ?: t.javaClass.simpleName}")
            refresh()
            return Executed(stateIn, false, null, null, true)
        }
        if (!stopSimFlag) stopTurnFlag = false
        activeTurnId = null
        val outcome = run.outcome

        if (run.failed) {
            val now = System.currentTimeMillis()
            val slotDay = WorldClock.dayOf(slot)
            val slotHour = WorldClock.hourOf(slot)
            val detail = outcome.noActionReason ?: outcome.endReason
            val reason = if (kind == CoreTurnKind.JOURNAL) {
                "Journal turn failed after ${outcome.attempts.size} attempt(s) ($detail). The night is held at this slot; the journal stays pending."
            } else {
                "Action turn failed after ${outcome.attempts.size} attempt(s) ($detail). The clock is held at this slot."
            }
            repo.setControl(paused = true, stopped = false, nextSlotDueMs = current.meta.nextSlotDueMs)
            repo.addIntervention(InterventionKind.TURN_FAILED, reason, run.turnId, slot, slotDay, slotHour, now)
            setError(
                if (kind == CoreTurnKind.JOURNAL) {
                    "Journal round failed after bounded retries ($detail). The world is paused at ${WorldClock.clockLabel(slot)}; the journal stays pending and the night will not pass until it is written. Resume to try the journal again."
                } else {
                    "Action round failed after bounded retries ($detail). The world is paused at ${WorldClock.clockLabel(slot)}; the clock did not advance. Resume to try this hour again."
                },
            )
            refresh()
            return Executed(run.state, false, outcome, run.turnId, blocked = true)
        }

        refresh()
        return Executed(run.state, outcome.startJournalTurn, outcome, run.turnId, blocked = false)
    }

    private fun ensureModel(meta: com.gemmavillage.core.world.WorldMeta): String? {
        val entry = ModelCatalog.byId(meta.modelId) ?: return "Unknown model id: ${meta.modelId}."
        val file = shelf.installedFile(meta.modelId)
            ?: return "Model file missing: ${entry.displayName}. Download it on the Model Shelf."
        val backend = runCatching { BackendKind.valueOf(meta.backend) }.getOrDefault(BackendKind.GPU)
        val format = runCatching { ActionFormat.valueOf(meta.actionFormat) }.getOrDefault(ActionFormat.NATIVE_TOOL_CALLS)
        val effective = meta.settings.effective(entry)
        val key = "${meta.modelId}|${meta.backend}|${meta.actionFormat}|${file.absolutePath}|${file.length()}|" +
            "${effective.temperature}|${effective.topP}|${effective.topK}|${effective.contextTokens}|" +
            "${effective.thinkingBudgetTokens}|${effective.actionMaxOutputTokens}|${effective.journalMaxOutputTokens}"
        if (model != null && modelKey == key) return null
        closeModel()
        val loaded = LiveResidentModel(entry, file.absolutePath, backend, format, cacheDir, effective)
        return try {
            loaded.load()
            model = loaded
            modelKey = key
            null
        } catch (t: Throwable) {
            runCatching { loaded.close() }
            "Could not load ${entry.displayName}: ${t.message ?: t.javaClass.simpleName}"
        }
    }

    private fun closeModel() {
        val active = model
        model = null
        modelKey = null
        if (active != null) runCatching { active.close() }
        turnRunner.clearLoopFlags()
    }

    private fun haltNow() {
        val rec = runCatching { repo.record() }.getOrNull() ?: return
        repo.setControl(paused = false, stopped = true, nextSlotDueMs = rec.meta.nextSlotDueMs)
        closeModel()
        onServiceStateChanged()
    }

    private fun requireReason(reason: String): Boolean {
        if (reason.trim().isEmpty()) {
            _ui.update { it.copy(error = "A reason is required for every pause, stop, or resume.", notice = null) }
            return false
        }
        return true
    }

    private fun setError(message: String) {
        _ui.update { it.copy(error = message, notice = null) }
    }

    private fun setNotice(message: String) {
        _ui.update { it.copy(error = null, notice = message) }
    }

    private fun durationText(ms: Long): String =
        if (ms >= 60_000L) "${ms / 60_000L} real minutes" else "${ms / 1000L} seconds"
}
