package com.gemmavillage.core.prompt

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.PromptSection
import com.gemmavillage.core.world.BodySensations
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.PlaceText
import com.gemmavillage.core.world.PlacedKind
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.ResidentVoice
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldMap
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.WorldWeather
import com.gemmavillage.core.world.itemLabel
import com.gemmavillage.core.world.nodeLabel
import kotlin.math.abs
import kotlin.math.max

/** One completed past reply, used only by the mechanical compression history. No chain of thought. */
data class PromptHistoryEntry(
    val day: Int,
    val hour: Int,
    val slot: Long,
    val kind: TurnKind,
    val action: String,
    val result: String,
    val energy: Int,
    val hunger: Int,
    val health: Int,
)

enum class FrameKind { SEED, COMPRESSION }

/** Built-in text for each prompt builder section before an edit or include toggle. */
data class PromptSectionDefaults(
    val name: String,
    val worldRules: String,
    val energy: String,
    val hunger: String,
    val journalPrompt: String,
    val autonomy: String,
)

/** The one-time system instruction for a persistent conversation window. */
data class ConversationFrame(
    val kind: FrameKind,
    val text: String,
    val layerTokens: Map<String, Int>,
    val totalTokens: Int,
    val version: String = PromptBudget.VERSION,
    val budgetOverflows: List<String> = emptyList(),
    /** First message after the system frame, in the locked update voice. */
    val triggerText: String = "",
)

/** The only content added to a live persistent conversation for a new reply. */
data class EnvironmentUpdate(
    val result: String,
    val alerts: List<String>,
    val text: String,
    val layerTokens: Map<String, Int>,
    val totalTokens: Int,
    /** Raw ambient perception lines included in this update (empty when perception was skipped). */
    val perceptionLines: List<String> = emptyList(),
    /** True when the perception layer is the full scene (seed, first update, or after a walk/place). */
    val perceptionFull: Boolean = false,
)

/** Fixed token budgets for seed and compression frames. One token is estimated as four chars. */
object PromptBudget {
    const val VERSION = "two-residents-2026-12-31.1"
    const val RULES_TOKENS = 560
    const val JOURNAL_TOKENS = 760
    const val EVENTS_TOKENS = 760
    const val STATE_TOKENS = 320
    const val TOTAL_TOKENS = 3000
    const val CHARS_PER_TOKEN = 4

    fun estimate(text: String): Int =
        if (text.isEmpty()) 0 else (text.length + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN
}

/**
 * Builds the persistent-conversation messages for one resident:
 * - SEED (system instruction, once per compression window): rules, her own journal entries
 *   (recent always, older by recency/place), current activity, and active threshold alerts.
 * - ENVIRONMENT UPDATE (tool/environment message per later reply): only the last action result
 *   and new threshold alerts. No repeated rules, scenery, body, or inventory.
 * - COMPRESSION (system instruction for the journal reset): rules, her journal entries, events
 *   since the last compression, current activity/alerts, and the exact journal question.
 *
 * All text is descriptive. No goals, no advice, no numbers, no engine-written summaries.
 */
object ResidentPrompts {
    const val CALL_TOOL_LINE = "Choose a tool to use."

    /**
     * First tool-role environment payload after a seed or compression system frame. The runtime
     * rejects an empty message, so this gives a real, non-empty awake state instead of a blank
     * snapshot with an empty value.
     */
    const val ENVIRONMENT_TRIGGER_TEXT = "You are awake."
    const val JOURNAL_QUESTION = "What happened, and what do you want to remember?"
    const val JOURNAL_HEADER = PromptComposer.JOURNAL_HEADER
    const val RULES_HEADER = "How things work"
    const val ACTION_HEADER = "How you act"
    const val FUZZY_JOURNAL_LINE = "Write your journal entry in plain words in your reply."
    const val JOURNAL_RETRY_LINE = "Write your journal entry now."
    const val FUZZY_VERBS_LINE = "check body, check pack, examine, walk, take, eat, combine, place, put in ground, rest, sleep, do nothing"
    const val PERCEPTION_HEADER = "Perception"
    const val TALK_HEADER = "Talk"

