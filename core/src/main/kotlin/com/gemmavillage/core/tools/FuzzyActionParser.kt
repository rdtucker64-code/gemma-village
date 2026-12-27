package com.gemmavillage.core.tools

import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.ItemCatalog
import com.gemmavillage.core.world.NodeKind
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.itemLabel
import com.gemmavillage.core.world.nodeLabel
import java.util.Locale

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

    fun logLine(): String =
        "parsedAction=${action?.tool ?: "(none)"} | verb=${verb ?: "(none)"} | matched=\"" +
            (matchedText ?: "(none)") + "\" | target=" + (target ?: "(none)") +
            " | count=" + (count?.toString() ?: "(default)") +
            " | confidence=" + String.format(Locale.US, "%.2f", confidence) +
            " | reason=" + reason
}

/**
 * Fuzzy-text action parser. Reads a reply written in plain words and returns the first
 * recognized verb with a plain target and count when the world knows them. It never changes
 * state; WorldRules validates and applies the returned call.
 */
object FuzzyActionParser {
    val SYNONYMS: List<Pair<String, String>> = listOf(
        // look_around
        "look around" to "look_around",
        "look about" to "look_around",
        "take a look around" to "look_around",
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
        // examine
        "look at" to "examine",
        "look closely at" to "examine",
        "look closely" to "examine",
        "look over" to "examine",
        "examine" to "examine",
        "examining" to "examine",
        "inspect" to "examine",
        "inspecting" to "examine",
        "study" to "examine",
        "check closely" to "examine",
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
        // combine
        "combine" to "combine",
        "combining" to "combine",
        "put together" to "combine",
        "join" to "combine",
        "bind" to "combine",
        "tie together" to "combine",
        "lash together" to "combine",
        "strike together" to "combine",
        "strike" to "combine",
        "rub together" to "combine",
        "rub" to "combine",
        "cook" to "combine",
        "cooking" to "combine",
        "warm" to "combine",
        // put_in_ground
        "put in the ground" to "put_in_ground",
        "put in ground" to "put_in_ground",
        "put into the ground" to "put_in_ground",
        "place in the ground" to "put_in_ground",
        "bury in the ground" to "put_in_ground",
        "bury" to "put_in_ground",
        "plant seeds" to "put_in_ground",
        "plant the seeds" to "put_in_ground",
        "sow" to "put_in_ground",
        "plant" to "put_in_ground",
        // place
        "place" to "place",
        "placing" to "place",
        "put down" to "place",
        "putting down" to "place",
        "set down" to "place",
        "lay down" to "place",
        "lay" to "place",
        "put" to "place",
        "putting" to "place",
        "set" to "place",
        // rest
        "take a rest" to "rest",
        "have a rest" to "rest",
        "sit down" to "rest",
        "sitting" to "rest",
        "rest" to "rest",
        "resting" to "rest",
        "sit" to "rest",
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
        // write_journal
        "write journal" to "write_journal",
        "write in journal" to "write_journal",
        "write in my journal" to "write_journal",
        "write my journal" to "write_journal",
        "write a journal entry" to "write_journal",
    )

    private val NODE_ALIASES: Map<NodeKind, List<String>> = mapOf(
        NodeKind.BERRY_BUSH to listOf("berry bush", "berry bushes", "bushes", "bush", "berries", "berry"),
        NodeKind.DEAD_BRANCH to listOf(
            "wood pile", "wood piles", "dead branch", "dead branches", "pile of wood",
            "pieces of wood", "piece of wood", "wood", "branches", "branch", "fallen sticks",
        ),
        NodeKind.FIBER_PLANT to listOf("fiber plant", "fiber plants", "fibre plant", "fibre plants", "fiber", "fibre"),
        NodeKind.LOOSE_STONE to listOf("loose stone", "loose stones", "stone", "stones"),
        NodeKind.SEED_HEADS to listOf("seed heads", "seed head", "seeds", "seed"),
        NodeKind.ROCK to listOf("rock", "rocks", "stone", "stones"),
        NodeKind.FALLEN_LOG to listOf("fallen log", "fallen logs", "log", "logs"),
        NodeKind.BOULDER to listOf("boulder", "boulders", "large rock", "large stone"),
        NodeKind.STANDING_TREE to listOf("standing tree", "standing trees", "tree", "trees"),
    )

