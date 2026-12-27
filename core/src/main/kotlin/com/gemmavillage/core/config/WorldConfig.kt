package com.gemmavillage.core.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Phenomena that resident-facing text can mention. The key is stable; the label is what
 * residents read. Renaming rain in the config changes every prompt and result that uses it.
 */
enum class Phenomenon(val key: String, val defaultLabel: String) {
    CLEAR("clear", "clear sky"),
    RAIN("rain", "rain"),
    STORM("storm", "storm"),
    SNOW("snow", "snow"),
    COLD_NIGHT("cold_night", "cold night"),
    WARM_DAY("warm_day", "warm day"),
}

@Serializable
data class PhenomenonNames(val overrides: Map<String, String> = emptyMap()) {
    fun labelFor(phenomenon: Phenomenon): String =
        overrides[phenomenon.key]?.trim()?.takeIf { it.isNotEmpty() } ?: phenomenon.defaultLabel

    fun withLabel(phenomenon: Phenomenon, label: String): PhenomenonNames {
        val clean = label.trim()
        require(clean.isNotEmpty()) { "A phenomenon label must not be blank." }
        return copy(overrides = overrides + (phenomenon.key to clean))
    }

    fun reset(phenomenon: Phenomenon): PhenomenonNames = copy(overrides = overrides - phenomenon.key)
}

/** Body pressure switches. Defaults keep the baseline rules. */
@Serializable
data class BodyRuleToggles(
    val energyEnabled: Boolean = true,
    val hungerEnabled: Boolean = true,
)

/**
 * Stored, versioned world config. Phase 0 defines it and the rules/prompts read it, so no
 * phenomenon name or body toggle is hardcoded. The experiment UI ships later.
 */
@Serializable
data class WorldConfig(
    val schemaVersion: Int = 1,
    val configVersion: Int = 1,
    val body: BodyRuleToggles = BodyRuleToggles(),
    val phenomena: PhenomenonNames = PhenomenonNames(),
) {
    fun withBodyRules(toggles: BodyRuleToggles): WorldConfig =
        copy(configVersion = configVersion + 1, body = toggles)

    fun withPhenomenonLabel(phenomenon: Phenomenon, label: String): WorldConfig =
        copy(configVersion = configVersion + 1, phenomena = phenomena.withLabel(phenomenon, label))

    fun toJson(): String = json.encodeToString(this)

    companion object {
        val DEFAULT: WorldConfig = WorldConfig()

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }

        fun fromJson(text: String): WorldConfig = json.decodeFromString(text)
    }
}
