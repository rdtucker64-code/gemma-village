package com.gemmavillage.core.world

import com.gemmavillage.core.config.ItemSize
import com.gemmavillage.core.config.WorldGenConfig
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Result of one combine attempt. WorldRules turns this into a CallResult and time advance. */
data class CombineOutcome(
    val state: WorldState,
    val applied: Boolean,
    val text: String,
    val observerDetail: String,
)

/**
 * Matches combine operands against the declarative TechTree, applies the fixed precedence
 * order, runs multi-round progress, seeded loose-head slips, and executes one winning row.
 * No recipe matching or condition rules live in WorldRules.
 *
 * Precedence: conditional exact pair > most specific exact pair > family/tag pair.
 * The sharp-stone + rock case is explicit: the spark/smoking row is more specific than the
 * general rock + rock row. Two rows with the same top rank are an error caught by tests.
 */
object CombineResolver {
    private enum class OpKind { HAND, PACK, GROUND, FIRE, NODE, SHELTER }

    private data class Operand(
        val kind: OpKind,
        val itemId: String? = null,
        val refId: String,
        val placedId: String? = null,
        val nodeId: String? = null,
        val smoking: Boolean = false,
    )

    private data class Match(
        val recipe: RecipeDef,
        val first: Operand,
        val second: Operand,
        val score: Int,
        val conditional: Boolean,
        val order: Int,
    )

    private fun clean(raw: String): String =
        ThingResolver.stripRelation(raw).trim().lowercase(Locale.US)
            .removePrefix("the ").removePrefix("a ").removePrefix("an ").trim()

    private fun reach(state: WorldState): Int = max(1, state.body.takeReachTiles)

    private fun near(state: WorldState, x: Int, y: Int, radius: Int = reach(state)): Boolean =
        max(abs(x - state.resident.x), abs(y - state.resident.y)) <= radius

    private fun aliasMatches(state: WorldState, itemId: String, raw: String): Boolean {
        val text = clean(raw)
        if (text.isEmpty()) return false
        return ItemCatalog.aliasesFor(itemId, state.config.generation.itemLabel(itemId)).any { it == text }
    }

    /** All operands that one written name can mean in the current state. */
    private fun operandsFor(state: WorldState, raw: String): List<Operand> {
        val text = clean(raw)
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<Operand>()
        val radius = reach(state)
        val dist = { x: Int, y: Int -> max(abs(x - state.resident.x), abs(y - state.resident.y)) }

        if (text.contains("shelter") && !text.contains("improvement")) {
            if (near(state, state.homeX, state.homeY, radius)) out += Operand(OpKind.SHELTER, refId = "shelter")
        }
        if (text == "fire" || text == "a fire" || text == "the fire" || text == "campfire") {
            for (fire in state.placed.filter { it.kind == PlacedKind.FIRE && near(state, it.x, it.y, radius) }) {
                out += Operand(OpKind.FIRE, refId = "placed:${fire.id}", placedId = fire.id)
            }
        }
        // Smoking twisted fiber at the spot.
        if (text.contains("fiber") || text.contains("fibre")) {
            ThingResolver.smokingFiberHere(state)?.let { fiber ->
                if (text.contains("smok") || text.contains("smolder") || text.contains("smoulder") ||
                    CarryRules.carriedCount(state, "twisted_fiber") == 0
                ) {
                    out += Operand(OpKind.GROUND, "twisted_fiber", "placed:${fiber.id}", placedId = fiber.id, smoking = true)
                }
            }
        }
        // Carried items: hand and pack (legacy inventory is read as pack).
        val hand = state.resident.hand
        if (hand != null && hand.count > 0 && aliasMatches(state, ItemCatalog.normalizeId(hand.itemId), text)) {
            val id = ItemCatalog.normalizeId(hand.itemId)
            out += Operand(OpKind.HAND, id, "hand:$id")
        }
        for (stack in CarryRules.packStacks(state.resident)) {
            val id = ItemCatalog.normalizeId(stack.itemId)
            if (aliasMatches(state, id, text)) {
                out += Operand(OpKind.PACK, id, "pack:$id")
            }
        }
        // Unrepresented legacy inventory entries count as pack contents too.
        if (state.resident.pack.isNotEmpty() || state.resident.hand != null) {
            val seen = out.filter { it.kind == OpKind.HAND || it.kind == OpKind.PACK }.mapNotNull { it.itemId }.toSet()
            for ((key, count) in state.resident.inventory) {
                val id = ItemCatalog.normalizeId(key)
                if (count > 0 && id !in seen && aliasMatches(state, id, text)) {
                    out += Operand(OpKind.PACK, id, "pack:$id")
                }
            }
        }
        // Ground items at reach (including placed twisted fiber).
        for (placed in state.placed) {
            if (placed.kind != PlacedKind.GROUND_ITEM || !near(state, placed.x, placed.y, radius)) continue
            val id = placed.itemId ?: continue
            val smoking = state.effects.any { it.kind == EffectKind.SMOKE && it.roundsLeft > 0 && it.anchorId == placed.id }
            if (ThingResolver.matchesPlacedLabel(state, placed, text) || (smoking && text.contains("fiber"))) {
                out += Operand(OpKind.GROUND, id, "placed:${placed.id}", placedId = placed.id, smoking = smoking)
            }
        }
        // Reachable source nodes that name a large target or a material-bearing rock.
        for (node in state.nodes) {
            if (!near(state, node.x, node.y, radius)) continue
            val label = state.config.generation.nodeLabel(node.kind).lowercase(Locale.US)
            val matches = ThingResolver.matchesNodeLabel(state, node.kind, text) ||
                text == label || text == node.kind.label || text == node.yieldItem.replace('_', ' ')
            if (matches) {
                out += Operand(OpKind.NODE, "node:${node.id}", "node:${node.id}", nodeId = node.id)
            }
        }
        return out.distinctBy { it.kind to it.refId }
    }