    private val SPECIAL_TARGETS: List<Pair<String, String>> = listOf(
        "broken bridge" to "broken bridge",
        "bridge" to "broken bridge",
        "stream" to "stream",
        "water" to "stream",
        "standing tree" to "standing tree",
        "tree" to "standing tree",
        "dry shelter" to "shelter",
        "shelter" to "shelter",
        "home" to "shelter",
        "boulder" to "boulder",
        "fire" to "fire",
        "campfire" to "fire",
        "platform" to "platform",
    )

    private val SHELTER_ALIASES: List<String> = listOf("dry shelter", "the shelter", "shelter", "my home", "home")
    private val DIRECTIONS: List<String> = listOf(
        "north-east", "north-west", "south-east", "south-west", "northeast", "northwest", "southeast", "southwest",
        "north", "south", "east", "west", "ne", "nw", "se", "sw", "n", "s", "e", "w",
    )
    private val LANDMARKS: List<String> = listOf(
        "broken bridge", "bridge", "stream", "water", "shore", "beach", "bank", "woods", "forest",
        "meadow", "clearing", "grass",
    )

    private val NUMBER_WORDS: Map<String, Int> = mapOf(
        "zero" to 0, "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5,
        "six" to 6, "seven" to 7, "eight" to 8, "nine" to 9, "ten" to 10,
    )
    private val NUMBER_TOKEN_REGEX = Regex("(?<![a-z0-9_])(\\d+|zero|one|two|three|four|five|six|seven|eight|nine|ten)(?![a-z0-9_])")

    private data class Synonym(val phrase: String, val verb: String, val regex: Regex) {
        val length: Int get() = phrase.length
    }

    private val compiledSynonyms: List<Synonym> = SYNONYMS.map { (phrase, verb) ->
        Synonym(phrase, verb, wordRegex(phrase))
    }

    private data class VerbMatch(val start: Int, val end: Int, val verb: String, val phrase: String)

    private data class PhraseMatch(val start: Int, val end: Int, val target: String, val label: String)

