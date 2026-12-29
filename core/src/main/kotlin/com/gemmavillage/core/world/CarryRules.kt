package com.gemmavillage.core.world

import com.gemmavillage.core.config.ItemSize

/** Outcome of routing one result into the pack, the hand, or the ground. */
data class RoutedResult(
    val state: WorldState,
    val itemId: String,
    val count: Int,
    val toHand: Boolean,
    val toGround: Boolean,
)

/**
 * One place for pack units, carry limit, the one-hand rule, and result routing.
 * Small items and woven shapes live in the pack. Medium items live in the hand. Large
 * things cannot be taken. A woven shape is passive: it gives pack capacity and never
 * occupies the hand. Legacy schema-3 inventory entries are treated as pack contents so
 * old fixtures keep working; new rules write pack and hand only.
 */
object CarryRules {
    fun packStacks(resident: ResidentState): List<ItemStack> {
        val out = ArrayList<ItemStack>()
        for (stack in resident.pack) if (stack.count > 0) out += stack
        if (resident.pack.isEmpty() && resident.hand == null) {
            for ((id, count) in resident.inventory) if (count > 0) out += ItemStack(ItemCatalog.normalizeId(id), count)
        }
        return out
    }

    fun allStacks(resident: ResidentState): List<ItemStack> {
        val out = ArrayList<ItemStack>()
        out += packStacks(resident)
        resident.hand?.takeIf { it.count > 0 }?.let { out += it }
        // If a legacy fixture also has inventory while pack/hand exist, include unrepresented ids.
        if (resident.pack.isNotEmpty() || resident.hand != null) {
            val seen = out.map { ItemCatalog.normalizeId(it.itemId) }.toSet()
            for ((id, count) in resident.inventory) {
                val norm = ItemCatalog.normalizeId(id)
                if (count > 0 && norm !in seen) out += ItemStack(norm, count)
            }
        }
        return out
    }

    fun carriedCount(state: WorldState, itemId: String): Int {
        val norm = ItemCatalog.normalizeId(itemId)
        var total = 0
        for (stack in allStacks(state.resident)) {
            if (ItemCatalog.normalizeId(stack.itemId) == norm || stack.itemId == itemId) total += stack.count
        }
        return total
    }

    fun carriedCountOfRaw(state: WorldState, itemId: String): Int {
        val exact = allStacks(state.resident).filter { it.itemId == itemId }.sumOf { it.count }
        return if (exact > 0) exact else carriedCount(state, itemId)
    }

    fun packUnits(state: WorldState): Int = packStacks(state.resident).sumOf { it.count }

    fun packBonus(state: WorldState): Int =
        packStacks(state.resident).sumOf { stack -> ItemCatalog.packBonus(ItemCatalog.normalizeId(stack.itemId)) * stack.count }

    fun packCapacity(state: WorldState): Int = state.config.generation.sizeRules.packCapacity + packBonus(state)

    fun carryCount(state: WorldState): Int = allStacks(state.resident).sumOf { it.count }

    fun effectiveSize(state: WorldState, itemId: String): ItemSize =
        state.config.generation.sizeOf(ItemCatalog.normalizeId(itemId))

    /** True when this item can be picked up at all (large and not-takeable sizes cannot). */
    fun canTakeItem(state: WorldState, itemId: String): Boolean {
        val size = effectiveSize(state, itemId)
        return size.ordinal < state.config.generation.sizeRules.notTakeable.ordinal
    }

    /** True when the pack can hold [count] more of a small item, including woven passive items. */
    fun canAddToPack(state: WorldState, itemId: String, count: Int): Boolean {
        if (count <= 0) return true
        if (effectiveSize(state, itemId) != ItemSize.SMALL) return false
        if (packUnits(state) + count > packCapacity(state)) return false
        if (carryCount(state) + count > state.config.generation.sizeRules.carryLimit) return false
        return true
    }

    fun handFree(resident: ResidentState): Boolean = resident.hand == null || resident.hand.count <= 0

    private fun addStack(stacks: List<ItemStack>, itemId: String, count: Int): List<ItemStack> {
        val out = ArrayList<ItemStack>()
        var merged = false
        for (stack in stacks) {
            if (!merged && stack.itemId == itemId) {
                out += stack.copy(count = stack.count + count)
                merged = true
            } else if (stack.count > 0) {
                out += stack
            }
        }
        if (!merged) out += ItemStack(itemId, count)
        return out
    }

    private fun removeStack(stacks: List<ItemStack>, itemId: String, count: Int): Pair<List<ItemStack>, Int> {
        var left = count
        val norm = ItemCatalog.normalizeId(itemId)
        val out = ArrayList<ItemStack>()
        for (stack in stacks) {
            if (left > 0 && ItemCatalog.normalizeId(stack.itemId) == norm) {
                val take = minOf(left, stack.count)
                left -= take
                if (stack.count - take > 0) out += stack.copy(count = stack.count - take)
            } else if (stack.count > 0) {
                out += stack
            }
        }
        return out to (count - left)
    }

