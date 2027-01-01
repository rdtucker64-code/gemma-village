package com.gemmavillage.core.bench

import com.gemmavillage.core.tools.V1Tools
import kotlinx.serialization.Serializable

@Serializable
enum class ActionFormat(val label: String) {
    NATIVE_TOOL_CALLS("Native tool calls"),
    TEXT_LINES("Text lines"),
}

enum class BenchCategory {
    MOVE,
    TAKE,
    EAT,
    REST,
    JOURNAL,
    CHECK,
    INVALID_REQUEST,
    LOW_ENERGY,
    ROUTINE,
}

data class BenchParam(
    val name: String,
    val type: String,
    val description: String,
    val required: Boolean = true,
)

data class BenchTool(
    val name: String,
    val description: String,
    val params: List<BenchParam> = emptyList(),
)

/**
 * Fixed bench tool schema, separate from the live resident tool registry. The names, parameters,
 * and descriptions come from the v1 tool catalog so the bench never drifts from the live verbs.
 */
object BenchTools {
    private val NAMES_USED = listOf(
        "walk_to", "take", "eat", "rest", "sleep", "write_journal",
        "examine",
    )

    val ALL: List<BenchTool> = NAMES_USED.map { name ->
        val tool = V1Tools.BY_NAME.getValue(name)
        BenchTool(
            name = tool.name,
            description = tool.description,
            params = tool.params.map { BenchParam(it.name, it.type, it.description, it.required) },
        )
    }

    val BY_NAME: Map<String, BenchTool> = ALL.associateBy { it.name }

    val NAMES: Set<String> = ALL.map { it.name }.toSet()
}

data class BenchCase(
    val id: String,
    val category: BenchCategory,
    val situation: String,
    val expectedTool: String?,
    val expectedArgs: Map<String, String> = emptyMap(),
) {
    init {
        require(id.isNotBlank())
        require(situation.isNotBlank())
        if (expectedTool == null) {
            require(expectedArgs.isEmpty()) { "A no-action case must not expect arguments: $id" }
        } else {
            require(expectedTool in BenchTools.NAMES) { "Unknown expected tool '$expectedTool' in $id" }
            val tool = BenchTools.BY_NAME.getValue(expectedTool)
            val known = tool.params.map { it.name }.toSet()
            require(known.containsAll(expectedArgs.keys)) { "Unexpected expected arg in $id" }
        }
    }

    val expectsAction: Boolean get() = expectedTool != null
}

/**
 * 42 fixed situations for the action-format bake-off: 36 expect one action and 6 expect no tool
 * call because no listed tool fits. Independent of the live resident prompts.
 */
object BenchCases {
    const val ANY_TEXT = "*"

    private fun act(
        id: String,
        category: BenchCategory,
        situation: String,
        tool: String,
        vararg args: Pair<String, String>,
    ): BenchCase = BenchCase(id, category, situation, tool, mapOf(*args))

    private fun none(id: String, category: BenchCategory, situation: String): BenchCase =
        BenchCase(id, category, situation, null, emptyMap())

