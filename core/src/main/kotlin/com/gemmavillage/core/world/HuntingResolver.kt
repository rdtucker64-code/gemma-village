package com.gemmavillage.core.world

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * Phase 2C hunting, fishing, netting, snare, and bare-hand carcass processing rules.
 *
 * Uses direct mechanical language (kill, cut, skin, pluck) with deterministic seeded rolls
 * keyed by (seed, slot, rngCounter). All resident-facing labels come from WorldGenConfig.
 */
object HuntingResolver {
    private const val HUNT_SALT = 8803
    private const val RECOVER_SALT = 8819

    private fun roll(state: WorldState, salt: Int): Pair<WorldState, Double> {
        val nextCounter = state.rngCounter + 1L
        val r = WorldAnimals.hash01(state.seed, state.slot, nextCounter.toInt(), salt)
        return state.copy(rngCounter = nextCounter) to r
    }

    private fun clean(raw: String): String =
        ThingResolver.stripRelation(raw).trim().lowercase(Locale.US)

    private fun animalKindFromPhrase(raw: String): AnimalKind? {
        val c = clean(raw)
        if (c.isEmpty()) return null
        return when {
            c in setOf("rabbit", "a rabbit", "the rabbit", "bunny", "hare") || c.startsWith("rabbit_") -> AnimalKind.RABBIT
            c in setOf("bird", "a bird", "the bird") || c.startsWith("bird_") -> AnimalKind.BIRD
            c in setOf("fish", "a fish", "the fish") || c.startsWith("fish_") -> AnimalKind.FISH
            c in setOf("insects", "insect", "bugs", "bug", "flies") || c.startsWith("insects_") -> AnimalKind.INSECTS
            else -> null
        }
    }

    private fun isStreamPhrase(state: WorldState, raw: String): Boolean {
        val c = clean(raw)
        if (c.isEmpty()) return false
        val waterLabel = state.config.generation.terrainLabel(Terrain.WATER).lowercase(Locale.US)
        val streamLabel = state.config.generation.itemLabel("stream").lowercase(Locale.US)
        return c in setOf("stream", "water", "river", "creek", waterLabel, streamLabel)
    }

    private fun nearWater(state: WorldState): Boolean {
        val map = WorldRules.mapOf(state)
        val rx = state.resident.x
        val ry = state.resident.y
        if (map.terrainAt(rx, ry) == Terrain.SHORE || map.terrainAt(rx, ry) == Terrain.WATER) return true
        for (dy in -1..1) {
            for (dx in -1..1) {
                val nx = rx + dx
                val ny = ry + dy
                if (nx in 0 until WORLD_SIZE && ny in 0 until WORLD_SIZE && map.terrainAt(nx, ny) == Terrain.WATER) {
                    return true
                }
            }
        }
        return false
    }

    private fun carriedItemIdMatching(state: WorldState, raw: String): String? {
        val c = clean(raw)
        if (c.isEmpty()) return null
        val gen = state.config.generation
        val carriedIds = buildList {
            state.resident.hand?.let { if (it.count > 0) add(ItemCatalog.normalizeId(it.itemId)) }
            for (stack in CarryRules.packStacks(state.resident)) {
                if (stack.count > 0) add(ItemCatalog.normalizeId(stack.itemId))
            }
        }.distinct()
        return carriedIds.firstOrNull { id ->
            val aliases = ItemCatalog.aliasesFor(id, gen.itemLabel(id))
            c == id || c == gen.itemLabel(id).lowercase(Locale.US) || c in aliases
        }
    }

