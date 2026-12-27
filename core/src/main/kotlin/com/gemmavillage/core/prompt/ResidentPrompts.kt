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

/** Result of building one resident prompt: text, per-layer token counts, and prompt version. */
data class PromptBuild(
    val text: String,
    val layerTokens: Map<String, Int>,
    val totalTokens: Int,
    val version: String = PromptBudget.VERSION,
)

/** Fixed hard token budgets for the prompt layers. One token is estimated as four characters. */
object PromptBudget {
    const val VERSION = "phase1-layered-2026-12-26.1"
    const val RULES_TOKENS = 560
    const val BODY_TOKENS = 520
    const val RECENT_TOKENS = 400
    const val TODAY_TOKENS = 540
    const val JOURNAL_TOKENS = 440
    const val CHARS_PER_TOKEN = 4

    fun estimate(text: String): Int =
        if (text.isEmpty()) 0 else (text.length + CHARS_PER_TOKEN - 1) / CHARS_PER_TOKEN
}

/**
 * Builds each round's resident prompt fresh from five capped layers:
 * 1. fixed rules,
 * 2. current body sensations, carried inventory, place, nearby things in plain words,
 * 3. the last few hours in detail (action and world result lines only),
 * 4. today's events as a short mechanical list (actions, results, weather changes, body changes),
 * 5. the resident's own journal entries: the newest always, older ones by recency and place.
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
    ): PromptBuild {
        val map = WorldRules.mapOf(state)
        val layers = LinkedHashMap<String, String>()
        layers["rules"] = fitLayer(RULES_HEADER, ruleLines(state, turnKind), PromptBudget.RULES_TOKENS)
        layers["body"] = fitLayer(null, bodyLayerLines(state, map), PromptBudget.BODY_TOKENS)
        layers["recent"] = fitLayer("LAST FEW HOURS", recentLines(state, history), PromptBudget.RECENT_TOKENS, omitWhenEmpty = true)
        layers["today"] = fitLayer("EARLIER TODAY", todayLines(state, history), PromptBudget.TODAY_TOKENS, omitWhenEmpty = true)
        layers["journal"] = journalLayer(state, ownJournal, PromptBudget.JOURNAL_TOKENS)

        val text = buildString {
            for ((_, layer) in layers) {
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
        val layerTokens = LinkedHashMap<String, Int>()
        for ((key, value) in layers) layerTokens[key] = PromptBudget.estimate(value)
        return PromptBuild(
            text = text,
            layerTokens = layerTokens,
            totalTokens = PromptBudget.estimate(text),
            version = PromptBudget.VERSION,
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
        // Mechanical weather changes at each hour of today up to the current slot.
        var s = dayStartSlot
        while (s <= state.slot) {
            if (s > dayStartSlot) {
                val hour = WorldClock.hourOf(s)
                val previousHour = WorldClock.hourOf(s - 1)
                val weather = WorldClock.weatherFor(hour)
                if (weather != WorldClock.weatherFor(previousHour)) {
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

    /**
     * Own journal layer. The newest [BodyRuleConfig.journalAlwaysEntries] entries are always
     * included (truncated only to fit the hard cap). Older entries are chosen mechanically by
     * place distance and recency until the token budget is full.
     */
    private fun journalLayer(state: WorldState, ownJournal: List<JournalEntry>, budgetTokens: Int): String {
        val body = state.body
        val mine = ownJournal
            .filter { it.worldId == state.worldId && it.residentId == state.resident.id }
            .sortedWith(compareBy({ it.slot }, { it.day }, { it.id }))
        val builder = StringBuilder(JOURNAL_HEADER)
        if (mine.isEmpty()) {
            builder.append("\n(none)")
            return builder.toString()
        }
        val maxChars = budgetTokens * PromptBudget.CHARS_PER_TOKEN
        val recent = mine.takeLast(body.journalAlwaysEntries)
        val recentIds = recent.map { it.id }.toSet()
        val older = mine.filter { it.id !in recentIds }
        val currentSlot = state.slot
        val scoredOlder = older.sortedWith(
            compareBy(
                { entry ->
                    val distance = if (entry.x >= 0 && entry.y >= 0) {
                        max(abs(entry.x - state.resident.x), abs(entry.y - state.resident.y))
                    } else {
                        60
                    }
                    val ageSlots = max(0L, currentSlot - entry.slot)
                    val ageDays = (ageSlots / WorldClock.SLOTS_PER_DAY).toInt()
                    distance + ageDays * 6
                },
                { -it.slot },
            ),
        )
        var remaining = maxChars - builder.length
        for (entry in recent) {
            val prefix = "\n- Day ${entry.day}: "
            if (remaining <= prefix.length + 1) continue
            val room = remaining - prefix.length
            val text = if (entry.text.length <= room) entry.text else entry.text.take(room.coerceAtLeast(1))
            builder.append(prefix).append(text)
            remaining -= prefix.length + text.length
        }
        for (entry in scoredOlder) {
            val prefix = "\n- Day ${entry.day}: "
            if (remaining <= prefix.length + 12) break
            val room = remaining - prefix.length
            val text = if (entry.text.length <= room) entry.text else entry.text.take(room)
            builder.append(prefix).append(text)
            remaining -= prefix.length + text.length
        }
        val out = builder.toString()
        return if (PromptBudget.estimate(out) <= budgetTokens) out else truncateTokens(out, budgetTokens)
    }

    /** Builds a layer with a hard token cap. Drops oldest lines first, then truncates. */
    private fun fitLayer(header: String?, lines: List<String>, budgetTokens: Int, omitWhenEmpty: Boolean = false): String {
        val cleaned = lines.map { it.trimEnd() }.toMutableList()
        while (cleaned.isNotEmpty() && cleaned.last().isEmpty()) cleaned.removeAt(cleaned.size - 1)
        if (cleaned.isEmpty() && omitWhenEmpty) return ""
        val maxChars = budgetTokens * PromptBudget.CHARS_PER_TOKEN
        if (header == null) {
            val text = cleaned.joinToString("\n")
            return if (text.length <= maxChars) text else text.take(maxChars)
        }
        val body = ArrayList<String>()
        body += header
        body += if (cleaned.isEmpty()) listOf("(none)") else cleaned
        while (body.size > 2 && PromptBudget.estimate(body.joinToString("\n")) > budgetTokens) {
            // Keep the header; drop the oldest content line first.
            body.removeAt(1)
        }
        var text = body.joinToString("\n")
        if (text.length > maxChars) text = text.take(maxChars)
        return text
    }

    private fun truncateTokens(text: String, budgetTokens: Int): String {
        val maxChars = budgetTokens * PromptBudget.CHARS_PER_TOKEN
        return if (text.length <= maxChars) text else text.take(maxChars)
    }

    private fun cleanLine(text: String, maxChars: Int): String {
        val one = text.replace('\n', ' ').replace('\r', ' ').trim()
        return if (one.length <= maxChars) one else one.take(maxChars - 3).trimEnd() + "..."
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
            "Weather: ${state.config.phenomena.labelFor(WorldClock.weatherFor(hour))} | " +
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
