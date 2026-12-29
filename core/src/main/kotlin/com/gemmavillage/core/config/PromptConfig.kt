package com.gemmavillage.core.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One editable prompt section. Blank text follows the built-in default. */
@Serializable
data class PromptSection(
    val text: String = "",
    val included: Boolean = true,
)

/**
 * Versioned prompt section set. The name line uses the resident name from Model parameters;
 * there is no second name field. The autonomy line is off by default so the baseline prompt
 * does not steer toward self-direction.
 */
@Serializable
data class PromptSectionSettings(
    val version: Int = PromptConfig.CURRENT_PROMPT_SECTION_VERSION,
    val name: PromptSection = PromptSection(),
    val worldRules: PromptSection = PromptSection(),
    val energy: PromptSection = PromptSection(),
    val hunger: PromptSection = PromptSection(),
    val journalPrompt: PromptSection = PromptSection(),
    val autonomy: PromptSection = PromptSection(included = false),
) {
    fun normalized(): PromptSectionSettings = copy(
        version = PromptConfig.CURRENT_PROMPT_SECTION_VERSION,
        name = name.copy(text = name.text.trimEnd()),
        worldRules = worldRules.copy(text = worldRules.text.trimEnd()),
        energy = energy.copy(text = energy.text.trimEnd()),
        hunger = hunger.copy(text = hunger.text.trimEnd()),
        journalPrompt = journalPrompt.copy(text = journalPrompt.text.trimEnd()),
        autonomy = autonomy.copy(text = autonomy.text.trimEnd()),
    )
}

/** One preset prompt set. Presets can also set the offered action verbs and body toggles. */
data class PromptPreset(
    val id: String,
    val label: String,
    val description: String,
    val sections: PromptSectionSettings,
    val offeredActionVerbs: List<String> = PromptConfig.DEFAULT_ACTION_VERBS,
    val hiddenVerbs: List<String> = emptyList(),
    val bodyToggles: BodyRuleToggles = BodyRuleToggles(),
)

/**
 * Editable prompt text and offered verbs for one world, locked at creation and saved in the
 * world state. Blank text fields mean "use the built-in default". A custom prompt set can be
 * saved as the app's new creation default or reset to factory defaults.
 *
 * Legacy editable fields stay readable so old saved defaults and snapshots still decode:
 * - seedFrameOverride: non-blank text replaces the generated seed frame body.
 * - orderLine: replaces "Choose a tool to use." in native frames.
 * - journalQuestion: legacy journal question fallback for the compression prompt.
 * - journalHonestyLine: replaces the honesty line in the rules section.
 * - triggerText: replaces the awake trigger (verbatim, all voices).
 * - offeredActionVerbs / offeredJournalVerbs: verbs offered per turn kind.
 * - hiddenVerbs: verbs removed from the offered action list.
 * - verbSetVersion: saved prompt schema marker. Pre-2B saved defaults lack it; migration
 *   adds Phase 2B action verbs unless the user explicitly hid them.
 */
