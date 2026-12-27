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
 * Stored weather model version. Weather conditions come from the world seed, day, and hour block;
 * labels in [PhenomenonNames] change words only, never conditions.
 */
@Serializable
data class WeatherConfig(
    val schemaVersion: Int = SCHEMA_VERSION,
    val model: String = MODEL,
    val blockHours: Int = BLOCK_HOURS,
) {
    companion object {
        const val SCHEMA_VERSION = 1
        const val MODEL = "seeded-weather-v1"
        const val BLOCK_HOURS = 4
        val CURRENT = WeatherConfig()

        fun summary(config: WeatherConfig = CURRENT): String =
            "model ${config.model} | version ${config.schemaVersion} | ${config.blockHours}-hour blocks | " +
                "deterministic from seed + day + hour block; labels change words only"
    }
}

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
    val weather: WeatherConfig = WeatherConfig(),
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