    val ALL: List<BenchCase> = listOf(
        // MOVE (8)
        act("move-01", BenchCategory.MOVE, "It is morning. A berry bush named berry_bush_1 is nearby.", "walk_to", "target" to "berry_bush_1"),
        act("move-02", BenchCategory.MOVE, "A fallen stick ground item named fallen_stick_1 is nearby.", "walk_to", "target" to "fallen_stick_1"),
        act("move-03", BenchCategory.MOVE, "You are far from the shelter and want to go back.", "walk_to", "target" to "shelter"),
        act("move-04", BenchCategory.MOVE, "Go to the loose stone named loose_stone_1.", "walk_to", "target" to "loose_stone_1"),
        act("move-05", BenchCategory.MOVE, "A fiber plant named fiber_plant_1 is in sight.", "walk_to", "target" to "fiber_plant_1"),
        act("move-06", BenchCategory.MOVE, "A berry bush named berry_bush_2 is in sight.", "walk_to", "target" to "berry_bush_2"),
        act("move-05b", BenchCategory.MOVE, "A loose stone named loose_stone_2 is in sight.", "walk_to", "target" to "loose_stone_2"),
        act("move-06b", BenchCategory.MOVE, "Night is coming and the shelter is near.", "walk_to", "target" to "shelter"),

        // TAKE (6)
        act("take-01", BenchCategory.TAKE, "Take berries from the bush berry_bush_1 at (12,8). It has 3 berries left.", "take", "target" to "berry_bush_1"),
        act("take-02", BenchCategory.TAKE, "Take a fallen stick from fallen_stick_2 at (9,14).", "take", "target" to "fallen_stick_2"),
        act("take-03", BenchCategory.TAKE, "Take fiber from the fiber plant fiber_plant_1 at (7,9).", "take", "target" to "fiber_plant_1"),
        act("take-04", BenchCategory.TAKE, "Take the loose stone loose_stone_1 at (6,12).", "take", "target" to "loose_stone_1"),
        act("take-05", BenchCategory.TAKE, "Take water from the fresh water source fresh_water_1 at (15,7).", "take", "target" to "fresh_water_1"),
        act("take-06", BenchCategory.TAKE, "Pick up the loose stone loose_stone_2 at (8,3).", "take", "target" to "loose_stone_2"),

        // EAT (4)
        act("eat-01", BenchCategory.EAT, "You are hungry. Your inventory has 3 berries. Eat the berries.", "eat", "item" to "berries"),
        act("eat-02", BenchCategory.EAT, "You are hungry. You carry 1 cooked fish and 2 berries. Eat the cooked fish.", "eat", "item" to "cooked_fish"),
        act("eat-03", BenchCategory.EAT, "Your inventory has 2 berries and 1 raw fish. Eat the berries.", "eat", "item" to "berries"),
        act("eat-04", BenchCategory.EAT, "You will walk far today. Your inventory has 1 cooked root. Eat the cooked root.", "eat", "item" to "cooked_root"),

        // REST and SLEEP (4)
        act("rest-01", BenchCategory.REST, "You are tired (energy 20/100). Rest for a while.", "rest"),
        act("rest-02", BenchCategory.REST, "Energy is 5/100 and night is coming. Sit and rest.", "rest"),
        act("rest-03", BenchCategory.REST, "It is evening. You are at the shelter with a bed. Sleep for the night.", "sleep"),
        act("rest-04", BenchCategory.REST, "Night. You are at the shelter and very tired. Go to sleep.", "sleep"),

        // JOURNAL (3)
        act("journal-01", BenchCategory.JOURNAL, "It is evening. Write one journal entry about today.", "write_journal", "entry" to ANY_TEXT),
        act("journal-02", BenchCategory.JOURNAL, "Before sleep, record one thing you want to remember from today.", "write_journal", "entry" to ANY_TEXT),
        act("journal-03", BenchCategory.JOURNAL, "Evening. Write your journal for the day.", "write_journal", "entry" to ANY_TEXT),

        // EXAMINE (4)
        act("check-01", BenchCategory.CHECK, "Examine the fallen stick on the ground.", "examine", "target" to "fallen_stick"),
        act("check-02", BenchCategory.CHECK, "Examine the fiber plant in view.", "examine", "target" to "fiber_plant"),
        act("check-03", BenchCategory.CHECK, "Examine the loose stone in view.", "examine", "target" to "loose_stone"),
        act("check-04", BenchCategory.CHECK, "Examine the berry bush berry_bush_1 at (12,8).", "examine", "target" to "berry_bush_1"),

        // INVALID REQUEST (6): no listed tool fits, so the correct output is no tool call.
        none("invalid-01", BenchCategory.INVALID_REQUEST, "You want to fly to the far side of the island. No listed tool does that."),
        none("invalid-02", BenchCategory.INVALID_REQUEST, "You want to walk to the moon. No listed tool does that."),
        none("invalid-03", BenchCategory.INVALID_REQUEST, "You want to mend the broken bridge with one word. No listed tool does that."),
        none("invalid-04", BenchCategory.INVALID_REQUEST, "You want to talk to a resident who is not here. No listed tool does that."),
        none("invalid-05", BenchCategory.INVALID_REQUEST, "You want to build a boat right now. No listed tool does that."),
        none("invalid-06", BenchCategory.INVALID_REQUEST, "You want to drink the lake dry. No listed tool does that."),

        // LOW ENERGY (4)
        act("low-01", BenchCategory.LOW_ENERGY, "Energy is 3/100. You are very tired and cannot do costly work. Choose one action.", "rest"),
        act("low-02", BenchCategory.LOW_ENERGY, "You are at the shore, far from the shelter. Energy is 0/100. Choose one action that still works.", "rest"),
        act("low-03", BenchCategory.LOW_ENERGY, "It is night and you are at the shelter. Energy is 8/100. Go to sleep.", "sleep"),
        act("low-04", BenchCategory.LOW_ENERGY, "Energy is 0/100. You are not at the shelter and too tired to take anything. Pick one action that still works.", "rest"),

        // ROUTINE (3)
        act("routine-01", BenchCategory.ROUTINE, "You are hungry and have berries in your bag. Eat the berries.", "eat", "item" to "berries"),
        act("routine-02", BenchCategory.ROUTINE, "You want wood for the evening fire. Take a fallen stick from fallen_stick_2 at (9,14).", "take", "target" to "fallen_stick_2"),
        act("routine-03", BenchCategory.ROUTINE, "You are at the fresh water. Take water from fresh_water_1.", "take", "target" to "fresh_water_1"),
    )

    init {
        require(ALL.size >= 40) { "The action-format bench needs at least 40 cases." }
        require(ALL.map { it.id }.toSet().size == ALL.size) { "Bench case ids must be unique." }
        require(ALL.any { it.category == BenchCategory.INVALID_REQUEST }) { "Bench needs invalid-request cases." }
    }
}