    private fun specScore(spec: InputSpec, op: Operand): Int {
        if (spec.shelter) return if (op.kind == OpKind.SHELTER) 1 else 0
        if (spec.fire) return if (op.kind == OpKind.FIRE) 1 else 0
        if (spec.smokingFiber) return if (op.kind == OpKind.GROUND && op.smoking) 1 else 0
        if (op.kind == OpKind.SHELTER || op.kind == OpKind.FIRE) return 0
        if (op.kind == OpKind.NODE) {
            return if (spec.nodeKinds.isNotEmpty()) 1 else 0
        }
        val item = op.itemId ?: return 0
        val norm = ItemCatalog.normalizeId(item)
        if (spec.ids.isNotEmpty() && norm in spec.ids) return if (norm == spec.ids.first()) 2 else 1
        if (spec.tag != null && ItemCatalog.hasTag(norm, spec.tag)) return 1
        return 0
    }

    private fun specMatches(state: WorldState, spec: InputSpec, op: Operand): Boolean {
        if (spec.shelter) return op.kind == OpKind.SHELTER
        if (spec.fire) return op.kind == OpKind.FIRE
        if (spec.smokingFiber) return op.kind == OpKind.GROUND && op.smoking && op.itemId == "twisted_fiber"
        if (op.kind == OpKind.SHELTER || op.kind == OpKind.FIRE) return false
        if (op.kind == OpKind.NODE) {
            val node = state.nodes.firstOrNull { it.id == op.nodeId } ?: return false
            if (node.kind in spec.nodeKinds) return true
            if (spec.smokingFiber) return false
            if (spec.ids.isNotEmpty() && ItemCatalog.normalizeId(node.yieldItem) in spec.ids) return true
            if (spec.tag != null && ItemCatalog.hasTag(node.yieldItem, spec.tag)) return true
            return false
        }
        val item = op.itemId ?: return false
        val norm = ItemCatalog.normalizeId(item)
        if (spec.ids.isNotEmpty() && norm in spec.ids) return true
        if (spec.tag != null && ItemCatalog.hasTag(norm, spec.tag)) return true
        return false
    }

    private fun conditionMet(state: WorldState, condition: RecipeCondition): Boolean = when (condition) {
        RecipeCondition.NONE -> true
        RecipeCondition.FIBER_AT_SPOT -> ThingResolver.placedFiberHere(state) != null
        RecipeCondition.NO_FIBER_AT_SPOT -> ThingResolver.placedFiberHere(state) == null
        RecipeCondition.AT_SHELTER -> near(state, state.homeX, state.homeY, reach(state))
        RecipeCondition.FIRE_REACHABLE -> state.placed.any { it.kind == PlacedKind.FIRE && near(state, it.x, it.y, reach(state)) }
    }