    fun parse(text: String, state: WorldState, turnKind: TurnKind): FuzzyParseResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return FuzzyParseResult(null, 0.0, "blank reply", target = null)
        if (turnKind == TurnKind.JOURNAL) {
            return FuzzyParseResult(
                action = ActionCall("write_journal", mapOf("entry" to trimmed)),
                confidence = 1.0,
                reason = "journal turn: the whole reply is the journal entry (${trimmed.length} chars)",
                verb = "write_journal",
            )
        }
        val lower = trimmed.lowercase(Locale.US)
        val allowed = V1Tools.offeredIn(state, TurnKind.ACTION)
        if ("put_in_ground" in allowed && Regex("\\b(put|place|plant|bury|sow)(ing)?\\b.*\\b(in(to)? the ground|in ground|in soil|into soil)\\b").containsMatchIn(lower)) {
            val item = findItemPhrase(lower, state)
            if (item != null) {
                return FuzzyParseResult(
                    ActionCall("put_in_ground", mapOf("item" to item.target)), 1.0,
                    "verb 'put_in_ground' matched ground placement; item='${item.target}'",
                    "put_in_ground", item.label, target = item.target,
                )
            }
        }
        val verbMatch = firstVerb(lower, allowed)
            ?: return FuzzyParseResult(null, 0.0, "no recognized verb found")
        val verb = verbMatch.verb
        val rest = lower.substring(verbMatch.end)
        return when (verb) {
            "look_around", "check_body", "check_pack", "rest", "sleep", "do_nothing" ->
                FuzzyParseResult(ActionCall(verb, emptyMap()), 1.0, "verb '$verb' matched \"${verbMatch.phrase}\"", verb, verbMatch.phrase)

            "write_journal" ->
                FuzzyParseResult(
                    ActionCall("write_journal", mapOf("entry" to trimmed)), 1.0,
                    "verb 'write_journal' matched \"${verbMatch.phrase}\"",
                    verb, verbMatch.phrase,
                )

            "examine" -> {
                val target = findThingPhrase(rest, state)
                    ?: return FuzzyParseResult(null, 0.35, "verb 'examine' matched \"${verbMatch.phrase}\" but no thing is named", verb, verbMatch.phrase)
                FuzzyParseResult(
                    ActionCall("examine", mapOf("target" to target.target)), 1.0,
                    "verb 'examine' matched \"${verbMatch.phrase}\"; target '${target.target}' matched \"${target.label}\"",
                    verb, verbMatch.phrase, target = target.target,
                )
            }

            "walk_to" -> {
                val place = findPlace(rest, state)
                    ?: return FuzzyParseResult(null, 0.35, "verb 'walk_to' matched \"${verbMatch.phrase}\" but no known place or thing is named", verb, verbMatch.phrase)
                FuzzyParseResult(
                    ActionCall("walk_to", mapOf("target" to place.target)), 1.0,
                    "verb 'walk_to' matched \"${verbMatch.phrase}\"; target '${place.target}' matched \"${place.label}\"",
                    verb, verbMatch.phrase, target = place.target,
                )
            }

            "take" -> {
                val node = findThingPhrase(rest, state)
                    ?: return FuzzyParseResult(null, 0.35, "verb 'take' matched \"${verbMatch.phrase}\" but no thing is named", verb, verbMatch.phrase)
                val count = extractCount(rest)
                val args = LinkedHashMap<String, String?>()
                args["target"] = node.target
                if (count != null) args["count"] = count.toString()
                FuzzyParseResult(
                    ActionCall("take", args), 1.0,
                    "verb 'take' matched \"${verbMatch.phrase}\"; target '${node.target}' matched \"${node.label}\"" +
                        (if (count != null) "; count $count stated" else "; count default 1"),
                    verb, verbMatch.phrase, target = node.target, count = count,
                )
            }

            "eat" -> {
                val item = findItemPhrase(rest, state)
                    ?: return FuzzyParseResult(null, 0.35, "verb 'eat' matched \"${verbMatch.phrase}\" but no item is named", verb, verbMatch.phrase)
                FuzzyParseResult(
                    ActionCall("eat", mapOf("item" to item.target)), 1.0,
                    "verb 'eat' matched \"${verbMatch.phrase}\"; item '${item.target}' matched \"${item.label}\"",
                    verb, verbMatch.phrase, target = item.target,
                )
            }

            "combine" -> {
                val phrases = combinePhrases(rest, state).take(2)
                if (phrases.size < 2) {
                    return FuzzyParseResult(null, 0.35, "verb 'combine' matched \"${verbMatch.phrase}\" but fewer than two things are named", verb, verbMatch.phrase)
                }
                FuzzyParseResult(
                    ActionCall("combine", mapOf("a" to phrases[0].target, "b" to phrases[1].target)), 1.0,
                    "verb 'combine' matched \"${verbMatch.phrase}\"; a='${phrases[0].target}' b='${phrases[1].target}'",
                    verb, verbMatch.phrase, target = phrases[0].target,
                )
            }

            "place" -> {
                val item = findItemPhrase(rest, state)
                    ?: return FuzzyParseResult(null, 0.35, "verb 'place' matched \"${verbMatch.phrase}\" but no carried item is named", verb, verbMatch.phrase)
                val ontoStart = Regex("\\bon(to)?\\b|\\bagainst\\b").find(rest)?.range?.last?.plus(1)
                val onto = if (ontoStart != null && ontoStart < rest.length) findThingPhrase(rest.substring(ontoStart), state)?.target else null
                val args = LinkedHashMap<String, String?>()
                args["item"] = item.target
                if (onto != null) args["onto"] = onto
                FuzzyParseResult(
                    ActionCall("place", args), 1.0,
                    "verb 'place' matched \"${verbMatch.phrase}\"; item='${item.target}'" + (if (onto != null) " onto='$onto'" else ""),
                    verb, verbMatch.phrase, target = item.target,
                )
            }

            "put_in_ground" -> {
                val item = findItemPhrase(lower, state)
                    ?: return FuzzyParseResult(null, 0.35, "verb 'put_in_ground' matched \"${verbMatch.phrase}\" but no carried item is named", verb, verbMatch.phrase)
                FuzzyParseResult(
                    ActionCall("put_in_ground", mapOf("item" to item.target)), 1.0,
                    "verb 'put_in_ground' matched \"${verbMatch.phrase}\"; item='${item.target}'",
                    verb, verbMatch.phrase, target = item.target,
                )
            }

            else -> FuzzyParseResult(null, 0.35, "verb '$verb' is not an action in this turn", verb, verbMatch.phrase)
        }
    }

    private fun firstVerb(lower: String, allowed: Set<String>): VerbMatch? {
        var best: VerbMatch? = null
        for (synonym in compiledSynonyms) {
            if (synonym.verb !in allowed) continue
            val match = synonym.regex.find(lower) ?: continue
            val candidate = VerbMatch(match.range.first, match.range.last + 1, synonym.verb, synonym.phrase)
            val current = best
            if (current == null ||
                candidate.start < current.start ||
                (candidate.start == current.start && candidate.phrase.length > current.phrase.length)
            ) {
                best = candidate
            }
        }
        return best
    }

    /** All plain thing phrases in [lower], earliest first, longest at equal start, non-overlapping. */
    private fun thingPhrases(lower: String, state: WorldState): List<PhraseMatch> {
        val candidates = ArrayList<PhraseMatch>()
        val gen = state.config.generation
        for (kind in NodeKind.entries) {
            val labels = NODE_ALIASES[kind].orEmpty() + gen.nodeLabel(kind)
            for (alias in labels.filter { it.isNotBlank() }.distinct()) {
                wordRegex(alias).findAll(lower).forEach { m ->
                    candidates += PhraseMatch(m.range.first, m.range.last + 1, gen.nodeLabel(kind), alias)
                }
            }
        }
        for (def in ItemCatalog.ALL) {
            val configured = gen.itemLabel(def.id)
            val labels = ItemCatalog.aliasesFor(def.id, configured) + configured
            for (alias in labels.filter { it.isNotBlank() }.distinct()) {
                wordRegex(alias).findAll(lower).forEach { m ->
                    candidates += PhraseMatch(m.range.first, m.range.last + 1, configured, alias)
                }
            }
        }
        for (node in state.nodes) {
            val idRegex = Regex("(?<![a-z0-9_])${Regex.escape(node.id.lowercase(Locale.US))}(?![a-z0-9_])")
            idRegex.findAll(lower).forEach { m ->
                candidates += PhraseMatch(m.range.first, m.range.last + 1, gen.nodeLabel(node.kind), node.id)
            }
        }
        for ((alias, target) in SPECIAL_TARGETS) {
            wordRegex(alias).findAll(lower).forEach { m ->
                candidates += PhraseMatch(m.range.first, m.range.last + 1, target, alias)
            }
        }
        val sorted = candidates.sortedWith(compareBy<PhraseMatch> { it.start }.thenByDescending { it.end - it.start })
        val chosen = ArrayList<PhraseMatch>()
        for (candidate in sorted) {
            if (chosen.any { candidate.start < it.end && it.start < candidate.end }) continue
            chosen += candidate
        }
        return chosen.sortedBy { it.start }
    }

    /** Combine operands: catalog things plus a bare fire name, longest phrase first, no duplicates. */
    private fun combinePhrases(lower: String, state: WorldState): List<PhraseMatch> {
        val candidates = ArrayList<PhraseMatch>()
        val gen = state.config.generation
        for (def in ItemCatalog.ALL) {
            val configured = gen.itemLabel(def.id)
            val labels = ItemCatalog.aliasesFor(def.id, configured) + configured
            for (alias in labels.filter { it.isNotBlank() }.distinct()) {
                wordRegex(alias).findAll(lower).forEach { m ->
                    candidates += PhraseMatch(m.range.first, m.range.last + 1, configured, alias)
                }
            }
        }
        for (alias in listOf("fire", "campfire", "smoking fiber", "smoking twisted fiber")) {
            wordRegex(alias).findAll(lower).forEach { m ->
                val target = if (alias == "campfire") "fire" else alias
                candidates += PhraseMatch(m.range.first, m.range.last + 1, target, alias)
            }
        }
        val sorted = candidates.sortedWith(compareBy<PhraseMatch> { it.start }.thenByDescending { it.end - it.start })
        val chosen = ArrayList<PhraseMatch>()
        for (candidate in sorted) {
            if (chosen.any { candidate.start < it.end && it.start < candidate.end }) continue
            chosen += candidate
        }
        return chosen.sortedBy { it.start }
    }

    private fun findThingPhrase(lower: String, state: WorldState): PhraseMatch? {
        val all = thingPhrases(lower, state)
        // Prefer a node/placed/special target over a carried item for take/examine/walk.
        val preferred = all.filter { match -> !isOnlyCarriedItem(match, state) }
        return (preferred.ifEmpty { all }).minWithOrNull(compareBy<PhraseMatch> { it.start }.thenByDescending { it.end - it.start })
    }

    private fun isOnlyCarriedItem(match: PhraseMatch, state: WorldState): Boolean {
        // Items that are not also node aliases are item-only names.
        val nodeLabels = NodeKind.entries.flatMap { kind ->
            (NODE_ALIASES[kind].orEmpty() + state.config.generation.nodeLabel(kind)).map { it.lowercase(Locale.US) }
        }
        return nodeLabels.none { it == match.label.lowercase(Locale.US) || match.label.lowercase(Locale.US).contains(it) }
    }

    private fun findItemPhrase(lower: String, state: WorldState): PhraseMatch? {
        val candidates = ArrayList<PhraseMatch>()
        val gen = state.config.generation
        for (def in ItemCatalog.ALL) {
            val configured = gen.itemLabel(def.id)
            val labels = ItemCatalog.aliasesFor(def.id, configured) + configured
            for (alias in labels.filter { it.isNotBlank() }.distinct()) {
                wordRegex(alias).findAll(lower).forEach { m ->
                    candidates += PhraseMatch(m.range.first, m.range.last + 1, def.id, alias)
                }
            }
        }
        val sorted = candidates.sortedWith(
            compareBy<PhraseMatch> { it.start }.thenByDescending { it.end - it.start }.thenBy { it.target.length },
        )
        return sorted.firstOrNull()
    }

    private fun findPlace(lower: String, state: WorldState): PhraseMatch? {
        val candidates = ArrayList<PhraseMatch>()
        for (alias in SHELTER_ALIASES) {
            wordRegex(alias).find(lower)?.let { candidates += PhraseMatch(it.range.first, it.range.last + 1, "shelter", alias) }
        }
        for (direction in DIRECTIONS) {
            wordRegex(direction).find(lower)?.let { candidates += PhraseMatch(it.range.first, it.range.last + 1, direction, direction) }
        }
        for (landmark in LANDMARKS) {
            wordRegex(landmark).find(lower)?.let { candidates += PhraseMatch(it.range.first, it.range.last + 1, landmark, landmark) }
        }
        findThingPhrase(lower, state)?.let { match -> candidates += match }
        return candidates.filter { it.label.isNotBlank() }
            .minWithOrNull(compareBy<PhraseMatch> { it.start }.thenByDescending { it.end - it.start })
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

    private fun numberValue(raw: String): Int? = raw.toIntOrNull() ?: NUMBER_WORDS[raw.lowercase(Locale.US)]

    private fun wordRegex(phrase: String): Regex {
        val body = phrase.trim().lowercase(Locale.US).split(Regex("\\s+")).joinToString("\\s+") { Regex.escape(it) }
        return Regex("(?<![a-z0-9_])$body(?![a-z0-9_])")
    }
}
