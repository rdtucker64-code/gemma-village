package com.gemmavillage.core.prompt

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.world.AlertRules
import com.gemmavillage.core.world.BodySensations
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.PlaceText
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldMap
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.WorldWeather
import kotlin.math.abs
import kotlin.math.max

/** One completed past round, used by the mechanical memory layers. No chain of thought. */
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

/**
 * Result of building one resident prompt: text, per-layer token counts, prompt version, and any
 * budget overflows. An overflow means mandatory content alone exceeds its budget; it is reported
 * so tests and logs surface it as a bug, never hidden by dropping rules or alerts.
 */
data class PromptBuild(
    val text: String,
    val layerTokens: Map<String, Int>,
    val totalTokens: Int,
    val version: String = PromptBudget.VERSION,
    val budgetOverflows: List<String> = emptyList(),
)

/** Fixed hard token budgets for the prompt layers. One token is estimated as four characters. */
object PromptBudget {
    const val VERSION = "phase4-15min-2026-12-27.1"
    const val RULES_TOKENS = 560
    const val MOMENT_TOKENS = 300
    const val PERCEPTION_TOKENS = 600
    const val EVENTS_TOKENS = 760
    const val JOURNAL_TOKENS = 760
    const val TOTAL_TOKENS = 3000
    const val CHARS_PER_TOKEN = 4

    fun estimate(text: String): Int =
        if (text.isEmpty()) 0 else (text.length + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN
}

/**
 * Token limits for one prompt build. Tests use tiny limits to prove the drop priority. The
 * defaults are the production budgets in [PromptBudget].
 */
data class PromptLimits(
    val rulesTokens: Int = PromptBudget.RULES_TOKENS,
    val momentTokens: Int = PromptBudget.MOMENT_TOKENS,
    val perceptionTokens: Int = PromptBudget.PERCEPTION_TOKENS,
    val eventsTokens: Int = PromptBudget.EVENTS_TOKENS,
    val journalTokens: Int = PromptBudget.JOURNAL_TOKENS,
    val totalTokens: Int = PromptBudget.TOTAL_TOKENS,
)

/**
 * Builds each round's resident prompt fresh from capped layers:
 * 1. rules (mandatory),
 * 2. NOW: threshold alerts, current activity, last action result (mandatory),
 * 3. WHAT YOU PERCEIVE: only an info-call result in this turn, or current perception/body for a
 *    compression round (mandatory when present; absent from a base action prompt),
 * 4. SINCE YOU LAST REMEMBERED: detailed actions, results, weather, and body changes since the
 *    last compression, at most 24 turns (optional, oldest lines shed first),
 * 5. OWN JOURNAL: her own entries, whole, chronological oldest to newest; newest entries are
 *    always kept, older entries enter by mechanical recency and place relevance (optional,
 *    older entries shed first).
 *
 * The base action prompt carries no surroundings, sun, weather, inventory, or body list. Those
 * come only from look_around, check_body, and check_pack results, or in the compression prompt.
 * Chain of thought is never an input. No summary, goal, importance ranking, loop flag, or
 * observer warning enters the prompt. Internal times and day numbers never appear.
 */
object ResidentPrompts {
    const val CALL_TOOL_LINE = "Call exactly one tool now."
    const val ACTION_QUESTION = PromptComposer.MORNING_QUESTION
    const val JOURNAL_QUESTION = PromptComposer.EVENING_QUESTION
    const val JOURNAL_HEADER = PromptComposer.JOURNAL_HEADER
    const val RULES_HEADER = "HOW THINGS WORK"
    const val MOMENT_HEADER = "NOW"
    const val PERCEPTION_HEADER = "WHAT YOU PERCEIVE"
    const val EVENTS_HEADER = "SINCE YOU LAST REMEMBERED"

    /** Convenience: prompt text only. */
    fun build(
        state: WorldState,
        ownJournal: List<JournalEntry>,
        turnKind: TurnKind,
        history: List<PromptHistoryEntry> = emptyList(),
        perceptionLines: List<String>? = null,
    ): String = buildLayered(state, ownJournal, turnKind, history, perceptionLines = perceptionLines).text