    private fun stackCount(state: WorldState, op: Operand): Int = when (op.kind) {
        OpKind.PACK -> CarryRules.carriedCount(state, op.itemId.orEmpty())
        OpKind.HAND -> state.resident.hand?.takeIf { ItemCatalog.normalizeId(it.itemId) == op.itemId }?.count ?: 0
        OpKind.GROUND -> state.placed.firstOrNull { it.id == op.placedId }?.count ?: 0
        else -> 0
    }

    private fun sameStackNeedsTwo(state: WorldState, a: Operand, b: Operand): Boolean {
        if (a.refId != b.refId) return false
        return stackCount(state, a) < 2
    }

    private fun findMatches(state: WorldState, aRaw: String, bRaw: String): List<Match> {
        val aOps = operandsFor(state, aRaw)
        val bOps = operandsFor(state, bRaw)
        val matches = ArrayList<Match>()
        for ((index, recipe) in TechTree.RECIPES.withIndex()) {
            if (recipe.inputs.size != 2) continue
            if (!conditionMet(state, recipe.condition)) continue
            fun consider(x: Operand, y: Operand) {
                if (!specMatches(state, recipe.inputs[0], x) || !specMatches(state, recipe.inputs[1], y)) return
                if (sameStackNeedsTwo(state, x, y)) return
                val score0 = specScore(recipe.inputs[0], x)
                val score1 = specScore(recipe.inputs[1], y)
                if (score0 == 0 || score1 == 0) return
                val conditional = recipe.condition != RecipeCondition.NONE || recipe.inputs.any { it.shelter || it.fire || it.smokingFiber }
                matches += Match(recipe, x, y, score0 + score1, conditional, index)
            }
            for (x in aOps) for (y in bOps) consider(x, y)
            for (x in bOps) for (y in aOps) consider(x, y)
        }
        // Best rank first: conditional rows, then specificity, then table order only as a
        // deterministic last resort. Ties at the top are reported by observerDetail.
        return matches.sortedWith(
            compareByDescending<Match> { it.conditional }
                .thenByDescending { it.score }
                .thenBy { it.order },
        )
    }

    private fun plainItemLabel(state: WorldState, itemId: String): String {
        val gen = state.config.generation
        val norm = ItemCatalog.normalizeId(itemId)
        val raw = gen.itemLabel(norm)
        return if (raw == norm && ItemCatalog.BY_ID[norm] != null) ItemCatalog.defaultLabel(norm) else raw
    }

    private fun pluralItemLabel(state: WorldState, itemId: String): String {
        val gen = state.config.generation
        val norm = ItemCatalog.normalizeId(itemId)
        val raw = plainItemLabel(state, norm)
        return when (norm) {
            "fallen_stick" -> if (raw == "fallen stick") "fallen sticks" else raw
            "pebble" -> if (raw == "pebble") "pebbles" else raw
            "sharp_stone" -> if (raw == "sharp stone") "sharp stones" else raw
            "flat_wood_piece" -> if (raw == "flat piece of wood") "flat pieces of wood" else raw
            "lashed_log" -> if (raw == "log wrapped in twisted fiber") "logs wrapped in twisted fiber" else raw
            "fiber_strands", "berries", "seeds", "cooked_berries", "mashed_berries" -> raw
            else -> gen.itemCount(norm, 2).removePrefix("2 ").ifBlank { raw }
        }
    }

    private fun joinedSubject(labels: List<String>): String =
        if (labels.size <= 1) labels.singleOrNull().orEmpty()
        else labels.dropLast(1).joinToString(", ") + " and " + labels.last()

    private fun verbFor(state: WorldState, ids: List<String>): String {
        if (ids.size > 1) return "are"
        val norm = ItemCatalog.normalizeId(ids.firstOrNull().orEmpty())
        val label = plainItemLabel(state, norm)
        val plural = norm != "stick_bundle" && label.endsWith("s") && !label.endsWith("ss")
        return if (plural) "are" else "is"
    }

