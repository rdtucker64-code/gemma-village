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

    /**
     * Replace legacy pile-of-wood resource nodes with fallen stick ground items at the same
     * places and counts. TEST worlds run this on load, including schema-4 test snapshots.
     */
    fun migrateFallenStickNodes(state: WorldState): WorldState {
        val legacy = state.nodes.filter { it.kind == NodeKind.DEAD_BRANCH }
        if (legacy.isEmpty()) return state
        val usedIds = state.placed.map { it.id }.toMutableSet()
        var stickSeq = 1
        fun nextStickId(): String {
            while (true) {
                val candidate = "fallen_stick_$stickSeq"
                stickSeq++
                if (usedIds.add(candidate)) return candidate
            }
        }
        val sticks = legacy.mapNotNull { node ->
            if (node.amount <= 0) return@mapNotNull null
            PlacedThing(
                id = nextStickId(),
                x = node.x,
                y = node.y,
                kind = PlacedKind.GROUND_ITEM,
                itemId = "fallen_stick",
                count = node.amount,
            )
        }
        val note = "Fallen stick ground items replace wood nodes."
        val mergedNote = if (state.migrationNote.isBlank()) note else "${state.migrationNote} $note"
        return state.copy(
            nodes = state.nodes.filterNot { it.kind == NodeKind.DEAD_BRANCH },
            placed = state.placed + sticks,
            migrationNote = mergedNote,
        )
    }

    fun toV4(state: WorldState, allowLiving: Boolean = false): WorldState {
        if (state.schemaVersion >= 4) {
            return if (state.kind == WorldKind.TEST) migrateFallenStickNodes(state) else state
        }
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
        val migrated = state.copy(
            schemaVersion = 4,
            nodes = nodes,
            resident = migratedResident,
            migrationNote = "Explicit schema 3 to 4 migration (${state.kind.name}).",
        )
        return migrateFallenStickNodes(migrated)
    }

    /**
     * Explicit schema 4 -> 5 migration (Phase 2C: seasons and animals).
     * Living worlds are blocked unless [allowLiving] = true; Seed 3 is never auto-migrated.
     */
    fun toV5(state: WorldState, allowLiving: Boolean = false): WorldState {
        if (state.schemaVersion >= 5) {
            return if (state.kind == WorldKind.TEST) migrateFallenStickNodes(state) else state
        }
        if (state.kind == WorldKind.LIVING && !allowLiving) {
            throw WorldMigrationRequiredException(
                "Living world schema ${state.schemaVersion} was not migrated. Migration needs explicit approval.",
            )
        }
        val v4 = if (state.schemaVersion < 4) toV4(state, allowLiving) else migrateFallenStickNodes(state)
        val map = WorldGenerator.map(v4.seed)
        val hasAnimals = v4.animals.isNotEmpty()
        val (animals, burrows, nextSeq) = if (hasAnimals) {
            Triple(v4.animals, emptyList<PlacedThing>(), v4.nextThingSeq)
        } else {
            WorldAnimals.spawnInitial(
                seed = v4.seed,
                map = map,
                nodes = v4.nodes,
                homeX = v4.homeX,
                homeY = v4.homeY,
                config = v4.config.generation.animals,
                startSeq = v4.nextThingSeq.coerceAtLeast(v4.placed.size + 1),
            )
        }
        val note = "Explicit schema ${v4.schemaVersion} to 5 migration (${v4.kind.name})."
        val mergedNote = if (v4.migrationNote.isBlank()) note else "${v4.migrationNote} $note"
        return v4.copy(
            schemaVersion = 5,
            animals = animals,
            placed = v4.placed + burrows,
            nextThingSeq = nextSeq,
            migrationNote = mergedNote,
        )
    }

    /**
     * Explicit schema 5 -> 6 migration: two residents with separate homes, bodies, and prompts.
     * TEST worlds get the second resident at the west dry hole on load. Living worlds are blocked
     * unless [allowLiving] = true.
     */
    fun toV6(state: WorldState, allowLiving: Boolean = false): WorldState {
        if (state.schemaVersion >= 6) {
            return if (state.kind == WorldKind.TEST) migrateFallenStickNodes(state) else state
        }
        if (state.kind == WorldKind.LIVING && !allowLiving) {
            throw WorldMigrationRequiredException(
                "Living world schema ${state.schemaVersion} was not migrated to two residents. Migration needs explicit approval.",
            )
        }
        val v5 = if (state.schemaVersion < 5) toV5(state, allowLiving) else migrateFallenStickNodes(state)
        val primary = v5.resident.copy(
            body = v5.body,
            prompts = v5.config.prompts,
            promptPresetId = v5.resident.promptPresetId.ifBlank { "default" },
            homeX = if (v5.resident.homeX >= 0) v5.resident.homeX else v5.homeX,
            homeY = if (v5.resident.homeY >= 0) v5.resident.homeY else v5.homeY,
        )
        val others = if (v5.residents.isNotEmpty()) {
            v5.residents.map { r ->
                r.copy(
                    body = r.body,
                    prompts = r.prompts,
                    homeX = if (r.homeX >= 0) r.homeX else WorldGenerator.HOME2_X,
                    homeY = if (r.homeY >= 0) r.homeY else WorldGenerator.HOME2_Y,
                )
            }
        } else {
            val name = WorldGenerator.secondResidentNameFor(v5.seed, primary.name)
            listOf(
                ResidentState(
                    id = "resident_2",
                    name = name,
                    x = WorldGenerator.HOME2_X,
                    y = WorldGenerator.HOME2_Y,
                    energy = v5.body.startEnergy.coerceIn(0, 100),
                    hunger = v5.body.startHunger.coerceIn(0, 100),
                    health = v5.body.startHealth.coerceIn(v5.body.healthFloor, 100),
                    known = WorldGenerator.revealKnown(WorldGenerator.HOME2_X, WorldGenerator.HOME2_Y, v5.body.sightRadius, emptyList()),
                    eventsSeen = 0,
                    body = v5.body,
                    prompts = v5.config.prompts,
                    promptPresetId = "default",
                    homeX = WorldGenerator.HOME2_X,
                    homeY = WorldGenerator.HOME2_Y,
                ),
            )
        }
        val note = "Explicit schema ${v5.schemaVersion} to 6 migration (${v5.kind.name}): two residents."
        val mergedNote = if (v5.migrationNote.isBlank()) note else "${v5.migrationNote} $note"
        return v5.copy(
            schemaVersion = 6,
            resident = primary,
            residents = others,
            migrationNote = mergedNote,
        )
    }
}
