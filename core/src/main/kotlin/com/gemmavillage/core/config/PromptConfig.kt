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
 * Editable prompt sections and offered verbs for one world, locked at creation and saved in the
 * world state. Prompt sections are the sole source for the assembled seed and compression prompts.
 * Blank section text follows the built-in default; toggling a section off removes it from both
 * the live preview and the runtime prompt.
 *
 * Legacy saved defaults containing removed override keys (seedFrameOverride, orderLine,
 * journalQuestion, journalHonestyLine, triggerText) are migrated on load by ignoring those keys
 * while preserving all section values and verb settings.
 */
@Serializable
data class PromptConfig(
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
                offeredActionVerbs = (offeredActionVerbs + PHASE_2B_ADDED_ACTION_VERBS + MULTI_RESIDENT_ADDED_ACTION_VERBS + FOLLOW_GIVE_ADDED_ACTION_VERBS)
                    .filter { it !in hiddenNow }.distinct(),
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

    /** Applies a preset's section text, include toggles, verb choices, and body toggles. */
    fun withPreset(preset: PromptPreset): PromptConfig = copy(
        sections = preset.sections.normalized(),
        offeredActionVerbs = preset.offeredActionVerbs,
        hiddenVerbs = preset.hiddenVerbs,
    ).normalized()

    fun factoryReset(): PromptConfig = PromptConfig()

    fun toJson(): String = json.encodeToString(normalized())

    fun summary(): String =
        "sections name=${sections.name.included} world=${sections.worldRules.included} " +
            "energy=${sections.energy.included} hunger=${sections.hunger.included} " +
            "journal=${sections.journalPrompt.included} autonomy=${sections.autonomy.included} | " +
            "offered action verbs ${effectiveActionVerbs().joinToString(",")} | " +
            "offered journal verbs ${effectiveJournalVerbs().joinToString(",")} | " +
            "hidden verbs ${normalized().hiddenVerbs.joinToString(",").ifBlank { "(none)" }}"

    companion object {
        const val DEFAULT_ORDER_LINE = "Choose a tool to use."
        const val DEFAULT_HONESTY_LINE = "Other residents cannot read your journal. Someone outside this place can."
        const val DEFAULT_NAME_LINE = "Your name is {name}."
        const val DEFAULT_JOURNAL_PROMPT = "Write what happened, what you noticed, and what you want to do next."
        const val DEFAULT_JOURNAL_TEXT = DEFAULT_JOURNAL_PROMPT
        const val DEFAULT_JOURNAL_SECTION = "$DEFAULT_HONESTY_LINE\n$DEFAULT_JOURNAL_PROMPT"
        const val DEFAULT_AUTONOMY_LINE = "You are autonomous. No one is giving you instructions or waiting for a reply."

        val ACTION_VERB_CATALOG: List<String> = listOf(
            "check_body", "check_pack", "examine", "walk_to", "take", "eat", "combine",
            "place", "put_in_ground", "rest", "sleep", "do_nothing", "write_journal",
            "talk_to", "follow", "give", "accept", "decline",
        )
        val JOURNAL_VERB_CATALOG: List<String> = listOf("write_journal")
        val ALL_OFFERABLE: List<String> = (ACTION_VERB_CATALOG + JOURNAL_VERB_CATALOG).distinct()
        val DEFAULT_ACTION_VERBS: List<String> = ACTION_VERB_CATALOG
        val DEFAULT_JOURNAL_VERBS: List<String> = JOURNAL_VERB_CATALOG

        const val CURRENT_VERB_SET_VERSION = 4
        const val CURRENT_PROMPT_SECTION_VERSION = 1

        /** Action verbs added in Phase 2B; legacy saved defaults get these unless hidden. */
        val PHASE_2B_ADDED_ACTION_VERBS: List<String> = listOf(
            "examine", "combine", "place", "put_in_ground", "write_journal",
        )

        /** Talk verbs added for two residents; legacy saved defaults get these unless hidden. */
        val MULTI_RESIDENT_ADDED_ACTION_VERBS: List<String> = listOf("talk_to", "accept", "decline")

        /** Follow and give verbs; legacy saved defaults get these unless hidden. */
        val FOLLOW_GIVE_ADDED_ACTION_VERBS: List<String> = listOf("follow", "give")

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
            "talk_to" to "talk to",
            "follow" to "follow",
            "give" to "give",
            "accept" to "accept talk",
            "decline" to "decline talk",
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