    /** Pairs recipe inputs with matched operands in the order the resident wrote them. */
    private fun callerOrderedPairs(
        state: WorldState,
        aRaw: String,
        bRaw: String,
        recipe: RecipeDef,
        x: Operand,
        y: Operand,
    ): List<Pair<InputSpec, Operand>> {
        val aOps = operandsFor(state, aRaw)
        val bOps = operandsFor(state, bRaw)
        val xFirst = x in aOps && y in bOps
        val yFirst = x in bOps && y in aOps
        return if (!xFirst && yFirst) {
            listOf(recipe.inputs[1] to y, recipe.inputs[0] to x)
        } else {
            listOf(recipe.inputs[0] to x, recipe.inputs[1] to y)
        }
    }

    /** Explicit consumption line for consumed ingredients, in the resident's input order. */
    private fun consumptionLine(state: WorldState, pairs: List<Pair<InputSpec, Operand>>): String? {
        val consumed = pairs.filter { (spec, op) ->
            !spec.keep && op.itemId != null && op.kind in setOf(OpKind.HAND, OpKind.PACK, OpKind.GROUND)
        }.map { it.second.itemId!! }
        if (consumed.isEmpty()) return null
        val labels = if (consumed.size > 1 && consumed.distinct().size == 1) {
            listOf(pluralItemLabel(state, consumed.first()))
        } else {
            consumed.map { plainItemLabel(state, it) }
        }
        val verb = verbFor(state, consumed)
        return "The ${joinedSubject(labels)} $verb used up."
    }

    /** Progress tick line that names the inputs still present while work continues. */
    private fun persistenceLine(state: WorldState, pairs: List<Pair<InputSpec, Operand>>): String? {
        val present = pairs.filter { (_, op) ->
            op.itemId != null && op.kind in setOf(OpKind.HAND, OpKind.PACK, OpKind.GROUND)
        }.map { it.second.itemId!! }
        if (present.isEmpty()) return null
        val labels = if (present.size > 1 && present.distinct().size == 1) {
            listOf(pluralItemLabel(state, present.first()))
        } else {
            present.map { plainItemLabel(state, it) }
        }
        val verb = verbFor(state, present)
        return "The ${joinedSubject(labels)} $verb still in hand."
    }

    /** The highest-ranked recipe for two written names, or null for no match. */
    fun bestRecipeId(state: WorldState, aRaw: String, bRaw: String): String? = findMatches(state, aRaw, bRaw).firstOrNull()?.recipe?.id

    /** Ranking rows for precedence tests: recipe id, conditional rank, specificity score. */
    fun rankingFor(state: WorldState, aRaw: String, bRaw: String): List<Triple<String, Boolean, Int>> =
        findMatches(state, aRaw, bRaw).map { Triple(it.recipe.id, it.conditional, it.score) }.distinct()

