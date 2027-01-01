package com.gemmavillage.core.tools

import com.gemmavillage.core.world.CarryRules
import com.gemmavillage.core.world.ItemCatalog
import com.gemmavillage.core.world.ItemKind
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WORLD_SIZE
import com.gemmavillage.core.world.WorldState
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.math.abs
import kotlin.math.max

enum class ToolPhase(val number: Int) {
    PHASE_1(1),
    PHASE_4(4),
    PHASE_5(5),
    PHASE_6(6),
    PHASE_7(7),
    PHASE_8(8),
}

data class ToolParam(
    val name: String,
    val type: String,
    val description: String,
    val required: Boolean = true,
)

data class V1Tool(
    val name: String,
    val phase: ToolPhase,
    val description: String,
    val params: List<ToolParam> = emptyList(),
) {
    val usage: String
        get() = if (params.isEmpty()) name else name + " " + params.joinToString(" ") { "${it.name}=<${it.type}>" }

    fun param(name: String): ToolParam? = params.firstOrNull { it.name == name }
}

/**
 * The single source of truth for the v1 verb list, used by prompts, native tool schemas, the
 * text action parser, and validation. There are no goal, help, teach, drink, build, repair,
 * decorate, or purpose-specific verbs here.
 */
object V1Tools {
    val ALL: List<V1Tool> = listOf(
        // Phase 1
        V1Tool(
            "check_body",
            ToolPhase.PHASE_1,
            "Report what your body feels like. Describes only. Free unless repeated back-to-back.",
        ),
        V1Tool(
            "check_pack",
            ToolPhase.PHASE_1,
            "List carried items and their properties. Describes only. Free unless repeated back-to-back.",
        ),
        V1Tool(
            "walk_to",
            ToolPhase.PHASE_1,
            "Walk toward a known place by name. Moves a short way each call and costs effort.",
            listOf(
                ToolParam("target", "string", "A direction, a landmark, the small hole in the rocks, dry, or a plain thing name such as the berry bush."),
            ),
        ),
        V1Tool(
            "take",
            ToolPhase.PHASE_1,
            "Take from a thing you saw within reach. The thing decides what comes free.",
            listOf(
                ToolParam("target", "string", "Plain name of a thing within reach, such as the berry bush."),
                ToolParam("count", "integer", "How many to take. Default one.", required = false),
            ),
        ),
        V1Tool(
            "eat",
            ToolPhase.PHASE_1,
            "Try to eat one carried item. The item's properties decide the mild result.",
            listOf(ToolParam("item", "string", "Name of a carried item, such as berries.")),
        ),
        V1Tool(
            "rest",
            ToolPhase.PHASE_1,
            "Sit and rest a while. Restores a little energy. Works only when energy is low; when energy is high the body will not settle.",
        ),
        V1Tool(
            "sleep",
            ToolPhase.PHASE_1,
            "Sleep for a long rest until you wake. Restores energy. Works only when energy is low; when energy is high the body will not settle.",
        ),
        V1Tool(
            "do_nothing",
            ToolPhase.PHASE_1,
            "Stay still and let a while pass. Nothing happens.",
        ),
        V1Tool(
            "write_journal",
            ToolPhase.PHASE_1,
            "Write one journal entry: what happened, what you noticed, what you want to do next. Other residents cannot read your journal. Someone outside this place can.",
            listOf(ToolParam("entry", "string", "The journal text: what happened, what you noticed, what you want to do next.")),
        ),
        // Phase 4
        V1Tool(
            "examine",
            ToolPhase.PHASE_4,
            "Report the plain physical properties of one thing in view. Describes only. Free unless repeated back-to-back.",
            listOf(ToolParam("target", "string", "Plain name of a thing in view, such as the berry bush or the fallen stick.")),
        ),
        V1Tool(
            "read",
            ToolPhase.PHASE_4,
            "Read your own journal, a visible note, the notice board, or a book. Described content only.",
            listOf(ToolParam("target", "string", "own_journal, or the id of a note, book, or the notice board.")),
        ),
        V1Tool(
            "make_camp",
            ToolPhase.PHASE_4,
            "Set up a simple camp at the current tile.",
        ),
        V1Tool(
            "mark_place",
            ToolPhase.PHASE_4,
            "Give a personal name to a tile on your own map.",
            listOf(
                ToolParam("name", "string", "The place name."),
                ToolParam("x", "integer", "Tile x from 0 to 63."),
                ToolParam("y", "integer", "Tile y from 0 to 63."),
            ),
        ),
        V1Tool(
            "choose_name",
            ToolPhase.PHASE_4,
            "Set your own name. The name persists.",
            listOf(ToolParam("name", "string", "The name to use.")),
        ),
        // Phase 5
        V1Tool(
            "place",
            ToolPhase.PHASE_5,
            "Put a carried item on the ground here, or onto a reachable thing when relevant.",
            listOf(
                ToolParam("item", "string", "Plain name of a carried item."),
                ToolParam("onto", "string", "A reachable thing to put it onto, if any.", required = false),
            ),
        ),
        V1Tool(
            "put_in_ground",
            ToolPhase.PHASE_5,
            "Put a carried thing into the soil at your feet.",
            listOf(ToolParam("item", "string", "Plain name of a carried item.")),
        ),
        V1Tool(
            "combine",
            ToolPhase.PHASE_5,
            "Combine two things you carry or can reach; properties decide the result. Failure gives a plain physics fact.",
            listOf(
                ToolParam("a", "string", "First plain thing name."),
                ToolParam("b", "string", "Second plain thing name."),
            ),
        ),
        // Phase 6
        V1Tool(
            "talk_to",
            ToolPhase.PHASE_6,
            "Speak to another resident. Takes no time or energy; they accept or decline in their own turn.",
            listOf(
                ToolParam("target", "string", "Other resident id, name, or other resident."),
                ToolParam("text", "string", "What you say."),
            ),
        ),
        V1Tool(
            "follow",
            ToolPhase.PHASE_6,
            "Follow another resident. Each round you walk to stay near them until you stop or do another action.",
            listOf(ToolParam("target", "string", "Resident id, known name, or other resident.")),
        ),
        V1Tool(
            "accept",
            ToolPhase.PHASE_6,
            "Accept a pending talk request from another resident in your own turn.",
            listOf(
                ToolParam("from", "string", "Resident id or name. Optional when one request waits.", required = false),
                ToolParam("text", "string", "Optional words to say back.", required = false),
            ),
        ),
        V1Tool(
            "leave_note",
            ToolPhase.PHASE_6,
            "Leave a physical note at a board, a door, or a sign.",
            listOf(
                ToolParam("text", "string", "Note text."),
                ToolParam("at", "string", "Board, door, or sign id. Defaults to the nearest one at this tile.", required = false),
            ),
        ),
        V1Tool(
            "give",
            ToolPhase.PHASE_6,
            "Hand a carried item to another resident nearby. They receive it at once and notice it.",
            listOf(
                ToolParam("item", "string", "Carried item name from your pack or hand."),
                ToolParam("to", "string", "Resident id, known name, or other resident."),
                ToolParam("count", "integer", "How many. Default one.", required = false),
            ),
        ),
        V1Tool(
            "invite",
            ToolPhase.PHASE_6,
            "Ask a resident to come or join. It is a request until accepted.",
            listOf(
                ToolParam("to", "string", "Resident id."),
                ToolParam("text", "string", "What you ask."),
            ),
        ),
        V1Tool(
            "decline",
            ToolPhase.PHASE_6,
            "Decline a pending talk request from another resident in your own turn.",
            listOf(
                ToolParam("from", "string", "Resident id or name. Optional when one request waits.", required = false),
                ToolParam("text", "string", "Optional words to say back.", required = false),
            ),
        ),
        V1Tool(
            "share_journal",
            ToolPhase.PHASE_6,
            "Copy one own journal entry as a fixed snapshot to a named resident or the public board. The original stays private from other residents.",
            listOf(
                ToolParam("entry", "string", "Journal entry id or day."),
                ToolParam("to", "string", "Resident id or public."),
            ),
        ),
        // Phase 7
        V1Tool(
            "write_book",
            ToolPhase.PHASE_7,
            "Publish a book from your own knowledge. Journal text enters only through a public share_journal copy.",
            listOf(
                ToolParam("title", "string", "Book title."),
                ToolParam("text", "string", "Book text."),
            ),
        ),
        // Phase 8
        V1Tool(
            "name_animal",
            ToolPhase.PHASE_8,
            "Name the dog or another animal. The name persists.",
            listOf(
                ToolParam("animal", "string", "Animal id."),
                ToolParam("name", "string", "The name."),
            ),
        ),
        V1Tool(
            "compose",
            ToolPhase.PHASE_8,
            "Make a short melody that can play in the observer window.",
            listOf(ToolParam("melody", "string", "Short melody in note names, such as C4 D4 E4.")),
        ),
    )

