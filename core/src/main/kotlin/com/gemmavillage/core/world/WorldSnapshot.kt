package com.gemmavillage.core.world

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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

    fun decode(text: String): WorldState = json.decodeFromString(WorldState.serializer(), text)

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