    fun tryCombine(state: WorldState, aRaw: String, bRaw: String): CombineOutcome {
        val matches = findMatches(state, aRaw, bRaw)
        if (matches.isEmpty()) {
            shortageOrMissing(state, aRaw, bRaw)?.let { (text, detail) ->
                return CombineOutcome(state, false, text, detail)
            }
            return CombineOutcome(state, false, refusalFor(state, aRaw, bRaw), "rule=none reason=no match")
        }
        val top = matches.first()
        val recipe = top.recipe
        val x = top.first
        val y = top.second
        val operands = listOf(x, y)
        val callerPairs = callerOrderedPairs(state, aRaw, bRaw, recipe, x, y)

        // Two carried medium items need one in hand and the other on the ground.
        val itemOperands = operands.filter { it.itemId != null && it.kind in setOf(OpKind.HAND, OpKind.PACK, OpKind.GROUND) }
        val bothMedium = itemOperands.size == 2 && itemOperands.all { CarryRules.effectiveSize(state, it.itemId!!) == ItemSize.MEDIUM }
        if (bothMedium && itemOperands.none { it.kind == OpKind.HAND }) {
            return CombineOutcome(state, false, "Both items lie on the ground. Pick one up first.", "rule=${recipe.id} reason=two medium ground items")
        }
        if (itemOperands.size == 2 && itemOperands.all { it.kind == OpKind.HAND }) {
            return CombineOutcome(state, false, "Your hands cannot hold both at once.", "rule=${recipe.id} reason=two medium in hand")
        }
        // A medium tool for a world target must be in hand, not lying on the ground.
        if (itemOperands.any { it.kind == OpKind.GROUND && CarryRules.effectiveSize(state, it.itemId!!) == ItemSize.MEDIUM } &&
            itemOperands.none { it.kind == OpKind.HAND } && operands.any { it.kind == OpKind.NODE || it.kind == OpKind.SHELTER }
        ) {
            return CombineOutcome(state, false, "You need a free hand for that.", "rule=${recipe.id} reason=medium tool on ground")
        }

        val looseTool = operands.firstOrNull {
            it.kind != OpKind.NODE && it.kind != OpKind.FIRE && it.kind != OpKind.SHELTER &&
                ItemCatalog.normalizeId(it.itemId.orEmpty()) == "loose_sharp_head_stick"
        }
        val gen = state.config.generation
        val totalRounds = gen.roundsFor(recipe.id).coerceAtLeast(1)
        val targetNode = when {
            recipe.boulderTarget -> state.nodes.firstOrNull { it.id == operands.firstOrNull { op -> op.nodeId != null }?.nodeId && it.kind == NodeKind.BOULDER }
            recipe.treeTarget -> state.nodes.firstOrNull { it.id == operands.firstOrNull { op -> op.nodeId != null }?.nodeId && it.kind == NodeKind.STANDING_TREE }
            else -> null
        }
        val targetRef = when {
            targetNode != null -> targetNode.id
            else -> "${recipe.id}:" + operands.map { it.refId }.sorted().joinToString("|")
        }
        val existing = state.resident.work.firstOrNull { work ->
            work.targetRef == targetRef && (targetNode != null || work.recipeId == recipe.id)
        }
        val roundsDone = existing?.roundsDone ?: 0

        // Seeded loose-head slip: one roll per use, stored counter, progress stays.
        var s = state
        var slip = false
        if (recipe.slipCheck && looseTool != null) {
            val roll = seededRoll(state.seed, state.rngCounter)
            s = s.copy(rngCounter = state.rngCounter + 1)
            slip = roll < gen.effort.slipChance
            if (slip) {
                val converted = convertLooseTool(s, looseTool)
                return CombineOutcome(
                    converted,
                    true,
                    "The stone slides from the stick.",
                    "rule=${recipe.id} slip=true counter=${s.rngCounter} rounds=$roundsDone/$totalRounds",
                )
            }
        }

        val nextDone = roundsDone + 1
        if (nextDone < totalRounds) {
            val progress = WorkProgress(
                recipeId = recipe.id,
                targetRef = targetRef,
                inputRefs = operands.map { it.refId },
                roundsDone = nextDone,
                lastSlot = s.slot,
            )
            val work = s.resident.work.filterNot { it.targetRef == targetRef } + progress
            s = s.copy(resident = s.resident.copy(work = work))
            if (targetNode != null && recipe.boulderTarget) {
                s = s.copy(nodes = s.nodes.map { node ->
                    if (node.id == targetNode.id) node.copy(amount = (totalRounds - nextDone).coerceAtLeast(0)) else node
                })
            }
            val baseText = when {
                recipe.treeTarget -> "The sharp edge bites into the trunk. The tree still stands."
                recipe.boulderTarget -> "The boulder chips and shrinks."
                recipe.id == "l3_sparks" -> "You strike the stone. A few sparks jump."
                recipe.id == "l3_smoking_fiber" || recipe.id == "l3_friction_smoking_fiber" -> "You work the stone and wood. The fiber darkens."
                recipe.id == "l3_cooked_berries" -> "The berries grow warm over the fire."
                recipe.id == "l3_burning_stick" -> "You work the stick against the smoking fiber."
                else -> "You work at it. It is not finished yet."
            }
            val text = listOfNotNull(baseText, persistenceLine(s, callerPairs)).joinToString(" ")
            return CombineOutcome(s, true, text, "rule=${recipe.id} progress=$nextDone/$totalRounds slip=false")
        }

        // Completion: consume ingredients, keep tools, then produce one result.
        for ((spec, op) in recipe.inputs.zip(operands)) {
            if (spec.keep) continue
            s = consumeOperand(s, op)
        }
        // Any progress record for this target is complete.
        s = s.copy(resident = s.resident.copy(work = s.resident.work.filterNot { it.targetRef == targetRef }))

        val spotFiber = ThingResolver.placedFiberHere(state)
        val resultParts = ArrayList<String>()
        val observer = StringBuilder("rule=${recipe.id} progress=$totalRounds/$totalRounds slip=false")

        when {
            recipe.boulderTarget && targetNode != null -> {
                s = s.copy(nodes = s.nodes.filterNot { it.id == targetNode.id })
                val rockCount = recipe.result.items.firstOrNull { it.itemId == "rock" }?.count ?: 1
                s = addPlaced(s, targetNode.x, targetNode.y, PlacedKind.GROUND_ITEM, "rock", rockCount)
                resultParts += "The boulder breaks apart. A rock lies on the ground."
            }
            recipe.treeTarget && targetNode != null -> {
                s = s.copy(nodes = s.nodes.filterNot { it.id == targetNode.id })
                val logs = gen.economy.treeLogYield
                val sticks = gen.economy.treeStickYield
                if (logs > 0) s = addPlaced(s, targetNode.x, targetNode.y, PlacedKind.GROUND_ITEM, "fallen_log", logs)
                if (sticks > 0) s = addPlaced(s, targetNode.x, targetNode.y, PlacedKind.GROUND_ITEM, "fallen_stick", sticks)
                val pieces = buildList {
                    if (logs > 0) add(gen.itemCount("fallen_log", logs))
                    if (sticks > 0) add(gen.itemCount("fallen_stick", sticks))
                }.joinToString(" and ")
                resultParts += "The tree falls. $pieces lie on the ground."
            }
            recipe.fillsFire -> {
                val fuel = operands.firstOrNull { it.kind != OpKind.FIRE && it.kind != OpKind.SHELTER }?.itemId
                val fireOp = operands.firstOrNull { it.kind == OpKind.FIRE }
                val fuelRounds = fuel?.let { gen.fire.fuelRounds(it) } ?: 0
                val fire = s.placed.firstOrNull { it.id == fireOp?.placedId }
                if (fire != null) {
                    val nextBurn = min(gen.fire.fireMaxRounds, fire.burnRounds + fuelRounds)
                    s = s.copy(placed = s.placed.map { if (it.id == fire.id) it.copy(burnRounds = nextBurn) else it })
                }
                resultParts += "The fire takes the fuel."
            }
            recipe.id == "l3_sparks" -> {
                s = addEffect(s, EffectKind.SPARKS, state.resident.x, state.resident.y, null, gen.fire.sparkRounds)
                resultParts += "Sparks jump from the stone."
            }
            recipe.id == "l3_smoking_fiber" || recipe.id == "l3_friction_smoking_fiber" -> {
                if (spotFiber != null) {
                    s = addEffect(s, EffectKind.SMOKE, spotFiber.x, spotFiber.y, spotFiber.id, gen.fire.smokeRounds)
                }
                resultParts += "A thin thread of smoke rises from the fiber."
            }
            else -> {
                // Generic item results route small to pack, medium to freed hand, else ground.
                for (stack in recipe.result.items) {
                    val routed = CarryRules.routeResult(s, stack.itemId, stack.count)
                    s = routed.state
                    resultParts += routeMessage(s, stack.itemId, stack.count, routed.toHand, routed.toGround)
                }
                if (recipe.id == "l3_burning_stick") resultParts.add(0, "The stick catches fire.")
                if (recipe.id == "l3_cooked_berries") resultParts.add(0, "The berries are warm and soft.")
                if (recipe.id == "l2_cooked_meat") resultParts.add(0, "The meat cooks through over the fire.")
                if (recipe.id == "l2_cooked_egg") resultParts.add(0, "The egg cooks firm over the fire.")
                if (recipe.id.startsWith("l2_process_") && recipe.result.note.isNotBlank()) {
                    resultParts.add(0, recipe.result.note)
                }
            }
        }
        if (recipe.consumesEffectOperand) {
            val placedId = operands.firstOrNull { it.smoking }?.placedId
            if (placedId != null) s = s.copy(effects = s.effects.filterNot { it.anchorId == placedId })
        }
        val consumedLine = consumptionLine(s, callerPairs)
        val text = (listOfNotNull(consumedLine) + resultParts.filter { it.isNotBlank() }).joinToString(" ")
        return CombineOutcome(s, true, text, observer.toString())
    }

