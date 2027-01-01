package com.gemmavillage.core.world

import com.gemmavillage.core.config.PromptPreset

/**
 * Talk rules shared by every resident. Spoken attempts cost no time or energy. The other
 * resident accepts or declines in their own turn. Each pair gets three free exchanges; after
 * three exchanges without a world action, talk costs a turn until a non-talk action resets it.
 *
 * Dialog uses one separate channel per participant set. Two residents use
 * "dialog:resident_1+resident_2"; the same sorted-participant key extends to 3+ residents
 * without a schema change.
 */
object TalkRules {
    const val MINUTES_PER_EXCHANGE = 1
    const val FREE_EXCHANGES_PER_PAIR = 3
    const val TURN_LOSS_THRESHOLD_MINUTES = 7

    /** Stable channel id for a participant set (sorted ids; works for groups of any size). */
    fun channelId(participants: Collection<String>): String =
        "dialog:" + participants.map { it.trim() }.filter { it.isNotEmpty() }.distinct().sorted().joinToString("+")

    fun channelId(vararg participants: String): String = channelId(participants.toList())

    fun channelParticipants(channel: String): List<String> =
        channel.removePrefix("dialog:").split('+').map { it.trim() }.filter { it.isNotEmpty() }

    /** Name shown for [target] to the active resident: only after meeting/introduction. */
    fun labelFor(observer: ResidentState, target: ResidentState): String =
        if (target.id in observer.knownResidents) target.name else "the other resident"

    /** Applies a preset to one resident's own prompt set; the world prompt config mirrors the primary resident. */
    fun applyPromptPreset(state: WorldState, residentId: String, preset: PromptPreset): WorldState {
        val updated = state.updateResident(residentId) { resident ->
            resident.copy(
                prompts = resident.prompts.withPreset(preset).normalized(),
                promptPresetId = preset.id,
            )
        }
        if (residentId != updated.resident.id) return updated
        return updated.copy(config = updated.config.copy(prompts = updated.resident.prompts))
    }
}
