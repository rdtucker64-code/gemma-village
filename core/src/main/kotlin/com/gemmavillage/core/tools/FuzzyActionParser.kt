package com.gemmavillage.core.tools

import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.ItemKind
import com.gemmavillage.core.world.NodeKind
import com.gemmavillage.core.world.PerceivedNode
import com.gemmavillage.core.world.ResourceNode
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.itemLabel
import com.gemmavillage.core.world.nodeLabel
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/** Result of reading one plain-text reply in fuzzy mode. */
data class FuzzyParseResult(
    val action: ActionCall?,
    val confidence: Double,
    val reason: String,
    val verb: String? = null,
    val matchedText: String? = null,
    val target: String? = null,
    val count: Int? = null,
) {
    val lowConfidence: Boolean get() = action == null

    /** One-line parse summary for the diagnostic attempt log. */
    fun logLine(): String =
        "parsedAction=${action?.tool ?: "(none)"} | verb=${verb ?: "(none)"} | matched=\"" +
            (matchedText ?: "(none)") + "\" | target=" + (target ?: "(none)") +
            " | count=" + (count?.toString() ?: "(default)") +
            " | confidence=" + String.format(Locale.US, "%.2f", confidence) +
            " | reason=" + reason
}

/**
 * Fuzzy-text action parser. Reads a reply written in plain words and returns the first
 * recognized verb with a target and count when the world knows them. It never changes state;
 * WorldRules validates and applies the returned call.
 *
 * - First recognized verb wins. Text after it stays in the saved reply as her thinking/text.
 * - On a journal turn, the whole reply text is the journal entry.
 * - No verb or a verb with no named known target gives a low-confidence result with no action,
 *   so the turn loop responds "Nothing happens." and counts it like a refusal for time.
 */
object FuzzyActionParser {
    /** Reported synonym table. Phrases are matched as whole words; the earliest match wins. */
    val SYNONYMS: List<Pair<String, String>> = listOf(
        // look_around
        "look around" to "look_around",
        "look about" to "look_around",
        "take a look" to "look_around",
        "have a look" to "look_around",
        "looking around" to "look_around",
        "look" to "look_around",
        "looking" to "look_around",
        "see" to "look_around",
        "seeing" to "look_around",
        "observe" to "look_around",
        "survey" to "look_around",
        "watch" to "look_around",
        "glance" to "look_around",
        "scan" to "look_around",
        "peer" to "look_around",
        // check_body
        "check body" to "check_body",
        "check my body" to "check_body",
        "check your body" to "check_body",
        "checking body" to "check_body",
        "checking my body" to "check_body",
        "check how i feel" to "check_body",
        "how do i feel" to "check_body",
        "check health" to "check_body",
        "check energy" to "check_body",
        "check hunger" to "check_body",
        "feel my body" to "check_body",
        "feel body" to "check_body",
        // check_pack
        "check pack" to "check_pack",
        "check my pack" to "check_pack",
        "check your pack" to "check_pack",
        "checking pack" to "check_pack",
        "checking my pack" to "check_pack",
        "check bag" to "check_pack",
        "check my bag" to "check_pack",
        "check inventory" to "check_pack",
        "check what i carry" to "check_pack",
        "check what is in my pack" to "check_pack",
        "look in my pack" to "check_pack",
        "look in my bag" to "check_pack",
        "look inside my pack" to "check_pack",
        "look inside my bag" to "check_pack",
        // walk_to
        "walk to" to "walk_to",
        "walk toward" to "walk_to",
        "walk towards" to "walk_to",
        "walking to" to "walk_to",
        "walking toward" to "walk_to",
        "walking towards" to "walk_to",
        "walking" to "walk_to",
        "walk" to "walk_to",
        "go to" to "walk_to",
        "going to" to "walk_to",
        "head to" to "walk_to",
        "head toward" to "walk_to",
        "move to" to "walk_to",
        "travel to" to "walk_to",
        "approach" to "walk_to",
        "going" to "walk_to",
        "go" to "walk_to",
        "head" to "walk_to",
        "move" to "walk_to",
        "travel" to "walk_to",
        // take
        "pick up" to "take",
        "picking up" to "take",
        "grab" to "take",
        "grabbing" to "take",
        "take" to "take",
        "taking" to "take",
        "pick" to "take",
        "picking" to "take",
        "pluck" to "take",
        "collect" to "take",
        "collecting" to "take",
        "snatch" to "take",
        // eat
        "take a bite" to "eat",
        "have a bite" to "eat",
        "eat" to "eat",
        "eating" to "eat",
        "bite" to "eat",
        "consume" to "eat",
        "nibble" to "eat",
        "munch" to "eat",
        // rest
        "take a rest" to "rest",
        "have a rest" to "rest",
        "sit down" to "rest",
        "sitting" to "rest",
        "rest" to "rest",
        "resting" to "rest",
        "sit" to "rest",
        // nap
        "take a nap" to "nap",
        "have a nap" to "nap",
        "short sleep" to "nap",
        "napping" to "nap",
        "nap" to "nap",
        "doze" to "nap",
        "snooze" to "nap",
        // sleep
        "go to sleep" to "sleep",
        "going to sleep" to "sleep",
        "lie down to sleep" to "sleep",
        "long rest" to "sleep",
        "go to bed" to "sleep",
        "sleeping" to "sleep",
        "sleep" to "sleep",
        // do_nothing
        "do nothing" to "do_nothing",
        "doing nothing" to "do_nothing",
        "stay still" to "do_nothing",
        "stand still" to "do_nothing",
        "stay put" to "do_nothing",
        "remain still" to "do_nothing",
        "sit still" to "do_nothing",
        "wait" to "do_nothing",
        "waiting" to "do_nothing",
        // write_journal (journal turns only)
        "write journal" to "write_journal",
        "write in journal" to "write_journal",
        "write my journal" to "write_journal",
        "write a journal entry" to "write_journal",
    )

