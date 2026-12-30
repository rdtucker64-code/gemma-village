package com.gemmavillage.app.world

import android.content.Context
import com.gemmavillage.app.shelf.ShelfRepository
import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.model.BackendKind
import com.gemmavillage.core.model.ModelCatalog
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.PromptBudget
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.turn.AppliedCall
import com.gemmavillage.core.turn.ConsecutiveFailureTracker
import com.gemmavillage.core.turn.FailureAction
import com.gemmavillage.core.turn.RunLogCall
import com.gemmavillage.core.turn.RunLogExporter
import com.gemmavillage.core.turn.RunLogIntervention
import com.gemmavillage.core.turn.RunLogJournal
import com.gemmavillage.core.turn.RunLogMeta
import com.gemmavillage.core.turn.RunLogRound
import com.gemmavillage.core.turn.TurnOutcome
import com.gemmavillage.core.turn.TurnPolicy
import com.gemmavillage.core.turn.TurnPort
import com.gemmavillage.core.turn.TurnSpec
import com.gemmavillage.core.turn.WorldTurnRunner
import com.gemmavillage.core.world.BodySensations
import com.gemmavillage.core.world.InterventionKind
import com.gemmavillage.core.world.InterventionRecord
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.TurnKind as CoreTurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRecord
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldSpeed
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.WorldWeather
import kotlinx.coroutines.CompletableDeferred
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
import kotlinx.coroutines.withContext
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
    private val failureTracker = ConsecutiveFailureTracker()
    private val initialized = CompletableDeferred<Unit>()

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

        override fun saveJournal(entry: JournalEntry, turnId: String, nowMs: Long) {
            repo.saveJournal(entry, turnId, nowMs)
            refresh()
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
            try {
                runCatching {
                    val recovered = repo.recoverInterruptedTurns(System.currentTimeMillis())
                    refresh()
                    if (recovered > 0) {
                        setNotice("Recovered from an interrupted turn at the last saved action. That slot was not replayed.")
                    }
                }.onFailure { setError("Could not open the ${repo.kind.name.lowercase(Locale.US)} world: ${it.message ?: it.javaClass.simpleName}") }
            } finally {
                initialized.complete(Unit)
            }
        }
    }

    /** Called when Android restarts the foreground service without the app open. */
    suspend fun restoreLoopForService() {
        initialized.await()
        withContext(Dispatchers.IO) {
            runCatching {
                val rec = repo.record()
                refresh()
                if (rec != null && !rec.meta.stopped && !rec.meta.paused) ensureLoop(startService = false)
            }.onFailure {
                setError("Could not restore the ${repo.kind.name.lowercase(Locale.US)} world clock: ${it.message ?: it.javaClass.simpleName}")
            }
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
            worldKind = repo.kind,
        )
    }

    /** Creates this repository's world. The living world can be created once; test worlds can be reset. */
    fun createWorld(
        seed: Long,
        modelId: String,
        backend: BackendKind,
        settings: ModelRunSettings = ModelRunSettings(),
        replyDelayMs: Long = WorldClock.DEFAULT_REPLY_DELAY_MS,
        actionFormat: ResidentActionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
        updateVoice: ResidentUpdateVoice = ResidentUpdateVoice.SECOND_PERSON,
        worldConfig: WorldConfig = WorldConfig.DEFAULT,
        bodyConfig: BodyRuleConfig = BodyRuleConfig(),
        residentName: String? = null,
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
                if (!WorldClock.isValidReplyDelayMs(replyDelayMs)) {
                    setError(
                        "Reply delay must be ${WorldClock.MIN_REPLY_DELAY_MS / 1000L}-${WorldClock.MAX_REPLY_DELAY_MS / 1000L} s " +
                            "in ${WorldClock.REPLY_DELAY_STEP_MS / 1000L} s steps.",
                    )
                    refresh()
                    return@launch
                }
                val speed = if (repo.kind == WorldKind.TEST) WorldSpeed.FAST else WorldSpeed.NORMAL
                repo.createWorld(
                    seed, entry, chosenBackend, actionFormat, speed, System.currentTimeMillis(), effective, replyDelayMs,
                    updateVoice, worldConfig, bodyConfig, residentName,
                )
                val actionMinutes = worldConfig.generation.minutesPerActionReply
                closeModel()
                stopSimFlag = false
                stopTurnFlag = false
                pendingSkippedSlots = 0
                failureTracker.reset()
                val delayText = WorldClock.replyDelayLabel(replyDelayMs)
                setNotice(
                    if (repo.kind == WorldKind.TEST) {
                        "Test world created with ${entry.displayName} · action format ${actionFormat.label} (locked) · update voice ${updateVoice.label} (locked). Flat time: each action reply advances $actionMinutes in-world minutes; information-only replies are free once in a row; the first physics refusal is free and the second in a row advances $actionMinutes minutes with no effort energy cost; sleep resolves to wake in one reply. Reply delay: $delayText after each reply ends (real time only; advances no in-world time)."
                    } else {
                        "Living world created with ${entry.displayName} · action format ${actionFormat.label} (locked) · update voice ${updateVoice.label} (locked). Press Start simulation to begin. Flat time: each action reply advances $actionMinutes in-world minutes. Reply delay: $delayText after each reply ends (real time only; advances no in-world time)."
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
                failureTracker.reset()
                repo.setControl(paused = false, stopped = false, nextSlotDueMs = System.currentTimeMillis())
                setNotice("Simulation started. The first reply runs now; each action reply advances 15 in-world minutes and sleep resolves to wake in one reply.")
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
                repo.addIntervention(
                    InterventionKind.RESUME, reason.trim(), null, slot,
                    WorldClock.dayOf(slot), WorldClock.hourOf(slot), now,
                )
                stopSimFlag = false
                stopTurnFlag = false
                pendingSkippedSlots = 0
                failureTracker.reset()
                repo.setControl(paused = false, stopped = false, nextSlotDueMs = now)
                setNotice("Resumed. The next reply starts now. Missed wall-clock time is not replayed.")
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
                conversationMode = turn.conversationMode,
                contextSeedTokens = turn.contextSeedTokens,
                contextUpdateTokens = turn.contextUpdateTokens,
                contextReplyTokens = turn.contextReplyTokens,
                contextTotalTokens = turn.contextTotalTokens,
                windowReplies = turn.windowReplies,
                timeAdvancedMinutes = turn.timeAdvancedMinutes,
                wakeReason = turn.wakeReason,
                promptText = turn.promptSentText,
                triggerText = turn.triggerText,
            )
        }
        val effective = if (entry != null) meta.settings.effective(entry) else meta.settings
        val thinkingEnabled = entry != null && effective.thinkingEnabled(entry)
        val logMeta = RunLogMeta(
            worldId = meta.worldId,
            worldKind = meta.kind.name,
            seed = state.seed,
            modelId = meta.modelId,
            backend = meta.backend,
            actionFormat = meta.actionFormat,
            updateVoice = meta.updateVoice,
            thinkingEnabled = thinkingEnabled,
            thinkingBudgetTokens = if (thinkingEnabled) effective.thinkingBudgetTokens else 0,
            actionMaxOutputTokens = effective.actionMaxOutputTokens,
            journalMaxOutputTokens = effective.journalMaxOutputTokens,
            temperature = effective.temperature,
            topP = effective.topP,
            topK = effective.topK,
            contextTokens = effective.contextTokens,
            clockSpeed = meta.speed.name,
            replyDelayMs = meta.replyDelayMs,
            tickMs = POLL_MS,
            worldCreatedAtMs = meta.createdAtMs,
            runStartedAtMs = turns.firstOrNull()?.createdAtMs,
            runEndedAtMs = turns.lastOrNull()?.completedAtMs?.takeIf { it > 0L },
            modelSha256 = meta.modelSha256,
            promptVersion = PromptBudget.VERSION,
            bodyConfig = BodySensations.configSummary(state.body, state.config.body),
            weatherConfig = WorldWeather.configSummary(state.config.weather, state.config.generation.weatherFrequencies),
            phenomenaConfig = Phenomenon.entries.joinToString(" | ") { "${it.key}=${state.config.phenomena.labelFor(it)}" },
            generationConfig = state.config.generation.summary(state.body),
            promptConfig = state.config.prompts.summary(),
            minutesPerActionReply = state.config.generation.minutesPerActionReply,
            clockConfig = "in-world clock: 96 slots per day at 15-minute slots; each action reply advances " +
                "${state.config.generation.minutesPerActionReply} in-world minutes; real-world prompt pacing is the locked reply delay",
            nextSlotRule = "next prompt starts ${WorldClock.replyDelayLabel(meta.replyDelayMs)} after the previous reply ends; " +
                "real time only; zero replies skipped; a failed round retries after the same reply delay up to ${failureTracker.cap} consecutive failures",
            residentName = state.resident.name,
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

    private fun ensureLoop(startService: Boolean = true) {
        if (loopJob?.isActive == true) return
        if (startService) WorldService.start(context)
        loopJob = scope.launch {
            try {
                while (isActive) {
                    val rec = runCatching { repo.record() }.getOrNull() ?: break
                    val meta = rec.meta
                    if (meta.stopped) break
                    if (meta.paused) {
                        delay(POLL_MS)
                        continue
                    }
                    val now = System.currentTimeMillis()
                    val delayMs = meta.replyDelayMs
                    var due = meta.nextSlotDueMs
                    if (now - due > delayMs) {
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
                    if (now < due) {
                        delay((due - now).coerceIn(1L, POLL_MS))
                        continue
                    }
                    val processed = processReply(rec)
                    if (processed.blocked) {
                        refresh()
                        break
                    }
                    if (processed.observerStop) {
                        // Observer stop: do not save clock state, advance last_slot, mark events
                        // seen, or reset the failure tracker.
                        refresh()
                        if (stopSimFlag) {
                            stopSimFlag = false
                            stopTurnFlag = false
                            haltNow()
                            setNotice("Simulation stopped at the last valid action.")
                            refresh()
                            break
                        }
                        stopTurnFlag = false
                        delay(delayMs.coerceIn(POLL_MS, 5_000L))
                        continue
                    }
                    val ended = System.currentTimeMillis()
                    val nextDue = WorldClock.nextPromptDueMs(ended, delayMs)
                    repo.saveClockState(processed.state, processed.state.slot, nextDue, ended)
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

    private data class ReplyFinished(
        val state: WorldState,
        val lastTurnId: String?,
        val blocked: Boolean,
        val observerStop: Boolean = false,
    )

    private suspend fun processReply(rec: WorldRecord): ReplyFinished {
        var state = rec.state
        val startedMs = System.currentTimeMillis()
        // Sleep is resolved inside its own reply; this recovers only a legacy snapshot that was
        // saved asleep mid-collapse.
        if (state.resident.asleep) {
            state = WorldRules.completeSleep(state).state
        }
        if (stopSimFlag || stopTurnFlag) {
            return ReplyFinished(state, null, blocked = false, observerStop = true)
        }
        val entry = ModelCatalog.byId(rec.meta.modelId)
        val settings = if (entry != null) rec.meta.settings.effective(entry) else rec.meta.settings
        val voice = ResidentUpdateVoice.fromStored(rec.meta.updateVoice)
        val nextUpdateTokens = if (state.resident.conversationSeeded && !state.resident.asleep) {
            ResidentPrompts.buildEnvironmentUpdate(state, voice).totalTokens
        } else {
            0
        }
        val kind = WorldRules.turnKindDue(
            state = state,
            contextTokens = settings.contextTokens,
            maxOutputTokens = settings.maxOutputTokens(false),
            nextUpdateTokens = nextUpdateTokens,
        )
        val turn = executeTurn(state, state.slot, kind, startedMs)
        if (turn.blocked) return ReplyFinished(turn.state, turn.turnId, blocked = true)
        // A failed round that will be retried keeps the state exactly as before it.
        if (turn.outcome?.failed == true) return ReplyFinished(turn.state, turn.turnId, blocked = false)
        if (TurnPolicy.isObserverStop(turn.outcome)) {
            return ReplyFinished(turn.state, turn.turnId, blocked = false, observerStop = true)
        }
        val seen = WorldRules.markEventsSeen(turn.state)
        return ReplyFinished(seen, turn.turnId, blocked = false)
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
            activeModel.sessionFor(stateIn.resident.id)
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
                actionFormat = ResidentActionFormat.fromStored(current.meta.actionFormat),
                updateVoice = ResidentUpdateVoice.fromStored(current.meta.updateVoice),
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
            val kindLabel = if (kind == CoreTurnKind.JOURNAL) "Compression round" else "Action round"
            val preserve = if (kind == CoreTurnKind.JOURNAL) {
                "Detailed events retained; the journal stays pending at this slot."
            } else {
                "The clock held at this slot; no in-world time advanced."
            }
            val decision = failureTracker.onFailure()
            val baseReason = "$kindLabel failed after ${outcome.attempts.size} attempt(s) ($detail). $preserve"
            val retryAfter = WorldClock.replyDelayLabel(current.meta.replyDelayMs)
            repo.addIntervention(
                InterventionKind.TURN_FAILED,
                if (decision == FailureAction.PAUSE) {
                    "$baseReason Consecutive failed round cap reached " +
                        "(${failureTracker.consecutiveFailures} of ${failureTracker.cap}); world paused."
                } else {
                    "$baseReason Consecutive failure ${failureTracker.consecutiveFailures} of ${failureTracker.cap}; " +
                        "retrying this turn after the $retryAfter reply delay."
                },
                run.turnId, slot, slotDay, slotHour, now,
            )
            if (decision == FailureAction.PAUSE) {
                repo.setControl(paused = true, stopped = false, nextSlotDueMs = current.meta.nextSlotDueMs)
                setError(
                    if (kind == CoreTurnKind.JOURNAL) {
                        "Compression round failed after bounded retries ($detail). The world paused at " +
                            "${WorldClock.clockLabel(slot)} after ${failureTracker.consecutiveFailures} consecutive failed rounds " +
                            "(cap ${failureTracker.cap}). Detailed events are retained and the entry stays pending. Resume to try again."
                    } else {
                        "Action round failed after bounded retries ($detail). The world paused at " +
                            "${WorldClock.clockLabel(slot)} after ${failureTracker.consecutiveFailures} consecutive failed rounds " +
                            "(cap ${failureTracker.cap}); the clock did not advance. Resume to try again."
                    },
                )
                refresh()
                return Executed(run.state, false, outcome, run.turnId, blocked = true)
            }
            setNotice(
                "$kindLabel failed after ${outcome.attempts.size} attempt(s) ($detail). The failure and her full reply are logged. " +
                    "Retrying this turn in $retryAfter (consecutive failure ${failureTracker.consecutiveFailures} of ${failureTracker.cap}).",
            )
            refresh()
            return Executed(run.state, false, outcome, run.turnId, blocked = false)
        }

        // Observer stop leaves the failure count untouched and never counts as success.
        if (TurnPolicy.shouldResetFailureTracker(outcome)) {
            val recovered = failureTracker.consecutiveFailures > 0
            failureTracker.onSuccess()
            if (recovered) setNotice("The retried round succeeded. The world clock continues.")
        }
        refresh()
        return Executed(run.state, outcome.startJournalTurn, outcome, run.turnId, blocked = false)
    }

    private fun ensureModel(meta: com.gemmavillage.core.world.WorldMeta): String? {
        val entry = ModelCatalog.byId(meta.modelId) ?: return "Unknown model id: ${meta.modelId}."
        val file = shelf.installedFile(meta.modelId)
            ?: return "Model file missing: ${entry.displayName}. Download it on the Model Shelf."
        val backend = runCatching { BackendKind.valueOf(meta.backend) }.getOrDefault(BackendKind.GPU)
        val format = ResidentActionFormat.fromStored(meta.actionFormat)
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

    companion object {
        private const val POLL_MS = 100L
    }
}