    /**
     * Plain-words action frame for fuzzy mode. No schemas, no JSON, no function language, and no
     * tool words. Lists the available verbs as ordinary words.
     */
    fun fuzzyActionLayer(actionVerbs: List<String> = PromptConfig.DEFAULT_ACTION_VERBS): String {
        val words = actionVerbs.map { PromptConfig.FUZZY_WORDS[it] ?: it }.joinToString(", ")
        return buildString {
            appendLine(ACTION_HEADER)
            appendLine("You act by writing what you do in plain words at the start of your reply.")
            appendLine("You can write: $words.")
            appendLine("On a journal turn, your whole reply is your journal entry, in plain words.")
            appendLine("For a walk, name the place. For a take, name the thing and how many. For food, name what you eat. For examine, name a thing. For combine, name two things. For place, name the thing and where.")
            appendLine("If you write something that cannot be done here, nothing happens.")
        }.trimEnd()
    }
    /** Marks each returned journal entry as something written in the past, never a goal or task. */
    const val EARLIER_WROTE_MARKER = "Earlier you wrote:"
    const val NOW_HEADER = "Right now"
    const val ALERTS_HEADER = "Alerts"
    const val EVENTS_HEADER = "Since you last remembered"
    const val RESULT_HEADER = "Result"
    const val SENSATION_HEADER = "Sensation"

    /** Built-in section text shown in the editor and used when a section text is blank. */
    fun promptSectionDefaults(
        state: WorldState,
        format: ResidentActionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
        voice: ResidentUpdateVoice = ResidentUpdateVoice.SECOND_PERSON,
    ): PromptSectionDefaults {
        val protected = setOf(PromptConfig.DEFAULT_HONESTY_LINE)
        val rules = ResidentVoice.frameRules(listOf(RULES_HEADER) + baseRuleLines(state, format), voice, protected).joinToString("\n")
        val energy = ResidentVoice.frameRules(energyRuleLines(state), voice, protected).joinToString("\n")
        val hunger = ResidentVoice.frameRules(hungerRuleLines(state), voice, protected).joinToString("\n")
        val recName = recordedName(state)
        val nameDefault = if (recName.isEmpty()) "" else ResidentVoice.frameText("Your name is $recName.", voice)
        val journalDefault = ResidentVoice.frameRules(PromptConfig.DEFAULT_JOURNAL_SECTION.lines(), voice, protected).joinToString("\n")
        return PromptSectionDefaults(
            name = nameDefault,
            worldRules = rules,
            energy = energy,
            hunger = hunger,
            journalPrompt = journalDefault,
            autonomy = ResidentVoice.frameText(PromptConfig.DEFAULT_AUTONOMY_LINE, voice),
        )
    }

    private fun renderSection(
        state: WorldState,
        section: PromptSection,
        defaultText: String,
        voice: ResidentUpdateVoice,
        isName: Boolean = false,
    ): String? {
        if (!section.included) return null
        if (isName) {
            val recName = recordedName(state)
            if (recName.isEmpty()) return null
            val custom = section.text.trim()
            if (custom.isEmpty()) return defaultText.takeIf { it.isNotBlank() }
            val text = custom.replace("{name}", recName)
            return ResidentVoice.frameRules(text.lines(), voice, setOf(PromptConfig.DEFAULT_HONESTY_LINE)).joinToString("\n")
        }
        val custom = section.text.trim()
        if (custom.isEmpty()) return defaultText.takeIf { it.isNotBlank() }
        return ResidentVoice.frameRules(custom.lines(), voice, setOf(PromptConfig.DEFAULT_HONESTY_LINE)).joinToString("\n")
    }

    private fun appendSectionLayers(
        layers: LinkedHashMap<String, String>,
        state: WorldState,
        prompts: PromptConfig,
        defaults: PromptSectionDefaults,
        voice: ResidentUpdateVoice,
        overflows: MutableList<String>,
    ) {
        val sections = prompts.sections.normalized()
        renderSection(state, sections.name, defaults.name, voice, isName = true)?.let { layers["identity"] = it }
        renderSection(state, sections.worldRules, defaults.worldRules, voice)?.let { value ->
            layers["rules"] = mandatoryLayer(null, value.lines(), PromptBudget.RULES_TOKENS, "rules", overflows)
        }
        renderSection(state, sections.energy, defaults.energy, voice)?.let { layers["energy"] = it }
        renderSection(state, sections.hunger, defaults.hunger, voice)?.let { layers["hunger"] = it }
    }