@Serializable
data class PromptConfig(
    val seedFrameOverride: String = "",
    val orderLine: String = "",
    val journalQuestion: String = "",
    val journalHonestyLine: String = "",
    val triggerText: String = "",
    val offeredActionVerbs: List<String> = DEFAULT_ACTION_VERBS,
    val offeredJournalVerbs: List<String> = DEFAULT_JOURNAL_VERBS,
    val hiddenVerbs: List<String> = emptyList(),
    val verbSetVersion: Int = CURRENT_VERB_SET_VERSION,
    val sections: PromptSectionSettings = PromptSectionSettings(),
) {
    fun normalized(): PromptConfig {
        val source = if (verbSetVersion < CURRENT_VERB_SET_VERSION) {
            val hiddenNow = hiddenVerbs.toSet()
            copy(
                offeredActionVerbs = (offeredActionVerbs + PHASE_2B_ADDED_ACTION_VERBS.filter { it !in hiddenNow }).distinct(),
                offeredJournalVerbs = (offeredJournalVerbs + JOURNAL_VERB_CATALOG.filter { it !in hiddenNow }).distinct(),
                verbSetVersion = CURRENT_VERB_SET_VERSION,
            )
        } else this
        val hidden = source.hiddenVerbs.filter { it in ALL_OFFERABLE }.distinct()
        val action = source.offeredActionVerbs.filter { it in ACTION_VERB_CATALOG }.distinct()
            .ifEmpty { DEFAULT_ACTION_VERBS }
        val journal = source.offeredJournalVerbs.filter { it in JOURNAL_VERB_CATALOG }.distinct()
            .ifEmpty { DEFAULT_JOURNAL_VERBS }
        return source.copy(
            offeredActionVerbs = action,
            offeredJournalVerbs = journal,
            hiddenVerbs = hidden,
            sections = source.sections.normalized(),
        )
    }

    /** Offered action verbs after hidden verbs are removed; never empty. */
    fun effectiveActionVerbs(): List<String> {
        val clean = normalized()
        return clean.offeredActionVerbs.filter { it !in clean.hiddenVerbs }.ifEmpty { DEFAULT_ACTION_VERBS }
    }

    /** Legacy journal verb list; journal turns are plain text and offer no tools now. */
    fun effectiveJournalVerbs(): List<String> {
        val clean = normalized()
        return clean.offeredJournalVerbs.filter { it !in clean.hiddenVerbs }.ifEmpty { DEFAULT_JOURNAL_VERBS }
    }

    fun hidden(verb: String): PromptConfig = normalized().let { clean ->
        if (verb !in ALL_OFFERABLE) clean else clean.copy(hiddenVerbs = (clean.hiddenVerbs + verb).distinct()).normalized()
    }

    fun visible(verb: String): PromptConfig =
        normalized().let { clean -> clean.copy(hiddenVerbs = clean.hiddenVerbs - verb).normalized() }

    fun isHidden(verb: String): Boolean = verb in hiddenVerbs

    fun honestyLine(): String = journalHonestyLine.trim().ifEmpty { DEFAULT_HONESTY_LINE }

    fun orderLineOrDefault(): String = orderLine.trim().ifEmpty { DEFAULT_ORDER_LINE }

    fun seedOverrideText(residentName: String): String? {
        val raw = seedFrameOverride.trim()
        if (raw.isEmpty()) return null
        return raw.replace("{name}", residentName)
    }

    /** Applies a preset's section text, include toggles, verb choices, and body toggles. */
    fun withPreset(preset: PromptPreset): PromptConfig = copy(
        sections = preset.sections.normalized(),
        offeredActionVerbs = preset.offeredActionVerbs,
        hiddenVerbs = preset.hiddenVerbs,
    ).normalized()

    fun factoryReset(): PromptConfig = PromptConfig()

    fun toJson(): String = json.encodeToString(normalized())

    fun summary(): String =
        "seed frame ${if (seedFrameOverride.isBlank()) "generated (default)" else "custom override"} | " +
            "sections name=${sections.name.included} world=${sections.worldRules.included} " +
            "energy=${sections.energy.included} hunger=${sections.hunger.included} " +
            "journal=${sections.journalPrompt.included} autonomy=${sections.autonomy.included} | " +
            "order line ${if (orderLine.isBlank()) "default \"$DEFAULT_ORDER_LINE\"" else "\"${orderLine.trim()}\""} | " +
            "journal question ${if (journalQuestion.isBlank()) "default (voice-specific)" else "\"${journalQuestion.trim()}\""} | " +
            "honesty line ${if (journalHonestyLine.isBlank()) "default exact" else "\"${honestyLine()}\""} | " +
            "trigger ${if (triggerText.isBlank()) "default (voice-specific)" else "\"${triggerText.trim()}\""} | " +
            "offered action verbs ${effectiveActionVerbs().joinToString(",")} | " +
            "offered journal verbs ${effectiveJournalVerbs().joinToString(",")} | " +
            "hidden verbs ${normalized().hiddenVerbs.joinToString(",").ifBlank { "(none)" }}"

    companion object {
        const val DEFAULT_ORDER_LINE = "Choose a tool to use."
        const val DEFAULT_HONESTY_LINE = "Other residents cannot read your journal. Someone outside this place can."
        const val DEFAULT_NAME_LINE = "Your name is {name}."
        const val DEFAULT_JOURNAL_PROMPT = "You write in your journal when asked."
        const val DEFAULT_JOURNAL_TEXT = "write something"
        const val DEFAULT_AUTONOMY_LINE = "You are autonomous. No one is giving you instructions or waiting for a reply."

        val ACTION_VERB_CATALOG: List<String> = listOf(
            "check_body", "check_pack", "examine", "walk_to", "take", "eat", "combine",
            "place", "put_in_ground", "rest", "sleep", "do_nothing", "write_journal",
        )
        val JOURNAL_VERB_CATALOG: List<String> = listOf("write_journal")
        val ALL_OFFERABLE: List<String> = (ACTION_VERB_CATALOG + JOURNAL_VERB_CATALOG).distinct()
        val DEFAULT_ACTION_VERBS: List<String> = ACTION_VERB_CATALOG
        val DEFAULT_JOURNAL_VERBS: List<String> = JOURNAL_VERB_CATALOG

        const val CURRENT_VERB_SET_VERSION = 2
        const val CURRENT_PROMPT_SECTION_VERSION = 1

        /** Action verbs added in Phase 2B; legacy saved defaults get these unless hidden. */
        val PHASE_2B_ADDED_ACTION_VERBS: List<String> = listOf(
            "examine", "combine", "place", "put_in_ground", "write_journal",
        )

        /** Friendly words for verbs, used by the fuzzy text action layer. */
        val FUZZY_WORDS: Map<String, String> = mapOf(
            "check_body" to "check body",
            "check_pack" to "check pack",
            "examine" to "examine",
            "walk_to" to "walk",
            "take" to "take",
            "eat" to "eat",
            "combine" to "combine",
            "place" to "place",
            "put_in_ground" to "put in ground",
            "rest" to "rest",
            "sleep" to "sleep",
            "do_nothing" to "do nothing",
            "write_journal" to "write journal",
        )

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }

        fun fromJsonOrFactory(text: String?): PromptConfig {
            if (text.isNullOrBlank()) return PromptConfig()
            return runCatching {
                val root = json.parseToJsonElement(text) as? JsonObject
                val storedVersion = (root?.get("verbSetVersion") as? JsonPrimitive)?.content?.toIntOrNull()
                val decoded = json.decodeFromString<PromptConfig>(text)
                // Missing marker means pre-2B saved defaults; version 0 triggers verb migration.
                decoded.copy(verbSetVersion = storedVersion ?: 0).normalized()
            }.getOrElse { PromptConfig() }
        }
    }
}

