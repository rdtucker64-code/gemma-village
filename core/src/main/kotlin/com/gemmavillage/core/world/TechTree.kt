package com.gemmavillage.core.world

/** An input slot in a recipe. A slot can be a carried item, a ground item, or a world target. */
data class InputSpec(
    val ids: Set<String> = emptySet(),
    val tag: String? = null,
    val nodeKinds: Set<NodeKind> = emptySet(),
    val placedKinds: Set<PlacedKind> = emptySet(),
    val smokingFiber: Boolean = false,
    val fire: Boolean = false,
    val shelter: Boolean = false,
    /** Tools stay in hand/pack/ground when the recipe completes. Ingredients are consumed. */
    val keep: Boolean = false,
)

data class RecipeResult(
    val items: List<ItemStack> = emptyList(),
    val placed: List<PlacedThing> = emptyList(),
    val effect: EffectKind? = null,
    val effectRounds: Int = 0,
    val growSeed: Boolean = false,
    val note: String = "",
)

data class RecipeDef(
    val id: String,
    val tier: Int,
    val inputs: List<InputSpec>,
    val condition: RecipeCondition = RecipeCondition.NONE,
    val result: RecipeResult,
    val defaultRounds: Int,
    val slipCheck: Boolean = false,
    val boulderTarget: Boolean = false,
    val treeTarget: Boolean = false,
    val fillsFire: Boolean = false,
    val burnsFuel: Boolean = false,
    val consumesEffectOperand: Boolean = false,
)

enum class RecipeCondition { NONE, FIBER_AT_SPOT, NO_FIBER_AT_SPOT, AT_SHELTER, FIRE_REACHABLE }

/**
 * One declarative recipe table for Phase 2B. The resolver owns matching, precedence, progress,
 * and all state changes. Default fire steps are 2-3 rounds: fire is hard to discover, not hard
 * to repeat. Striking tools and friction wood survive those steps.
 */
object TechTree {
    private fun item(id: String, keep: Boolean = false) = InputSpec(setOf(id), keep = keep)
    private fun family(tag: String, keep: Boolean = false) = InputSpec(tag = tag, keep = keep)
    private fun node(kind: NodeKind, keep: Boolean = true) = InputSpec(nodeKinds = setOf(kind), keep = keep)
    private val fire = InputSpec(fire = true, placedKinds = setOf(PlacedKind.FIRE), keep = true)
    private val shelter = InputSpec(shelter = true, keep = true)
    private val smokingFiber = InputSpec(smokingFiber = true, keep = false)
    private val placedFiber = InputSpec(setOf("twisted_fiber"), keep = false)

