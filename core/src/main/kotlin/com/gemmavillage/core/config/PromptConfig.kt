package com.gemmavillage.core.config

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Editable prompt text and offered verbs for one world, locked at creation and saved in the
 * world state. Blank text fields mean "use the built-in default". A custom prompt set can be
 * saved as the app's new creation default or reset to factory defaults.
 *
 * - seedFrameOverride: non-blank text replaces the generated seed frame body (layers are not
 *   added). `{name}` becomes the recorded resident name. `{journal}` is replaced by the
 *   journal layer; when `{journal}` is absent, the journal layer is appended after the
 *   override so prompt editing can never remove her journal memory.
 * - orderLine: replaces "Choose a tool to use." in native frames.
 * - journalQuestion: replaces the compression journal question (verbatim, all voices).
 * - journalHonestyLine: replaces the honesty line in the rules layer and is kept exact in
 *   first-person voice.
 * - triggerText: replaces the awake trigger (verbatim, all voices).
 * - offeredActionVerbs / offeredJournalVerbs: verbs offered per turn kind.
 * - hiddenVerbs: verbs removed from both offered lists (tools visible/hidden toggle).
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
        return source.copy(offeredActionVerbs = action, offeredJournalVerbs = journal, hiddenVerbs = hidden)
    }

    /** Offered action verbs after hidden verbs are removed; never empty. */
    fun effectiveActionVerbs(): List<String> {
        val clean = normalized()
        return clean.offeredActionVerbs.filter { it !in clean.hiddenVerbs }.ifEmpty { DEFAULT_ACTION_VERBS }
    }

    /** Offered journal verbs after hidden verbs are removed; never empty. */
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

    fun factoryReset(): PromptConfig = PromptConfig()

    fun toJson(): String = json.encodeToString(normalized())

    fun summary(): String =
        "seed frame ${if (seedFrameOverride.isBlank()) "generated (default)" else "custom override"} | " +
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

        val ACTION_VERB_CATALOG: List<String> = listOf(
            "look_around", "check_body", "check_pack", "examine", "walk_to", "take", "eat", "combine",
            "place", "put_in_ground", "rest", "sleep", "do_nothing", "write_journal",
        )
        val JOURNAL_VERB_CATALOG: List<String> = listOf("write_journal")
        val ALL_OFFERABLE: List<String> = ACTION_VERB_CATALOG + JOURNAL_VERB_CATALOG
        val DEFAULT_ACTION_VERBS: List<String> = ACTION_VERB_CATALOG
        val DEFAULT_JOURNAL_VERBS: List<String> = JOURNAL_VERB_CATALOG

        const val CURRENT_VERB_SET_VERSION = 2

        /** Action verbs added in Phase 2B; legacy saved defaults get these unless hidden. */
        val PHASE_2B_ADDED_ACTION_VERBS: List<String> = listOf(
            "examine", "combine", "place", "put_in_ground", "write_journal",
        )

        /** Friendly words for verbs, used by the fuzzy text action layer. */
        val FUZZY_WORDS: Map<String, String> = mapOf(
            "look_around" to "look",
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
