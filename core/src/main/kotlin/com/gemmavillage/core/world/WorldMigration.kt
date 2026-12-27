package com.gemmavillage.core.world

/** Thrown when a schema-3 snapshot would auto-migrate. Living worlds never migrate on load. */
class WorldMigrationRequiredException(message: String) : IllegalStateException(message)

/**
 * Explicit schema 3 -> 4 migration.
 *
 * Repository rule: no living world is migrated without Ryan's explicit go. WorldSnapshot.decode
 * blocks every schema-3 LIVING snapshot; only TEST snapshots may migrate on load. Calling
 * [toV4] on a LIVING state requires [allowLiving] = true and is reserved for an explicit go.
 * Migration never deletes overflow: carried items move into the pack even if the pack is full.
 */
object WorldMigration {
    fun migrateItemId(raw: String): String = when (raw.trim().lowercase()) {
        "wood" -> "fallen_stick"
        "fiber" -> "fiber_strands"
        "stone" -> "pebble"
        else -> ItemCatalog.normalizeId(raw)
    }

    private fun migratedYield(kind: NodeKind): String = when (kind) {
        NodeKind.BERRY_BUSH -> "berries"
        NodeKind.DEAD_BRANCH -> "fallen_stick"
        NodeKind.FIBER_PLANT -> "fiber_strands"
        NodeKind.LOOSE_STONE -> "pebble"
        NodeKind.SEED_HEADS -> "seeds"
        NodeKind.ROCK -> "rock"
        NodeKind.FALLEN_LOG -> "fallen_log"
        NodeKind.BOULDER -> "boulder"
        NodeKind.STANDING_TREE -> "standing_tree"
    }

    fun toV4(state: WorldState, allowLiving: Boolean = false): WorldState {
        if (state.schemaVersion >= 4) return state
        if (state.kind == WorldKind.LIVING && !allowLiving) {
            throw WorldMigrationRequiredException(
                "Living world schema ${state.schemaVersion} was not migrated. Migration needs explicit approval.",
            )
        }
        val nodes = state.nodes.map { node ->
            val hasNewYield = node.itemId.isNotBlank()
            node.copy(
                itemId = if (hasNewYield) node.itemId else migratedYield(node.kind),
                maxAmount = if (node.maxAmount > 0) node.maxAmount else node.amount,
            )
        }
        val resident = state.resident
        val pack = ArrayList<ItemStack>()
        for (stack in resident.pack) pack += ItemStack(migrateItemId(stack.itemId), stack.count)
        for ((key, count) in resident.inventory) {
            if (count <= 0) continue
            val id = migrateItemId(key)
            val index = pack.indexOfFirst { it.itemId == id }
            if (index >= 0) pack[index] = pack[index].copy(count = pack[index].count + count)
            else pack += ItemStack(id, count)
        }
        val hand = resident.hand?.let { hand ->
            val id = migrateItemId(hand.itemId)
            val size = state.config.generation.sizeOf(id)
            if (ItemCatalog.isPassiveCarried(id) || size != com.gemmavillage.core.config.ItemSize.MEDIUM) {
                val index = pack.indexOfFirst { it.itemId == id }
                if (index >= 0) pack[index] = pack[index].copy(count = pack[index].count + hand.count)
                else pack += ItemStack(id, hand.count)
                null
            } else {
                ItemStack(id, hand.count)
            }
        }
        val migratedResident = resident.copy(
            inventory = emptyMap(),
            pack = pack,
            hand = hand,
        )
        return state.copy(
            schemaVersion = 4,
            nodes = nodes,
            resident = migratedResident,
            migrationNote = "Explicit schema 3 to 4 migration (${state.kind.name}).",
        )
    }
}