    private val ACTION_VERBS: Set<String> = V1Tools.PHASE_5_ACTION_VERBS

    private val NODE_ALIASES: Map<NodeKind, List<String>> = mapOf(
        NodeKind.BERRY_BUSH to listOf("berry bush", "berry bushes", "bushes", "bush", "berries", "berry"),
        NodeKind.DEAD_BRANCH to listOf(
            "wood pile", "wood piles", "dead branch", "dead branches", "pile of wood",
            "pieces of wood", "piece of wood", "wood", "branches", "branch",
        ),
        NodeKind.FIBER_PLANT to listOf("fiber plant", "fiber plants", "fibre plant", "fibre plants", "fiber", "fibre"),
        NodeKind.LOOSE_STONE to listOf("loose stone", "loose stones", "stones", "stone", "rocks", "rock"),
    )

    private val ITEM_ALIASES: Map<ItemKind, List<String>> = mapOf(
        ItemKind.BERRIES to listOf("berries", "berry"),
        ItemKind.WOOD to listOf("pieces of wood", "piece of wood", "wood", "logs", "log"),
        ItemKind.FIBER to listOf("fiber", "fibre"),
        ItemKind.STONE to listOf("stones", "stone", "rocks", "rock"),
    )

    private val SHELTER_ALIASES: List<String> = listOf("dry shelter", "the shelter", "shelter", "my home", "home")