    private fun perceptionLayerFrom(lines: List<String>, voice: ResidentUpdateVoice): String {
        val mapped = lines.map { ResidentVoice.frameText(it, voice) }
        return (listOf(PERCEPTION_HEADER) + mapped.map { "- $it" }).joinToString("\n")
    }

    private fun perceptionLayer(state: WorldState, voice: ResidentUpdateVoice): String =
        perceptionLayerFrom(WorldRules.ambientPerceptionLines(state), voice)

    /** Seed frame: prompt sections (sole source), memory, state, perception, alerts. */
    fun buildSeedFrame(
        state: WorldState,
        ownJournal: List<JournalEntry>,
        format: ResidentActionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
        voice: ResidentUpdateVoice = ResidentUpdateVoice.SECOND_PERSON,
    ): ConversationFrame {
        val overflows = ArrayList<String>()
        val prompts = state.config.prompts.normalized()
        val trigger = triggerText(state, voice)
        val defaults = promptSectionDefaults(state, format, voice)
        val layers = LinkedHashMap<String, String>()
        appendSectionLayers(layers, state, prompts, defaults, voice, overflows)
        val sections = prompts.sections.normalized()
        renderSection(state, sections.journalPrompt, defaults.journalPrompt, voice)?.let { layers["journal_prompt"] = it }
        renderSection(state, sections.autonomy, defaults.autonomy, voice)?.let { layers["autonomy"] = it }
        // Only included sections contribute lines. A lone section renders alone; runtime context
        // joins when at least two sections are active. All sections off gives an empty seed.
        val sectionCount = layers.size
        val journalOn = sections.journalPrompt.included
        val worldOn = sections.worldRules.included
        if (sectionCount >= 2) {
            if (journalOn) {
                layers["journal"] = selectJournalLayer(state, ownJournal, overflows, voice)
            }
            if (worldOn) {
                layers["state"] = mandatoryLayer(NOW_HEADER, nowLines(state, voice), PromptBudget.STATE_TOKENS, "state", overflows)
                if (!state.resident.asleep) layers["perception"] = perceptionLayer(state, voice)
                layers["alerts"] = alertsLayer(state, voice)
                val talkLines = pendingTalkLines(state, voice)
                if (talkLines.isNotEmpty()) layers["talk"] = talkLines.joinToString("\n")
                // (perception is always full in a seed frame)
                if (format == ResidentActionFormat.FUZZY_TEXT) {
                    layers["action"] = ResidentVoice.frameText(fuzzyActionLayer(prompts.effectiveActionVerbs()), voice)
                }
            }
        }
        val text = compose(
            layers,
            callLine = sectionCount >= 2 && format == ResidentActionFormat.NATIVE_TOOL_CALLS,
            orderLine = CALL_TOOL_LINE,
        )
        return ConversationFrame(
            kind = FrameKind.SEED,
            text = text,
            layerTokens = tokenMap(layers),
            totalTokens = PromptBudget.estimate(text),
            budgetOverflows = overflows.toList(),
            triggerText = trigger,
        )
    }