    /** Bare-hand catch/kill attempt via `take` on a live animal. */
    fun tryBareHandCatch(state: WorldState, animal: AnimalEntity): CallResult {
        if (animal.kind == AnimalKind.INSECTS) {
            return WorldRules.refusePublic(state, "The insects scatter before your hand closes.")
        }
        val reach = max(1, state.body.takeReachTiles)
        val dist = max(abs(animal.x - state.resident.x), abs(animal.y - state.resident.y))
        if (dist > reach) {
            return WorldRules.refusePublic(state, "The ${animal.kind.label} is too far away.")
        }
        val (s0, r) = roll(state, HUNT_SALT)
        val energy = WorldRules.effortEnergyPublic(s0, s0.body.takeEnergy)
        if (r < s0.config.generation.hunting.bareHandCatchChance) {
            return applyKill(s0, animal, energy, "You catch and kill the ${animal.kind.label}.")
        }
        val map = WorldGenerator.map(s0.seed)
        val allowed = when (animal.kind) {
            AnimalKind.RABBIT -> setOf(Terrain.MEADOW)
            AnimalKind.BIRD -> setOf(Terrain.WOODS, Terrain.MEADOW)
            AnimalKind.FISH -> setOf(Terrain.WATER)
            AnimalKind.INSECTS -> setOf(Terrain.MEADOW)
        }
        val fled = WorldAnimals.fleeStep(animal, s0.resident.x, s0.resident.y, map, allowed, s0.homeX, s0.homeY, steps = 2)
        val nextAnimals = s0.animals.map { if (it.id == animal.id) fled else it }
        val next = s0.copy(
            animals = nextAnimals,
            resident = s0.resident.copy(energy = energy, activity = null),
        )
        val missText = if (animal.kind == AnimalKind.FISH) {
            "Your hand closes on water. The fish darts away."
        } else {
            "You lunge at the ${animal.kind.label}, but it bolts away."
        }
        return WorldRules.resultPublic(state, next, missText, "${s0.resident.name} tried to catch a ${animal.kind.label} and missed.", observerDetail = "hunt=bare_hand_miss")
    }

    /**
     * Bare-hand carcass processing via `take` on a dead animal: yields raw meat only;
     * without a sharp edge, hide and bone are not recovered cleanly (D3).
     */
    fun tryBareHandProcess(state: WorldState, carcassId: String, groundPlaced: PlacedThing?): CallResult {
        var s = state
        if (groundPlaced != null) {
            val left = groundPlaced.count - 1
            s = s.copy(
                placed = if (left > 0) {
                    s.placed.map { if (it.id == groundPlaced.id) it.copy(count = left) else it }
                } else {
                    s.placed.filterNot { it.id == groundPlaced.id }
                },
            )
        } else {
            val (afterRemove, removed) = CarryRules.removeCarried(s, carcassId, 1)
            if (removed <= 0) return WorldRules.refusePublic(state, "You do not have a ${s.config.generation.itemLabel(carcassId)}.")
            s = afterRemove
        }
        val routed = CarryRules.routeResult(s, "raw_meat", 1)
        s = routed.state.copy(
            resident = routed.state.resident.copy(
                energy = WorldRules.effortEnergyPublic(s, s.body.takeEnergy),
                activity = null,
            ),
        )
        val label = s.config.generation.itemLabel(carcassId)
        val text = "You pull raw meat from the $label with your hands. Without a sharp edge, no clean hide or bone comes free. ${routeText(s, routed)}"
        return WorldRules.resultPublic(state, s, text, "${s.resident.name} cut meat from a $label by hand.", observerDetail = "process=bare_hand")
    }

    private fun routeText(state: WorldState, routed: RoutedResult): String {
        val gen = state.config.generation
        val label = gen.itemLabel(routed.itemId)
        return when {
            routed.toHand -> "You hold the $label."
            routed.toGround -> "The $label lies on the ground at your feet."
            else -> "You add ${gen.itemCount(routed.itemId, routed.count)} to your pack."
        }
    }