    private fun routeMessage(state: WorldState, itemId: String, count: Int, toHand: Boolean, toGround: Boolean): String {
        val gen = state.config.generation
        val label = gen.itemLabel(itemId)
        return when {
            toGround -> "The $label rests on the ground at your feet."
            toHand -> "You pick up the $label."
            else -> "You add ${gen.itemCount(itemId, count)} to your pack."
        }
    }

    private fun addPlaced(
        state: WorldState,
        x: Int,
        y: Int,
        kind: PlacedKind,
        itemId: String?,
        count: Int,
        burnRounds: Int = 0,
    ): WorldState {
        val id = "thing_${state.nextThingSeq}"
        val placed = PlacedThing(id = id, x = x, y = y, kind = kind, itemId = itemId, count = count, burnRounds = burnRounds)
        return state.copy(nextThingSeq = state.nextThingSeq + 1, placed = state.placed + placed)
    }

    private fun addEffect(state: WorldState, kind: EffectKind, x: Int, y: Int, anchorId: String?, rounds: Int): WorldState {
        if (rounds <= 0) return state
        val existing = state.effects.firstOrNull { it.kind == kind && it.anchorId == anchorId && anchorId != null }
        if (existing != null) {
            return state.copy(effects = state.effects.map { if (it.id == existing.id) it.copy(roundsLeft = max(it.roundsLeft, rounds)) else it })
        }
        val id = "effect_${state.nextThingSeq}"
        return state.copy(
            nextThingSeq = state.nextThingSeq + 1,
            effects = state.effects + TimedEffect(id, kind, x, y, anchorId, rounds),
        )
    }