/** Core prompt presets. Every field stays editable after a preset is applied. */
object PromptPresets {
    val DEFAULT = PromptPreset(
        id = "default",
        label = "Default",
        description = "Separate sections with the autonomy line off and all action verbs on.",
        sections = PromptSectionSettings(),
        offeredActionVerbs = PromptConfig.DEFAULT_ACTION_VERBS,
        hiddenVerbs = emptyList(),
        bodyToggles = BodyRuleToggles(energyEnabled = true, hungerEnabled = true),
    )

    val AUTONOMOUS = PromptPreset(
        id = "autonomous",
        label = "Autonomous",
        description = "Turns the autonomy line on. It can still be edited or turned off.",
        sections = PromptSectionSettings(
            autonomy = PromptSection(included = true),
        ),
        offeredActionVerbs = PromptConfig.DEFAULT_ACTION_VERBS,
        hiddenVerbs = emptyList(),
        bodyToggles = BodyRuleToggles(energyEnabled = true, hungerEnabled = true),
    )

    val NO_ACTION_JOURNAL = PromptPreset(
        id = "no_action_journal",
        label = "No action journal",
        description = "Hides write_journal from action turns. Compression is still plain text.",
        sections = PromptSectionSettings(),
        offeredActionVerbs = PromptConfig.DEFAULT_ACTION_VERBS.filter { it != "write_journal" },
        hiddenVerbs = listOf("write_journal"),
        bodyToggles = BodyRuleToggles(energyEnabled = true, hungerEnabled = true),
    )

    val ALL: List<PromptPreset> = listOf(DEFAULT, AUTONOMOUS, NO_ACTION_JOURNAL)
}