    /**
     * Handle Phase 2C hunting/fishing/bow/net combines before standard TechTree crafting.
     * Returns null when the operands are not a hunting/fishing interaction.
     */
    fun tryCombine(state: WorldState, aRaw: String, bRaw: String): CallResult? {
        val idA = carriedItemIdMatching(state, aRaw)
        val idB = carriedItemIdMatching(state, bRaw)
        val animalA = animalKindFromPhrase(aRaw)
        val animalB = animalKindFromPhrase(bRaw)
        val streamA = isStreamPhrase(state, aRaw)
        val streamB = isStreamPhrase(state, bRaw)

        // 0. Bare hands on a carcass (D3: hands yield meat only).
        val cleanA = clean(aRaw)
        val cleanB = clean(bRaw)
        val handsA = cleanA in setOf("hand", "hands", "bare hand", "bare hands")
        val handsB = cleanB in setOf("hand", "hands", "bare hand", "bare hands")
        if (handsA && idB != null && ItemCatalog.hasTag(idB, ItemCatalog.TAG_CARCASS)) {
            return tryBareHandProcess(state, idB, null)
        }
        if (handsB && idA != null && ItemCatalog.hasTag(idA, ItemCatalog.TAG_CARCASS)) {
            return tryBareHandProcess(state, idA, null)
        }

        // 1. Bow + Arrow (auto-target nearest visible animal) OR Bow/Arrow + Animal (carrying the other).
        val isBowArrow = (idA == "bow" && idB != null && ItemCatalog.hasTag(idB, ItemCatalog.TAG_ARROW)) ||
            (idB == "bow" && idA != null && ItemCatalog.hasTag(idA, ItemCatalog.TAG_ARROW))
        if (isBowArrow) {
            val arrowId = if (idA == "bow") idB!! else idA!!
            return shootBow(state, arrowId, targetKind = null)
        }
        if ((idA == "bow" && animalB != null) || (idB == "bow" && animalA != null)) {
            val kind = animalA ?: animalB!!
            val arrowId = when {
                CarryRules.carriedCount(state, "stone_tipped_arrow") > 0 -> "stone_tipped_arrow"
                CarryRules.carriedCount(state, "arrow") > 0 -> "arrow"
                else -> return WorldRules.refusePublic(state, "You do not have an arrow to shoot.")
            }
            return shootBow(state, arrowId, targetKind = kind)
        }
        if ((idA != null && ItemCatalog.hasTag(idA, ItemCatalog.TAG_ARROW) && animalB != null) ||
            (idB != null && ItemCatalog.hasTag(idB, ItemCatalog.TAG_ARROW) && animalA != null)
        ) {
            val arrowId = if (animalB != null) idA!! else idB!!
            val kind = animalA ?: animalB!!
            if (CarryRules.carriedCount(state, "bow") <= 0) {
                return WorldRules.refusePublic(state, "You need the curved stick with stretched twisted fiber to shoot that.")
            }
            return shootBow(state, arrowId, targetKind = kind)
        }

        // 2. Fishing: fishing_rod + stream OR fiber_net + stream.
        if ((idA == "fishing_rod" && streamB) || (idB == "fishing_rod" && streamA)) {
            return fishStream(state, toolId = "fishing_rod")
        }
        if ((idA == "fiber_net" && streamB) || (idB == "fiber_net" && streamA)) {
            return fishStream(state, toolId = "fiber_net")
        }

        // 3. Netting birds or melee/tool kill on an animal.
        val animalKind = animalA ?: animalB
        val toolId = if (animalA != null) idB else idA
        if (animalKind != null && toolId != null) {
            return meleeOrNetAnimal(state, toolId, animalKind)
        }

        return null
    }