    private val NUMBER_WORDS: Map<String, Int> = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
    )

    private val NUMBER_TOKEN_REGEX = Regex("(?<![a-z0-9_])(\\d+|zero|one|two|three|four|five|six|seven|eight|nine|ten)(?![a-z0-9_])")

    private data class Synonym(val phrase: String, val verb: String, val regex: Regex) {
        val length: Int get() = phrase.length
    }

    private val compiledSynonyms: List<Synonym> = SYNONYMS.map { (phrase, verb) ->
        val body = phrase.trim().lowercase(Locale.US).split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) }
        Synonym(phrase, verb, Regex("(?<![a-z0-9_])$body(?![a-z0-9_])"))
    }

    private data class VerbMatch(val start: Int, val length: Int, val verb: String, val phrase: String)

    private data class PlaceMatch(val start: Int, val length: Int, val target: String, val label: String)

    fun parse(text: String, state: WorldState, turnKind: TurnKind): FuzzyParseResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            return FuzzyParseResult(null, 0.0, "blank reply", target = null)
        }
        if (turnKind == TurnKind.JOURNAL) {
            return FuzzyParseResult(
                action = ActionCall("write_journal", mapOf("entry" to trimmed)),
                confidence = 1.0,
                reason = "journal turn: the whole reply is the journal entry (${trimmed.length} chars)",
                verb = "write_journal",
                matchedText = null,
                target = null,
                count = null,
            )
        }
        val lower = trimmed.lowercase(Locale.US)
        val allowed = if (turnKind == TurnKind.ACTION) V1Tools.offeredIn(state, TurnKind.ACTION) else setOf("write_journal")
        val verbMatch = firstVerb(lower, allowed)
            ?: return FuzzyParseResult(null, 0.0, "no recognized verb found", verb = null, matchedText = null)
        val verb = verbMatch.verb
        return when (verb) {
            "look_around", "check_body", "check_pack", "rest", "nap", "sleep", "do_nothing" ->
                FuzzyParseResult(
                    action = ActionCall(verb, emptyMap()),
                    confidence = 1.0,
                    reason = "verb '$verb' matched \"${verbMatch.phrase}\"",
                    verb = verb,
                    matchedText = verbMatch.phrase,
                )

            "walk_to" -> {
                val place = findPlace(lower, state)
                    ?: return FuzzyParseResult(
                        null, 0.35,
                        "verb 'walk_to' matched \"${verbMatch.phrase}\" but no known place or thing is named",
                        verb = verb, matchedText = verbMatch.phrase,
                    )
                FuzzyParseResult(
                    action = ActionCall("walk_to", mapOf("target" to place.target)),
                    confidence = 1.0,
                    reason = "verb 'walk_to' matched \"${verbMatch.phrase}\"; target '${place.target}' matched \"${place.label}\"",
                    verb = verb,
                    matchedText = verbMatch.phrase,
                    target = place.target,
                )
            }

            "take" -> {
                val node = findNode(lower, state, preferReach = true)
                    ?: return FuzzyParseResult(
                        null, 0.35,
                        "verb 'take' matched \"${verbMatch.phrase}\" but no known thing is named",
                        verb = verb, matchedText = verbMatch.phrase,
                    )
                val count = extractCount(lower)
                val args = LinkedHashMap<String, String?>()
                args["target"] = node.target
                if (count != null) args["count"] = count.toString()
                FuzzyParseResult(
                    action = ActionCall("take", args),
                    confidence = 1.0,
                    reason = "verb 'take' matched \"${verbMatch.phrase}\"; target '${node.target}' matched \"${node.label}\"" +
                        (if (count != null) "; count $count stated" else "; count default 1"),
                    verb = verb,
                    matchedText = verbMatch.phrase,
                    target = node.target,
                    count = count,
                )
            }

            "eat" -> {
                val item = findItem(lower, state)
                    ?: return FuzzyParseResult(
                        null, 0.35,
                        "verb 'eat' matched \"${verbMatch.phrase}\" but no item is named",
                        verb = verb, matchedText = verbMatch.phrase,
                    )
                FuzzyParseResult(
                    action = ActionCall("eat", mapOf("item" to item.first)),
                    confidence = 1.0,
                    reason = "verb 'eat' matched \"${verbMatch.phrase}\"; item '${item.first}' matched \"${item.second}\"",
                    verb = verb,
                    matchedText = verbMatch.phrase,
                    target = item.first,
                )
            }

            else -> FuzzyParseResult(
                null, 0.35,
                "verb '$verb' is not an action in this turn",
                verb = verb, matchedText = verbMatch.phrase,
            )
        }
    }

    private fun firstVerb(lower: String, allowed: Set<String>): VerbMatch? {
        var best: VerbMatch? = null
        for (synonym in compiledSynonyms) {
            if (synonym.verb !in allowed) continue
            val match = synonym.regex.find(lower) ?: continue
            val candidate = VerbMatch(match.range.first, synonym.length, synonym.verb, synonym.phrase)
            val current = best
            if (current == null ||
                candidate.start < current.start ||
                (candidate.start == current.start && candidate.length > current.length)
            ) {
                best = candidate
            }
        }
        return best
    }

    private fun findPlace(lower: String, state: WorldState): PlaceMatch? {
        val candidates = ArrayList<PlaceMatch>()
        for (alias in SHELTER_ALIASES) {
            val match = wordRegex(alias).find(lower) ?: continue
            candidates += PlaceMatch(match.range.first, alias.length, "shelter", alias)
        }
        findNode(lower, state, preferReach = false)?.let { node ->
            candidates += PlaceMatch(node.start, node.length, node.target, node.label)
        }
        return candidates.minWithOrNull(compareBy<PlaceMatch> { it.start }.thenByDescending { it.length })
    }

    private data class NodeMatch(
        val start: Int,
        val length: Int,
        val target: String,
        val label: String,
        val explicit: Boolean = false,
    )

    private fun findNode(lower: String, state: WorldState, preferReach: Boolean): NodeMatch? {
        val candidates = ArrayList<NodeMatch>()
        // Explicit known ids in the reply, such as berry_bush_2.
        val knownIds = LinkedHashMap<String, String>()
        for (node in state.nodes) knownIds[node.id.lowercase(Locale.US)] = node.id
        for (node in state.resident.perception?.nodes.orEmpty()) knownIds[node.id.lowercase(Locale.US)] = node.id
        for ((lowerId, id) in knownIds) {
            val match = wordRegex(lowerId).find(lower) ?: continue
            candidates += NodeMatch(match.range.first, lowerId.length, id, lowerId, explicit = true)
        }
        // Unknown kind_N ids still resolve so WorldRules can refuse with a physics fact.
        val idRegex = Regex("(?<![a-z0-9_])(berry_bush|wood_pile|fiber_plant|loose_stone)_(\\d+)(?![a-z0-9_])")
        idRegex.findAll(lower).forEach { match ->
            val raw = match.value
            if (knownIds.containsKey(raw)) return@forEach
            candidates += NodeMatch(match.range.first, raw.length, raw, raw, explicit = true)
        }
        // Kind names, ids without an index, common short names, and any configured thing label.
        for ((kind, aliases) in NODE_ALIASES) {
            val configured = state.config.generation.nodeLabel(kind).lowercase(Locale.US).trim()
            for (alias in (aliases + configured).filter { it.isNotBlank() }.distinct()) {
                val match = wordRegex(alias).find(lower) ?: continue
                val after = lower.substring(match.range.last + 1)
                val indexMatch = Regex("^\\s*(?:number\\s+)?(\\d+|one|two|three|four|five|six|seven|eight|nine|ten)\\b").find(after)
                val index = indexMatch?.let { numberValue(it.groupValues[1]) }
                val target = if (index != null && index >= 1) {
                    "${kind.idPrefix}_$index"
                } else {
                    pickNodeId(state, kind, preferReach)
                }
                val resolved = target ?: continue
                candidates += NodeMatch(
                    match.range.first,
                    alias.length,
                    resolved,
                    alias,
                    explicit = index != null && index >= 1,
                )
            }
        }
        // An explicit id or numbered thing ("berry bush 2") wins over a plain kind word.
        val explicitCandidates = candidates.filter { it.explicit }
        val pool = if (explicitCandidates.isNotEmpty()) explicitCandidates else candidates
        return pool.minWithOrNull(compareBy<NodeMatch> { it.start }.thenByDescending { it.length })
    }

    private data class ItemMatch(val item: String, val label: String, val start: Int)

    private fun findItem(lower: String, state: WorldState): Pair<String, String>? {
        val matches = ArrayList<ItemMatch>()
        for ((kind, aliases) in ITEM_ALIASES) {
            val configured = state.config.generation.itemLabel(kind).lowercase(Locale.US).trim()
            for (alias in (aliases + configured).filter { it.isNotBlank() }.distinct()) {
                val match = wordRegex(alias).find(lower) ?: continue
                matches += ItemMatch(kind.id, alias, match.range.first)
            }
        }
        val best = matches.minWithOrNull(compareBy<ItemMatch> { it.start }.thenByDescending { it.label.length }) ?: return null
        return best.item to best.label
    }

    private fun pickNodeId(state: WorldState, kind: NodeKind, preferReach: Boolean): String? {
        val rx = state.resident.x
        val ry = state.resident.y
        fun distance(x: Int, y: Int): Int = max(abs(x - rx), abs(y - ry))
        val perceived = state.resident.perception?.nodes.orEmpty().filter { it.kind == kind }
        val perceivedSorted = perceived.sortedWith(
            compareBy<PerceivedNode> { if (preferReach && it.inReach) 0 else 1 }
                .thenBy { if (preferReach && it.amount <= 0) 1 else 0 }
                .thenBy { distance(it.x, it.y) }
                .thenBy { it.id },
        )
        perceivedSorted.firstOrNull()?.let { return it.id }
        val live = state.nodes.filter { it.kind == kind }
        val liveSorted = live.sortedWith(
            compareBy<ResourceNode> { if (it.amount <= 0) 1 else 0 }
                .thenBy { distance(it.x, it.y) }
                .thenBy { it.id },
        )
        return liveSorted.firstOrNull()?.id
    }

    private fun extractCount(lower: String): Int? {
        for (match in NUMBER_TOKEN_REGEX.findAll(lower)) {
            if (isNodeIndex(lower, match.range.first)) continue
            val value = numberValue(match.groupValues[1]) ?: continue
            if (value in 0..999) return value
        }
        return null
    }

    private fun isNodeIndex(lower: String, matchStart: Int): Boolean {
        val before = lower.substring(0, matchStart).trimEnd()
        return NODE_ALIASES.values.flatten().any { alias -> before.endsWith(alias) }
    }

    private fun numberValue(raw: String): Int? =
        raw.toIntOrNull() ?: NUMBER_WORDS[raw.lowercase(Locale.US)]

    private fun wordRegex(phrase: String): Regex {
        val body = phrase.trim().lowercase(Locale.US).split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) }
        return Regex("(?<![a-z0-9_])$body(?![a-z0-9_])")
    }
}
