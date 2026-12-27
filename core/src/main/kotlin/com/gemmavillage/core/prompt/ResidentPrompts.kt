package com.gemmavillage.core.prompt

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.world.Activity
import com.gemmavillage.core.world.BodySensations
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.PlaceText
import com.gemmavillage.core.world.ResourceNode
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldMap
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.WorldWeather
import java.util.Locale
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
 * so tests and logs surface it as a bug, never hidden by dropping perception or core rules.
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
    const val VERSION = "phase1-layered-2026-12-27.1"
    const val RULES_TOKENS = 560
    const val BODY_TOKENS = 520
    const val RECENT_TOKENS = 400
    const val TODAY_TOKENS = 540
    const val JOURNAL_TOKENS = 440
    const val TOTAL_TOKENS = 2600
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
    val bodyTokens: Int = PromptBudget.BODY_TOKENS,
    val recentTokens: Int = PromptBudget.RECENT_TOKENS,
    val todayTokens: Int = PromptBudget.TODAY_TOKENS,
    val journalTokens: Int = PromptBudget.JOURNAL_TOKENS,
    val totalTokens: Int = PromptBudget.TOTAL_TOKENS,
)

/**
 * Builds each round's resident prompt fresh from five capped layers:
 * 1. fixed rules (mandatory),
 * 2. current body sensations, carried inventory, place, nearby things in plain words (mandatory),
 * 3. the last few hours in detail (action and world result lines only),
 * 4. today's events as a short mechanical list (actions, results, weather changes, body changes),
 * 5. the resident's own journal entries, chronological oldest to newest.
 *
 * Truncation priority: rules and the body/perception/inventory layer are mandatory and are never
 * truncated first. When room is short, older journal entries are shed first, then earlier-today
 * detail, then recent-hours detail. Every layer is made of whole lines only: lines and journal
 * entries are dropped whole, never cut mid-sentence. If mandatory content alone exceeds its
 * budget, the prompt keeps it whole and reports an overflow for the log and tests.
 *
 * Chain of thought is never an input. No summary, goal, importance ranking, loop flag, or
 * observer warning enters the prompt. Internal ids appear only as tool argument names.
 */
object ResidentPrompts {
    const val CALL_TOOL_LINE = "Call exactly one tool now."
    const val ACTION_QUESTION = PromptComposer.MORNING_QUESTION
    const val JOURNAL_QUESTION = PromptComposer.EVENING_QUESTION
    const val JOURNAL_HEADER = PromptComposer.JOURNAL_HEADER
    const val RULES_HEADER = "HOW THINGS WORK"
    const val RECENT_HEADER = "LAST FEW HOURS"
    const val TODAY_HEADER = "EARLIER TODAY"

    /** Convenience: prompt text only. */
    fun build(
        state: WorldState,
        ownJournal: List<JournalEntry>,
        turnKind: TurnKind,
        history: List<PromptHistoryEntry> = emptyList(),
    ): String = buildLayered(state, ownJournal, turnKind, history).text