    private fun shootBow(state: WorldState, arrowId: String, targetKind: AnimalKind?): CallResult {
        val visible = WorldAnimals.visibleAnimals(state).filter { it.kind == AnimalKind.RABBIT || it.kind == AnimalKind.BIRD }
        val target = if (targetKind != null) {
            visible.firstOrNull { it.kind == targetKind }
        } else {
            visible.firstOrNull()
        }
        if (target == null) {
            val what = targetKind?.label ?: "animal"
            return WorldRules.refusePublic(state, "There is no $what in view to shoot.")
        }
        val (afterArrow, removed) = CarryRules.removeCarried(state, arrowId, 1)
        if (removed <= 0) return WorldRules.refusePublic(state, "You do not have a ${state.config.generation.itemLabel(arrowId)}.")

        val dist = max(abs(target.x - state.resident.x), abs(target.y - state.resident.y))
        val h = state.config.generation.hunting
        val baseChance = when {
            dist <= 4 -> h.bowHitClose
            dist <= 9 -> h.bowHitMid
            else -> h.bowHitFar
        }
        val tipBonus = if (arrowId == "stone_tipped_arrow") h.tippedArrowBonus else 0.0
        val chance = (baseChance + tipBonus).coerceIn(0.0, 0.95)

        val (s1, hitRoll) = roll(afterArrow, HUNT_SALT)
        val (s2, recRoll) = roll(s1, RECOVER_SALT)
        val energy = WorldRules.effortEnergyPublic(s2, s2.body.combineEnergyPerRound)
        val arrowLabel = s2.config.generation.itemLabel(arrowId)
        val recovered = recRoll < h.arrowRecoveryChance

        var working = s2
        if (recovered) {
            val id = "thing_${working.nextThingSeq}"
            working = working.copy(
                nextThingSeq = working.nextThingSeq + 1,
                placed = working.placed + PlacedThing(id, target.x, target.y, PlacedKind.GROUND_ITEM, arrowId, 1),
            )
        }

        val arrowNote = if (recovered) "The $arrowLabel lands on the ground nearby." else "The $arrowLabel snaps on impact."
        if (hitRoll < chance) {
            val baseText = "You loose the $arrowLabel at the ${target.kind.label} and kill it. $arrowNote"
            return applyKill(working, target, energy, baseText, spawnAtTarget = true)
        }
        val map = WorldGenerator.map(working.seed)
        val allowed = if (target.kind == AnimalKind.RABBIT) setOf(Terrain.MEADOW) else setOf(Terrain.WOODS, Terrain.MEADOW)
        val fled = WorldAnimals.fleeStep(target, working.resident.x, working.resident.y, map, allowed, working.homeX, working.homeY, steps = 2)
        val next = working.copy(
            animals = working.animals.map { if (it.id == target.id) fled else it },
            resident = working.resident.copy(energy = energy, activity = null),
        )
        val text = "You loose the $arrowLabel at the ${target.kind.label}, and miss. The ${target.kind.label} bolts away. $arrowNote"
        return WorldRules.resultPublic(state, next, text, "${working.resident.name} shot at a ${target.kind.label} and missed.", observerDetail = "hunt=bow_miss target=${target.kind.label}")
    }

    private fun meleeOrNetAnimal(state: WorldState, toolId: String, kind: AnimalKind): CallResult {
        if (kind == AnimalKind.INSECTS) {
            return WorldRules.refusePublic(state, "The insects scatter through the air.")
        }
        val target = WorldAnimals.visibleAnimals(state).firstOrNull { it.kind == kind }
            ?: return WorldRules.refusePublic(state, "There is no ${kind.label} in view.")
        val dist = max(abs(target.x - state.resident.x), abs(target.y - state.resident.y))
        val h = state.config.generation.hunting
        val isNet = toolId == "fiber_net"
        val isSpear = ItemCatalog.hasTag(toolId, ItemCatalog.TAG_STONE_HEAD)
        val isWeapon = isSpear || toolId in setOf("sharp_stone", "rock", "fallen_stick")
        if (isNet && kind != AnimalKind.BIRD && kind != AnimalKind.FISH) {
            return WorldRules.refusePublic(state, "The ${kind.label} slips away from the woven sheet.")
        }
        if (!isNet && !isWeapon) {
            return WorldRules.refusePublic(state, "Nothing happens.")
        }
        val maxReach = when {
            isNet -> 2
            isSpear -> 2
            else -> max(1, state.body.takeReachTiles)
        }
        if (dist > maxReach) {
            return WorldRules.refusePublic(state, "The ${kind.label} is too far away.")
        }
        val chance = when {
            isNet -> h.netBirdChance
            isSpear -> h.spearKillChance
            else -> h.toolKillChance
        }
        val (s1, hitRoll) = roll(state, HUNT_SALT)
        val energy = WorldRules.effortEnergyPublic(s1, s1.body.combineEnergyPerRound)
        val toolLabel = s1.config.generation.itemLabel(toolId)
        if (hitRoll < chance) {
            val verbText = if (isNet) {
                "You throw the $toolLabel over the ${kind.label} and kill it."
            } else {
                "You strike the ${kind.label} with the $toolLabel and kill it."
            }
            return applyKill(s1, target, energy, verbText)
        }
        val map = WorldGenerator.map(s1.seed)
        val allowed = when (kind) {
            AnimalKind.RABBIT -> setOf(Terrain.MEADOW)
            AnimalKind.BIRD -> setOf(Terrain.WOODS, Terrain.MEADOW)
            AnimalKind.FISH -> setOf(Terrain.WATER)
            AnimalKind.INSECTS -> setOf(Terrain.MEADOW)
        }
        val fled = WorldAnimals.fleeStep(target, s1.resident.x, s1.resident.y, map, allowed, s1.homeX, s1.homeY, steps = 2)
        val next = s1.copy(
            animals = s1.animals.map { if (it.id == target.id) fled else it },
            resident = s1.resident.copy(energy = energy, activity = null),
        )
        val missText = if (isNet) {
            "You throw the $toolLabel at the ${kind.label}, but it darts clear."
        } else {
            "You strike at the ${kind.label} with the $toolLabel, but it bolts away."
        }
        return WorldRules.resultPublic(state, next, missText, "${s1.resident.name} missed a ${kind.label} with $toolLabel.", observerDetail = "hunt=melee_miss")
    }

