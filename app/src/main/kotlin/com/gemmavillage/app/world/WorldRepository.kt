package com.gemmavillage.app.world

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.model.BackendKind
import com.gemmavillage.core.model.ModelEntry
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.turn.AppliedCall
import com.gemmavillage.core.turn.AttemptLogText
import com.gemmavillage.core.turn.TurnOutcome
import com.gemmavillage.core.turn.TurnPolicy
import com.gemmavillage.core.turn.TurnSpec
import com.gemmavillage.core.world.InterventionKind
import com.gemmavillage.core.world.InterventionRecord
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldBackup
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldMeta
import com.gemmavillage.core.world.WorldRecord
import com.gemmavillage.core.world.WorldSnapshot
import com.gemmavillage.core.world.WorldSpeed
import com.gemmavillage.core.world.WorldState
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * One repository serves one database file and one world kind. The living world repository and
 * the debug test world repository use different files and cannot write each other's rows.
 * The fast clock is refused here for living worlds, on top of the core clock guard.
 */
class WorldRepository(context: Context, val kind: WorldKind, fileName: String) {
    private val helper = WorldDb(context, fileName)
    val worldId: String = if (kind == WorldKind.LIVING) "village" else "test_village"

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun exists(): Boolean {
        helper.readableDatabase.rawQuery("SELECT 1 FROM world_meta WHERE id = ? AND kind = ? LIMIT 1", arrayOf(worldId, kind.name)).use { c ->
            return c.moveToFirst()
        }
    }