    val RECIPES: List<RecipeDef> = listOf(
        // L1: one round by default.
        RecipeDef("l1_stone_head_stick", 1, listOf(item("rock"), item("fallen_stick")), result = RecipeResult(items = listOf(ItemStack("stone_head_stick", 1))), defaultRounds = 1),
        RecipeDef("l1_sharp_stone", 1, listOf(item("rock"), InputSpec(setOf("rock", "sharp_stone"), tag = ItemCatalog.TAG_STONE)), result = RecipeResult(items = listOf(ItemStack("sharp_stone", 1))), defaultRounds = 1),
        RecipeDef("l1_twisted_fiber", 1, listOf(item("fiber_strands"), item("fiber_strands")), result = RecipeResult(items = listOf(ItemStack("twisted_fiber", 1))), defaultRounds = 1),
        RecipeDef("l1_stick_bundle", 1, listOf(item("fallen_stick"), item("fallen_stick")), result = RecipeResult(items = listOf(ItemStack("stick_bundle", 1))), defaultRounds = 1),
        RecipeDef("l1_mashed_berries", 1, listOf(item("berries"), item("berries")), result = RecipeResult(items = listOf(ItemStack("mashed_berries", 1))), defaultRounds = 1),
        RecipeDef("l1_handful_of_pebbles", 1, listOf(item("pebble"), item("pebble")), result = RecipeResult(items = listOf(ItemStack("handful_of_pebbles", 1))), defaultRounds = 1),

        // L2.
        RecipeDef("l2_loose_sharp_head_stick", 2, listOf(item("sharp_stone"), item("fallen_stick")), result = RecipeResult(items = listOf(ItemStack("loose_sharp_head_stick", 1))), defaultRounds = 2),
        RecipeDef("l2_bound_sharp_head_stick", 2, listOf(item("twisted_fiber"), item("loose_sharp_head_stick")), result = RecipeResult(items = listOf(ItemStack("bound_sharp_head_stick", 1))), defaultRounds = 2),
        RecipeDef(
            "l2_pebbles_from_rock", 2,
            listOf(
                InputSpec(tag = ItemCatalog.TAG_STONE_HEAD, keep = true),
                InputSpec(setOf("rock"), nodeKinds = setOf(NodeKind.ROCK)),
            ),
            result = RecipeResult(items = listOf(ItemStack("pebble", 3))), defaultRounds = 2, slipCheck = true,
        ),
        RecipeDef(
            "l2_rock_from_boulder", 2,
            listOf(InputSpec(tag = ItemCatalog.TAG_STONE_HEAD, keep = true), node(NodeKind.BOULDER)),
            result = RecipeResult(items = listOf(ItemStack("rock", 1)), note = "boulder becomes rock on its tile"),
            defaultRounds = 4, slipCheck = true, boulderTarget = true,
        ),
        RecipeDef(
            "l2_flat_wood_from_log", 2,
            listOf(item("sharp_stone", keep = true), item("fallen_log")),
            result = RecipeResult(items = listOf(ItemStack("flat_wood_piece", 1))), defaultRounds = 3,
        ),
        RecipeDef("l2_woven_hollow_shape", 2, listOf(item("twisted_fiber"), item("stick_bundle")), result = RecipeResult(items = listOf(ItemStack("woven_hollow_shape", 1))), defaultRounds = 3),
        RecipeDef("l2_lashed_log", 2, listOf(item("twisted_fiber"), item("fallen_log")), result = RecipeResult(items = listOf(ItemStack("lashed_log", 1))), defaultRounds = 2),
        RecipeDef("l2_flat_wood_stack", 2, listOf(item("flat_wood_piece"), item("flat_wood_piece")), result = RecipeResult(items = listOf(ItemStack("flat_wood_stack", 1))), defaultRounds = 2),
        RecipeDef("l2_cut_fiber", 2, listOf(item("sharp_stone", keep = true), item("fiber_strands")), result = RecipeResult(items = listOf(ItemStack("cut_fiber", 1))), defaultRounds = 2),
        RecipeDef(
            "l2_cut_tree", 2,
            listOf(InputSpec(ids = setOf("sharp_stone"), tag = ItemCatalog.TAG_STONE_HEAD, keep = true), node(NodeKind.STANDING_TREE)),
            result = RecipeResult(note = "tree falls; logs and sticks on its tile"),
            defaultRounds = 4, slipCheck = true, treeTarget = true,
        ),

        // L3 fire steps: 2-3 rounds. Striking and friction tools survive.
        RecipeDef(
            "l3_sparks", 3,
            listOf(item("sharp_stone", keep = true), InputSpec(setOf("rock"), nodeKinds = setOf(NodeKind.ROCK), keep = true)),
            condition = RecipeCondition.NO_FIBER_AT_SPOT,
            result = RecipeResult(effect = EffectKind.SPARKS, effectRounds = 2),
            defaultRounds = 2, slipCheck = true,
        ),
        RecipeDef(
            "l3_smoking_fiber", 3,
            listOf(item("sharp_stone", keep = true), InputSpec(setOf("rock"), nodeKinds = setOf(NodeKind.ROCK), keep = true)),
            condition = RecipeCondition.FIBER_AT_SPOT,
            result = RecipeResult(effect = EffectKind.SMOKE, effectRounds = 3),
            defaultRounds = 2, slipCheck = true,
        ),
        RecipeDef(
            "l3_friction_smoking_fiber", 3,
            listOf(item("fallen_stick", keep = true), item("fallen_log", keep = true)),
            condition = RecipeCondition.FIBER_AT_SPOT,
            result = RecipeResult(effect = EffectKind.SMOKE, effectRounds = 3),
            defaultRounds = 3,
        ),
        RecipeDef(
            "l3_burning_stick", 3,
            listOf(smokingFiber, item("fallen_stick")),
            result = RecipeResult(items = listOf(ItemStack("burning_stick", 1))),
            defaultRounds = 2, consumesEffectOperand = true,
        ),
        RecipeDef(
            "l3_feed_fire", 3,
            listOf(InputSpec(tag = ItemCatalog.TAG_FUEL), fire),
            condition = RecipeCondition.FIRE_REACHABLE,
            result = RecipeResult(note = "fire takes fuel"),
            defaultRounds = 1, fillsFire = true, burnsFuel = true,
        ),
        RecipeDef(
            "l3_cooked_berries", 3,
            listOf(item("berries"), fire),
            condition = RecipeCondition.FIRE_REACHABLE,
            result = RecipeResult(items = listOf(ItemStack("cooked_berries", 1))),
            defaultRounds = 2,
        ),
        RecipeDef("l3_flat_wood_bound_with_fiber", 3, listOf(item("flat_wood_piece"), item("twisted_fiber")), result = RecipeResult(items = listOf(ItemStack("flat_wood_bound_with_fiber", 1))), defaultRounds = 5),
        RecipeDef("l3_logs_bound_together", 3, listOf(item("lashed_log"), item("lashed_log")), result = RecipeResult(items = listOf(ItemStack("logs_bound_together", 1))), defaultRounds = 5),
        RecipeDef("l3_bigger_woven_hollow_shape", 3, listOf(item("woven_hollow_shape"), item("twisted_fiber")), result = RecipeResult(items = listOf(ItemStack("bigger_woven_hollow_shape", 1))), defaultRounds = 5),

        // Phase 2C: hunting, fishing, trapping, warmth, cooking, and carcass processing.
        RecipeDef("l2_long_twisted_fiber", 2, listOf(item("twisted_fiber"), item("twisted_fiber")), result = RecipeResult(items = listOf(ItemStack("long_twisted_fiber", 1))), defaultRounds = 2),
        RecipeDef("l2_bow", 2, listOf(item("fallen_stick"), item("twisted_fiber")), result = RecipeResult(items = listOf(ItemStack("bow", 1))), defaultRounds = 2),
        RecipeDef("l2_fishing_rod", 2, listOf(item("fallen_stick"), item("long_twisted_fiber")), result = RecipeResult(items = listOf(ItemStack("fishing_rod", 1))), defaultRounds = 2),
        RecipeDef("l2_arrow", 2, listOf(item("fallen_stick"), item("feather")), result = RecipeResult(items = listOf(ItemStack("arrow", 1))), defaultRounds = 2),
        RecipeDef("l2_stone_tipped_arrow", 2, listOf(item("arrow"), item("sharp_stone")), result = RecipeResult(items = listOf(ItemStack("stone_tipped_arrow", 1))), defaultRounds = 2),
        RecipeDef("l3_fiber_net", 3, listOf(item("long_twisted_fiber"), item("long_twisted_fiber")), result = RecipeResult(items = listOf(ItemStack("fiber_net", 1))), defaultRounds = 3),
        RecipeDef("l3_snare", 3, listOf(item("stick_bundle"), item("long_twisted_fiber")), result = RecipeResult(items = listOf(ItemStack("snare", 1))), defaultRounds = 2),
        RecipeDef("l2_hide_wrap", 2, listOf(item("hide"), item("twisted_fiber")), result = RecipeResult(items = listOf(ItemStack("hide_wrap", 1))), defaultRounds = 2),
        RecipeDef(
            "l2_cooked_meat", 2,
            listOf(item("raw_meat"), fire),
            condition = RecipeCondition.FIRE_REACHABLE,
            result = RecipeResult(items = listOf(ItemStack("cooked_meat", 1))),
            defaultRounds = 2,
        ),
        RecipeDef(
            "l2_cooked_egg", 2,
            listOf(item("egg"), fire),
            condition = RecipeCondition.FIRE_REACHABLE,
            result = RecipeResult(items = listOf(ItemStack("cooked_egg", 1))),
            defaultRounds = 2,
        ),
        RecipeDef(
            "l2_process_rabbit", 2,
            listOf(InputSpec(ids = setOf("sharp_stone"), tag = ItemCatalog.TAG_STONE_HEAD, keep = true), item("dead_rabbit")),
            result = RecipeResult(items = listOf(ItemStack("raw_meat", 2), ItemStack("hide", 1), ItemStack("bone", 1)), note = "You cut the rabbit open and skin it."),
            defaultRounds = 2,
        ),
        RecipeDef(
            "l2_process_bird", 2,
            listOf(InputSpec(ids = setOf("sharp_stone"), tag = ItemCatalog.TAG_STONE_HEAD, keep = true), item("dead_bird")),
            result = RecipeResult(items = listOf(ItemStack("raw_meat", 1), ItemStack("feather", 2)), note = "You pluck and cut the bird."),
            defaultRounds = 1,
        ),
        RecipeDef(
            "l2_process_fish", 2,
            listOf(InputSpec(ids = setOf("sharp_stone"), tag = ItemCatalog.TAG_STONE_HEAD, keep = true), item("dead_fish")),
            result = RecipeResult(items = listOf(ItemStack("raw_meat", 1), ItemStack("bone", 1)), note = "You cut the fish open and strip the meat."),
            defaultRounds = 1,
        ),
    )

    val BY_ID: Map<String, RecipeDef> = RECIPES.associateBy { it.id }

    fun recipeRounds(config: com.gemmavillage.core.config.WorldGenConfig, id: String): Int =
        config.effort.recipeRounds[id]?.coerceAtLeast(1) ?: BY_ID[id]?.defaultRounds ?: 1

}