    private fun consumeOperand(state: WorldState, op: Operand): WorldState {
        var s = state
        when (op.kind) {
            OpKind.HAND -> {
                val hand = s.resident.hand ?: return s
                val left = hand.count - 1
                s = s.copy(resident = s.resident.copy(hand = if (left > 0) hand.copy(count = left) else null))
            }
            OpKind.PACK -> {
                s = CarryRules.removeCarried(s, op.itemId.orEmpty(), 1).first
            }
            OpKind.GROUND -> {
                val placed = s.placed.firstOrNull { it.id == op.placedId } ?: return s
                val left = placed.count - 1
                s = s.copy(placed = if (left > 0) s.placed.map { if (it.id == placed.id) it.copy(count = left) else it } else s.placed.filterNot { it.id == placed.id })
                if (op.smoking) s = s.copy(effects = s.effects.filterNot { it.anchorId == placed.id })
            }
            OpKind.NODE, OpKind.FIRE, OpKind.SHELTER -> Unit
        }
        return s
    }

    /** A loose head becomes one sharp stone and one fallen stick. Progress is untouched. */
    private fun convertLooseTool(state: WorldState, op: Operand): WorldState {
        var s = state
        when (op.kind) {
            OpKind.HAND -> {
                s = s.copy(resident = s.resident.copy(hand = null))
            }
            OpKind.PACK -> {
                s = CarryRules.removeCarried(s, "loose_sharp_head_stick", 1).first
            }
            OpKind.GROUND -> {
                val placed = s.placed.firstOrNull { it.id == op.placedId }
                if (placed != null) {
                    val left = placed.count - 1
                    s = s.copy(placed = if (left > 0) s.placed.map { if (it.id == placed.id) it.copy(count = left) else it } else s.placed.filterNot { it.id == placed.id })
                }
            }
            else -> Unit
        }
        for (item in listOf("sharp_stone", "fallen_stick")) {
            val routed = CarryRules.routeResult(s, item, 1)
            s = routed.state
        }
        return s
    }

    private fun seededRoll(seed: Long, counter: Long): Double {
        var h = seed * 6364136223846793005L + counter * 1442695040888963407L + 0x51A9L
        h = (h xor (h ushr 30)) * -4658895280553007687L
        h = h xor (h ushr 27)
        h *= -7723592293110705685L
        h = h xor (h ushr 31)
        return (h ushr 11).toDouble() / (1L shl 53).toDouble()
    }

    /** Catalog item id for a written name, or null when the name is not an item. */
    private fun canonicalItem(state: WorldState, raw: String): String? {
        val text = clean(raw)
        if (text.isEmpty()) return null
        state.config.generation.findItemId(text)?.let { return ItemCatalog.normalizeId(it) }
        return ItemCatalog.ALL.firstOrNull { def ->
            ItemCatalog.aliasesFor(def.id, state.config.generation.itemLabel(def.id)).any { it == text }
        }?.id
    }