    /**
     * Environment update: last result, perception changes on awake turns, and new alerts.
     * Perception is full after a seed, the first update, or a walk/place change; otherwise
     * only lines that differ from the last sent perception are appended. Refusal and
     * information rounds send the result only, with no perception layer.
     */
    fun buildEnvironmentUpdate(
        state: WorldState,
        voice: ResidentUpdateVoice = ResidentUpdateVoice.SECOND_PERSON,
    ): EnvironmentUpdate {
        val recorded = recordedName(state)
        val rawResult = state.resident.pendingResult.trim()
        val result = if (rawResult.isEmpty()) "" else ResidentVoice.residentText(rawResult, voice, recorded)
        val alerts = state.resident.pendingAlerts
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { ResidentVoice.residentText(it, voice, recorded) }
        val layers = LinkedHashMap<String, String>()
        layers["result"] = if (result.isEmpty()) "$RESULT_HEADER\n(none)" else "$RESULT_HEADER\n$result"
        var perceptionLines = emptyList<String>()
        var perceptionFull = false
        if (!state.resident.asleep && !state.resident.resultOnlyNextUpdate) {
            val current = WorldRules.ambientPerceptionLines(state)
            when {
                state.resident.perceptionDirty || state.resident.lastPerception.isEmpty() -> {
                    perceptionLines = current
                    perceptionFull = true
                }
                else -> {
                    val known = state.resident.lastPerception
                    perceptionLines = current.filter { it !in known }
                }
            }
            if (perceptionLines.isNotEmpty()) {
                layers["perception"] = perceptionLayerFrom(perceptionLines, voice)
            }
        }
        layers["alerts"] = if (alerts.isEmpty()) "" else (listOf(ALERTS_HEADER) + alerts.map { "- $it" }).joinToString("\n")
        val talkLines = pendingTalkLines(state, voice)
        if (talkLines.isNotEmpty()) layers["talk"] = talkLines.joinToString("\n")
        val text = layers.values.filter { it.isNotBlank() }.joinToString("\n\n")
        return EnvironmentUpdate(
            result = result,
            alerts = alerts,
            text = text,
            layerTokens = tokenMap(layers),
            totalTokens = PromptBudget.estimate(text),
            perceptionLines = perceptionLines,
            perceptionFull = perceptionFull,
        )
    }

    /** Compression frame: fresh system frame with detail since last compression and the editable journal-prompt section. */
    fun buildCompressionFrame(
        state: WorldState,
        ownJournal: List<JournalEntry>,
        history: List<PromptHistoryEntry> = emptyList(),
        format: ResidentActionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
        voice: ResidentUpdateVoice = ResidentUpdateVoice.SECOND_PERSON,
    ): ConversationFrame {
        val overflows = ArrayList<String>()
        val prompts = state.config.prompts.normalized()
        val defaults = promptSectionDefaults(state, format, voice)
        val layers = LinkedHashMap<String, String>()
        appendSectionLayers(layers, state, prompts, defaults, voice, overflows)
        val sections = prompts.sections.normalized()
        renderSection(state, sections.autonomy, defaults.autonomy, voice)?.let { layers["autonomy"] = it }
        val question = renderSection(state, sections.journalPrompt, defaults.journalPrompt, voice).orEmpty()
        val activeSections = layers.size + if (question.isNotEmpty()) 1 else 0
        val journalOn = sections.journalPrompt.included
        val worldOn = sections.worldRules.included
        if (activeSections >= 2) {
            if (journalOn) {
                val journal = selectJournalLayer(state, ownJournal, overflows, voice)
                val eventLines = eventsLines(state, history, voice)
                val eventsHeader = ResidentVoice.frameText(EVENTS_HEADER, voice)
                val keptEvents = fitOptionalLines(eventsHeader, eventLines, PromptBudget.EVENTS_TOKENS)
                val events = if (keptEvents.isEmpty()) "" else (listOf(eventsHeader) + keptEvents).joinToString("\n")
                layers["journal"] = journal
                layers["events"] = events
            }
            if (worldOn) {
                layers["state"] = mandatoryLayer(NOW_HEADER, nowLines(state, voice), PromptBudget.STATE_TOKENS, "state", overflows)
                layers["alerts"] = alertsLayer(state, voice)
            }
        }
        val body = compose(layers, callLine = false)
        val text = when {
            body.isEmpty() -> question
            question.isEmpty() -> body
            else -> "$body\n\n$question"
        }
        return ConversationFrame(
            kind = FrameKind.COMPRESSION,
            text = text,
            layerTokens = tokenMap(layers),
            totalTokens = PromptBudget.estimate(text),
            budgetOverflows = overflows.toList(),
            triggerText = triggerText(state, voice),
        )
    }

    private fun triggerText(state: WorldState, voice: ResidentUpdateVoice): String =
        ResidentVoice.trigger(voice, recordedName(state))

    private fun compose(layers: Map<String, String>, callLine: Boolean, orderLine: String = CALL_TOOL_LINE): String = buildString {
        for ((_, layer) in layers) {
            if (layer.isBlank()) continue
            appendLine(layer)
            appendLine()
        }
        if (callLine) append(orderLine)
    }.trimEnd()