    val NAMES: Set<String> = ALL.map { it.name }.toSet()
    val BY_NAME: Map<String, V1Tool> = ALL.associateBy { it.name }

    /** Information verbs: free unless repeated back-to-back. */
    val INFO_VERBS: Set<String> = setOf("check_body", "check_pack", "examine")

    /**
     * Stable action-turn verb set for the current phase. The offered list never depends on
     * situation: take/eat/walk_to are always present and refuse with physics when impossible.
     */
    val TALK_VERBS: Set<String> = setOf("talk_to", "accept", "decline")

    val PHASE_5_ACTION_VERBS: Set<String> = setOf(
        "check_body", "check_pack", "examine", "walk_to", "take", "eat", "combine",
        "place", "put_in_ground", "rest", "sleep", "do_nothing", "write_journal",
        "talk_to", "follow", "give", "accept", "decline",
    )

    /** Journal/compression turns are plain text and offer no tools. */
    val JOURNAL_VERBS: Set<String> = emptySet()

    /** Stable verb set for the current phase, including the journal verb. */
    val PHASE_5_STABLE_VERBS: Set<String> = PHASE_5_ACTION_VERBS + JOURNAL_VERBS

    /** Action verbs kept for body-rule internals but not offered to the model. */
    val LEGACY_INTERNAL_VERBS: Set<String> = emptySet()

