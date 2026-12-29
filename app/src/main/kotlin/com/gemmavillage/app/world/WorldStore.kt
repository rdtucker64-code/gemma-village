package com.gemmavillage.app.world

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldState

/** Minimal column database shape used by the additive create-time schema helper. */
interface CreateColumnDb {
    fun tableColumns(table: String): Set<String>
    fun execSql(sql: String)
}

/**
 * Additive create-time columns for world_meta. Both living and test creation call this before
 * inserting a row. Existing read paths never call it, so opening an old database is unchanged.
 */
object WorldCreateSchema {
    val REQUIRED_DEFINITIONS: List<String> = listOf(
        "reply_delay_ms INTEGER NOT NULL DEFAULT 5000",
        "update_voice TEXT NOT NULL DEFAULT 'SECOND_PERSON'",
    )

    fun missingDefinitions(existingColumns: Set<String>): List<String> =
        REQUIRED_DEFINITIONS.filter { it.substringBefore(' ') !in existingColumns }

    fun alterStatements(existingColumns: Set<String>): List<String> =
        missingDefinitions(existingColumns).map { "ALTER TABLE world_meta ADD COLUMN $it" }

    /** Adds missing columns in place. A second call finds nothing missing and changes nothing. */
    fun apply(db: CreateColumnDb) {
        val existing = db.tableColumns("world_meta")
        for (sql in alterStatements(existing)) db.execSql(sql)
    }
}

/** One tool call recorded in a round. There is at most one per round. */
data class TurnCallRecord(
    val tool: String,
    val argsJson: String,
    val applied: Boolean,
    val resultText: String,
)

data class TurnRecord(
    val turnId: String,
    val residentId: String,
    val day: Int,
    val hour: Int,
    val slot: Long,
    val kind: String,
    val status: String,
    val endReason: String?,
    val modelText: String,
    val thought: String?,
    val createdAtMs: Long,
    val completedAtMs: Long = 0L,
    val bodyStats: String = "",
    val perceptionSummary: String = "",
    val finishReason: String? = null,
    val noActionReason: String? = null,
    val warnings: List<String> = emptyList(),
    val durationMs: Long = 0L,
    val calls: List<TurnCallRecord> = emptyList(),
    val promptLayerTokens: Map<String, Int> = emptyMap(),
    val promptTotalTokens: Int = 0,
    val attempts: List<String> = emptyList(),
    val rawOutput: String = "",
    val thinkingTokens: Int = 0,
    val outputTokens: Int = 0,
    val conversationMode: String = "",
    val contextSeedTokens: Int = 0,
    val contextUpdateTokens: Int = 0,
    val contextReplyTokens: Int = 0,
    val contextTotalTokens: Int = 0,
    val windowReplies: Int = 0,
    val timeAdvancedMinutes: Int = 0,
    val wakeReason: String? = null,
    val promptSentText: String = "",
    val triggerText: String = "",
)

/** What the foreground service shows. Only the world clock; never journal, thought, or reasons. */
data class ServiceState(
    val running: Boolean = false,
    val paused: Boolean = false,
    val notificationText: String = "",
    val worldKind: WorldKind? = null,
)

/** Picks the active world for the shared foreground service. A running world beats a paused one. */
fun selectServiceState(living: ServiceState?, test: ServiceState?, current: WorldKind?): ServiceState? {
    val candidates = listOfNotNull(living, test).filter { it.running }
    return candidates.firstOrNull { !it.paused && it.worldKind == current }
        ?: candidates.firstOrNull { !it.paused }
        ?: candidates.firstOrNull { it.worldKind == current }
        ?: candidates.firstOrNull()
}

/**
 * SQLite schema with write-ahead logging. The world snapshot is one row; journals, turns,
 * chain of thought, tool calls, round details, and interventions live in separate tables so
 * private text never enters the world snapshot or public events.
 *
 * The database file stays at schema version 3. New per-round log fields live in a separate
 * `round_logs` table that is created lazily on the first written turn, so an existing paused
 * living-world database is never altered or migrated by opening it.
 */