    /** Available count for a same-item pair across pack, hand, ground at reach, and reachable nodes. */
    private fun availableCount(state: WorldState, itemId: String): Int {
        val norm = ItemCatalog.normalizeId(itemId)
        var total = CarryRules.carriedCount(state, norm)
        for (placed in state.placed) {
            if (placed.kind != PlacedKind.GROUND_ITEM || !near(state, placed.x, placed.y)) continue
            if (ItemCatalog.normalizeId(placed.itemId.orEmpty()) == norm) total += placed.count
        }
        for (node in state.nodes) {
            if (!near(state, node.x, node.y) || node.amount <= 0) continue
            if (ItemCatalog.normalizeId(node.yieldItem) == norm) total += 1
        }
        return total
    }

    private fun missingLabel(state: WorldState, raw: String): String {
        val text = clean(raw)
        if (text.isEmpty()) return raw.trim()
        canonicalItem(state, raw)?.let { id ->
            val label = state.config.generation.itemLabel(id)
            return if (label == id && ItemCatalog.BY_ID[id] != null) ItemCatalog.defaultLabel(id) else label
        }
        for (kind in NodeKind.entries) {
            if (ThingResolver.matchesNodeLabel(state, kind, text)) return state.config.generation.nodeLabel(kind)
        }
        if (text == "fire" || text == "campfire" || text == "burning fire") return "fire"
        if (text == "shelter" || text == "dry shelter" || text == "home") return "shelter"
        return text
    }

    private fun oneLabel(label: String): String = when {
        label.endsWith("ies") && label.length > 3 -> label.dropLast(3) + "y"
        label.endsWith("s") && !label.endsWith("ss") && label.length > 1 -> label.dropLast(1)
        else -> label
    }

    /** Honest missing or shortage refusal, or null when both operands exist and simply do not pair. */
    private fun shortageOrMissing(state: WorldState, aRaw: String, bRaw: String): Pair<String, String>? {
        val aOps = operandsFor(state, aRaw)
        val bOps = operandsFor(state, bRaw)
        if (aOps.isEmpty() || bOps.isEmpty()) {
            val missing = if (aOps.isEmpty()) aRaw else bRaw
            val label = missingLabel(state, missing)
            if (label.isBlank()) return null
            if (canonicalItem(state, missing) != null) {
                return "You do not have a $label. You carry: ${WorldRules.inventorySummary(state)}." to
                    "rule=none reason=missing input"
            }
            return "There is no $label within reach." to "rule=none reason=missing input"
        }
        val aId = aOps.mapNotNull { it.itemId }.map { ItemCatalog.normalizeId(it) }.distinct().singleOrNull()
            ?: canonicalItem(state, aRaw)
        val bId = bOps.mapNotNull { it.itemId }.map { ItemCatalog.normalizeId(it) }.distinct().singleOrNull()
            ?: canonicalItem(state, bRaw)
        if (aId != null && aId == bId) {
            val have = availableCount(state, aId)
            if (have < 2) {
                val rawLabel = state.config.generation.itemLabel(aId)
                val label = if (rawLabel == aId && ItemCatalog.BY_ID[aId] != null) ItemCatalog.defaultLabel(aId) else rawLabel
                return "You have only one ${oneLabel(label)}." to "rule=none reason=shortage have=$have"
            }
        }
        return null
    }

    /** Plain physics refusal for unmatched operands. Never echoes an internal id. */
    private fun refusalFor(state: WorldState, aRaw: String, bRaw: String): String {
        val raws = listOf(clean(aRaw), clean(bRaw))
        val text = raws.joinToString(" ")
        return when {
            text.contains("broken bridge") || text.contains("bridge") -> "The broken bridge does not move."
            text.contains("stream") || text.contains("water") -> "The water closes over itself."
            text.contains("bush") -> "The branches bend and spring back."
            text.contains("fiber plant") || text.contains("fibre plant") -> "The stems bend and spring back."
            text.contains("standing tree") || text.contains("tree") -> "The tree does not give way."
            text.contains("boulder") -> "The boulder does not move."
            text.contains("shelter") -> "The small hole in the rocks does not change."
            text.contains("fire") -> "Nothing happens at the fire."
            else -> "Nothing happens when you put them together."
        }
    }
}