    fun buildLayered(
        state: WorldState,
        ownJournal: List<JournalEntry>,
        turnKind: TurnKind,
        history: List<PromptHistoryEntry> = emptyList(),
        limits: PromptLimits = PromptLimits(),
        perceptionLines: List<String>? = null,
    ): PromptBuild {
        val map = WorldRules.mapOf(state)
        val overflows = ArrayList<String>()
        val rulesText = mandatoryLayer(
            RULES_HEADER,
            ruleLines(state, turnKind),
            limits.rulesTokens,
            "rules",
            overflows,
        )
        val momentText = mandatoryLayer(
            MOMENT_HEADER,
            momentLines(state, history),
            limits.momentTokens,
            "moment",
            overflows,
        )

        val perceived = when {
            turnKind == TurnKind.JOURNAL -> perceptionLines ?: WorldRules.perceptionAndBodyLines(state, map)
            perceptionLines != null && perceptionLines.isNotEmpty() -> perceptionLines
            else -> emptyList()
        }
        val perceptionText = if (perceived.isEmpty()) {
            ""
        } else {
            mandatoryLayer(
                PERCEPTION_HEADER,
                perceived.flatMap { it.lines() }.filter { it.isNotBlank() },
                limits.perceptionTokens,
                "perception",
                overflows,
            )
        }

        val eventLines = eventsLines(state, history)
        var eventsKept = fitOptionalLines(EVENTS_HEADER, eventLines, limits.eventsTokens)
        val journalResult = selectJournal(state, ownJournal, map, limits.journalTokens, overflows)
        val journalKept = ArrayList(journalResult.entries)

        fun eventsLayer(): String =
            if (eventsKept.isEmpty()) "" else (listOf(EVENTS_HEADER) + eventsKept).joinToString("\n")

        fun journalLayer(): String = renderJournal(journalKept)

        fun layers(): LinkedHashMap<String, String> {
            val result = LinkedHashMap<String, String>()
            result["rules"] = rulesText
            result["moment"] = momentText
            result["perception"] = perceptionText
            result["events"] = eventsLayer()
            result["journal"] = journalLayer()
            return result
        }

        fun compose(layerMap: Map<String, String>): String = buildString {
            for ((_, layer) in layerMap) {
                if (layer.isBlank()) continue
                appendLine(layer)
                appendLine()
            }
            if (turnKind == TurnKind.JOURNAL) {
                append(JOURNAL_QUESTION)
            } else {
                append(ACTION_QUESTION)
            }
            appendLine()
            append(CALL_TOOL_LINE)
        }

        var builtLayers = layers()
        var text = compose(builtLayers)
        // Total budget: shed older (non-newest) journal entries first, then older event lines,
        // then newest journal entries only as a last resort. Mandatory layers stay whole.
        while (PromptBudget.estimate(text) > limits.totalTokens) {
            if (journalKept.size > journalResult.alwaysCount) {
                journalKept.removeAt(0)
            } else if (eventsKept.isNotEmpty()) {
                eventsKept = eventsKept.drop(1)
            } else if (journalKept.isNotEmpty()) {
                journalKept.removeAt(0)
            } else {
                overflows += "total prompt needs ${PromptBudget.estimate(text)} tokens, over its " +
                    "${limits.totalTokens} budget; mandatory layers kept whole"
                break
            }
            builtLayers = layers()
            text = compose(builtLayers)
        }

        val layerTokens = LinkedHashMap<String, Int>()
        for ((key, value) in builtLayers) layerTokens[key] = PromptBudget.estimate(value)
        return PromptBuild(
            text = text,
            layerTokens = layerTokens,
            totalTokens = PromptBudget.estimate(text),
            version = PromptBudget.VERSION,
            budgetOverflows = overflows.toList(),
        )
    }

    /** Rules trimmed to what applies to this turn. Descriptive facts only, no clock numbers. */
    private fun ruleLines(state: WorldState, turnKind: TurnKind): List<String> {
        val toggles = state.config.body
        val body = state.body
        val rules = ArrayList<String>()
        if (turnKind == TurnKind.ACTION) {
            if (toggles.energyEnabled) {
                rules += "Energy drains slowly while awake and faster with effort. At zero energy, walking, taking, and eating fail."
                rules += "Rest restores little. A nap restores a little. A long sleep restores more when warm, dry, and sheltered."
            } else {
                rules += "Energy does not change here."
            }
            if (toggles.hungerEnabled) {
                rules += "Hunger grows while you are awake. Eating berries eases it."
            } else {
                rules += "Hunger stays fixed here."
            }
            rules += "Rain makes walking and taking harder. Cold and wet make sleep less restful. Home is a dry shelter. Exposed cold or wet sleep can hurt your health, never below ${body.healthFloor}."
            rules += "You may look around, check your body, or check your pack once before you act. These take no time."
            rules += "Calling the same verb again continues an activity. Any other action ends it."
        }
        rules += "Other residents cannot read your journal. You can read only your own journal."
        return rules
    }