class WorldDb(context: Context, name: String) : SQLiteOpenHelper(context.applicationContext, name, null, 3) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        createSchema(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createRoundDetails(db)
        if (oldVersion < 3) addModelSettingsColumns(db)
    }

    companion object {
        /** Additive create-time column check for both living and test databases. */
        fun ensureCreateColumns(db: SQLiteDatabase) {
            WorldCreateSchema.apply(object : CreateColumnDb {
                override fun tableColumns(table: String): Set<String> {
                    val out = HashSet<String>()
                    db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                        while (c.moveToNext()) out += c.getString(1)
                    }
                    return out
                }

                override fun execSql(sql: String) {
                    db.execSQL(sql)
                }
            })
        }

        fun createSchema(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS world_meta(
                    id TEXT PRIMARY KEY,
                    kind TEXT NOT NULL,
                    speed TEXT NOT NULL,
                    paused INTEGER NOT NULL,
                    stopped INTEGER NOT NULL,
                    next_slot_due INTEGER NOT NULL,
                    last_slot INTEGER NOT NULL,
                    model_id TEXT NOT NULL,
                    model_sha256 TEXT NOT NULL,
                    backend TEXT NOT NULL,
                    action_format TEXT NOT NULL,
                    update_voice TEXT NOT NULL DEFAULT 'SECOND_PERSON',
                    created_at INTEGER NOT NULL,
                    temperature REAL NOT NULL DEFAULT 0.8,
                    top_p REAL NOT NULL DEFAULT 0.95,
                    top_k INTEGER NOT NULL DEFAULT 40,
                    context_tokens INTEGER NOT NULL DEFAULT 8192,
                    thinking_budget INTEGER NOT NULL DEFAULT 512,
                    action_max_output INTEGER NOT NULL DEFAULT 1024,
                    journal_max_output INTEGER NOT NULL DEFAULT 1280,
                    reply_delay_ms INTEGER NOT NULL DEFAULT 5000
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS world_state(
                    id TEXT PRIMARY KEY,
                    json TEXT NOT NULL,
                    state_hash TEXT NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS journals(
                    id TEXT PRIMARY KEY,
                    world_id TEXT NOT NULL,
                    resident_id TEXT NOT NULL,
                    day INTEGER NOT NULL,
                    slot INTEGER NOT NULL,
                    text TEXT NOT NULL,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS turns(
                    turn_id TEXT PRIMARY KEY,
                    world_id TEXT NOT NULL,
                    resident_id TEXT NOT NULL,
                    day INTEGER NOT NULL,
                    hour INTEGER NOT NULL,
                    slot INTEGER NOT NULL,
                    kind TEXT NOT NULL,
                    status TEXT NOT NULL,
                    end_reason TEXT,
                    model_text TEXT NOT NULL DEFAULT '',
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS chain_of_thought(
                    turn_id TEXT PRIMARY KEY,
                    world_id TEXT NOT NULL,
                    text TEXT NOT NULL,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS tool_calls(
                    call_id TEXT PRIMARY KEY,
                    turn_id TEXT NOT NULL,
                    world_id TEXT NOT NULL,
                    seq INTEGER NOT NULL,
                    tool TEXT NOT NULL,
                    args_json TEXT NOT NULL,
                    applied INTEGER NOT NULL,
                    result_text TEXT NOT NULL,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            createRoundDetails(db)
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS interventions(
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    world_id TEXT NOT NULL,
                    kind TEXT NOT NULL,
                    reason TEXT NOT NULL,
                    turn_id TEXT,
                    slot INTEGER NOT NULL,
                    day INTEGER NOT NULL,
                    hour INTEGER NOT NULL,
                    at_epoch_ms INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_journals_world ON journals(world_id, resident_id, day)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_turns_world ON turns(world_id, slot)")
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_interventions_world ON interventions(world_id, id)")
        }

        /** Adds the per-world model settings columns to a version 1 or 2 database. */
        fun addModelSettingsColumns(db: SQLiteDatabase) {
            val columns = listOf(
                "temperature REAL NOT NULL DEFAULT 0.8",
                "top_p REAL NOT NULL DEFAULT 0.95",
                "top_k INTEGER NOT NULL DEFAULT 40",
                "context_tokens INTEGER NOT NULL DEFAULT 8192",
                "thinking_budget INTEGER NOT NULL DEFAULT 512",
                "action_max_output INTEGER NOT NULL DEFAULT 1024",
                "journal_max_output INTEGER NOT NULL DEFAULT 1280",
                "reply_delay_ms INTEGER NOT NULL DEFAULT 5000",
                "update_voice TEXT NOT NULL DEFAULT 'SECOND_PERSON'",
            )
            val existing = HashSet<String>()
            db.rawQuery("PRAGMA table_info(world_meta)", null).use { c ->
                while (c.moveToNext()) existing += c.getString(1)
            }
            for (definition in columns) {
                val name = definition.substringBefore(' ')
                if (name !in existing) db.execSQL("ALTER TABLE world_meta ADD COLUMN $definition")
            }
        }

        /** Per-round observer/export detail: body, perception, finish reason, warnings, timing. */
        fun createRoundDetails(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS round_details(
                    turn_id TEXT PRIMARY KEY,
                    world_id TEXT NOT NULL,
                    body_stats TEXT NOT NULL DEFAULT '',
                    perception_summary TEXT NOT NULL DEFAULT '',
                    finish_reason TEXT,
                    no_action_reason TEXT,
                    warnings TEXT NOT NULL DEFAULT '',
                    duration_ms INTEGER NOT NULL DEFAULT 0,
                    completed_at INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_round_details_world ON round_details(world_id)")
        }

        /** Lazily created per-round prompt/token/attempt log. Never created on an untouched database. */
        fun ensureRoundLogs(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS round_logs(
                    turn_id TEXT PRIMARY KEY,
                    world_id TEXT NOT NULL,
                    prompt_layers TEXT NOT NULL DEFAULT '',
                    prompt_total INTEGER NOT NULL DEFAULT 0,
                    attempts TEXT NOT NULL DEFAULT '',
                    raw_output TEXT NOT NULL DEFAULT '',
                    thinking_tokens INTEGER NOT NULL DEFAULT 0,
                    output_tokens INTEGER NOT NULL DEFAULT 0,
                    energy INTEGER NOT NULL DEFAULT -1,
                    hunger INTEGER NOT NULL DEFAULT -1,
                    health INTEGER NOT NULL DEFAULT -1,
                    conversation_mode TEXT NOT NULL DEFAULT '',
                    context_seed INTEGER NOT NULL DEFAULT 0,
                    context_update INTEGER NOT NULL DEFAULT 0,
                    context_reply INTEGER NOT NULL DEFAULT 0,
                    context_total INTEGER NOT NULL DEFAULT 0,
                    window_replies INTEGER NOT NULL DEFAULT 0,
                    time_advanced INTEGER NOT NULL DEFAULT 0,
                    wake_reason TEXT,
                    prompt_text TEXT NOT NULL DEFAULT '',
                    trigger_text TEXT NOT NULL DEFAULT ''
                )
                """.trimIndent(),
            )
            val existing = HashSet<String>()
            db.rawQuery("PRAGMA table_info(round_logs)", null).use { c ->
                while (c.moveToNext()) existing += c.getString(1)
            }
            val additions = listOf(
                "conversation_mode TEXT NOT NULL DEFAULT ''",
                "context_seed INTEGER NOT NULL DEFAULT 0",
                "context_update INTEGER NOT NULL DEFAULT 0",
                "context_reply INTEGER NOT NULL DEFAULT 0",
                "context_total INTEGER NOT NULL DEFAULT 0",
                "window_replies INTEGER NOT NULL DEFAULT 0",
                "time_advanced INTEGER NOT NULL DEFAULT 0",
                "wake_reason TEXT",
                "prompt_text TEXT NOT NULL DEFAULT ''",
                "trigger_text TEXT NOT NULL DEFAULT ''",
            )
            for (definition in additions) {
                val name = definition.substringBefore(' ')
                if (name !in existing) db.execSQL("ALTER TABLE round_logs ADD COLUMN $definition")
            }
        }

        /** Lazily created place record per journal entry, for mechanical place relevance. */
        fun ensureJournalPlaces(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS journal_places(
                    journal_id TEXT PRIMARY KEY,
                    world_id TEXT NOT NULL,
                    x INTEGER NOT NULL DEFAULT -1,
                    y INTEGER NOT NULL DEFAULT -1,
                    place TEXT NOT NULL DEFAULT ''
                )
                """.trimIndent(),
            )
        }
    }
}