    fun buildLayered(
        state: WorldState,
        ownJournal: List<JournalEntry>,
        turnKind: TurnKind,
        history: List<PromptHistoryEntry> = emptyList(),
        limits: PromptLimits = PromptLimits(),
    ): PromptBuild {
        val map = WorldRules.mapOf(state)
        val overflows = ArrayList<String>()
        val rulesText = mandatoryLayer(RULES_HEADER, ruleLines(state, turnKind), limits.rulesTokens, "rules", overflows)
        val bodyText = mandatoryLayer(null, bodyLayerLines(state, map), limits.bodyTokens, "body", overflows)

        var recentKept = fitOptionalLines(RECENT_HEADER, recentLines(state, history), limits.recentTokens)
        var todayKept = fitOptionalLines(TODAY_HEADER, todayLines(state, history), limits.todayTokens)
        val journalKept = ArrayList(fitJournalSuffix(chronologicalOwnJournal(state, ownJournal), limits.journalTokens))

        fun recentLayer(): String =
            if (recentKept.isEmpty()) "" else (listOf(RECENT_HEADER) + recentKept).joinToString("\n")

        fun todayLayer(): String =
            if (todayKept.isEmpty()) "" else (listOf(TODAY_HEADER) + todayKept).joinToString("\n")

        fun layers(): LinkedHashMap<String, String> {
            val result = LinkedHashMap<String, String>()
            result["rules"] = rulesText
            result["body"] = bodyText
            result["recent"] = recentLayer()
            result["today"] = todayLayer()
            result["journal"] = renderJournal(journalKept)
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
        // Total budget: shed oldest journal entries first, then earlier-today lines, then recent
        // hours. Mandatory rules and body/perception are never shed.
        while (PromptBudget.estimate(text) > limits.totalTokens) {
            if (journalKept.isNotEmpty()) {
                journalKept.removeAt(0)
            } else if (todayKept.isNotEmpty()) {
                todayKept = todayKept.drop(1)
            } else if (recentKept.isNotEmpty()) {
                recentKept = recentKept.drop(1)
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

    /** Rules trimmed to what applies to this turn. Descriptive facts only. */
    private fun ruleLines(state: WorldState, turnKind: TurnKind): List<String> {
        val toggles = state.config.body
        val body = state.body
        val rules = ArrayList<String>()
        if (turnKind == TurnKind.ACTION) {
            if (toggles.energyEnabled) {
                rules += "Energy is spent on effort. At zero energy, walking, taking, and eating fail."
                rules += "Resting and sleeping always restore energy."
            } else {
                rules += "Energy does not change here."
            }
            if (toggles.hungerEnabled) {
                rules += "Hunger grows by ${body.hungerPerHour} each waking hour. Eating berries eases it."
            } else {
                rules += "Hunger stays fixed here."
            }
            rules += "Rain makes walking and taking harder. Rain and cold nights make sleep less restful."
            rules += "Home is a dry shelter. Sleeping at home keeps out the cold night. Sleeping outside on a cold night hurts your health, never below ${body.healthFloor}."
            val night = String.format(Locale.US, "%02d:00", body.nightSleepStartHour)
            val wake = String.format(Locale.US, "%02d:00", body.wakeHour)
            rules += "A sleep from $night on lasts until $wake. The journal is written when night sleep begins."
        }
        rules += "Other residents cannot read your journal. You can read only your own journal."
        return rules
    }

    /** Visible nodes in sight range, nearest first, capped. */
    private fun visibleNodes(state: WorldState, limit: Int = VISIBLE_LIMIT): List<ResourceNode> {
        val resident = state.resident
        val radius = state.body.sightRadius
        return state.nodes
            .filter {
                val dx = it.x - resident.x
                val dy = it.y - resident.y
                dx * dx + dy * dy <= radius * radius
            }
            .sortedWith(compareBy({ max(abs(it.x - resident.x), abs(it.y - resident.y)) }, { it.id }))
            .take(limit)
    }

    /** Body sensations, carried inventory, place, and nearby things. No numbers, no coordinates. */
    private fun bodyLayerLines(state: WorldState, map: WorldMap): List<String> {
        val hour = WorldClock.hourOf(state.slot)
        val lines = ArrayList<String>()
        lines += "BODY"
        lines += BodySensations.lines(state)
        lines += "IN YOUR PACK"
        lines += "You are carrying: ${WorldRules.inventorySummary(state)}."
        lines += "WHERE YOU ARE"
        lines += "${WorldClock.clockLabel(state.slot)} (${WorldClock.periodLabel(hour)}). Weather: ${PlaceText.weatherLabel(state)}."
        lines += PlaceText.whereYouAre(state, map)
        WorldRules.activityLine(state, map)?.let { lines += it }
        lines += "WHAT YOU SEE"
        val nearby = visibleNodes(state)
        if (nearby.isEmpty()) {
            lines += "- Nothing comes into view."
        } else {
            nearby.forEach { lines += "- ${PlaceText.nodeLine(state, it)}" }
        }
        return lines
    }

    /** Last few completed hours in detail: hour and one world result line each. */
    private fun recentLines(state: WorldState, history: List<PromptHistoryEntry>): List<String> {
        val actions = history
            .filter { it.kind == TurnKind.ACTION && it.slot <= state.slot }
            .sortedWith(compareBy({ it.slot }, { it.day }, { it.hour }))
            .takeLast(state.body.recentHoursShown)
        return actions.map { entry ->
            val text = cleanLine(entry.result.ifBlank { entry.action }, 132)
            "- ${hourLabel(entry.hour)} $text"
        }
    }

    /** Today's events as a short mechanical list: actions and results, weather, body changes. */
    private fun todayLines(state: WorldState, history: List<PromptHistoryEntry>): List<String> {
        val today = WorldClock.dayOf(state.slot)
        val dayStartSlot = WorldClock.slotOf(today, WorldClock.WAKE_HOUR)
        val events = ArrayList<Triple<Long, String, Int>>() // slot, text, priority
        val entries = history
            .filter { it.day == today && it.slot >= dayStartSlot && it.slot <= state.slot }
            .sortedWith(compareBy({ it.slot }, { it.kind.ordinal }))
        if (entries.isNotEmpty() || state.slot > dayStartSlot) {
            events += Triple(dayStartSlot, "The day began.", 0)
        }
        for (entry in entries) {
            if (entry.kind == TurnKind.JOURNAL) continue
            val text = cleanLine(entry.result.ifBlank { entry.action }, 120)
            if (text.isNotBlank()) events += Triple(entry.slot, text, 0)
        }
        // Mechanical weather changes at each hour of today up to the current slot, from the
        // same seeded weather source that drives perception, body effects, and public events.
        var s = dayStartSlot
        while (s <= state.slot) {
            if (s > 0L) {
                val weather = WorldWeather.weatherFor(state.seed, s)
                if (weather != WorldWeather.weatherFor(state.seed, s - 1)) {
                    events += Triple(s, "The weather changed to ${state.config.phenomena.labelFor(weather)}.", 0)
                }
            }
            s += 1L
        }
        // Mechanical body changes: a sensation line that differs from the previous snapshot.
        val snapshots = ArrayList<Pair<Long, Triple<Int, Int, Int>>>()
        for (entry in entries) {
            // Recovered crash turns have the call and result but no logged body numbers (-1).
            if (entry.kind == TurnKind.ACTION && entry.energy in 0..100 && entry.hunger in 0..100 && entry.health in 0..100) {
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
                        events += Triple(slot, line, 1)
                    }
                }
            }
            previousBody = currentBody
        }
        val ordered = events.sortedWith(compareBy({ it.first }, { it.third }))
        return ordered.map { (slot, text, _) -> "- ${hourLabel(WorldClock.hourOf(slot))} $text" }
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

    /**
     * Choose the newest whole journal entries that fit the journal token budget. Older entries are
     * shed first. Entries are never cut mid-entry; the result stays chronological oldest to newest.
     */
    private fun fitJournalSuffix(entries: List<JournalEntry>, budgetTokens: Int): List<JournalEntry> {
        if (entries.isEmpty()) return emptyList()
        val kept = ArrayDeque<JournalEntry>()
        for (i in entries.indices.reversed()) {
            kept.addFirst(entries[i])
            if (PromptBudget.estimate(renderJournal(kept.toList())) > budgetTokens) {
                kept.removeFirst()
                break
            }
        }
        return kept.toList()
    }

    /** Journal layer: header plus whole entries oldest to newest, or "(none)". */
    private fun renderJournal(entries: List<JournalEntry>): String {
        val builder = StringBuilder(JOURNAL_HEADER)
        if (entries.isEmpty()) {
            builder.append("\n(none)")
            return builder.toString()
        }
        for (entry in entries) {
            val text = entry.text.replace('\n', ' ').replace('\r', ' ').trim()
            builder.append("\n- Day ${entry.day}: ").append(text)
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

    private fun hourLabel(hour: Int): String = String.format(Locale.US, "%02d:00", hour)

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
        val nearby = visibleNodes(state)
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

    private const val VISIBLE_LIMIT = 7
}
