package com.gemmavillage.core.world

import com.gemmavillage.core.config.PromptConfig
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.security.MessageDigest

/**
 * Versioned world snapshot codec and state hash.
 *
 * The hash covers world content and journal entries only. Turn records, chain of thought,
 * interventions, and control state are stored elsewhere and excluded, so observer reads,
 * pause, and welfare stops never change the world hash.
 */
object WorldSnapshot {
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    fun encode(state: WorldState): String = json.encodeToString(WorldState.serializer(), state)

    /** Decode without the migration gate, for explicit migration tools and tests only. */
    fun decodeRaw(text: String): WorldState = json.decodeFromString(WorldState.serializer(), text)

    /**
     * Decode with the living-world migration gate. Pre-v5 LIVING snapshots are refused and
     * left untouched. Pre-v5 TEST snapshots migrate on load under the repository rule.
     */
    fun decode(text: String): WorldState {
        val root = json.parseToJsonElement(text) as? JsonObject
        val schema = (root?.get("schemaVersion") as? JsonPrimitive)?.content?.toIntOrNull() ?: 3
        val promptsNode = (root?.get("config") as? JsonObject)?.get("prompts") as? JsonObject
        val promptVersion = (promptsNode?.get("verbSetVersion") as? JsonPrimitive)?.content?.toIntOrNull()
        var state = decodeRaw(text)
        if (schema < state.schemaVersion) {
            state = state.copy(schemaVersion = schema)
        }
        if (schema < 5 || state.schemaVersion < 5) {
            if (state.kind == WorldKind.LIVING) {
                throw WorldMigrationRequiredException(
                    "Living world schema $schema was not migrated. Migration needs explicit approval.",
                )
            }
            state = WorldMigration.toV5(state, allowLiving = false)
        }
        if (schema < 6 || state.schemaVersion < 6) {
            if (state.kind == WorldKind.LIVING) {
                throw WorldMigrationRequiredException(
                    "Living world schema $schema was not migrated to two residents. Migration needs explicit approval.",
                )
            }
            state = WorldMigration.toV6(state, allowLiving = false)
        }
        if (state.kind == WorldKind.TEST) {
            state = WorldMigration.migrateFallenStickNodes(state)
        }
        if (promptsNode != null && (promptVersion == null || promptVersion < PromptConfig.CURRENT_VERB_SET_VERSION)) {
            state = state.copy(config = state.config.copy(prompts = state.config.prompts.copy(verbSetVersion = 0).normalized()))
        }
        return state
    }

    fun encodeJournals(journals: List<JournalEntry>): String {
        val sorted = journals.sortedWith(compareBy({ it.worldId }, { it.residentId }, { it.day }, { it.slot }, { it.id }))
        return json.encodeToString(ListSerializer(JournalEntry.serializer()), sorted)
    }

    fun stateHash(state: WorldState, journals: List<JournalEntry>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(encode(state).toByteArray(Charsets.UTF_8))
        digest.update('\n'.code.toByte())
        digest.update(encodeJournals(journals).toByteArray(Charsets.UTF_8))
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