    private fun tokenMap(layers: Map<String, String>): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        for ((key, value) in layers) out[key] = PromptBudget.estimate(value)
        return out
    }

    /** World rules: descriptive facts only, no clock numbers, no numeric body floors, no goals/advice. */
    private fun baseRuleLines(state: WorldState, format: ResidentActionFormat): List<String> {
        val rules = ArrayList<String>()
        rules += "Time passes because you act. Each action takes a while."
        rules += "Checking your body, checking your pack, or examining something takes no time unless repeated back-to-back."
        val rainWord = state.config.phenomena.labelFor(com.gemmavillage.core.config.Phenomenon.RAIN)
            .replaceFirstChar { it.uppercase() }
        rules += "$rainWord makes walking and taking harder."
        rules += if (format == ResidentActionFormat.FUZZY_TEXT) {
            "Writing the same verb again continues an activity. Any other action ends it."
        } else {
            "Calling the same verb again continues an activity. Any other action ends it."
        }
        rules += "Talking to another resident takes no time or energy. They accept or decline in their own turn."
        return rules
    }

    private fun energyRuleLines(state: WorldState): List<String> {
        return if (state.config.body.energyEnabled) {
            listOf(
                "Effort uses energy. Walking costs a little energy over distance but takes no time; taking, eating, combining, placing, and putting things in the ground cost a little; resting restores a little. At zero energy those actions fail.",
                "Rest restores a little and then no more until you sleep. Rest and sleep work only when energy is low; when energy is high the body will not settle. Sleep is a long rest, and a rest when energy is spent becomes a long rest. Sleeping restores energy.",
            )
        } else {
            listOf("Energy does not change here.")
        }
    }

    private fun hungerRuleLines(state: WorldState): List<String> {
        return if (state.config.body.hungerEnabled) {
            listOf("Hunger grows while you are awake. Eating food eases it.")
        } else {
            listOf("Hunger stays fixed here.")
        }
    }

    private fun recordedName(state: WorldState): String = state.resident.name.trim()

    /** Current activity and active threshold alerts for a seed/compression frame. */
    private fun nowLines(state: WorldState, voice: ResidentUpdateVoice): List<String> {
        val activity = WorldRules.activityLine(state) ?: "You are not in the middle of anything."
        return listOf("- ${ResidentVoice.frameText(activity, voice)}")
    }

    /** Pending talk requests waiting for this resident's accept or decline in their own turn. */
    private fun pendingTalkLines(state: WorldState, voice: ResidentUpdateVoice): List<String> {
        val me = state.resident
        if (me.pendingTalks.isEmpty()) return emptyList()
        val lines = ArrayList<String>()
        lines += ResidentVoice.frameText(TALK_HEADER, voice)
        for (request in me.pendingTalks) {
            val other = state.residentById(request.fromId) ?: state.residents.firstOrNull { it.id == request.fromId }
            val label = if (request.fromId in me.knownResidents && other != null) other.name else "The other resident"
            val line = "$label says: \"${request.text}\" You can accept or decline."
            lines += "- ${ResidentVoice.frameText(line, voice)}"
        }
        return lines
    }

    private fun alertsLayer(state: WorldState, voice: ResidentUpdateVoice): String {
        val alerts = state.resident.pendingAlerts
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { ResidentVoice.frameText(it, voice) }
        if (alerts.isEmpty()) return ""
        return (listOf(ALERTS_HEADER) + alerts.map { "- $it" }).joinToString("\n")
    }