    private fun fishStream(state: WorldState, toolId: String): CallResult {
        if (!nearWater(state)) {
            return WorldRules.refusePublic(state, "You are not close enough to the stream.")
        }
        val h = state.config.generation.hunting
        val needed = if (toolId == "fiber_net") h.netFishRounds else h.rodFishRounds
        val chance = if (toolId == "fiber_net") h.netFishChance else h.rodFishChance
        val recipeKey = if (toolId == "fiber_net") "fish_net" else "fish_rod"
        val prev = state.resident.work.firstOrNull { it.recipeId == recipeKey }
        val done = (prev?.roundsDone ?: 0) + 1
        val energy = WorldRules.effortEnergyPublic(state, state.body.combineEnergyPerRound)
        val toolLabel = state.config.generation.itemLabel(toolId)

        if (done < needed) {
            val nextWork = state.resident.work.filterNot { it.recipeId == recipeKey } +
                WorkProgress(recipeKey, "stream", listOf(toolId), done, state.slot)
            val next = state.copy(
                resident = state.resident.copy(
                    energy = energy,
                    activity = null,
                    work = nextWork,
                ),
            )
            val progressText = if (toolId == "fiber_net") {
                "You hold the $toolLabel in the current and wait."
            } else {
                "You hold the $toolLabel over the water and watch the line."
            }
            return WorldRules.resultPublic(state, next, progressText, "${state.resident.name} fished in the stream ($done/$needed).", observerDetail = "fish=progress $done/$needed")
        }

        val liveFish = state.animals
            .filter { it.alive && it.kind == AnimalKind.FISH }
            .minByOrNull { max(abs(it.x - state.resident.x), abs(it.y - state.resident.y)) }
        val (s1, r) = roll(state, HUNT_SALT)
        val cleared = s1.copy(
            resident = s1.resident.copy(
                energy = energy,
                activity = null,
                work = s1.resident.work.filterNot { it.recipeId == recipeKey },
            ),
        )
        if (liveFish != null && r < chance) {
            val withoutFish = cleared.copy(animals = cleared.animals.filterNot { it.id == liveFish.id })
            val routed = CarryRules.routeResult(withoutFish, "dead_fish", 1)
            val text = "You pull a fish from the stream and kill it. ${routeText(routed.state, routed)}"
            return WorldRules.resultPublic(state, routed.state, text, "${state.resident.name} caught a fish with $toolLabel.", observerDetail = "fish=caught tool=$toolId")
        }
        val missText = if (toolId == "fiber_net") {
            "You haul the $toolLabel from the water. It comes up empty."
        } else {
            "You lift the line from the water. Nothing took it."
        }
        return WorldRules.resultPublic(state, cleared, missText, "${state.resident.name} fished and caught nothing.", observerDetail = "fish=miss tool=$toolId")
    }