    /**
     * Creates this repository's world. The living world is created once and never overwritten;
     * only the test world can be recreated. The fast clock is refused for living worlds.
     */
    fun createWorld(
        seed: Long,
        model: ModelEntry,
        backend: BackendKind,
        format: ResidentActionFormat,
        speed: WorldSpeed,
        nowMs: Long,
        settings: ModelRunSettings = ModelRunSettings(),
        replyDelayMs: Long = WorldClock.DEFAULT_REPLY_DELAY_MS,
        updateVoice: ResidentUpdateVoice = ResidentUpdateVoice.SECOND_PERSON,
        worldConfig: WorldConfig = WorldConfig.DEFAULT,
        bodyConfig: BodyRuleConfig = BodyRuleConfig(),
        residentName: String? = null,
        secondPrompts: PromptConfig = worldConfig.prompts,
        secondBody: BodyRuleConfig = bodyConfig,
        promptPresetId: String = "default",
        secondPromptPresetId: String = "default",
    ): WorldRecord {
        if (kind == WorldKind.LIVING) {
            require(speed == WorldSpeed.NORMAL) { "Living worlds use the normal 15-minute turn clock." }
            check(!exists()) { "The living world already exists and cannot be overwritten." }
        }
        require(WorldClock.isValidReplyDelayMs(replyDelayMs)) {
            "Reply delay must be ${WorldClock.MIN_REPLY_DELAY_MS}-${WorldClock.MAX_REPLY_DELAY_MS} ms in ${WorldClock.REPLY_DELAY_STEP_MS} ms steps."
        }
        val effective = settings.effective(model)
        val state = WorldGenerator.create(
            worldId, kind, seed, worldConfig, bodyConfig, residentName,
            secondPrompts = secondPrompts,
            secondBody = secondBody,
            promptPresetId = promptPresetId,
            secondPromptPresetId = secondPromptPresetId,
        )
        val db = helper.writableDatabase
        // Additive create-time columns run for both living and test kinds before the insert.
        // Read paths still never alter an existing living database.
        WorldDb.ensureCreateColumns(db)
        db.beginTransaction()
        try {
            for (table in listOf("journals", "turns", "chain_of_thought", "tool_calls", "round_details", "interventions")) {
                db.delete(table, "world_id = ?", arrayOf(worldId))
            }
            if (tableExists(db, "round_logs")) db.delete("round_logs", "world_id = ?", arrayOf(worldId))
            db.delete("world_state", "id = ?", arrayOf(worldId))
            db.delete("world_meta", "id = ?", arrayOf(worldId))
            val meta = ContentValues().apply {
                put("id", worldId)
                put("kind", kind.name)
                put("speed", speed.name)
                put("paused", 0)
                put("stopped", 1)
                put("next_slot_due", nowMs)
                put("last_slot", -1L)
                put("model_id", model.id)
                put("model_sha256", model.sha256)
                put("backend", backend.name)
                put("action_format", format.name)
                put("update_voice", updateVoice.name)
                put("created_at", nowMs)
                put("temperature", effective.temperature)
                put("top_p", effective.topP)
                put("top_k", effective.topK)
                put("context_tokens", effective.contextTokens)
                put("thinking_budget", effective.thinkingBudgetTokens)
                put("action_max_output", effective.actionMaxOutputTokens)
                put("journal_max_output", effective.journalMaxOutputTokens)
                put("reply_delay_ms", replyDelayMs)
            }
            db.insertOrThrow("world_meta", null, meta)
            writeState(db, state, WorldSnapshot.stateHash(state, emptyList()), nowMs)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return record() ?: error("World was not saved.")
    }

    fun record(): WorldRecord? {
        val db = helper.readableDatabase
        val hasReplyDelay = columnExists(db, "world_meta", "reply_delay_ms")
        val hasUpdateVoice = columnExists(db, "world_meta", "update_voice")
        val replyDelayColumn = if (hasReplyDelay) ", reply_delay_ms" else ""
        val updateVoiceColumn = if (hasUpdateVoice) ", update_voice" else ""
        val meta = db.rawQuery(
            "SELECT kind, speed, paused, stopped, next_slot_due, last_slot, model_id, model_sha256, backend, action_format, created_at, " +
                "temperature, top_p, top_k, context_tokens, thinking_budget, action_max_output, journal_max_output" +
                replyDelayColumn + updateVoiceColumn + " FROM world_meta WHERE id = ? AND kind = ?",
            arrayOf(worldId, kind.name),
        ).use { c ->
            if (!c.moveToFirst()) return null
            WorldMeta(
                worldId = worldId,
                kind = WorldKind.valueOf(c.getString(0)),
                speed = WorldSpeed.valueOf(c.getString(1)),
                paused = c.getInt(2) != 0,
                stopped = c.getInt(3) != 0,
                nextSlotDueMs = c.getLong(4),
                lastProcessedSlot = c.getLong(5),
                modelId = c.getString(6),
                modelSha256 = c.getString(7),
                backend = c.getString(8),
                actionFormat = c.getString(9),
                createdAtMs = c.getLong(10),
                settings = ModelRunSettings(
                    temperature = c.getDouble(11),
                    topP = c.getDouble(12),
                    topK = c.getInt(13),
                    contextTokens = c.getInt(14),
                    thinkingBudgetTokens = c.getInt(15),
                    actionMaxOutputTokens = c.getInt(16),
                    journalMaxOutputTokens = c.getInt(17),
                ),
                replyDelayMs = if (hasReplyDelay) c.getLong(18) else WorldClock.DEFAULT_REPLY_DELAY_MS,
                updateVoice = if (hasUpdateVoice) {
                    c.getString(if (hasReplyDelay) 19 else 18)
                } else {
                    ResidentUpdateVoice.SECOND_PERSON.name
                },
            )
        }
        val row = db.rawQuery("SELECT json, state_hash FROM world_state WHERE id = ?", arrayOf(worldId)).use { c ->
            if (!c.moveToFirst()) return null
            c.getString(0) to c.getString(1)
        }
        val state = WorldSnapshot.decode(row.first)
        check(state.kind == kind) { "World kind mismatch in ${kind.name} database." }
        return WorldRecord(state, row.second, meta)
    }

    fun setSpeed(speed: WorldSpeed) {
        if (kind == WorldKind.LIVING) {
            require(speed == WorldSpeed.NORMAL) { "The fast clock is only allowed in test worlds." }
        }
        helper.writableDatabase.update("world_meta", ContentValues().apply { put("speed", speed.name) }, "id = ?", arrayOf(worldId))
    }

    fun setControl(paused: Boolean, stopped: Boolean, nextSlotDueMs: Long) {
        helper.writableDatabase.update(
            "world_meta",
            ContentValues().apply {
                put("paused", if (paused) 1 else 0)
                put("stopped", if (stopped) 1 else 0)
                put("next_slot_due", nextSlotDueMs)
            },
            "id = ?",
            arrayOf(worldId),
        )
    }

    fun setNextSlotDue(nextSlotDueMs: Long) {
        helper.writableDatabase.update(
            "world_meta",
            ContentValues().apply { put("next_slot_due", nextSlotDueMs) },
            "id = ?",
            arrayOf(worldId),
        )
    }

    /** Saves a state-only change (for example a per-resident pause) without touching turn bookkeeping. */
    fun saveState(state: WorldState, nowMs: Long) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val hash = WorldSnapshot.stateHash(state, journals())
            writeState(db, state, hash, nowMs)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun setLastProcessedSlot(slot: Long) {
        helper.writableDatabase.update("world_meta", ContentValues().apply { put("last_slot", slot) }, "id = ?", arrayOf(worldId))
    }

    fun turnExists(turnId: String): Boolean {
        helper.readableDatabase.rawQuery("SELECT 1 FROM turns WHERE turn_id = ? LIMIT 1", arrayOf(turnId)).use { c ->
            return c.moveToFirst()
        }
    }

    fun startTurn(turn: TurnSpec, nowMs: Long): Boolean {
        val values = ContentValues().apply {
            put("turn_id", turn.turnId)
            put("world_id", worldId)
            put("resident_id", turn.residentId)
            put("day", turn.day)
            put("hour", turn.hour)
            put("slot", turn.slot)
            put("kind", turn.kind.name)
            put("status", "RUNNING")
            putNull("end_reason")
            put("model_text", "")
            put("created_at", nowMs)
            put("updated_at", nowMs)
        }
        val row = helper.writableDatabase.insertWithOnConflict("turns", null, values, SQLiteDatabase.CONFLICT_IGNORE)
        return row != -1L
    }

    fun callExists(callId: String): Boolean {
        helper.readableDatabase.rawQuery("SELECT 1 FROM tool_calls WHERE call_id = ? LIMIT 1", arrayOf(callId)).use { c ->
            return c.moveToFirst()
        }
    }

    /**
     * One transaction per validated call: the tool call record, a journal entry when written,
     * and the updated world snapshot with its hash. A duplicate call ID never applies twice.
     */
    /** Saves a plain-text compression journal entry without a tool call. */
    fun saveJournal(entry: JournalEntry, turnId: String, nowMs: Long) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            db.insertWithOnConflict(
                "journals",
                null,
                ContentValues().apply {
                    put("id", entry.id)
                    put("world_id", entry.worldId)
                    put("resident_id", entry.residentId)
                    put("day", entry.day)
                    put("slot", entry.slot)
                    put("text", entry.text)
                    put("created_at", if (entry.createdAtEpochMs > 0L) entry.createdAtEpochMs else nowMs)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            WorldDb.ensureJournalPlaces(db)
            db.insertWithOnConflict(
                "journal_places",
                null,
                ContentValues().apply {
                    put("journal_id", entry.id)
                    put("world_id", entry.worldId)
                    put("x", entry.x)
                    put("y", entry.y)
                    put("place", entry.place)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun saveCall(call: AppliedCall, turnId: String, nowMs: Long): Boolean {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val values = ContentValues().apply {
                put("call_id", call.callId)
                put("turn_id", turnId)
                put("world_id", worldId)
                put("seq", call.seq)
                put("tool", call.call.tool)
                put("args_json", json.encodeToString(call.call.arguments ?: emptyMap<String, String>()))
                put("applied", if (call.result.applied) 1 else 0)
                val observerDetail = call.result.observerDetail
                put(
                    "result_text",
                    if (observerDetail.isBlank()) call.result.resultText
                    else "${call.result.resultText}\n[observer: $observerDetail]",
                )
                put("created_at", nowMs)
            }
            val inserted = db.insertWithOnConflict("tool_calls", null, values, SQLiteDatabase.CONFLICT_IGNORE)
            if (inserted == -1L) {
                db.setTransactionSuccessful()
                return false
            }
            if (call.result.applied) {
                call.result.journalEntry?.let { entry ->
                    db.insertWithOnConflict(
                        "journals",
                        null,
                        ContentValues().apply {
                            put("id", entry.id)
                            put("world_id", entry.worldId)
                            put("resident_id", entry.residentId)
                            put("day", entry.day)
                            put("slot", entry.slot)
                            put("text", entry.text)
                            put("created_at", if (entry.createdAtEpochMs > 0L) entry.createdAtEpochMs else nowMs)
                        },
                        SQLiteDatabase.CONFLICT_REPLACE,
                    )
                    WorldDb.ensureJournalPlaces(db)
                    db.insertWithOnConflict(
                        "journal_places",
                        null,
                        ContentValues().apply {
                            put("journal_id", entry.id)
                            put("world_id", entry.worldId)
                            put("x", entry.x)
                            put("y", entry.y)
                            put("place", entry.place)
                        },
                        SQLiteDatabase.CONFLICT_REPLACE,
                    )
                }
                val hash = WorldSnapshot.stateHash(call.result.state, journals())
                writeState(db, call.result.state, hash, nowMs)
            }
            db.setTransactionSuccessful()
            return true
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Ends a round: observer text, chain of thought, per-round detail (body, perception, warnings,
     * finish reason, timing) plus the prompt layer/token/attempt log. World snapshot and slot
     * bookkeeping change only when [consumingSlot] is true; a failed turn changes no world state
     * and consumes no slot.
     */
    fun finishTurn(
        turn: TurnSpec,
        outcome: TurnOutcome,
        stateWithEventsSeen: WorldState,
        nowMs: Long,
        bodyStats: String,
        perceptionSummary: String,
        warnings: List<String>,
        durationMs: Long,
        consumingSlot: Boolean,
    ) {
        val db = helper.writableDatabase
        val status = when {
            outcome.failed -> "FAILED"
            outcome.endReason == TurnPolicy.END_STOP_TURN -> "STOPPED"
            else -> "COMPLETED"
        }
        db.beginTransaction()
        try {
            WorldDb.ensureRoundLogs(db)
            db.update(
                "turns",
                ContentValues().apply {
                    put("status", status)
                    put("end_reason", outcome.endReason)
                    put("model_text", outcome.modelText)
                    put("updated_at", nowMs)
                },
                "turn_id = ?",
                arrayOf(turn.turnId),
            )
            db.insertWithOnConflict(
                "round_details",
                null,
                ContentValues().apply {
                    put("turn_id", turn.turnId)
                    put("world_id", worldId)
                    put("body_stats", bodyStats)
                    put("perception_summary", perceptionSummary)
                    put("finish_reason", outcome.finishReason)
                    put("no_action_reason", outcome.noActionReason)
                    put("warnings", warnings.joinToString("\n"))
                    put("duration_ms", durationMs)
                    put("completed_at", nowMs)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            val layers = outcome.promptLayerTokens.entries.joinToString(";") { "${it.key}=${it.value}" }
            // Whole reply blocks, verbatim and untruncated, stored as a JSON string array.
            val attemptsText = AttemptLogText.encode(outcome.attempts.map { AttemptLogText.block(it) })
            db.insertWithOnConflict(
                "round_logs",
                null,
                ContentValues().apply {
                    put("turn_id", turn.turnId)
                    put("world_id", worldId)
                    put("prompt_layers", layers)
                    put("prompt_total", outcome.promptTotalTokens)
                    put("attempts", attemptsText)
                    put("raw_output", outcome.rawOutput)
                    put("thinking_tokens", outcome.thinkingTokens)
                    put("output_tokens", outcome.outputTokens)
                    put("energy", stateWithEventsSeen.resident.energy)
                    put("hunger", stateWithEventsSeen.resident.hunger)
                    put("health", stateWithEventsSeen.resident.health)
                    put("conversation_mode", outcome.conversationMode)
                    put("context_seed", outcome.contextSeedTokens)
                    put("context_update", outcome.contextUpdateTokens)
                    put("context_reply", outcome.contextReplyTokens)
                    put("context_total", outcome.contextTotalTokens)
                    put("window_replies", outcome.windowReplies)
                    put("time_advanced", outcome.timeAdvancedMinutes)
                    put("wake_reason", outcome.wakeReason)
                    put("prompt_text", outcome.promptSentText)
                    put("trigger_text", outcome.triggerText)
                },
                SQLiteDatabase.CONFLICT_REPLACE,
            )
            if (!outcome.thought.isNullOrBlank()) {
                db.insertWithOnConflict(
                    "chain_of_thought",
                    null,
                    ContentValues().apply {
                        put("turn_id", turn.turnId)
                        put("world_id", worldId)
                        put("text", outcome.thought)
                        put("created_at", nowMs)
                    },
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
            }
            if (consumingSlot) {
                val hash = WorldSnapshot.stateHash(stateWithEventsSeen, journals())
                writeState(db, stateWithEventsSeen, hash, nowMs)
                val last = db.rawQuery("SELECT last_slot FROM world_meta WHERE id = ?", arrayOf(worldId)).use { c ->
                    if (c.moveToFirst()) c.getLong(0) else -1L
                }
                if (turn.slot > last) {
                    db.update("world_meta", ContentValues().apply { put("last_slot", turn.slot) }, "id = ?", arrayOf(worldId))
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun finishTurnWithError(turn: TurnSpec, reason: String, errorText: String, state: WorldState, nowMs: Long) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            db.update(
                "turns",
                ContentValues().apply {
                    put("status", "ERROR")
                    put("end_reason", reason)
                    put("model_text", errorText.take(500))
                    put("updated_at", nowMs)
                },
                "turn_id = ?",
                arrayOf(turn.turnId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /**
     * Saves the advanced clock state (for example a slot with no turn while the resident sleeps)
     * and updates the processed slot and the next due time in one transaction.
     */
    fun saveClockState(state: WorldState, lastProcessedSlot: Long, nextSlotDueMs: Long, nowMs: Long) {
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val hash = WorldSnapshot.stateHash(state, journals())
            writeState(db, state, hash, nowMs)
            db.update(
                "world_meta",
                ContentValues().apply {
                    put("last_slot", lastProcessedSlot)
                    put("next_slot_due", nextSlotDueMs)
                },
                "id = ?",
                arrayOf(worldId),
            )
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Crash recovery: close any turn left RUNNING and do not replay its slot. */
    fun recoverInterruptedTurns(nowMs: Long): Int {
        val state = record()?.state
        val db = helper.writableDatabase
        db.beginTransaction()
        try {
            val updated = db.update(
                "turns",
                ContentValues().apply {
                    put("status", "STOPPED")
                    put("end_reason", "crash_mid_turn")
                    put("updated_at", nowMs)
                },
                "world_id = ? AND status = ?",
                arrayOf(worldId, "RUNNING"),
            )
            if (updated > 0 && state != null) {
                db.update(
                    "world_meta",
                    ContentValues().apply { put("last_slot", maxOf(state.slot, lastProcessedSlot(db))) },
                    "id = ?",
                    arrayOf(worldId),
                )
            }
            db.setTransactionSuccessful()
            return updated
        } finally {
            db.endTransaction()
        }
    }

    private fun lastProcessedSlot(db: SQLiteDatabase): Long =
        db.rawQuery("SELECT last_slot FROM world_meta WHERE id = ?", arrayOf(worldId)).use { c ->
            if (c.moveToFirst()) c.getLong(0) else -1L
        }

    fun addIntervention(
        kind: InterventionKind,
        reason: String,
        turnId: String?,
        slot: Long,
        day: Int,
        hour: Int,
        atMs: Long,
    ): Long {
        val values = ContentValues().apply {
            put("world_id", worldId)
            put("kind", kind.name)
            put("reason", reason)
            put("turn_id", turnId)
            put("slot", slot)
            put("day", day)
            put("hour", hour)
            put("at_epoch_ms", atMs)
        }
        return helper.writableDatabase.insertOrThrow("interventions", null, values)
    }

    fun journals(residentId: String? = null): List<JournalEntry> {
        val db = helper.readableDatabase
        val args = if (residentId == null) arrayOf(worldId) else arrayOf(worldId, residentId)
        val where = if (residentId == null) "j.world_id = ?" else "j.world_id = ? AND j.resident_id = ?"
        val hasPlaces = tableExists(db, "journal_places")
        val sql = StringBuffer("SELECT j.id, j.resident_id, j.day, j.slot, j.text, j.created_at")
        if (hasPlaces) sql.append(", p.x, p.y, p.place") else sql.append(", -1, -1, ''")
        sql.append(" FROM journals j")
        if (hasPlaces) sql.append(" LEFT JOIN journal_places p ON p.journal_id = j.id")
        sql.append(" WHERE $where ORDER BY j.day ASC, j.slot ASC, j.id ASC")
        val out = ArrayList<JournalEntry>()
        db.rawQuery(sql.toString(), args).use { c ->
            while (c.moveToNext()) {
                out += JournalEntry(
                    id = c.getString(0),
                    worldId = worldId,
                    residentId = c.getString(1),
                    day = c.getInt(2),
                    slot = c.getLong(3),
                    text = c.getString(4),
                    createdAtEpochMs = c.getLong(5),
                    x = if (c.isNull(6)) -1 else c.getInt(6),
                    y = if (c.isNull(7)) -1 else c.getInt(7),
                    place = if (c.isNull(8)) "" else c.getString(8),
                )
            }
        }
        return out
    }

    /**
     * Completed action rounds for the resident, oldest first, for the mechanical prompt memory
     * layers: hour, action, world result, and body numbers after the round. No chain of thought.
     */
    fun history(residentId: String): List<PromptHistoryEntry> {
        val db = helper.readableDatabase
        val hasLogs = tableExists(db, "round_logs")
        val sql = StringBuffer()
        sql.append("SELECT t.day, t.hour, t.slot, t.kind, tc.tool, tc.result_text")
        if (hasLogs) sql.append(", rl.energy, rl.hunger, rl.health") else sql.append(", -1, -1, -1")
        sql.append(" FROM turns t JOIN tool_calls tc ON tc.turn_id = t.turn_id")
        if (hasLogs) sql.append(" LEFT JOIN round_logs rl ON rl.turn_id = t.turn_id")
        // A turn stopped by a crash after its call was saved keeps its place in the mechanical history,
        // so the action and result are not lost from the day's events. Its body numbers are unknown (-1).
        sql.append(" WHERE t.world_id = ? AND t.resident_id = ? AND t.kind = 'ACTION'")
        sql.append(" AND (t.status = 'COMPLETED' OR (t.status = 'STOPPED' AND t.end_reason = 'crash_mid_turn'))")
        sql.append(" AND tc.seq = (SELECT MAX(tc2.seq) FROM tool_calls tc2 WHERE tc2.turn_id = t.turn_id)")
        sql.append(" ORDER BY t.slot ASC, t.created_at ASC, t.turn_id ASC")
        val out = ArrayList<PromptHistoryEntry>()
        db.rawQuery(sql.toString(), arrayOf(worldId, residentId)).use { c ->
            while (c.moveToNext()) {
                out += PromptHistoryEntry(
                    day = c.getInt(0),
                    hour = c.getInt(1),
                    slot = c.getLong(2),
                    kind = runCatching { TurnKind.valueOf(c.getString(3)) }.getOrDefault(TurnKind.ACTION),
                    action = c.getString(4) ?: "",
                    result = c.getString(5) ?: "",
                    energy = c.getInt(6),
                    hunger = c.getInt(7),
                    health = c.getInt(8),
                )
            }
        }
        return out
    }

    fun turns(): List<TurnRecord> {
        val out = ArrayList<TurnRecord>()
        val db = helper.readableDatabase
        val callsByTurn = HashMap<String, MutableList<TurnCallRecord>>()
        db.rawQuery(
            "SELECT turn_id, tool, args_json, applied, result_text FROM tool_calls WHERE world_id = ? ORDER BY turn_id ASC, seq ASC",
            arrayOf(worldId),
        ).use { c ->
            while (c.moveToNext()) {
                callsByTurn.getOrPut(c.getString(0)) { ArrayList() } += TurnCallRecord(
                    tool = c.getString(1),
                    argsJson = c.getString(2),
                    applied = c.getInt(3) != 0,
                    resultText = c.getString(4),
                )
            }
        }
        val hasLogs = tableExists(db, "round_logs")
        val sql = StringBuilder()
        sql.append(
            "SELECT t.turn_id, t.resident_id, t.day, t.hour, t.slot, t.kind, t.status, t.end_reason, t.model_text, c.text, t.created_at, t.updated_at, " +
                "r.body_stats, r.perception_summary, r.finish_reason, r.no_action_reason, r.warnings, r.duration_ms",
        )
        if (hasLogs) {
            sql.append(", l.prompt_layers, l.prompt_total, l.attempts, l.raw_output, l.thinking_tokens, l.output_tokens, " +
                "l.conversation_mode, l.context_seed, l.context_update, l.context_reply, l.context_total, " +
                "l.window_replies, l.time_advanced, l.wake_reason, l.prompt_text, l.trigger_text")
        } else {
            sql.append(", '', 0, '', '', 0, 0, '', 0, 0, 0, 0, 0, 0, NULL, '', ''")
        }
        sql.append(
            " FROM turns t LEFT JOIN chain_of_thought c ON c.turn_id = t.turn_id" +
                " LEFT JOIN round_details r ON r.turn_id = t.turn_id",
        )
        if (hasLogs) sql.append(" LEFT JOIN round_logs l ON l.turn_id = t.turn_id")
        sql.append(" WHERE t.world_id = ? ORDER BY t.slot ASC, t.created_at ASC, t.turn_id ASC")
        db.rawQuery(sql.toString(), arrayOf(worldId)).use { c ->
            while (c.moveToNext()) {
                val turnId = c.getString(0)
                val layers = parseLayers(if (c.isNull(18)) "" else c.getString(18))
                out += TurnRecord(
                    turnId = turnId,
                    residentId = c.getString(1),
                    day = c.getInt(2),
                    hour = c.getInt(3),
                    slot = c.getLong(4),
                    kind = c.getString(5),
                    status = c.getString(6),
                    endReason = c.stringOrNull(7),
                    modelText = c.getString(8) ?: "",
                    thought = c.stringOrNull(9),
                    createdAtMs = c.getLong(10),
                    completedAtMs = if (c.isNull(11)) 0L else c.getLong(11),
                    bodyStats = if (c.isNull(12)) "" else c.getString(12),
                    perceptionSummary = if (c.isNull(13)) "" else c.getString(13),
                    finishReason = c.stringOrNull(14),
                    noActionReason = c.stringOrNull(15),
                    warnings = if (c.isNull(16)) emptyList() else c.getString(16).lines().filter { it.isNotBlank() },
                    durationMs = if (c.isNull(17)) 0L else c.getLong(17),
                    calls = callsByTurn[turnId] ?: emptyList(),
                    promptLayerTokens = layers,
                    promptTotalTokens = if (c.isNull(19)) 0 else c.getInt(19),
                    attempts = if (c.isNull(20)) emptyList() else AttemptLogText.decode(c.getString(20)),
                    rawOutput = if (c.isNull(21)) "" else c.getString(21),
                    thinkingTokens = if (c.isNull(22)) 0 else c.getInt(22),
                    outputTokens = if (c.isNull(23)) 0 else c.getInt(23),
                    conversationMode = if (c.isNull(24)) "" else c.getString(24),
                    contextSeedTokens = if (c.isNull(25)) 0 else c.getInt(25),
                    contextUpdateTokens = if (c.isNull(26)) 0 else c.getInt(26),
                    contextReplyTokens = if (c.isNull(27)) 0 else c.getInt(27),
                    contextTotalTokens = if (c.isNull(28)) 0 else c.getInt(28),
                    windowReplies = if (c.isNull(29)) 0 else c.getInt(29),
                    timeAdvancedMinutes = if (c.isNull(30)) 0 else c.getInt(30),
                    wakeReason = if (c.isNull(31)) null else c.getString(31),
                    promptSentText = if (c.isNull(32)) "" else c.getString(32),
                    triggerText = if (c.isNull(33)) "" else c.getString(33),
                )
            }
        }
        return out
    }

    fun interventions(): List<InterventionRecord> {
        val out = ArrayList<InterventionRecord>()
        helper.readableDatabase.rawQuery(
            "SELECT id, kind, reason, turn_id, slot, day, hour, at_epoch_ms FROM interventions WHERE world_id = ? ORDER BY id ASC",
            arrayOf(worldId),
        ).use { c ->
            while (c.moveToNext()) {
                out += InterventionRecord(
                    id = c.getLong(0),
                    worldId = worldId,
                    kind = InterventionKind.valueOf(c.getString(1)),
                    reason = c.getString(2),
                    turnId = if (c.isNull(3)) null else c.getString(3),
                    slot = c.getLong(4),
                    day = c.getInt(5),
                    hour = c.getInt(6),
                    atEpochMs = c.getLong(7),
                )
            }
        }
        return out
    }

    /** Basic off-device backup of the world state, journals, and metadata as one JSON text. */
    fun backupJson(nowMs: Long): String? {
        val rec = record() ?: return null
        return WorldBackup.build(rec, journals(), nowMs)
    }

    private fun parseLayers(text: String): Map<String, Int> {
        if (text.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, Int>()
        for (part in text.split(';')) {
            val key = part.substringBefore('=').trim()
            val value = part.substringAfter('=', "").trim().toIntOrNull() ?: continue
            if (key.isNotEmpty()) out[key] = value
        }
        return out
    }

    private fun tableExists(db: SQLiteDatabase, name: String): Boolean {
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1", arrayOf(name)).use { c ->
            return c.moveToFirst()
        }
    }

    private fun columnExists(db: SQLiteDatabase, table: String, column: String): Boolean {
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            while (c.moveToNext()) if (c.getString(1) == column) return true
        }
        return false
    }

    /** Test worlds are disposable, so their old table can gain the locked pacing column. */
    private fun ensureReplyDelayColumn(db: SQLiteDatabase) {
        if (!columnExists(db, "world_meta", "reply_delay_ms")) {
            db.execSQL("ALTER TABLE world_meta ADD COLUMN reply_delay_ms INTEGER NOT NULL DEFAULT 5000")
        }
    }

    /** Test worlds are disposable, so their old table can gain the locked update-voice column. */
    private fun ensureUpdateVoiceColumn(db: SQLiteDatabase) {
        if (!columnExists(db, "world_meta", "update_voice")) {
            db.execSQL("ALTER TABLE world_meta ADD COLUMN update_voice TEXT NOT NULL DEFAULT 'SECOND_PERSON'")
        }
    }

    private fun writeState(db: SQLiteDatabase, state: WorldState, hash: String, nowMs: Long) {
        val values = ContentValues().apply {
            put("id", worldId)
            put("json", WorldSnapshot.encode(state))
            put("state_hash", hash)
            put("updated_at", nowMs)
        }
        db.insertWithOnConflict("world_state", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun close() {
        helper.close()
    }

    private fun Cursor.stringOrNull(index: Int): String? = if (isNull(index)) null else getString(index)
}