    /**
     * Events since the last compression: actions and results, weather changes, threshold body
     * changes, and collapse/wake facts. No timestamps or day numbers. Detail fades after the
     * journal entry because the next seed frame does not contain this layer.
     */
    private fun eventsLines(
        state: WorldState,
        history: List<PromptHistoryEntry>,
        voice: ResidentUpdateVoice = ResidentUpdateVoice.SECOND_PERSON,
    ): List<String> {
        val lastCompression = state.resident.lastCompressionSlot
        val maxTurns = state.body.eventMaxTurns.coerceAtLeast(1)
        val actions = history
            .filter { it.kind == TurnKind.ACTION && it.slot > lastCompression && it.slot <= state.slot }
            .sortedWith(compareBy({ it.slot }, { it.day }, { it.hour }))
            .takeLast(maxTurns)
        val events = ArrayList<Triple<Long, String, Int>>()
        for (entry in actions) {
            val text = cleanLine(entry.result.ifBlank { entry.action }, 180)
            if (text.isNotBlank()) events += Triple(entry.slot, text, 0)
        }

        val startSlot = max(lastCompression + 1, 0)
        val rangeStart = if (state.slot - startSlot > WorldClock.TURNS_PER_DAY * 2) {
            state.slot - WorldClock.TURNS_PER_DAY * 2 + 1
        } else {
            startSlot
        }
        var s = rangeStart
        while (s <= state.slot) {
            if (s > 0L) {
                val frequencies = state.config.generation.weatherFrequencies
                val seasons = state.config.generation.seasons
                val weather = WorldWeather.weatherFor(state.seed, s, frequencies, seasons)
                if (weather != WorldWeather.weatherFor(state.seed, s - 1, frequencies, seasons)) {
                    events += Triple(s, "The weather changed to ${state.config.phenomena.labelFor(weather)}.", 1)
                }
            }
            s += 1L
        }

        val snapshots = ArrayList<Pair<Long, Triple<Int, Int, Int>>>()
        for (entry in actions) {
            if (entry.energy in 0..100 && entry.hunger in 0..100 && entry.health in 0..100) {
                snapshots += entry.slot to Triple(entry.energy, entry.hunger, entry.health)
            }
        }
        snapshots += state.slot to Triple(state.resident.energy, state.resident.hunger, state.resident.health)
        var previousBody: List<String>? = null
        for ((slot, stats) in snapshots) {
            val currentBody = bodyOnlyLines(stats.first, stats.second, stats.third, state)
            if (previousBody != null) {
                for ((index, line) in currentBody.withIndex()) {
                    if (previousBody.getOrNull(index) != line) {
                        events += Triple(slot, line, 2)
                    }
                }
            }
            previousBody = currentBody
        }

        for (event in state.events) {
            if (event.slot <= lastCompression || event.slot > state.slot) continue
            val generated = when {
                "collapses from weariness" in event.text -> "You collapsed from weariness."
                "woke from collapse" in event.text -> "You woke from collapse."
                else -> null
            }
            if (generated != null) events += Triple(event.slot, generated, 1)
        }

        val ordered = events.sortedWith(compareBy({ it.first }, { it.third }))
        return ordered.map { (_, text, _) ->
            val line = cleanLine(text, 180)
            "- ${ResidentVoice.frameText(line, voice)}"
        }
    }

    private fun bodyOnlyLines(energy: Int, hunger: Int, health: Int, state: WorldState): List<String> {
        val body: BodyRuleConfig = state.body
        val lines = ArrayList<String>()
        if (state.config.body.energyEnabled) BodySensations.energyLine(energy, body, true)?.let { lines += it }
        if (state.config.body.hungerEnabled) BodySensations.hungerLine(hunger, body, true)?.let { lines += it }
        BodySensations.healthLine(health, body)?.let { lines += it }
        return lines
    }

    private fun chronologicalOwnJournal(state: WorldState, ownJournal: List<JournalEntry>): List<JournalEntry> =
        ownJournal
            .filter { it.worldId == state.worldId && it.residentId == state.resident.id }
            .sortedWith(compareBy({ it.slot }, { it.day }, { it.id }))

    private data class JournalSelection(val entries: List<JournalEntry>, val alwaysCount: Int)