    private fun applyKill(
        state: WorldState,
        animal: AnimalEntity,
        energy: Int,
        leadText: String,
        spawnAtTarget: Boolean = false,
    ): CallResult {
        val carcassId = WorldAnimals.carcassIdFor(animal.kind)
        var s = state.copy(
            animals = state.animals.filterNot { it.id == animal.id },
            resident = state.resident.copy(energy = energy, activity = null),
        )
        val dist = max(abs(animal.x - s.resident.x), abs(animal.y - s.resident.y))
        val text = if (spawnAtTarget && dist > 1) {
            val id = "thing_${s.nextThingSeq}"
            s = s.copy(
                nextThingSeq = s.nextThingSeq + 1,
                placed = s.placed + PlacedThing(id, animal.x, animal.y, PlacedKind.GROUND_ITEM, carcassId, 1),
            )
            "$leadText A ${s.config.generation.itemLabel(carcassId)} lies ${PlaceText.lookRelation(animal.x - s.resident.x, animal.y - s.resident.y)}."
        } else {
            val routed = CarryRules.routeResult(s, carcassId, 1)
            s = routed.state
            "$leadText ${routeText(s, routed)}"
        }
        return WorldRules.resultPublic(state, s, text, "${s.resident.name} killed a ${animal.kind.label}.", observerDetail = "hunt=kill kind=${animal.kind.label}")
    }

    /** Place a snare on the ground at the resident's feet (never uses the word "snare" in prose). */
    fun handlePlaceSnare(state: WorldState): CallResult {
        val (afterRemove, removed) = CarryRules.removeCarried(state, "snare", 1)
        if (removed <= 0) {
            return WorldRules.refusePublic(state, "You do not have a ${state.config.generation.itemLabel("snare")}.")
        }
        val id = "thing_${afterRemove.nextThingSeq}"
        val placed = PlacedThing(id, afterRemove.resident.x, afterRemove.resident.y, PlacedKind.SNARE, "snare", 1, snareArmed = true, caughtKind = null)
        val next = afterRemove.copy(
            nextThingSeq = afterRemove.nextThingSeq + 1,
            placed = afterRemove.placed + placed,
            resident = afterRemove.resident.copy(
                energy = WorldRules.effortEnergyPublic(afterRemove, afterRemove.body.placeEnergy),
                activity = null,
            ),
        )
        val label = next.config.generation.itemLabel("snare")
        val text = "You set the $label on the ground. The $label is no longer in your hand."
        return WorldRules.resultPublic(state, next, text, "${next.resident.name} set a $label.", observerDetail = "place=snare")
    }

    /** Collect a caught rabbit from a sprung snare (and reset it), or pick up an empty snare. */
    fun handleTakeSnare(state: WorldState, snare: PlacedThing): CallResult {
        val label = state.config.generation.itemLabel("snare")
        val energy = WorldRules.effortEnergyPublic(state, state.body.takeEnergy)
        val caught = snare.caughtKind
        if (caught != null) {
            val carcassId = WorldAnimals.carcassIdFor(caught)
            val resetPlaced = state.placed.map {
                if (it.id == snare.id) it.copy(snareArmed = true, caughtKind = null) else it
            }
            val routed = CarryRules.routeResult(state.copy(placed = resetPlaced), carcassId, 1)
            val next = routed.state.copy(resident = routed.state.resident.copy(energy = energy, activity = null))
            val text = "You take the ${next.config.generation.itemLabel(carcassId)} from the $label and reset it. ${routeText(next, routed)}"
            return WorldRules.resultPublic(state, next, text, "${next.resident.name} checked a $label and took a dead ${caught.label}.", observerDetail = "snare=collect")
        }
        val without = state.copy(placed = state.placed.filterNot { it.id == snare.id })
        val routed = CarryRules.routeResult(without, "snare", 1)
        val next = routed.state.copy(resident = routed.state.resident.copy(energy = energy, activity = null))
        val text = "You pick up the $label. ${routeText(next, routed)}"
        return WorldRules.resultPublic(state, next, text, "${next.resident.name} picked up a $label.", observerDetail = "snare=pickup")
    }
}