    /** Add a small item to the pack only. Caller checks canAddToPack first. */
    fun addToPack(state: WorldState, itemId: String, count: Int): WorldState {
        val resident = state.resident
        if (resident.pack.isEmpty() && resident.hand == null && resident.inventory.isNotEmpty()) {
            // Convert a legacy fixture's inventory into real pack stacks before adding.
            val converted = packStacks(resident)
            val next = addStack(converted, itemId, count)
            return state.copy(resident = resident.copy(pack = next, inventory = emptyMap()))
        }
        return state.copy(resident = resident.copy(pack = addStack(resident.pack, itemId, count)))
    }

    /** Put one medium item in the free hand. Caller checks handFree and count == 1. */
    fun addToHand(state: WorldState, itemId: String): WorldState {
        val resident = state.resident
        val base = if (resident.pack.isEmpty() && resident.hand == null && resident.inventory.isNotEmpty()) {
            resident.copy(pack = packStacks(resident), inventory = emptyMap())
        } else resident
        return state.copy(resident = base.copy(hand = ItemStack(itemId, 1)))
    }

    /** Remove [count] from pack first, then a matching hand item, then legacy inventory. Returns state and removed count. */
    fun removeCarried(state: WorldState, itemId: String, count: Int): Pair<WorldState, Int> {
        val norm = ItemCatalog.normalizeId(itemId)
        val resident = state.resident
        var left = count
        val legacyKeyInInventory = resident.inventory.keys.firstOrNull { ItemCatalog.normalizeId(it) == norm }
        var pack = resident.pack
        var hand = resident.hand
        var legacy = resident.inventory
        if (resident.pack.isEmpty() && resident.hand == null && legacy.isNotEmpty() && legacyKeyInInventory != null) {
            val key = legacyKeyInInventory
            val have = legacy[key] ?: 0
            val take = minOf(left, have)
            left -= take
            val nextLegacy = legacy.toMutableMap()
            if (have - take <= 0) nextLegacy.remove(key) else nextLegacy[key] = have - take
            legacy = nextLegacy.toMap()
            return state.copy(resident = resident.copy(inventory = legacy)) to take
        }
        val (nextPack, fromPack) = removeStack(pack, norm, left)
        left -= fromPack
        pack = nextPack
        if (left > 0 && hand != null && ItemCatalog.normalizeId(hand.itemId) == norm) {
            val take = minOf(left, hand.count)
            left -= take
            hand = if (hand.count - take > 0) hand.copy(count = hand.count - take) else null
        }
        if (left > 0 && legacy.isNotEmpty()) {
            val key = legacy.keys.firstOrNull { ItemCatalog.normalizeId(it) == norm }
            if (key != null) {
                val have = legacy[key] ?: 0
                val take = minOf(left, have)
                left -= take
                val nextLegacy = legacy.toMutableMap()
                if (have - take <= 0) nextLegacy.remove(key) else nextLegacy[key] = have - take
                legacy = nextLegacy.toMap()
            }
        }
        val removed = count - left
        return state.copy(resident = resident.copy(pack = pack, hand = hand, inventory = legacy)) to removed
    }

    private fun newThingId(state: WorldState, prefix: String): Pair<WorldState, String> {
        val id = "${prefix}_${state.nextThingSeq}"
        return state.copy(nextThingSeq = state.nextThingSeq + 1) to id
    }

    fun placeOnGround(state: WorldState, itemId: String, count: Int, kind: PlacedKind = PlacedKind.GROUND_ITEM): WorldState {
        val (next, id) = newThingId(state, "thing")
        val placed = PlacedThing(id = id, x = state.resident.x, y = state.resident.y, kind = kind, itemId = itemId, count = count)
        return next.copy(placed = next.placed + placed)
    }

    /**
     * Route one result: small to pack if it fits, medium to the freed hand if free, else
     * the ground at her feet. Nothing is deleted. Woven shapes are passive pack items.
     */
    fun routeResult(state: WorldState, itemId: String, count: Int): RoutedResult {
        val size = effectiveSize(state, itemId)
        if (size == ItemSize.SMALL && canAddToPack(state, itemId, count)) {
            return RoutedResult(addToPack(state, itemId, count), itemId, count, toHand = false, toGround = false)
        }
        if (size == ItemSize.MEDIUM && count == 1 && handFree(state.resident)) {
            return RoutedResult(addToHand(state, itemId), itemId, count, toHand = true, toGround = false)
        }
        return RoutedResult(placeOnGround(state, itemId, count), itemId, count, toHand = false, toGround = true)
    }
}