    /**
     * Mechanical journal retrieval: newest [BodyRuleConfig.journalAlwaysEntries] entries are
     * always kept; older entries enter by place relevance then recency, whole entries only.
     */
    private fun selectJournal(
        state: WorldState,
        ownJournal: List<JournalEntry>,
        map: WorldMap,
        budgetTokens: Int,
        overflows: MutableList<String>,
    ): JournalSelection {
        val entries = chronologicalOwnJournal(state, ownJournal)
        if (entries.isEmpty()) return JournalSelection(emptyList(), 0)
        val alwaysCount = state.body.journalAlwaysEntries.coerceIn(0, entries.size)
        val recent = entries.takeLast(alwaysCount)
        val older = entries.dropLast(alwaysCount)
        val kept = recent.toMutableList()
        fun withinBudget(list: List<JournalEntry>): Boolean =
            PromptBudget.estimate(renderJournal(list.sortedWith(compareBy({ it.slot }, { it.day }, { it.id })))) <= budgetTokens

        val baseTokens = PromptBudget.estimate(renderJournal(recent))
        if (baseTokens > budgetTokens) {
            overflows += "journal layer needs $baseTokens tokens for the newest entries, over its $budgetTokens budget; kept whole"
        }
        if (alwaysCount == entries.size) return JournalSelection(recent, alwaysCount)
        val currentPlace = PlaceText.placeForJournal(state, map)
        val radius = WorldGenerator.sightRadius(state, map)
        fun placeRelevant(entry: JournalEntry): Boolean {
            if (entry.place.isNotBlank() && entry.place == currentPlace) return true
            if (entry.x >= 0 && entry.y >= 0) {
                val dx = entry.x - state.resident.x
                val dy = entry.y - state.resident.y
                if (dx * dx + dy * dy <= radius * radius) return true
            }
            return false
        }
        val candidates = older.sortedWith(
            compareByDescending<JournalEntry> { placeRelevant(it) }
                .thenByDescending { it.slot }
                .thenByDescending { it.day }
                .thenByDescending { it.id },
        )
        for (candidate in candidates) {
            val trial = (kept + candidate).sortedWith(compareBy({ it.slot }, { it.day }, { it.id }))
            if (withinBudget(trial)) kept += candidate
        }
        return JournalSelection(kept.sortedWith(compareBy({ it.slot }, { it.day }, { it.id })), alwaysCount)
    }

    private fun selectJournalLayer(
        state: WorldState,
        ownJournal: List<JournalEntry>,
        overflows: MutableList<String>,
        voice: ResidentUpdateVoice = ResidentUpdateVoice.SECOND_PERSON,
    ): String {
        val map = WorldRules.mapOf(state)
        val selection = selectJournal(state, ownJournal, map, PromptBudget.JOURNAL_TOKENS, overflows)
        return renderJournal(selection.entries, voice)
    }

    private fun renderJournal(
        entries: List<JournalEntry>,
        voice: ResidentUpdateVoice = ResidentUpdateVoice.SECOND_PERSON,
    ): String {
        // Only the header follows the voice. The past marker is a fixed literal and entry text
        // is never transformed.
        val header = ResidentVoice.frameText(JOURNAL_HEADER, voice)
        val builder = StringBuilder(header)
        if (entries.isEmpty()) {
            builder.append("\n(none)")
            return builder.toString()
        }
        for (entry in entries) {
            val text = entry.text.replace('\n', ' ').replace('\r', ' ').trim()
            builder.append("\n").append(EARLIER_WROTE_MARKER).append("\n- ").append(text)
        }
        return builder.toString()
    }

    private fun mandatoryLayer(
        header: String?,
        lines: List<String>,
        budgetTokens: Int,
        name: String,
        overflows: MutableList<String>,
    ): String {
        val cleaned = lines.map { it.trimEnd() }
        val body = if (header == null) cleaned else listOf(header) + cleaned
        val text = body.filter { it.isNotEmpty() || header != null }.joinToString("\n")
        val tokens = PromptBudget.estimate(text)
        if (tokens > budgetTokens) {
            overflows += "$name layer needs $tokens tokens, over its $budgetTokens budget; kept whole"
        }
        return text
    }

    private fun fitOptionalLines(header: String, lines: List<String>, budgetTokens: Int): List<String> {
        val cleaned = lines.map { it.trimEnd() }.filter { it.isNotEmpty() }
        if (cleaned.isEmpty()) return emptyList()
        val kept = ArrayDeque<String>()
        for (i in cleaned.indices.reversed()) {
            kept.addFirst(cleaned[i])
            val layerText = (listOf(header) + kept).joinToString("\n")
            if (PromptBudget.estimate(layerText) > budgetTokens) {
                kept.removeFirst()
                break
            }
        }
        return kept.toList()
    }