    /** NOW: alerts, current activity, and last action result. No ambient perception. */
    private fun momentLines(state: WorldState, history: List<PromptHistoryEntry>): List<String> {
        val lines = ArrayList<String>()
        for (alert in state.resident.pendingAlerts) {
            if (alert.isNotBlank()) lines += "- $alert"
        }
        val activity = WorldRules.activityLine(state) ?: "You are not in the middle of anything."
        lines += "- $activity"
        val last = history
            .filter { it.kind == TurnKind.ACTION && it.slot <= state.slot && it.result.isNotBlank() }
            .sortedWith(compareBy({ it.slot }, { it.day }, { it.hour }))
            .lastOrNull()
        val lastText = if (last == null) "(none)" else cleanLine(last.result, 180)
        lines += "- Last result: $lastText"
        return lines
    }

    /**
     * Events since the last compression: actions and results, weather changes, body changes,
     * and collapse/wake facts. No timestamps or day numbers. At most [eventMaxTurns] action turns.
     */
    private fun eventsLines(state: WorldState, history: List<PromptHistoryEntry>): List<String> {
        val lastCompression = state.resident.lastCompressionSlot
        val maxTurns = state.body.eventMaxTurns.coerceAtLeast(1)
        val actions = history
            .filter { it.kind == TurnKind.ACTION && it.slot > lastCompression && it.slot <= state.slot }
            .sortedWith(compareBy({ it.slot }, { it.day }, { it.hour }))
            .takeLast(maxTurns)
        val events = ArrayList<Triple<Long, String, Int>>() // slot, text, priority
        for (entry in actions) {
            val text = cleanLine(entry.result.ifBlank { entry.action }, 180)
            if (text.isNotBlank()) events += Triple(entry.slot, text, 0)
        }

        // Seeded weather changes since the last compression (no clock labels).
        val startSlot = max(lastCompression + 1, 0)
        val rangeStart = if (state.slot - startSlot > WorldClock.TURNS_PER_DAY * 2) {
            state.slot - WorldClock.TURNS_PER_DAY * 2 + 1
        } else {
            startSlot
        }
        var s = rangeStart
        while (s <= state.slot) {
            if (s > 0L) {
                val weather = WorldWeather.weatherFor(state.seed, s)
                if (weather != WorldWeather.weatherFor(state.seed, s - 1)) {
                    events += Triple(s, "The weather changed to ${state.config.phenomena.labelFor(weather)}.", 1)
                }
            }
            s += 1L
        }

        // Body sensation changes from snapshots in that window.
        val snapshots = ArrayList<Pair<Long, Triple<Int, Int, Int>>>()
        val firstIncludedSlot = actions.firstOrNull()?.slot ?: state.slot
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
                        events += Triple(max(slot, firstIncludedSlot), line, 2)
                    }
                }
            }
            previousBody = currentBody
        }

        // Collapse and collapse-wake facts from public events, transformed to resident words.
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
        return ordered.map { (_, text, _) -> "- ${cleanLine(text, 180)}" }
    }

    private fun bodyOnlyLines(energy: Int, hunger: Int, health: Int, state: WorldState): List<String> {
        val body: BodyRuleConfig = state.body
        val lines = ArrayList<String>()
        if (state.config.body.energyEnabled) lines += BodySensations.energyLine(energy, body, true).orEmpty()
        if (state.config.body.hungerEnabled) lines += BodySensations.hungerLine(hunger, body, true).orEmpty()
        lines += BodySensations.healthLine(health, body)
        return lines
    }

    /** Own journal entries in chronological order, oldest first. Other residents never enter. */
    private fun chronologicalOwnJournal(state: WorldState, ownJournal: List<JournalEntry>): List<JournalEntry> =
        ownJournal
            .filter { it.worldId == state.worldId && it.residentId == state.resident.id }
            .sortedWith(compareBy({ it.slot }, { it.day }, { it.id }))

    private data class JournalSelection(val entries: List<JournalEntry>, val alwaysCount: Int)

    /**
     * Mechanical journal retrieval: newest [BodyRuleConfig.journalAlwaysEntries] entries are
     * always kept; older entries enter by place relevance (same place or within sight) then
     * recency, while whole entries fit the journal budget. Output stays chronological.
     * No engine summary, importance ranking, or goal extraction.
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
        if (alwaysCount == entries.size) {
            return JournalSelection(recent, alwaysCount)
        }
        val currentPlace = PlaceText.placeForJournal(state, map)
        val radius = state.body.sightRadius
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
            if (withinBudget(trial)) {
                kept += candidate
            }
        }
        return JournalSelection(
            kept.sortedWith(compareBy({ it.slot }, { it.day }, { it.id })),
            alwaysCount,
        )
    }

    /** Journal layer: header plus whole entries oldest to newest, or "(none)". No day numbers. */
    private fun renderJournal(entries: List<JournalEntry>): String {
        val builder = StringBuilder(JOURNAL_HEADER)
        if (entries.isEmpty()) {
            builder.append("\n(none)")
            return builder.toString()
        }
        for (entry in entries) {
            val text = entry.text.replace('\n', ' ').replace('\r', ' ').trim()
            builder.append("\n- ").append(text)
        }
        return builder.toString()
    }

    /**
     * Mandatory layer: kept whole, never truncated. An over-budget mandatory layer is reported
     * in [overflows] so tests and the run log surface the bug instead of dropping content.
     */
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

    /**
     * Optional line layer: keep whole lines from newest to oldest until the token budget is full.
     * Older lines are shed first and no line is ever cut. An empty result omits the layer.
     */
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

    /** Whole-sentence line shortening for history lines, with no mid-sentence cut. */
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
        if (state.config.body.energyEnabled) stats += "Energy ${state.resident.energy}/100"
        if (state.config.body.hungerEnabled) stats += "Hunger ${state.resident.hunger}/100"
        stats += "Health ${state.resident.health}/100"
        return stats.joinToString(" | ")
    }

    /** Single-line plain-words perception summary for the observer card and the run log. */
    fun perceptionSummary(state: WorldState): String {
        val map = WorldRules.mapOf(state)
        val hour = WorldClock.hourOf(state.slot)
        val where = PlaceText.whereYouAre(state, map).joinToString(" ")
        val nearby = state.nodes
            .filter {
                val dx = it.x - state.resident.x
                val dy = it.y - state.resident.y
                dx * dx + dy * dy <= state.body.sightRadius * state.body.sightRadius
            }
            .sortedWith(compareBy({ max(abs(it.x - state.resident.x), abs(it.y - state.resident.y)) }, { it.id }))
            .take(7)
        val things = if (nearby.isEmpty()) {
            "none"
        } else {
            nearby.joinToString(", ") { node ->
                val dx = node.x - state.resident.x
                val dy = node.y - state.resident.y
                val distance = max(abs(dx), abs(dy))
                val whereWord = if (distance <= 1) "at your feet" else PlaceText.directionWord(dx, dy)
                "${node.kind.label} $whereWord (${node.id})"
            }
        }
        return "Time: ${WorldClock.clockLabel(state.slot)} (${WorldClock.periodLabel(hour)}) | " +
            "Weather: ${state.config.phenomena.labelFor(WorldWeather.weatherAt(state))} | " +
            "Place: $where | Visible: $things"
    }

    /**
     * System line for the text fallback format. Native tool calls use the plain prompt.
     * Names only the verbs offered this turn; nothing here enters the resident's world text.
     */
    fun textFormatSystemInstruction(verbs: List<String>): String = buildString {
        appendLine("Reply with exactly one line in this form:")
        appendLine("verb key=value key2=value2")
        appendLine("Available verbs: ${verbs.joinToString(", ")}")
        appendLine("- Use one verb from Available verbs.")
        appendLine("- Keys and values follow the verb, separated by single spaces.")
        appendLine("- Put a text value with spaces in double quotes.")
        appendLine("- Do not add an explanation, a list, or a second line.")
        appendLine("- If no verb fits, reply with one short sentence and do not write an action line.")
    }.trim()
}
