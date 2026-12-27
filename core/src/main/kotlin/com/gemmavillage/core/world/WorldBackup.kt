package com.gemmavillage.core.world

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Basic off-device world backup: one JSON document with the full world state, journals, and
 * metadata. A paused world can be exported without changing any state. Restore UI comes later.
 */
@Serializable
data class WorldBackup(
    @SerialName("format") val format: String = FORMAT,
    val exportedAtMs: Long,
    val worldId: String,
    val kind: String,
    val seed: Long,
    val modelId: String,
    val modelSha256: String,
    val backend: String,
    val actionFormat: String,
    val updateVoice: String = ResidentUpdateVoice.SECOND_PERSON.name,
    val replyDelayMs: Long = WorldClock.DEFAULT_REPLY_DELAY_MS,
    val settings: BackupSettings,
    val state: String,
    val stateHash: String,
    val journals: String,
) {
    @Serializable
    data class BackupSettings(
        val temperature: Double,
        val topP: Double,
        val topK: Int,
        val contextTokens: Int,
        val thinkingBudgetTokens: Int,
        val actionMaxOutputTokens: Int,
        val journalMaxOutputTokens: Int,
    )

    companion object {
        const val FORMAT = "gemma-village-backup-1"

        private val json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            prettyPrint = true
        }

        fun build(record: WorldRecord, journals: List<JournalEntry>, exportedAtMs: Long): String {
            val meta = record.meta
            val settings = meta.settings
            val backup = WorldBackup(
                exportedAtMs = exportedAtMs,
                worldId = meta.worldId,
                kind = meta.kind.name,
                seed = record.state.seed,
                modelId = meta.modelId,
                modelSha256 = meta.modelSha256,
                backend = meta.backend,
                actionFormat = meta.actionFormat,
                updateVoice = meta.updateVoice,
                replyDelayMs = meta.replyDelayMs,
                settings = BackupSettings(
                    temperature = settings.temperature,
                    topP = settings.topP,
                    topK = settings.topK,
                    contextTokens = settings.contextTokens,
                    thinkingBudgetTokens = settings.thinkingBudgetTokens,
                    actionMaxOutputTokens = settings.actionMaxOutputTokens,
                    journalMaxOutputTokens = settings.journalMaxOutputTokens,
                ),
                state = WorldSnapshot.encode(record.state),
                stateHash = record.stateHash,
                journals = WorldSnapshot.encodeJournals(journals),
            )
            return json.encodeToString(backup)
        }
    }
}