    private fun cleanLine(text: String, maxChars: Int): String {
        val one = text.replace('\n', ' ').replace('\r', ' ').trim()
        if (one.length <= maxChars) return one
        val head = one.take(maxChars)
        val lastStop = head.indexOfLast { it == '.' || it == '!' || it == '?' }
        if (lastStop >= 0) return head.take(lastStop + 1)
        val cut = head.lastIndexOf(' ')
        return if (cut > 0) head.take(cut).trimEnd() + "..." else head.take(maxChars - 3).trimEnd() + "..."
    }

    /** Single-line numeric body stats for the observer card and the run log. ASCII separators. */
    fun bodyStatsLine(state: WorldState): String {
        val stats = ArrayList<String>()
        if (state.config.body.energyEnabled) stats += "${state.body.statName("energy", "Energy")} ${state.resident.energy}/100"
        if (state.config.body.hungerEnabled) stats += "${state.body.statName("hunger", "Hunger")} ${state.resident.hunger}/100"
        stats += "${state.body.statName("health", "Health")} ${state.resident.health}/100"
        return stats.joinToString(" | ")
    }

    /** Single-line plain-words perception summary for the observer card and the run log. */
    /**
     * Retry message for a rebuilt conversation. Native action retries end with the tool-choice
     * line; the line is added once even if retries are repeated.
     */
    fun retryUpdateText(updateText: String, suffix: String): String {
        val line = suffix.trim()
        val base = updateText.trimEnd()
        if (line.isEmpty()) return base
        if (base.endsWith(line)) return base
        return if (base.isEmpty()) line else "$base\n\n$line"
    }

    /** Single-line plain-words perception summary for the observer card and the run log. No internal ids. */
    fun perceptionSummary(state: WorldState): String {
        val map = WorldRules.mapOf(state)
        val hour = WorldClock.hourOf(state.slot)
        val where = PlaceText.whereYouAre(state, map).joinToString(" ")
        val radius = WorldGenerator.sightRadius(state, map)
        val visible = ArrayList<Triple<Int, String, String>>()
        for (node in state.nodes) {
            val dx = node.x - state.resident.x
            val dy = node.y - state.resident.y
            if (dx * dx + dy * dy > radius * radius) continue
            val whereWord = PlaceText.lookRelation(dx, dy)
            val label = state.config.generation.nodeLabel(node.kind)
            visible += Triple(max(abs(dx), abs(dy)), label, "$label $whereWord")
        }
        for (placed in state.placed) {
            if (placed.kind != PlacedKind.GROUND_ITEM || placed.count <= 0) continue
            val dx = placed.x - state.resident.x
            val dy = placed.y - state.resident.y
            if (dx * dx + dy * dy > radius * radius) continue
            val whereWord = PlaceText.lookRelation(dx, dy)
            val label = state.config.generation.itemLabel(placed.itemId.orEmpty())
            visible += Triple(max(abs(dx), abs(dy)), label, "$label $whereWord")
        }
        val nearby = visible.sortedWith(compareBy({ it.first }, { it.second })).take(7)
        val things = if (nearby.isEmpty()) {
            "none"
        } else {
            nearby.joinToString(", ") { it.third }
        }
        return "Time: ${WorldClock.clockLabel(state.slot)} (${WorldClock.periodLabel(hour)}) | " +
            "Weather: ${state.config.phenomena.labelFor(WorldWeather.weatherAt(state))} | " +
            "Place: $where | Visible: $things"
    }

    /** System line for the text fallback format. Native tool calls use the plain frame. */
    fun textFormatSystemInstruction(verbs: List<String>): String = buildString {
        appendLine("Reply with exactly one line in this form:")
        appendLine("verb key=value key2=value2")
        appendLine("Available verbs: ${verbs.joinToString(", ")}")
        appendLine("- Use one verb from Available verbs.")
        appendLine("- Keys and values follow the verb, separated by single spaces.")
        appendLine("- Put a text value with spaces in double quotes.")
        appendLine("- Do not add commentary, a list, or a second line.")
        appendLine("- If no verb fits, reply with one short sentence and do not write an action line.")
    }.trim()
}