    /** Verbs that act during a normal awake turn in the Phase 1 slice. */
    val PHASE_1_ACTION_VERBS: Set<String> = PHASE_5_ACTION_VERBS

    /** All Phase 1 verbs, including write_journal. */
    val PHASE_1_LIVE_VERBS: Set<String> = PHASE_5_STABLE_VERBS

    /** Free information verbs and body actions always offered in an action turn. */
    val PHASE_1_ALWAYS_OFFERED_ACTION_VERBS: Set<String> =
        setOf("check_body", "check_pack", "rest", "sleep", "do_nothing")

    /** Every verb offered in a Phase 1 action turn (stable, situation-free). */
    val PHASE_1_OFFERED_ACTION_VERBS: Set<String> = PHASE_5_ACTION_VERBS

    /** Verbs that fail at zero energy: the body will not do the work. */
    val EFFORT_VERBS: Set<String> = setOf("take", "combine", "place", "put_in_ground", "walk_to", "follow", "eat")

    /** Verbs that always work, even at zero energy. */
    val ALWAYS_WORK_VERBS: Set<String> = setOf(
        "rest", "sleep", "do_nothing", "talk_to", "give", "accept", "decline", "write_journal", "check_body", "check_pack", "examine",
    )

    /** Verbs excluded from v1. Adding any of them back needs a new ruling. */
    val EXCLUDED: Set<String> = setOf(
        "set_goal", "review_goals", "plan_tomorrow", "ask_for_help", "teach", "drink",
        "build", "repair", "decorate", "gather", "collect_water", "chop", "mine", "fish",
        "craft", "cook", "till", "plant", "water", "harvest", "save_seeds", "nap",
    )

    fun activeIn(turnKind: TurnKind): Set<String> =
        if (turnKind == TurnKind.JOURNAL) emptySet() else PHASE_5_ACTION_VERBS

    /** True when the last look saw a grabbable thing within take reach. Never reads live nodes. */
    fun hasGrabbableInReach(state: WorldState): Boolean {
        val perception = state.resident.perception ?: return false
        return perception.nodes.any { it.amount > 0 && it.inReach }
    }

    /** True when the pack holds at least one edible item (configured food rules). */
    fun hasEdibleCarried(state: WorldState): Boolean {
        val food = state.config.generation.food
        if (state.resident.inventory.any { (key, count) -> count > 0 && (food.isEdible(key) || food.isEdible(ItemCatalog.normalizeId(key))) }) return true
        return CarryRules.allStacks(state.resident).any { stack ->
            stack.count > 0 && (food.isEdible(stack.itemId) || food.isEdible(ItemCatalog.normalizeId(stack.itemId)))
        }
    }

    /**
     * Home is always known from habit. Other walk destinations come only from the last look,
     * never from live node positions.
     */
    fun hasWalkDestination(state: WorldState): Boolean {
        if (!state.isAtHome() && (state.homeY * WORLD_SIZE + state.homeX) in state.resident.known) return true
        return !state.resident.perception?.nodes.isNullOrEmpty()
    }

    /**
     * Verbs offered to the model. The current phase has a stable list: the same tools every
     * action turn, regardless of situation. Availability is physics, not steering.
     */
    fun offeredIn(state: WorldState, turnKind: TurnKind): Set<String> {
        if (turnKind == TurnKind.JOURNAL) return emptySet()
        val prompts = state.config.prompts.normalized()
        return prompts.effectiveActionVerbs().toSet()
    }

    /** Tools offered for this turn, in v1 catalog order. */
    fun offeredTools(state: WorldState, turnKind: TurnKind): List<V1Tool> {
        val offered = offeredIn(state, turnKind)
        return ALL.filter { it.name in offered }
    }

    /** OpenAPI-style tool description JSON for LiteRT-LM native tool calling. */
    fun schemaJson(tool: V1Tool): String = buildJsonObject {
        put("name", tool.name)
        put("description", tool.description)
        if (tool.params.isNotEmpty()) {
            putJsonObject("parameters") {
                put("type", "object")
                putJsonObject("properties") {
                    for (param in tool.params) {
                        putJsonObject(param.name) {
                            put("type", param.type)
                            put("description", param.description)
                        }
                    }
                }
                putJsonArray("required") {
                    for (param in tool.params) if (param.required) add(JsonPrimitive(param.name))
                }
            }
        }
    }.toString()

    /** Native tool schemas for exactly the tools offered in this turn. */
    fun schemaJsonFor(state: WorldState, turnKind: TurnKind): List<String> =
        offeredTools(state, turnKind).map { schemaJson(it) }
}
