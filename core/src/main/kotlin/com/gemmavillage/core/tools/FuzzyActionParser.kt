package com.gemmavillage.core.tools

import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.CarryRules
import com.gemmavillage.core.world.EffectKind
import com.gemmavillage.core.world.ItemCatalog
import com.gemmavillage.core.world.NodeKind
import com.gemmavillage.core.world.PlacedKind
import com.gemmavillage.core.world.ThingResolver
import com.gemmavillage.core.world.Terrain
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.findItemId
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
        // follow
        "follow" to "follow",
        "following" to "follow",
        // give
        "give" to "give",
        "giving" to "give",
        "hand over" to "give",
        "hand" to "give",
        // write_journal
        "write journal" to "write_journal",
        "write in journal" to "write_journal",
        "write in my journal" to "write_journal",
        "write my journal" to "write_journal",
        "write a journal entry" to "write_journal",
    )

    private val NODE_ALIASES: Map<NodeKind, List<String>> = mapOf(
        NodeKind.BERRY_BUSH to listOf("berry bush", "berry bushes", "bushes", "bush", "berries", "berry"),
        NodeKind.DEAD_BRANCH to listOf("fallen stick", "fallen sticks", "stick", "sticks"),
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

    fun parse(text: String, state: WorldState, turnKind: TurnKind, strictTargets: Boolean = false): FuzzyParseResult {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return FuzzyParseResult(null, 0.0, "blank reply", target = null)
        if (turnKind == TurnKind.JOURNAL) {
            return FuzzyParseResult(
                action = null,
                confidence = 0.0,
                reason = "journal turns are plain text with no tool call",
            )
        }
        val lower = trimmed.lowercase(Locale.US)
        val allowed = V1Tools.offeredIn(state, TurnKind.ACTION)
        fun strictGate(result: FuzzyParseResult, vararg bridges: String?): FuzzyParseResult {
            if (!strictTargets) return result
            val action = result.action ?: return result
            for (bridge in bridges) {
                if (bridge != null && !strictBridgeOk(bridge)) {
                    return FuzzyParseResult(
                        null, 0.35,
                        "verb '${result.verb}' matched but target does not directly follow it",
                        result.verb, result.matchedText,
                    )
                }
            }
            val problem = strictTargetProblem(action, state)
            if (problem != null) {
                return FuzzyParseResult(
                    null, 0.35,
                    "verb '${result.verb}' matched but strict target rejected: $problem",
                    result.verb, result.matchedText,
                )
            }
            return result
        }
        if ("put_in_ground" in allowed) {
            val groundMatch = Regex("\\b(put|place|plant|bury|sow)(ing)?\\b.*\\b(in(to)? the ground|in ground|in soil|into soil)\\b")
                .find(lower)
            val groundVerb = Regex("\\b(put|place|plant|bury|sow)(ing)?\\b").find(lower)
            if (groundMatch != null && groundVerb != null &&
                (!strictTargets || strictIntroOk(lower.substring(0, groundVerb.range.first)))
            ) {
                val searchRegion = if (strictTargets) lower.substring(groundVerb.range.last + 1) else lower
                val item = findItemPhrase(searchRegion, state)
                if (item != null) {
                    val result = FuzzyParseResult(
                        ActionCall("put_in_ground", mapOf("item" to item.target)), 1.0,
                        "verb 'put_in_ground' matched ground placement; item='${item.target}'",
                        "put_in_ground", item.label, target = item.target,
                    )
                    val bridge = if (strictTargets) searchRegion.substring(0, item.start) else null
                    return strictGate(result, bridge)
                }
            }
        }
        val verbMatch = firstVerb(lower, allowed)
            ?: return FuzzyParseResult(null, 0.0, "no recognized verb found")
        if (strictTargets && !strictIntroOk(lower.substring(0, verbMatch.start))) {
            return FuzzyParseResult(
                null, 0.0, "action text does not start with the action",
                verbMatch.verb, verbMatch.phrase,
            )
        }
        val verb = verbMatch.verb
        val rest = lower.substring(verbMatch.end)
        return when (verb) {
            "check_body", "check_pack", "rest", "sleep", "do_nothing" ->
                FuzzyParseResult(ActionCall(verb, emptyMap()), 1.0, "verb '$verb' matched \"${verbMatch.phrase}\"", verb, verbMatch.phrase)

            "write_journal" ->
                FuzzyParseResult(
                    ActionCall("write_journal", mapOf("entry" to trimmed)), 1.0,
                    "verb 'write_journal' matched \"${verbMatch.phrase}\"",
                    verb, verbMatch.phrase,
                )

            "examine" -> {
                val thing = findThingPhrase(rest, state, strictTargets)
                val terrain = findTerrainPhrase(rest, state, strictTargets)
                val target = listOfNotNull(thing, terrain)
                    .minWithOrNull(compareBy<PhraseMatch> { it.start }.thenByDescending { it.end - it.start })
                    ?: return FuzzyParseResult(null, 0.35, "verb 'examine' matched \"${verbMatch.phrase}\" but no thing is named", verb, verbMatch.phrase)
                strictGate(
                    FuzzyParseResult(
                        ActionCall("examine", mapOf("target" to target.target)), 1.0,
                        "verb 'examine' matched \"${verbMatch.phrase}\"; target '${target.target}' matched \"${target.label}\"",
                        verb, verbMatch.phrase, target = target.target,
                    ),
                    rest.substring(0, target.start),
                )
            }

            "walk_to" -> {
                val place = findPlace(rest, state, strictTargets)
                    ?: return FuzzyParseResult(null, 0.35, "verb 'walk_to' matched \"${verbMatch.phrase}\" but no known place or thing is named", verb, verbMatch.phrase)
                strictGate(
                    FuzzyParseResult(
                        ActionCall("walk_to", mapOf("target" to place.target)), 1.0,
                        "verb 'walk_to' matched \"${verbMatch.phrase}\"; target '${place.target}' matched \"${place.label}\"",
                        verb, verbMatch.phrase, target = place.target,
                    ),
                    rest.substring(0, place.start),
                )
            }

            "follow" -> {
                val resident = findResidentPhrase(rest, state)
                    ?: return FuzzyParseResult(null, 0.35, "verb 'follow' matched \"${verbMatch.phrase}\" but no resident is named", verb, verbMatch.phrase)
                strictGate(
                    FuzzyParseResult(
                        ActionCall("follow", mapOf("target" to resident.target)), 1.0,
                        "verb 'follow' matched \"${verbMatch.phrase}\"; target '${resident.target}' matched \"${resident.label}\"",
                        verb, verbMatch.phrase, target = resident.target,
                    ),
                    rest.substring(0, resident.start),
                )
            }

            "give" -> {
                val item = findItemPhrase(rest, state)
                val resident = findResidentPhrase(rest, state)
                if (item == null || resident == null) {
                    return FuzzyParseResult(null, 0.35, "verb 'give' matched \"${verbMatch.phrase}\" but no carried item or resident is named", verb, verbMatch.phrase)
                }
                val count = extractCount(rest.substring(0, resident.start))
                val args = LinkedHashMap<String, String?>()
                args["item"] = item.target
                args["to"] = resident.target
                if (count != null) args["count"] = count.toString()
                strictGate(
                    FuzzyParseResult(
                        ActionCall("give", args), 1.0,
                        "verb 'give' matched \"${verbMatch.phrase}\"; item '${item.target}' to '${resident.target}'",
                        verb, verbMatch.phrase, target = item.target, count = count,
                    ),
                    rest.substring(0, item.start),
                )
            }

            "take" -> {
                val node = findThingPhrase(rest, state, strictTargets)
                    ?: return FuzzyParseResult(null, 0.35, "verb 'take' matched \"${verbMatch.phrase}\" but no thing is named", verb, verbMatch.phrase)
                val count = extractCount(rest)
                val args = LinkedHashMap<String, String?>()
                args["target"] = node.target
                if (count != null) args["count"] = count.toString()
                strictGate(
                    FuzzyParseResult(
                        ActionCall("take", args), 1.0,
                        "verb 'take' matched \"${verbMatch.phrase}\"; target '${node.target}' matched \"${node.label}\"" +
                            (if (count != null) "; count $count stated" else "; count default 1"),
                        verb, verbMatch.phrase, target = node.target, count = count,
                    ),
                    rest.substring(0, node.start),
                )
            }

            "eat" -> {
                val item = findItemPhrase(rest, state)
                    ?: return FuzzyParseResult(null, 0.35, "verb 'eat' matched \"${verbMatch.phrase}\" but no item is named", verb, verbMatch.phrase)
                strictGate(
                    FuzzyParseResult(
                        ActionCall("eat", mapOf("item" to item.target)), 1.0,
                        "verb 'eat' matched \"${verbMatch.phrase}\"; item '${item.target}' matched \"${item.label}\"",
                        verb, verbMatch.phrase, target = item.target,
                    ),
                    rest.substring(0, item.start),
                )
            }

            "combine" -> {
                val phrases = combinePhrases(rest, state).take(2)
                if (phrases.size < 2) {
                    return FuzzyParseResult(null, 0.35, "verb 'combine' matched \"${verbMatch.phrase}\" but fewer than two things are named", verb, verbMatch.phrase)
                }
                strictGate(
                    FuzzyParseResult(
                        ActionCall("combine", mapOf("a" to phrases[0].target, "b" to phrases[1].target)), 1.0,
                        "verb 'combine' matched \"${verbMatch.phrase}\"; a='${phrases[0].target}' b='${phrases[1].target}'",
                        verb, verbMatch.phrase, target = phrases[0].target,
                    ),
                    rest.substring(0, phrases[0].start),
                    rest.substring(phrases[0].end, phrases[1].start),
                )
            }

            "place" -> {
                val item = findItemPhrase(rest, state)
                    ?: return FuzzyParseResult(null, 0.35, "verb 'place' matched \"${verbMatch.phrase}\" but no carried item is named", verb, verbMatch.phrase)
                val ontoStart = Regex("\\bon(to)?\\b|\\bagainst\\b").find(rest)?.range?.last?.plus(1)
                val onto = if (ontoStart != null && ontoStart < rest.length) findThingPhrase(rest.substring(ontoStart), state, strictTargets)?.target else null
                val args = LinkedHashMap<String, String?>()
                args["item"] = item.target
                if (onto != null) args["onto"] = onto
                strictGate(
                    FuzzyParseResult(
                        ActionCall("place", args), 1.0,
                        "verb 'place' matched \"${verbMatch.phrase}\"; item='${item.target}'" + (if (onto != null) " onto='$onto'" else ""),
                        verb, verbMatch.phrase, target = item.target,
                    ),
                    rest.substring(0, item.start),
                )
            }

            "put_in_ground" -> {
                val item = findItemPhrase(rest, state)
                    ?: return FuzzyParseResult(null, 0.35, "verb 'put_in_ground' matched \"${verbMatch.phrase}\" but no carried item is named", verb, verbMatch.phrase)
                strictGate(
                    FuzzyParseResult(
                        ActionCall("put_in_ground", mapOf("item" to item.target)), 1.0,
                        "verb 'put_in_ground' matched \"${verbMatch.phrase}\"; item='${item.target}'",
                        verb, verbMatch.phrase, target = item.target,
                    ),
                    rest.substring(0, item.start),
                )
            }

            else -> FuzzyParseResult(null, 0.35, "verb '$verb' is not an action in this turn", verb, verbMatch.phrase)
        }
    }

    private val STRICT_INTRO = Regex(
        "^(?:(?:after that|i am going to|i'm going to|i would like to|i want to|i decide to|i choose to|i try to|i attempt to|i need to|i must|i should|i could|i can|i will|i'll|and|then|so|now|next|i)(?:[\\s,]+|$))*$",
    )
    private val STRICT_BRIDGE = Regex(
        "^(?:(?:the|a|an|some|my|your|this|that|at|to|toward|towards|from|of|off|on|onto|in|into|down|up|closely|over|near|beside|by|and|with|together|piece|pieces|bit|bits|handful|handfuls|zero|one|two|three|four|five|six|seven|eight|nine|ten|\\d+)(?:[\\s,]+|$))*$",
    )

    private fun normalizeStrict(raw: String): String =
        raw.trim().trim(',', ' ', '\t', '\n').lowercase(Locale.US).replace(Regex("\\s+"), " ").trim()

    private fun strictIntroOk(raw: String): Boolean {
        val clean = normalizeStrict(raw)
        return clean.isEmpty() || STRICT_INTRO.matches(clean)
    }

    private fun strictBridgeOk(raw: String): Boolean {
        val clean = normalizeStrict(raw)
        return clean.isEmpty() || STRICT_BRIDGE.matches(clean)
    }

    private fun strictTargetProblem(action: ActionCall, state: WorldState): String? = when (action.tool) {
        "walk_to" -> {
            val target = action.arguments["target"].orEmpty()
            if (ThingResolver.resolveWalk(state, target) == null) "place '$target' is not known" else null
        }
        "take" -> {
            val target = action.arguments["target"].orEmpty()
            if (ThingResolver.find(state, target, maxDistance = WorldGenerator.sightRadius(state)) == null) "thing '$target' is not in view" else null
        }
        "examine" -> {
            val target = action.arguments["target"].orEmpty()
            if (ThingResolver.examine(state, target) == null) "thing '$target' is not in view" else null
        }
        "eat" -> {
            val item = action.arguments["item"].orEmpty()
            if (!eatTargetAvailable(state, item)) "item '$item' is not held or within reach" else null
        }
        "place", "put_in_ground" -> {
            val item = action.arguments["item"].orEmpty()
            if (!isCarriedItem(state, item)) "item '$item' is not carried" else null
        }
        "follow" -> {
            val target = action.arguments["target"].orEmpty()
            if (WorldRules.resolveOtherResident(state, target) == null) "resident '$target' is not here" else null
        }
        "give" -> {
            val item = action.arguments["item"].orEmpty()
            val target = action.arguments["to"].orEmpty()
            when {
                !isCarriedItem(state, item) -> "item '$item' is not carried"
                WorldRules.resolveOtherResident(state, target) == null -> "resident '$target' is not here"
                else -> null
            }
        }
        "combine" -> {
            val a = action.arguments["a"].orEmpty()
            val b = action.arguments["b"].orEmpty()
            when {
                !combineOperandAvailable(state, a) -> "operand '$a' is not held or in reach"
                !combineOperandAvailable(state, b) -> "operand '$b' is not held or in reach"
                else -> null
            }
        }
        else -> null
    }

    private fun isCarriedItem(state: WorldState, raw: String): Boolean {
        val gen = state.config.generation
        val clean = ThingResolver.stripRelation(raw).trim().lowercase(Locale.US)
            .removePrefix("the ").removePrefix("a ").removePrefix("an ").trim()
        if (clean.isEmpty()) return false
        val requested = gen.findItemId(clean)?.let { ItemCatalog.normalizeId(it) }
        val ids = LinkedHashSet<String>()
        state.resident.hand?.takeIf { it.count > 0 }?.let { ids += ItemCatalog.normalizeId(it.itemId) }
        CarryRules.packStacks(state.resident).filter { it.count > 0 }.forEach { ids += ItemCatalog.normalizeId(it.itemId) }
        state.resident.inventory.filterValues { it > 0 }.keys.forEach { ids += ItemCatalog.normalizeId(it) }
        return ids.any { id ->
            if (requested != null && id == requested) return@any true
            val label = gen.itemLabel(id).lowercase(Locale.US)
            val aliases = ItemCatalog.aliasesFor(id, gen.itemLabel(id))
            clean == id || clean == id.replace('_', ' ') || clean == label ||
                clean in aliases || clean.replace('_', ' ') in aliases
        }
    }

    private fun eatTargetAvailable(state: WorldState, raw: String): Boolean {
        if (isCarriedItem(state, raw)) return true
        val gen = state.config.generation
        val norm = gen.findItemId(raw)?.let { ItemCatalog.normalizeId(it) } ?: ItemCatalog.normalizeId(raw)
        val reach = state.body.takeReachTiles
        val resident = state.resident
        fun distance(x: Int, y: Int): Int = max(abs(x - resident.x), abs(y - resident.y))
        val nodeOk = state.nodes.any { node ->
            node.amount > 0 && node.kind.takeable && distance(node.x, node.y) <= reach &&
                ItemCatalog.normalizeId(node.yieldItem) == norm
        }
        val placedOk = state.placed.any { placed ->
            (placed.kind == PlacedKind.GROUND_ITEM || placed.kind == PlacedKind.BURIED_ITEM) &&
                placed.count > 0 && distance(placed.x, placed.y) <= reach &&
                placed.itemId?.let { ItemCatalog.normalizeId(it) == norm } == true
        }
        return nodeOk || placedOk
    }

    private fun combineOperandAvailable(state: WorldState, raw: String): Boolean {
        if (isCarriedItem(state, raw)) return true
        val low = raw.lowercase(Locale.US)
        if (low in setOf("fire", "campfire")) {
            return state.placed.any { it.kind == PlacedKind.FIRE && it.burnRounds > 0 }
        }
        if (low in setOf("smoking fiber", "smoking twisted fiber")) {
            return state.placed.any { it.itemId == "twisted_fiber" && it.count > 0 } &&
                state.effects.any { it.kind == EffectKind.SMOKE && it.roundsLeft > 0 }
        }
        return ThingResolver.find(state, raw, maxDistance = WorldGenerator.sightRadius(state)) != null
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
    private fun thingPhrases(lower: String, state: WorldState, plainOnly: Boolean = false): List<PhraseMatch> {
        val candidates = ArrayList<PhraseMatch>()
        val gen = state.config.generation
        for (kind in NodeKind.entries) {
            val labels = NODE_ALIASES[kind].orEmpty() + gen.nodeLabel(kind)
            for (alias in labels.filter { it.isNotBlank() && (!plainOnly || '_' !in it) }.distinct()) {
                wordRegex(alias).findAll(lower).forEach { m ->
                    candidates += PhraseMatch(m.range.first, m.range.last + 1, gen.nodeLabel(kind), alias)
                }
            }
        }
        for (def in ItemCatalog.ALL) {
            val configured = gen.itemLabel(def.id)
            val labels = ItemCatalog.aliasesFor(def.id, configured) + configured
            for (alias in labels.filter { it.isNotBlank() && (!plainOnly || '_' !in it) }.distinct()) {
                wordRegex(alias).findAll(lower).forEach { m ->
                    candidates += PhraseMatch(m.range.first, m.range.last + 1, configured, alias)
                }
            }
        }
        if (!plainOnly) {
            for (node in state.nodes) {
                val idRegex = Regex("(?<![a-z0-9_])${Regex.escape(node.id.lowercase(Locale.US))}(?![a-z0-9_])")
                idRegex.findAll(lower).forEach { m ->
                    candidates += PhraseMatch(m.range.first, m.range.last + 1, gen.nodeLabel(node.kind), node.id)
                }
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

    private fun findThingPhrase(lower: String, state: WorldState, plainOnly: Boolean = false): PhraseMatch? {
        val all = thingPhrases(lower, state, plainOnly)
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

    private fun findResidentPhrase(lower: String, state: WorldState): PhraseMatch? {
        val candidates = ArrayList<PhraseMatch>()
        val aliases = listOf(
            "the other resident", "other resident", "another resident", "someone else",
            "the other person", "other person", "the other", "other", "someone",
        )
        for (alias in aliases) {
            wordRegex(alias).find(lower)?.let { m ->
                candidates += PhraseMatch(m.range.first, m.range.last + 1, alias, alias)
            }
        }
        for (resident in state.residents) {
            if (resident.name.isNotBlank()) {
                wordRegex(resident.name).find(lower)?.let { m ->
                    candidates += PhraseMatch(m.range.first, m.range.last + 1, resident.name, resident.name)
                }
            }
            if (resident.id.isNotBlank() && '_' in resident.id) {
                Regex("(?<![a-z0-9_])${Regex.escape(resident.id.lowercase(Locale.US))}(?![a-z0-9_])")
                    .find(lower)?.let { m ->
                        candidates += PhraseMatch(m.range.first, m.range.last + 1, resident.id, resident.id)
                    }
            }
        }
        return candidates.minWithOrNull(compareBy<PhraseMatch> { it.start }.thenByDescending { it.end - it.start })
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

    private fun findPlace(lower: String, state: WorldState, plainOnly: Boolean = false): PhraseMatch? {
        val candidates = ArrayList<PhraseMatch>()
        for (alias in SHELTER_ALIASES) {
            wordRegex(alias).find(lower)?.let { candidates += PhraseMatch(it.range.first, it.range.last + 1, "shelter", alias) }
        }
        for (direction in DIRECTIONS) {
            wordRegex(direction).find(lower)?.let { candidates += PhraseMatch(it.range.first, it.range.last + 1, direction, direction) }
        }
        findTerrainPhrase(lower, state, plainOnly)?.let { match -> candidates += match }
        findThingPhrase(lower, state, plainOnly)?.let { match -> candidates += match }
        return candidates.filter { it.label.isNotBlank() }
            .minWithOrNull(compareBy<PhraseMatch> { it.start }.thenByDescending { it.end - it.start })
    }

    private fun findTerrainPhrase(lower: String, state: WorldState, plainOnly: Boolean = false): PhraseMatch? {
        val candidates = ArrayList<PhraseMatch>()
        for (terrain in Terrain.entries) {
            for (alias in ThingResolver.terrainAliases(state, terrain)) {
                if (alias.isBlank() || (plainOnly && '_' in alias)) continue
                wordRegex(alias).find(lower)?.let { match ->
                    candidates += PhraseMatch(match.range.first, match.range.last + 1, alias, alias)
                }
            }
        }
        return candidates.minWithOrNull(compareBy<PhraseMatch> { it.start }.thenByDescending { it.end - it.start })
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
