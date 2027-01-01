package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.ItemSize
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.tools.V1Tools
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One proposed tool call from the model. Arguments are raw strings; validation is strict. */
data class ActionCall(val tool: String, val arguments: Map<String, String?>)

/** Result of validating and applying one tool call. */
data class CallResult(
    val state: WorldState,
    val applied: Boolean,
    val resultText: String,
    val event: PublicEvent? = null,
    val journalEntry: JournalEntry? = null,
    val startJournalTurn: Boolean = false,
    val endTurn: Boolean = false,
    /** True when the call was malformed, unknown, inactive in this turn, or missing arguments. */
    val invalid: Boolean = false,
    /** Observer-only detail: recipe id, progress rounds, slip result, refusal reason. */
    val observerDetail: String = "",
    /** Nearest valid alternative when the refusal is fixable. */
    val offer: RefusalOffer? = null,
    /** True when the attempt costs no in-world turn time (walk, talk attempt, short exchange). */
    val noTimeCost: Boolean = false,
    /** True when accumulated talk exchange time reached the turn-loss threshold. */
    val forceTurn: Boolean = false,
)

data class SleepResult(
    val state: WorldState,
    val resultText: String,
    val wakeReason: String?,
    val minutes: Int,
)

data class TimeResult(
    val state: WorldState,
    val resultText: String = "",
    val wakeReason: String? = null,
    val minutes: Int = 0,
)

/**
 * The only code that changes world state. Every verb checks range, terrain, stock, inventory,
 * energy, and perceived knowledge before it changes anything. Refusals carry a descriptive
 * physics fact, cost no effort energy, and change nothing else. TurnLoop advances no in-world
 * time for the first refusal in a row; the second consecutive refusal advances 15 minutes.
 * Resident-facing text is plain prose: no clock times, no day numbers, no turn counts, no raw
 * coordinates, no numeric body stats, and no advice or goals.
 */
object WorldRules {
    fun mapOf(state: WorldState): WorldMap = WorldGenerator.map(state.seed)

    /** Sight radius at the resident's tile: larger on the upper rocks vantage. */
    fun effectiveSightRadius(state: WorldState, map: WorldMap = mapOf(state)): Int =
        WorldGenerator.sightRadius(state, map)

    /** Walk energy: 1 per 5 tiles, at least 1 and at most 3. */
    fun walkEnergyCost(state: WorldState, tiles: Int): Int {
        if (!state.config.body.energyEnabled || tiles <= 0) return 0
        val per = state.body.walkTilesPerEnergyUnit.coerceAtLeast(1)
        val raw = (tiles + per - 1) / per
        return raw.coerceIn(state.body.walkMinEnergy, state.body.walkMaxEnergy)
    }

    private fun refuse(
        state: WorldState,
        text: String,
        invalid: Boolean = false,
        observerDetail: String = "",
        offer: RefusalOffer? = null,
        noTimeCost: Boolean = false,
    ): CallResult = CallResult(state, false, text, invalid = invalid, observerDetail = observerDetail, offer = offer, noTimeCost = noTimeCost)

    private fun result(
        original: WorldState,
        updated: WorldState,
        text: String,
        eventText: String?,
        applied: Boolean = true,
        journalEntry: JournalEntry? = null,
        endTurn: Boolean = false,
        observerDetail: String = "",
        noTimeCost: Boolean = false,
        forceTurn: Boolean = false,
    ): CallResult {
        if (!applied) return CallResult(original, false, text, observerDetail = observerDetail, noTimeCost = noTimeCost, forceTurn = forceTurn)
        var state = updated
        val alerts = ArrayList<String>()
        alerts += AlertRules.bodyAlerts(
            original.resident,
            updated.resident,
            updated.body,
            updated.config.body,
        )
        if (original.resident.x != updated.resident.x || original.resident.y != updated.resident.y) {
            alerts += AlertRules.coverAlerts(original, updated)
        }
        if (alerts.isNotEmpty()) {
            state = state.copy(
                resident = state.resident.copy(pendingAlerts = state.resident.pendingAlerts + alerts),
            )
        }
        var event: PublicEvent? = null
        if (eventText != null) {
            val id = state.nextEventId
            event = PublicEvent(id = id, slot = state.slot, text = eventText)
            state = state.copy(nextEventId = id + 1, events = state.events + event)
        }
        return CallResult(
            state = state,
            applied = true,
            resultText = text,
            event = event,
            journalEntry = journalEntry,
            endTurn = endTurn,
            observerDetail = observerDetail,
            noTimeCost = noTimeCost,
            forceTurn = forceTurn,
        )
    }

    private fun appendEvent(state: WorldState, text: String, slot: Long = state.slot): WorldState {
        val id = state.nextEventId
        return state.copy(nextEventId = id + 1, events = state.events + PublicEvent(id, slot, text))
    }

    private fun clearActivity(resident: ResidentState): ResidentState =
        if (resident.activity == null) resident else resident.copy(activity = null)

    /** True when the body is spent enough that a called rest becomes a long sleep. */
    fun spentEnergy(state: WorldState): Boolean =
        state.config.body.energyEnabled && state.resident.energy < state.body.spentEnergyThreshold

    /**
     * Rest and sleep are refused while energy is above the configured threshold (default 50).
     * The refusal is a plain sensation with no effort cost, and it counts as a physics refusal
     * for time (first refusal free, the next one in a row advances time).
     */
    private fun restRefusal(state: WorldState): CallResult? {
        if (!state.config.body.energyEnabled) return null
        if (state.resident.energy <= state.body.restRefusalAboveEnergy) return null
        val prompt = BodySensations.restRefusalLine(state.body)
        return refuse(
            state,
            prompt,
            offer = RefusalOffer(RefusalOfferKind.DO_NOTHING, prompt = prompt),
        )
    }

    private fun zeroEnergyRefusal(state: WorldState, tool: String): String? {
        if (!state.config.body.energyEnabled) return null
        if (state.resident.energy > 0) return null
        if (tool !in V1Tools.EFFORT_VERBS) return null
        return when (tool) {
            "walk_to", "follow" -> "Your legs will not carry you. You have no energy to walk."
            "eat" -> "Your arms will not lift the food to your mouth."
            else -> "Your arms will not lift. You have no energy for that."
        }
    }

    /** Strict argument check against the shared v1 tool catalog. Returns an error message or null. */
    private fun validateArgs(call: ActionCall): String? {
        val spec = V1Tools.BY_NAME[call.tool] ?: return "There is no action named \"${call.tool}\"."
        val known = spec.params.map { it.name }.toSet()
        val unknown = call.arguments.keys - known
        if (unknown.isNotEmpty()) {
            return "${call.tool} does not take \"${unknown.sorted().first()}\"."
        }
        for (param in spec.params) {
            val raw = call.arguments[param.name]
            if (raw == null) {
                if (param.required) return "${call.tool} needs ${param.name}."
                continue
            }
            if (param.type == "integer") {
                val clean = raw.trim()
                if (clean.toIntOrNull() == null) return "${param.name} must be a whole number."
            } else if (param.required && raw.isBlank()) {
                return "${call.tool} needs ${param.name}."
            }
        }
        return null
    }

    /** Percent of the context budget at which a journal/compression round starts. */
    const val CONTEXT_GUARD_PERCENT = 70

    /** Tokens used by the current conversation window (seed + updates + replies). */
    fun contextUsedTokens(state: WorldState): Int =
        state.resident.contextSeedTokens + state.resident.contextUpdateTokens + state.resident.contextReplyTokens

    /**
     * Token limit that starts a compression round: 70% of the context budget, capped so the
     * next reply's output reserve still fits in the context budget.
     */
    fun contextGuardLimit(contextTokens: Int, maxOutputTokens: Int): Int =
        min((contextTokens * CONTEXT_GUARD_PERCENT) / 100, contextTokens - maxOutputTokens).coerceAtLeast(1)

    /**
     * True when a journal round is due: before sleep, or when the estimated context reaches
     * the 70% guard. The old fixed every-24-replies compression is replaced by this guard.
     */
    fun compressionDue(
        state: WorldState,
        contextTokens: Int = ModelRunSettings.DEFAULT_CONTEXT_TOKENS,
        maxOutputTokens: Int = 1024,
        nextUpdateTokens: Int = 0,
    ): Boolean {
        if (state.resident.pendingSleep != null) return true
        if (contextTokens <= 0 || !state.resident.conversationSeeded) return false
        val limit = contextGuardLimit(contextTokens, maxOutputTokens)
        return contextUsedTokens(state) + nextUpdateTokens >= limit
    }

    /** The kind of turn due next for an awake resident. */
    fun turnKindDue(
        state: WorldState,
        contextTokens: Int = ModelRunSettings.DEFAULT_CONTEXT_TOKENS,
        maxOutputTokens: Int = 1024,
        nextUpdateTokens: Int = 0,
    ): TurnKind =
        if (compressionDue(state, contextTokens, maxOutputTokens, nextUpdateTokens)) TurnKind.JOURNAL else TurnKind.ACTION

    /**
     * Validate and apply one tool call. Time advancement is not done here: TurnLoop applies the
     * flat-time reply rule (action +15 minutes, first information-only reply +0, second in a row
     * +15, first physics refusal +0, second consecutive refusal +15, sleep until wake in one
     * reply). Every offered action verb stays in the stable list; impossible calls refuse with
     * physics facts and no effort energy cost.
     */
    fun apply(state: WorldState, turnKind: TurnKind, call: ActionCall, nowEpochMs: Long = 0L): CallResult {
        V1Tools.BY_NAME[call.tool]
            ?: return refuse(state, "There is no action named \"${call.tool}\".", invalid = true)
        if (turnKind == TurnKind.JOURNAL) {
            return refuse(state, "Nothing happens. This turn is only for writing in the journal.", invalid = true)
        }
        val legacyBodyVerb = turnKind == TurnKind.ACTION && call.tool in V1Tools.LEGACY_INTERNAL_VERBS
        val offered = V1Tools.offeredIn(state, turnKind)
        if (call.tool !in offered && !legacyBodyVerb) {
            val text = if (turnKind == TurnKind.ACTION && call.tool == "write_journal") {
                "A journal entry is written only when asked what happened and what you want to remember."
            } else {
                "Nothing happens. That act does nothing here."
            }
            return refuse(state, text, invalid = true)
        }
        validateArgs(call)?.let { return refuse(state, it, invalid = true) }

        if (state.resident.asleep) return refuse(state, "You are asleep.")

        val applied = if (turnKind == TurnKind.ACTION && call.tool in V1Tools.INFO_VERBS) {
            when (call.tool) {
                "examine" -> handleExamine(state, call)
                else -> refuse(state, "Nothing happens. That act does nothing here.")
            }
        } else {
            zeroEnergyRefusal(state, call.tool)?.let { return refuse(state, it) }
            when (call.tool) {
                "walk_to" -> handleWalkTo(state, call)
                "take" -> handleTake(state, call)
                "eat" -> handleEat(state, call)
                "examine" -> handleExamine(state, call)
                "combine" -> handleCombine(state, call)
                "place" -> handlePlace(state, call)
                "put_in_ground" -> handlePutInGround(state, call)
                "rest" -> restRefusal(state) ?: if (spentEnergy(state)) handleSleep(state) else handleRest(state)
                "do_nothing" -> handleDoNothing(state)
                "sleep" -> restRefusal(state) ?: handleSleep(state)
                "write_journal" -> handleWriteJournal(state, call, nowEpochMs, turnKind)
                "talk_to" -> handleTalkTo(state, call)
                "follow" -> handleFollow(state, call)
                "give" -> handleGive(state, call)
                "accept" -> handleTalkAnswer(state, call, accept = true)
                "decline" -> handleTalkAnswer(state, call, accept = false)
                else -> refuse(state, "Nothing happens. That act does nothing here.")
            }
        }
        if (!applied.applied || turnKind != TurnKind.ACTION || call.tool in V1Tools.TALK_VERBS) return applied
        var nextState = applied.state
        if (nextState.dialogExchanges.isNotEmpty()) nextState = nextState.copy(dialogExchanges = emptyMap())
        if (call.tool != "follow" && nextState.resident.activity is Activity.Following) {
            nextState = nextState.copy(resident = nextState.resident.copy(activity = null))
        }
        return if (nextState == applied.state) applied else applied.copy(state = nextState)
    }

    private fun visibleNodes(state: WorldState, max: Int = 24): List<ResourceNode> {
        val resident = state.resident
        val radius = WorldGenerator.sightRadius(state)
        return state.nodes
            .filter {
                val dx = it.x - resident.x
                val dy = it.y - resident.y
                dx * dx + dy * dy <= radius * radius
            }
            .sortedWith(compareBy({ max(abs(it.x - resident.x), abs(it.y - resident.y)) }, { it.id }))
            .take(max)
    }

    /**
     * Resolves compass directions, landmarks, and plain thing names. Internal ids are hidden
     * input aliases only and need a prior look. Unknown targets refuse with one plain line.
     */
    fun resolveWalkTarget(state: WorldState, raw: String): WalkTarget? = ThingResolver.resolveWalk(state, raw)

    /** Plain name for a tile: the start hole, the thing there, or the terrain. */
    fun placeNameAt(state: WorldState, pos: TilePos): String {
        if (pos == state.home) return "the ${PlaceText.START_NAME}"
        state.nodes.firstOrNull { it.x == pos.x && it.y == pos.y }?.let {
            return "the ${state.config.generation.nodeLabel(it.kind)}"
        }
        state.placed.firstOrNull {
            it.kind == PlacedKind.GROUND_ITEM && it.x == pos.x && it.y == pos.y && it.count > 0
        }?.let { return "the ${PlaceText.placedName(state, it)}" }
        val terrain = mapOf(state).terrainAt(pos.x, pos.y)
        return PlaceText.terrainPhrase(state, terrain).removePrefix("in ").removePrefix("on ")
    }

    private fun effortEnergy(state: WorldState, baseCost: Int, rainExtra: Boolean = false): Int {
        if (!state.config.body.energyEnabled) return state.resident.energy
        val extra = if (rainExtra && WeatherExposure.isExposedToRain(state)) state.body.rainEffortExtra else 0
        return (state.resident.energy - baseCost - extra).coerceAtLeast(0)
    }

    private fun handleWalkTo(state: WorldState, call: ActionCall): CallResult {
        val raw = call.arguments.getValue("target")!!.trim()
        val target = resolveWalkTarget(state, raw)
            ?: return refuse(state, "You do not know that place.")
        return walkToTarget(state, target)
    }

    private fun walkToTarget(state: WorldState, target: WalkTarget): CallResult {
        if (target.blocked != null) return refuse(state, target.blocked)
        val x = target.pos.x
        val y = target.pos.y
        val map = mapOf(state)
        val terrain = map.terrainAt(x, y)
        if (terrain == Terrain.WATER || terrain == Terrain.STREAM) return refuse(state, "That place is water. It cannot be walked to.")
        if (terrain == Terrain.BROKEN_BRIDGE) return refuse(state, "That is the platform above the water, missing middle. It cannot be crossed.")

        val resident = clearActivity(state.resident)
        val path = Pathfinder.find(map, resident.pos, target.pos)
            ?: return refuse(state, "There is no path from here to ${target.label}.")
        val steps = path.size - 1
        if (steps == 0) {
            val updated = state.copy(resident = resident)
            return result(
                state,
                updated,
                "You are already at ${target.label}.",
                "${resident.name} stood at ${target.label}.",
            )
        }

        val destination = target.pos
        val energy = if (state.config.body.energyEnabled) {
            (resident.energy - walkEnergyCost(state, steps)).coerceAtLeast(0)
        } else {
            resident.energy
        }
        val destSight = WorldGenerator.sightRadiusAt(state, destination, map)
        val movedResident = resident.copy(
            x = destination.x,
            y = destination.y,
            energy = energy,
            activity = null,
            known = WorldGenerator.revealKnown(destination.x, destination.y, destSight, resident.known),
        )
        val updated = state.copy(resident = movedResident)
        val text = if (target.direction) "You walk ${target.label}." else "You walk to ${target.label}."
        val event = "${resident.name} walked ${if (target.direction) target.label else "to ${target.label}"}."
        return result(state, updated, text, event)
    }

    private fun carriedRaw(state: WorldState, raw: String): Pair<String, Int>? {
        val gen = state.config.generation
        val stripped = ThingResolver.stripRelation(raw).trim()
        val clean = stripped.lowercase(Locale.US)
        if (clean.isEmpty()) return null
        // Legacy inventory exact key first (old fixtures use "wood" and "stone").
        if (state.resident.pack.isEmpty() && state.resident.hand == null) {
            val legacyKey = state.resident.inventory.keys.firstOrNull { it.equals(stripped, ignoreCase = true) }
            if (legacyKey != null) {
                val n = state.resident.inventory[legacyKey] ?: 0
                if (n > 0) return legacyKey to n
            }
        }
        for (stack in CarryRules.allStacks(state.resident)) {
            val id = ItemCatalog.normalizeId(stack.itemId)
            if (ItemCatalog.aliasesFor(id, gen.itemLabel(id)).any { it == clean }) return stack.itemId to stack.count
        }
        val found = gen.findItemId(stripped) ?: return null
        val norm = ItemCatalog.normalizeId(found)
        val count = CarryRules.carriedCount(state, norm)
        if (count > 0) return norm to count
        return null
    }

    private fun packMessage(state: WorldState, itemId: String, taken: Int): String =
        "You add ${state.config.generation.itemCount(itemId, taken)} to your pack."

    private fun handleTake(state: WorldState, call: ActionCall, exactRef: ThingRef? = null): CallResult {
        val target = call.arguments.getValue("target")!!.trim()
        val count = call.arguments["count"]?.trim()?.toInt() ?: 1
        if (count < 1) return refuse(state, "The count must be at least 1.")
        val gen = state.config.generation
        val resident = state.resident
        val reach = state.body.takeReachTiles
        val looksInternal = target.contains('_') || state.nodes.any { it.id.equals(target, ignoreCase = true) }
        val ref = exactRef ?: if (looksInternal) {
            ThingResolver.find(state, target, requirePerceivedId = true)
        } else {
            ThingResolver.find(state, target, requirePerceivedId = false)
        }
        if (ref == null) {
            val cleanTarget = ThingResolver.stripRelation(target).trim().lowercase(Locale.US)
            // Bare-hand carcass processing when taking "meat" / "raw meat" while carrying or standing by a carcass (D3).
            if (cleanTarget in setOf("meat", "raw meat", "fresh meat")) {
                val carriedCarcass = listOf("dead_rabbit", "dead_bird", "dead_fish").firstOrNull { CarryRules.carriedCount(state, it) > 0 }
                if (carriedCarcass != null) return HuntingResolver.tryBareHandProcess(state, carriedCarcass, null)
                val groundCarcass = state.placed.firstOrNull { p ->
                    p.kind == PlacedKind.GROUND_ITEM && p.itemId != null &&
                        ItemCatalog.hasTag(p.itemId, ItemCatalog.TAG_CARCASS) &&
                        max(abs(p.x - resident.x), abs(p.y - resident.y)) <= reach
                }
                if (groundCarcass != null) return HuntingResolver.tryBareHandProcess(state, groundCarcass.itemId!!, groundCarcass)
            }
            // Bare-hand catch/kill attempt on a visible live animal (D1).
            val animalKind = when {
                cleanTarget in setOf("rabbit", "bunny", "hare") || cleanTarget.startsWith("rabbit_") -> AnimalKind.RABBIT
                cleanTarget in setOf("bird") || cleanTarget.startsWith("bird_") -> AnimalKind.BIRD
                cleanTarget in setOf("fish") || cleanTarget.startsWith("fish_") -> AnimalKind.FISH
                cleanTarget in setOf("insects", "insect", "bugs", "bug") || cleanTarget.startsWith("insects_") -> AnimalKind.INSECTS
                else -> null
            }
            if (animalKind != null) {
                val animal = WorldAnimals.visibleAnimals(state).firstOrNull { it.kind == animalKind }
                if (animal != null) return HuntingResolver.tryBareHandCatch(state, animal)
            }
            return refuse(state, "Nothing is within reach to take.")
        }
        val distance = max(abs(ref.x - resident.x), abs(ref.y - resident.y))
        val node = ref.node
        if (node != null) {
            val nodeLabel = gen.nodeLabel(node.kind)
            if (!node.kind.takeable) return refuse(state, "The $nodeLabel is too large to lift.")
            val itemId = node.yieldItem
            if (!CarryRules.canTakeItem(state, itemId)) return refuse(state, "The $nodeLabel is too large to lift.")
            if (distance > reach) {
                if (node.amount <= 0) return refuse(state, "The $nodeLabel is out of reach.")
                val prompt = "The $nodeLabel is out of reach. Would you like to walk to it?"
                return refuse(
                    state,
                    prompt,
                    offer = RefusalOffer(
                        kind = RefusalOfferKind.WALK_TO_TAKE,
                        prompt = prompt,
                        target = "the $nodeLabel",
                        targetId = node.id,
                    ),
                )
            }
            if (node.amount <= 0) {
                return refuse(
                    state,
                    if (node.kind == NodeKind.BERRY_BUSH) "The $nodeLabel has no berries on it." else "The $nodeLabel has been picked clean.",
                )
            }
            val effective = gen.effectiveYield()
            if (effective <= 0) return refuse(state, "Nothing comes free.")
            val size = CarryRules.effectiveSize(state, itemId)
            var taken = if (node.kind.takeAll) min(node.amount, effective) else min(min(count, node.amount), effective)
            if (size == ItemSize.MEDIUM) taken = min(taken, 1)
            if (taken <= 0) return refuse(state, "Nothing comes free.")
            if (size == ItemSize.SMALL) {
                if (!CarryRules.canAddToPack(state, itemId, taken)) {
                    return refuse(state, if (CarryRules.packUnits(state) + taken > CarryRules.packCapacity(state)) "The pack is full." else "Your arms are full.")
                }
            } else if (size == ItemSize.MEDIUM) {
                if (!CarryRules.handFree(resident)) return refuse(state, "Your hands are full.")
            } else {
                return refuse(state, "The ${gen.itemLabel(itemId)} is too large to lift.")
            }
            val left = if (gen.depletionEnabled) node.amount - taken else node.amount
            var s = if (size == ItemSize.SMALL) {
                CarryRules.addToPack(state, itemId, taken)
            } else {
                CarryRules.addToHand(state, itemId)
            }
            var stingNote = ""
            var nextHealth = s.resident.health
            if (node.kind == NodeKind.BERRY_BUSH && WorldAnimals.insectsNear(state, node.x, node.y)) {
                val stingCounter = s.rngCounter + 1L
                val stingRoll = WorldAnimals.hash01(s.seed, s.slot, stingCounter.toInt(), 9103)
                s = s.copy(rngCounter = stingCounter)
                if (stingRoll < gen.animals.insectStingChance) {
                    nextHealth = (nextHealth - gen.animals.insectStingHealthLoss).coerceAtLeast(s.body.healthFloor)
                    stingNote = " An insect stings your skin."
                }
            }
            s = s.copy(
                resident = clearActivity(s.resident).copy(
                    energy = effortEnergy(state, state.body.takeEnergy, rainExtra = true),
                    health = nextHealth,
                ),
                nodes = s.nodes.map { if (it.id == node.id) it.copy(amount = left) else it },
            )
            val carryText = if (size == ItemSize.SMALL) packMessage(s, itemId, taken) else "You pick up the ${gen.itemLabel(itemId)}."
            val leftText = when {
                left > 0 -> ""
                node.kind == NodeKind.BERRY_BUSH -> " The $nodeLabel has no berries on it."
                else -> " The $nodeLabel is picked clean."
            }
            val text = "You take from the $nodeLabel. $carryText$leftText$stingNote"
            return result(
                state,
                s,
                text,
                "${resident.name} took ${gen.itemCount(itemId, taken)} from the $nodeLabel (${gen.nodeAmountWords(node.kind, left)}).",
            )
        }
        val placed = ref.placed ?: return refuse(state, "Nothing is within reach to take.")
        if (placed.kind == PlacedKind.PLANTED_SEEDS) {
            val matureStage = gen.economy.seedGrowthStages - 1
            if (placed.growthStage < matureStage) {
                return refuse(state, "The seeds are planted in the ground.")
            }
            if (distance > reach) {
                val prompt = "The grown plant is out of reach. Would you like to walk to it?"
                return refuse(
                    state,
                    prompt,
                    offer = RefusalOffer(RefusalOfferKind.WALK_TO_TAKE, prompt, "the grown plant", placed.id),
                )
            }
            // D6: Mature planted seeds yield berries + 1 seed and reset to stage 1 (farming loop).
            val hoursPerStage = gen.economy.seedGrowthHours / (gen.economy.seedGrowthStages - 1).coerceAtLeast(1)
            val resetPlaced = state.placed.map {
                if (it.id == placed.id) it.copy(growthStage = 1, growthHours = hoursPerStage) else it
            }
            var s = state.copy(placed = resetPlaced)
            val rBerries = CarryRules.routeResult(s, "berries", 2)
            s = rBerries.state
            val rSeeds = CarryRules.routeResult(s, "seeds", 1)
            s = rSeeds.state.copy(
                resident = clearActivity(rSeeds.state.resident).copy(
                    energy = effortEnergy(state, state.body.takeEnergy, rainExtra = true),
                ),
            )
            val text = "You harvest ${gen.itemCount("berries", 2)} and ${gen.itemCount("seeds", 1)} from the grown plant. The stems remain in the earth."
            return result(state, s, text, "${resident.name} harvested a grown plant.", observerDetail = "harvest=planted_seeds")
        }
        if (placed.kind == PlacedKind.SNARE) {
            if (distance > reach) {
                val snareLabel = gen.itemLabel("snare")
                val prompt = "The $snareLabel is out of reach. Would you like to walk to it?"
                return refuse(
                    state,
                    prompt,
                    offer = RefusalOffer(RefusalOfferKind.WALK_TO_TAKE, prompt, "the $snareLabel", placed.id),
                )
            }
            return HuntingResolver.handleTakeSnare(state, placed)
        }
        if (placed.kind != PlacedKind.GROUND_ITEM && placed.kind != PlacedKind.BURIED_ITEM) {
            val label = PlaceText.placedName(state, placed)
            return refuse(state, "The $label cannot be lifted.")
        }
        val itemId = placed.itemId ?: return refuse(state, "Nothing is within reach to take.")
        val label = gen.itemLabel(itemId)
        if (!CarryRules.canTakeItem(state, itemId)) return refuse(state, "The $label is too large to lift.")
        if (distance > reach) {
            val prompt = "The $label is out of reach. Would you like to walk to it?"
            return refuse(
                state,
                prompt,
                offer = RefusalOffer(
                    kind = RefusalOfferKind.WALK_TO_TAKE,
                    prompt = prompt,
                    target = "the $label",
                    targetId = placed.id,
                ),
            )
        }
        val size = CarryRules.effectiveSize(state, itemId)
        var taken = min(count, placed.count)
        if (size == ItemSize.MEDIUM) taken = min(taken, 1)
        if (taken <= 0) return refuse(state, "Nothing is there to take.")
        if (size == ItemSize.SMALL && !CarryRules.canAddToPack(state, itemId, taken)) {
            return refuse(state, if (CarryRules.packUnits(state) + taken > CarryRules.packCapacity(state)) "The pack is full." else "Your arms are full.")
        }
        if (size == ItemSize.MEDIUM && !CarryRules.handFree(resident)) return refuse(state, "Your hands are full.")
        var s = if (size == ItemSize.SMALL) CarryRules.addToPack(state, itemId, taken) else CarryRules.addToHand(state, itemId)
        val left = placed.count - taken
        s = s.copy(
            resident = clearActivity(s.resident).copy(energy = effortEnergy(state, state.body.takeEnergy, rainExtra = true)),
            placed = if (left > 0) s.placed.map { if (it.id == placed.id) it.copy(count = left) else it } else s.placed.filterNot { it.id == placed.id },
        )
        val carryText = if (size == ItemSize.SMALL) packMessage(s, itemId, taken) else "You pick up the $label."
        return result(state, s, "You take from the ground. $carryText", "${resident.name} took ${gen.itemCount(itemId, taken)} from the ground.")
    }

    private fun eatInReachOffer(state: WorldState, raw: String): RefusalOffer? {
        val gen = state.config.generation
        val resident = state.resident
        val reach = state.body.takeReachTiles
        val requestedId = gen.findItemId(raw)?.let { ItemCatalog.normalizeId(it) }
        val clean = ThingResolver.stripRelation(raw).trim().lowercase(Locale.US)
            .removePrefix("the ").removePrefix("a ").removePrefix("an ").trim()
        fun distance(x: Int, y: Int): Int = max(abs(x - resident.x), abs(y - resident.y))
        fun matchesItem(itemId: String): Boolean {
            val norm = ItemCatalog.normalizeId(itemId)
            if (requestedId != null && norm == requestedId) return true
            val label = gen.itemLabel(norm).lowercase(Locale.US)
            val names = ItemCatalog.aliasesFor(norm, gen.itemLabel(norm))
            return clean == norm || clean == norm.replace('_', ' ') || clean == label ||
                clean in names || clean.replace('_', ' ') in names
        }
        fun words(itemId: String): String =
            gen.itemCount(itemId, 2).substringAfter(' ', gen.itemLabel(itemId))

        val effective = gen.effectiveYield()
        val node = state.nodes
            .filter { node ->
                val norm = ItemCatalog.normalizeId(node.yieldItem)
                distance(node.x, node.y) <= reach && node.kind.takeable && node.amount > 0 &&
                    effective > 0 && matchesItem(node.yieldItem) &&
                    CarryRules.canTakeItem(state, norm) &&
                    CarryRules.effectiveSize(state, norm) == ItemSize.SMALL
            }
            .map { node ->
                val norm = ItemCatalog.normalizeId(node.yieldItem)
                val taken = if (node.kind.takeAll) {
                    min(node.amount, effective)
                } else {
                    min(1, min(node.amount, effective))
                }
                node to taken
            }
            .filter { (node, taken) ->
                taken > 0 && CarryRules.canAddToPack(state, ItemCatalog.normalizeId(node.yieldItem), taken)
            }
            .sortedWith(compareBy({ (node, _) -> distance(node.x, node.y) }, { (node, _) -> node.id }))
            .firstOrNull()
            ?.first
        if (node != null) {
            val itemId = ItemCatalog.normalizeId(node.yieldItem)
            val prompt = "Would you like to take some ${words(itemId)} to eat?"
            return RefusalOffer(
                kind = RefusalOfferKind.TAKE_TO_EAT,
                prompt = prompt,
                target = "the ${gen.nodeLabel(node.kind)}",
                targetId = node.id,
                itemId = itemId,
            )
        }
        val placed = state.placed
            .filter { placed ->
                val itemId = placed.itemId ?: return@filter false
                val norm = ItemCatalog.normalizeId(itemId)
                (placed.kind == PlacedKind.GROUND_ITEM || placed.kind == PlacedKind.BURIED_ITEM) &&
                    placed.count > 0 && distance(placed.x, placed.y) <= reach &&
                    matchesItem(itemId) && CarryRules.canTakeItem(state, norm) &&
                    CarryRules.effectiveSize(state, norm) == ItemSize.SMALL &&
                    CarryRules.canAddToPack(state, norm, 1)
            }
            .sortedWith(compareBy({ placed -> distance(placed.x, placed.y) }, { placed -> placed.id }))
            .firstOrNull()
        if (placed != null) {
            val itemId = ItemCatalog.normalizeId(placed.itemId.orEmpty())
            val prompt = "Would you like to take some ${words(itemId)} to eat?"
            return RefusalOffer(
                kind = RefusalOfferKind.TAKE_TO_EAT,
                prompt = prompt,
                target = PlaceText.placedName(state, placed),
                targetId = placed.id,
                itemId = itemId,
            )
        }
        return null
    }

    private fun handleEat(state: WorldState, call: ActionCall): CallResult {
        val raw = call.arguments.getValue("item")!!.trim()
        val gen = state.config.generation
        val found = carriedRaw(state, raw)
        if (found == null) {
            val label = gen.findItemId(raw)?.let { gen.itemLabel(it) }
            val offer = eatInReachOffer(state, raw)
            if (offer != null) return refuse(state, offer.prompt, offer = offer)
            return refuse(state, if (label != null) "You do not carry any $label." else "You do not carry anything like that.")
        }
        val itemId = found.first
        val norm = ItemCatalog.normalizeId(itemId)
        val itemLabel = gen.itemLabel(itemId).let { if (it == itemId && ItemCatalog.BY_ID[itemId] != null) ItemCatalog.defaultLabel(itemId) else it }
        val resident = clearActivity(state.resident)

        if (gen.food.isEdible(itemId) || gen.food.isEdible(norm)) {
            val foodId = if (gen.food.isEdible(itemId)) itemId else norm
            val (removedState, removed) = CarryRules.removeCarried(state, itemId, 1)
            if (removed <= 0) return refuse(state, "You do not carry any $itemLabel.")
            val r = removedState.resident
            val hungerBefore = r.hunger
            var hunger = hungerBefore
            if (state.config.body.hungerEnabled) {
                hunger = (hunger - gen.food.hungerFor(foodId, state.body)).coerceAtLeast(0)
            }
            val health = (r.health + gen.food.healthFor(foodId, state.body)).coerceAtMost(100)
            var energy = r.energy
            if (state.config.body.energyEnabled) {
                energy = (energy - state.body.eatEnergy).coerceAtLeast(0)
            }
            val updated = removedState.copy(
                resident = clearActivity(removedState.resident).copy(
                    hunger = hunger,
                    health = health,
                    energy = energy,
                ),
            )
            val delta = BodySensations.hungerDeltaLine(
                hungerBefore,
                hunger,
                state.body,
                state.config.body.hungerEnabled,
            )
            val text = if (delta != null) "You ate the $itemLabel. $delta" else "You ate the $itemLabel."
            return result(state, updated, text, "${resident.name} ate $itemLabel.")
        }

        // Non-food: a mild fact and a small energy cost. The item stays. No health loss.
        var energy = resident.energy
        if (state.config.body.energyEnabled) {
            energy = (energy - state.body.nonFoodEatEnergy).coerceAtLeast(0)
        }
        val updated = state.copy(resident = resident.copy(energy = energy))
        val property = ItemCatalog.byId(norm)?.property ?: "solid"
        val text = if (norm in setOf("fallen_log", "rock", "boulder", "standing_tree", "wood", "stone") || property == "solid" || property == "hard" && norm !in setOf("berries")) {
            "You bite the $itemLabel. It is hard; your teeth do not break it. It stays in your pack."
        } else {
            "You bite the $itemLabel. It is $property; your teeth do not break it. It stays in your pack."
        }
        return result(state, updated, text, "${resident.name} tried to eat $itemLabel.")
    }

    private fun handleExamine(state: WorldState, call: ActionCall): CallResult {
        val raw = call.arguments.getValue("target")!!.trim()
        val reply = ThingResolver.examine(state, raw) ?: return refuse(state, "Nothing like that is in view.")
        if (reply.tooFar) {
            val ref = ThingResolver.find(state, raw, maxDistance = effectiveSightRadius(state))
            val target = ThingResolver.stripRelation(raw).trim().ifEmpty { raw.trim() }
            val name = reply.text.substringBefore(" is too far away").removePrefix("The ")
            val prompt = if (name.isNotBlank() && reply.text.contains(" is too far away")) {
                "The $name is too far away. Would you like to walk to it?"
            } else {
                "It is too far away. Would you like to walk to it?"
            }
            return refuse(
                state,
                prompt,
                offer = RefusalOffer(
                    kind = RefusalOfferKind.WALK_CLOSER_EXAMINE,
                    prompt = prompt,
                    target = target,
                    targetId = ref?.id.orEmpty(),
                ),
            )
        }
        // Examining refreshes perception for the target node.
        val node = reply.node
        var updated = state
        if (node != null) {
            val existing = state.resident.perception?.nodes.orEmpty()
            val distance = max(abs(node.x - state.resident.x), abs(node.y - state.resident.y))
            val entry = PerceivedNode(node.id, node.kind, node.x, node.y, node.amount, distance <= state.body.takeReachTiles)
            val next = existing.filterNot { it.id == node.id } + entry
            updated = state.copy(resident = state.resident.copy(perception = PerceptionMemory(state.slot, next)))
        }
        return result(state, updated, reply.text, "${state.resident.name} examined something nearby.")
    }

    private fun handleCombine(state: WorldState, call: ActionCall): CallResult {
        val a = call.arguments.getValue("a")!!.trim()
        val b = call.arguments.getValue("b")!!.trim()
        HuntingResolver.tryCombine(state, a, b)?.let { return it }
        val outcome = CombineResolver.tryCombine(state, a, b)
        if (!outcome.applied) {
            return refuse(state, outcome.text, observerDetail = outcome.observerDetail)
        }
        var s = outcome.state
        if (state.config.body.energyEnabled) {
            val cost = state.body.combineEnergyPerRound
            s = s.copy(resident = clearActivity(s.resident).copy(energy = (s.resident.energy - cost).coerceAtLeast(0)))
        } else {
            s = s.copy(resident = clearActivity(s.resident))
        }
        return result(
            state,
            s,
            outcome.text,
            "${state.resident.name} combined two things.",
            observerDetail = outcome.observerDetail,
        )
    }

    private fun occupiedSpot(state: WorldState, x: Int, y: Int): Boolean =
        state.placed.any { (it.kind == PlacedKind.FIRE || it.kind == PlacedKind.PLATFORM) && it.x == x && it.y == y }

    private fun handlePlace(state: WorldState, call: ActionCall): CallResult {
        val raw = call.arguments.getValue("item")!!.trim()
        val onto = call.arguments["onto"]?.trim().orEmpty()
        val gen = state.config.generation
        val found = carriedRaw(state, raw) ?: return refuse(state, "You do not carry anything like that.")
        val itemId = ItemCatalog.normalizeId(found.first)
        val label = gen.itemLabel(itemId)
        val resident = state.resident

        if (itemId == "snare") {
            return HuntingResolver.handlePlaceSnare(state)
        }

        if (itemId == "burning_stick") {
            if (onto.isNotBlank() && onto.lowercase(Locale.US) != "ground" && onto.lowercase(Locale.US) != "the ground") {
                // Fuel under the burning stick: a carried small fuel or a ground fuel within reach.
                val radius = max(1, state.body.takeReachTiles)
                val groundFuel = state.placed.firstOrNull { placed ->
                    placed.kind == PlacedKind.GROUND_ITEM && placed.x == state.resident.x && placed.y == state.resident.y ||
                        (placed.kind == PlacedKind.GROUND_ITEM && max(abs(placed.x - state.resident.x), abs(placed.y - state.resident.y)) <= radius)
                }?.let { placed ->
                    placed.itemId?.takeIf { ItemCatalog.hasTag(it, ItemCatalog.TAG_FUEL) || it == "stick_bundle" || it == "burning_stick" }
                }
                val carriedFuel = carriedRaw(state, onto)?.let { pair -> ItemCatalog.normalizeId(pair.first).takeIf { ItemCatalog.hasTag(it, ItemCatalog.TAG_FUEL) } }
                val fuelId = groundFuel ?: carriedFuel
                if (fuelId == null) return refuse(state, "There is no fuel there.")
                var s = CarryRules.removeCarried(state, itemId, 1).first
                if (groundFuel != null) {
                    val gf = s.placed.firstOrNull { placed ->
                        placed.kind == PlacedKind.GROUND_ITEM && placed.itemId == groundFuel &&
                            max(abs(placed.x - state.resident.x), abs(placed.y - state.resident.y)) <= radius
                    }
                    if (gf != null) {
                        val left = gf.count - 1
                        s = s.copy(placed = if (left > 0) s.placed.map { if (it.id == gf.id) it.copy(count = left) else it } else s.placed.filterNot { it.id == gf.id })
                    }
                } else {
                    s = CarryRules.removeCarried(s, fuelId, 1).first
                }
                val fireId = "thing_${s.nextThingSeq}"
                val fire = PlacedThing(fireId, state.resident.x, state.resident.y, PlacedKind.FIRE, burnRounds = gen.fire.fireStartRounds)
                s = s.copy(nextThingSeq = s.nextThingSeq + 1, placed = s.placed + fire)
                s = s.copy(resident = clearActivity(s.resident).copy(energy = effortEnergy(state, state.body.placeEnergy)))
                val carriedAway = ArrayList<String>()
                carriedAway += noLongerInPack("burning stick")
                if (groundFuel == null) carriedAway += noLongerInPack(gen.itemLabel(fuelId))
                val fireText = "The fuel catches. A fire burns here. " + carriedAway.joinToString(" ")
                return result(state, s, fireText, "${resident.name} placed a burning stick on fuel.", observerDetail = "place=fire startRounds=${gen.fire.fireStartRounds}")
            }
            // Bare ground: a short-lived ground burning stick, not a fire.
            var s = CarryRules.removeCarried(state, itemId, 1).first
            val id = "thing_${s.nextThingSeq}"
            val placed = PlacedThing(id, state.resident.x, state.resident.y, PlacedKind.GROUND_ITEM, "burning_stick", 1, burnRounds = gen.fire.groundBurningRounds)
            s = s.copy(nextThingSeq = s.nextThingSeq + 1, placed = s.placed + placed)
            s = s.copy(resident = clearActivity(s.resident).copy(energy = effortEnergy(state, state.body.placeEnergy)))
            val groundText = "The burning stick lies on the ground. ${noLongerInPack("burning stick")}"
            return result(state, s, groundText, "${resident.name} set down a burning stick.", observerDetail = "place=ground burning stick rounds=${gen.fire.groundBurningRounds}")
        }

        if (occupiedSpot(state, state.resident.x, state.resident.y)) {
            return refuse(state, "There is already something there.")
        }
        var s = CarryRules.removeCarried(state, found.first, 1).first
        val id = "thing_${s.nextThingSeq}"
        val placed = if (itemId == "flat_wood_stack") {
            PlacedThing(id, state.resident.x, state.resident.y, PlacedKind.PLATFORM, "platform", 1)
        } else {
            PlacedThing(id, state.resident.x, state.resident.y, PlacedKind.GROUND_ITEM, itemId, 1)
        }
        s = s.copy(nextThingSeq = s.nextThingSeq + 1, placed = s.placed + placed)
        s = s.copy(resident = clearActivity(s.resident).copy(energy = effortEnergy(state, state.body.placeEnergy)))
        val text = "You place the $label on the ground. ${noLongerInPack(label)}"
        return result(state, s, text, "${resident.name} placed $label.", observerDetail = "place=${placed.kind.name}")
    }

    private fun handlePutInGround(state: WorldState, call: ActionCall): CallResult {
        val raw = call.arguments.getValue("item")!!.trim()
        val gen = state.config.generation
        val map = mapOf(state)
        val terrain = map.terrainAt(state.resident.x, state.resident.y)
        if (terrain != Terrain.MEADOW && terrain != Terrain.WOODS && terrain != Terrain.ROCK_HOLE) {
            return refuse(state, "The ground here will not take it.")
        }
        if (occupiedSpot(state, state.resident.x, state.resident.y)) return refuse(state, "That spot is occupied.")
        val found = carriedRaw(state, raw) ?: return refuse(state, "You do not carry anything like that.")
        val itemId = ItemCatalog.normalizeId(found.first)
        val label = gen.itemLabel(itemId)
        var s = CarryRules.removeCarried(state, found.first, 1).first
        val id = "thing_${s.nextThingSeq}"
        val placed = if (itemId == "seeds") {
            PlacedThing(id, state.resident.x, state.resident.y, PlacedKind.PLANTED_SEEDS, "seeds", 1)
        } else {
            PlacedThing(id, state.resident.x, state.resident.y, PlacedKind.BURIED_ITEM, itemId, 1)
        }
        s = s.copy(nextThingSeq = s.nextThingSeq + 1, placed = s.placed + placed)
        s = s.copy(resident = clearActivity(s.resident).copy(energy = effortEnergy(state, state.body.putInGroundEnergy)))
        val text = if (placed.kind == PlacedKind.PLANTED_SEEDS) {
            "You put the seeds in the ground. ${noLongerInPack("seeds")}"
        } else {
            "You put the $label in the ground. ${noLongerInPack(label)}"
        }
        return result(state, s, text, "${state.resident.name} put $label in the ground.", observerDetail = "putInGround=${placed.kind.name}")
    }

    private fun noLongerInPack(label: String): String {
        val verb = if (label.endsWith("s", ignoreCase = true)) "are" else "is"
        return "The $label $verb no longer in your pack."
    }

    private fun refById(state: WorldState, id: String): ThingRef? {
        if (id.isBlank()) return null
        state.nodes.firstOrNull { it.id == id }?.let { return ThingRef(node = it) }
        state.placed.firstOrNull { it.id == id }?.let { return ThingRef(placed = it) }
        return null
    }

    /**
     * Run the nearest valid alternative for a pending refusal offer. Acceptance keeps the
     * exact node or placed thing that was offered, so a same-kind neighbor cannot be used
     * by mistake. The turn loop handles time, logs, and confirmations.
     */
    fun applyFallback(state: WorldState, offer: RefusalOffer): CallResult {
        if (state.resident.asleep) return refuse(state, "You are asleep.")
        return when (offer.kind) {
            RefusalOfferKind.DO_NOTHING -> handleDoNothing(state)
            RefusalOfferKind.TAKE_TO_EAT -> {
                val ref = refById(state, offer.targetId)
                    ?: return refuse(state, "Nothing is within reach to take.")
                handleTake(state, ActionCall("take", mapOf("target" to offer.targetId)), exactRef = ref)
            }
            RefusalOfferKind.WALK_TO_TAKE, RefusalOfferKind.WALK_CLOSER_EXAMINE -> {
                zeroEnergyRefusal(state, "walk_to")?.let { return refuse(state, it) }
                val ref = refById(state, offer.targetId)
                val target = if (ref != null) {
                    val label = if (ref.node != null) {
                        "the ${state.config.generation.nodeLabel(ref.node.kind)}"
                    } else {
                        "the ${PlaceText.placedName(state, ref.placed!!)}"
                    }
                    WalkTarget(ref.pos, label)
                } else {
                    resolveWalkTarget(state, offer.target)
                }
                if (target == null) {
                    refuse(state, "You do not know that place.")
                } else {
                    walkToTarget(state, target)
                }
            }
            RefusalOfferKind.WALK_TO_GIVE -> {
                zeroEnergyRefusal(state, "walk_to")?.let { return refuse(state, it) }
                val resident = (if (offer.targetId.isNotBlank()) state.residentById(offer.targetId) else null)
                    ?: resolveOtherResident(state, offer.target)
                if (resident == null) {
                    refuse(state, "You do not know that place.")
                } else {
                    walkNearResident(state, resident)
                }
            }
        }
    }

    private fun handleRest(state: WorldState): CallResult {
        val resident = state.resident
        val body = state.body
        val wasResting = resident.activity == Activity.Resting
        val energyBefore = resident.energy
        var energy = resident.energy
        var used = resident.restGainUsed
        if (state.config.body.energyEnabled && used < body.restMaxEnergyPerAwakePeriod) {
            var gain = min(body.restEnergyPerTurn, body.restMaxEnergyPerAwakePeriod - used)
            if (state.config.body.hungerEnabled && resident.hunger >= body.hungerHighThreshold) gain /= 2
            if (gain > 0) {
                energy = (energy + gain).coerceAtMost(100)
                used += gain
            }
        }
        val updatedResident = resident.copy(
            energy = energy,
            activity = Activity.Resting,
            restGainUsed = used,
            zeroEnergyAwakeHours = 0,
        )
        val updated = state.copy(resident = updatedResident)
        val base = if (wasResting) "You keep resting." else "You rest a while."
        val delta = BodySensations.energyDeltaLine(energyBefore, energy, body, state.config.body.energyEnabled)
        val text = if (delta != null) "$base $delta" else base
        return result(state, updated, text, "${resident.name} rested a while.")
    }

    private fun handleDoNothing(state: WorldState): CallResult {
        val updated = state.copy(resident = clearActivity(state.resident))
        return result(
            state,
            updated,
            "You stay still. Nothing happens.",
            "${state.resident.name} stayed still for a while.",
        )
    }

    private val OTHER_RESIDENT_ALIASES: Set<String> = setOf(
        "other resident", "another resident", "the other resident", "resident", "the resident",
        "other", "the other", "another", "someone", "someone else", "other person", "the other person",
    )

    /** Resolve another resident by id, recorded/known name, or the plain perception name. */
    fun resolveOtherResident(state: WorldState, raw: String): ResidentState? {
        val clean = raw.trim().lowercase(Locale.US)
        val normalized = clean.removePrefix("the ").trim()
        val others = state.residents
        if (raw.isBlank()) return others.singleOrNull()
        others.firstOrNull { it.id.equals(raw.trim(), ignoreCase = true) }?.let { return it }
        others.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) }?.let { return it }
        if ((clean in OTHER_RESIDENT_ALIASES || normalized in OTHER_RESIDENT_ALIASES) && others.size == 1) {
            return others.single()
        }
        return null
    }

    private fun pendingTalkFor(state: WorldState, rawFrom: String): TalkRequest? {
        val pending = state.resident.pendingTalks
        if (pending.isEmpty()) return null
        val raw = rawFrom.trim()
        if (raw.isEmpty()) return pending.firstOrNull()
        val clean = raw.lowercase(Locale.US)
        val normalized = clean.removePrefix("the ").trim()
        pending.firstOrNull { request ->
            val requester = state.residentById(request.fromId)
            request.fromId.equals(raw, ignoreCase = true) ||
                requester?.name?.equals(raw, ignoreCase = true) == true
        }?.let { return it }
        val alias = clean in OTHER_RESIDENT_ALIASES || normalized in OTHER_RESIDENT_ALIASES
        if (alias && pending.size == 1) return pending.single()
        if (alias) {
            return pending.firstOrNull { request ->
                val requester = state.residentById(request.fromId)
                requester != null && requester.id != state.resident.id &&
                    state.residents.count { it.id != state.resident.id } == 1
            }
        }
        return null
    }

    /**
     * Spoken approach to another resident. The attempt costs no time or energy. The receiver
     * answers accept or decline in their own turn. The line enters the shared dialog channel,
     * never a journal or turn history.
     */
    private fun handleTalkTo(state: WorldState, call: ActionCall): CallResult {
        val rawTarget = call.arguments["target"]?.trim().orEmpty()
        val text = call.arguments["text"]?.trim().orEmpty()
        if (text.isEmpty()) return refuse(state, "Say something to talk.", noTimeCost = true)
        val other = resolveOtherResident(state, rawTarget)
            ?: return refuse(state, "There is no one else here to talk to.", noTimeCost = true)
        if (other.paused) return refuse(state, "${TalkRules.labelFor(state.resident, other).replaceFirstChar { it.uppercase() }} is not listening now.", noTimeCost = true)
        val channel = TalkRules.channelId(listOf(state.resident.id, other.id))
        val seq = state.dialogue.count { it.kind == "request" } + 1
        val request = TalkRequest(
            id = "talk_${state.worldId}_${state.resident.id}_${state.slot}_$seq",
            fromId = state.resident.id,
            toId = other.id,
            text = text,
            slot = state.slot,
        )
        var updated = state.updateResident(other.id) { it.copy(pendingTalks = it.pendingTalks + request) }
        updated = updated.copy(
            resident = updated.resident.copy(activity = null),
            dialogue = updated.dialogue + DialogEntry(
                id = request.id,
                channel = channel,
                fromId = state.resident.id,
                toId = other.id,
                text = text,
                slot = state.slot,
                kind = "request",
                minutes = TalkRules.MINUTES_PER_EXCHANGE,
            ),
        )
        val targetLabel = TalkRules.labelFor(state.resident, other)
        return result(
            state,
            updated,
            "You speak to $targetLabel.",
            "${state.resident.name} spoke to ${other.name}.",
            observerDetail = "talk=request to=${other.id} channel=$channel",
            noTimeCost = true,
        )
    }

    /** Receiver accepts or declines one pending talk request in their own turn. */
    private fun handleTalkAnswer(state: WorldState, call: ActionCall, accept: Boolean): CallResult {
        val rawFrom = call.arguments["from"]?.trim().orEmpty()
        val pending = pendingTalkFor(state, rawFrom) ?: return refuse(
            state,
            "There is no one waiting to talk to you.",
            noTimeCost = true,
        )
        val responder = state.resident
        val requester = state.residentById(pending.fromId)
            ?: return refuse(state, "There is no one waiting to talk to you.", noTimeCost = true)
        val channel = TalkRules.channelId(listOf(responder.id, requester.id))
        val requesterLabel = if (accept) requester.name else TalkRules.labelFor(responder, requester)
        val responderLabelForRequester = if (accept) responder.name else TalkRules.labelFor(requester, responder)
        val responderKnown = if (accept) (responder.knownResidents + requester.id).distinct() else responder.knownResidents
        val updatedResponder = responder.copy(
            pendingTalks = responder.pendingTalks.filterNot { it.id == pending.id },
            knownResidents = responderKnown,
            activity = null,
        )
        val requesterKnown = if (accept) (requester.knownResidents + responder.id).distinct() else requester.knownResidents
        val alert = if (accept) {
            "$responderLabelForRequester agreed to talk."
        } else {
            "$responderLabelForRequester declined to talk."
        }
        val responderLabelForRequesterCap = responderLabelForRequester.replaceFirstChar { it.uppercase() }
        val finalAlert = if (accept) alert else "$responderLabelForRequesterCap declined to talk."
        val updatedRequester = requester.copy(
            knownResidents = requesterKnown,
            pendingAlerts = requester.pendingAlerts + (if (accept) "$responderLabelForRequesterCap agreed to talk." else finalAlert),
        )
        val priorExchanges = state.dialogExchanges[channel] ?: 0
        val exchanges = priorExchanges + 1
        val forceTurn = exchanges > TalkRules.FREE_EXCHANGES_PER_PAIR
        val seq = state.dialogue.size + 1
        var updated = state.copy(
            resident = updatedResponder,
            talkMinutes = state.talkMinutes + TalkRules.MINUTES_PER_EXCHANGE,
            dialogExchanges = state.dialogExchanges + (channel to exchanges),
            dialogue = state.dialogue + DialogEntry(
                id = "talk_response_${state.worldId}_${responder.id}_${state.slot}_$seq",
                channel = channel,
                fromId = responder.id,
                toId = requester.id,
                text = call.arguments["text"]?.trim().orEmpty(),
                slot = state.slot,
                kind = if (accept) "accept" else "decline",
                minutes = TalkRules.MINUTES_PER_EXCHANGE,
            ),
        )
        updated = updated.updateResident(requester.id) { updatedRequester }
        val responseText = if (accept) {
            "You agree to talk with $requesterLabel."
        } else {
            "You decline to talk with $requesterLabel."
        }
        return result(
            state,
            updated,
            responseText,
            "${responder.name} ${if (accept) "agreed to talk with" else "declined to talk with"} ${requester.name}.",
            observerDetail = "talk=${if (accept) "accept" else "decline"} from=${requester.id} channel=$channel exchanges=$exchanges minutes=${exchanges * TalkRules.MINUTES_PER_EXCHANGE}",
            noTimeCost = !forceTurn,
            forceTurn = forceTurn,
        )
    }

    private fun residentDistance(a: ResidentState, b: ResidentState): Int =
        max(abs(a.x - b.x), abs(a.y - b.y))

    /** Walk to the target resident's tile; returns the new perspective state and tiles moved. */
    private fun moveNearResident(state: WorldState, target: ResidentState): Pair<WorldState, Int>? {
        val resident = state.resident
        if (resident.x == target.x && resident.y == target.y) return state to 0
        val map = mapOf(state)
        val path = Pathfinder.find(map, resident.pos, target.pos) ?: return null
        val steps = path.size - 1
        if (steps <= 0) return state to 0
        val destination = path.last()
        val energy = if (state.config.body.energyEnabled) {
            (resident.energy - walkEnergyCost(state, steps)).coerceAtLeast(0)
        } else {
            resident.energy
        }
        val destSight = WorldGenerator.sightRadiusAt(state, destination, map)
        val moved = resident.copy(
            x = destination.x,
            y = destination.y,
            energy = energy,
            known = WorldGenerator.revealKnown(destination.x, destination.y, destSight, resident.known),
        )
        return state.copy(resident = moved) to steps
    }

    private fun walkNearResident(state: WorldState, target: ResidentState): CallResult {
        val label = TalkRules.labelFor(state.resident, target)
        val moved = moveNearResident(state, target)
            ?: return refuse(state, "There is no path to $label.")
        val updated = moved.first.copy(resident = clearActivity(moved.first.resident))
        val text = if (moved.second == 0) "You are already near $label." else "You walk to $label."
        return result(
            state,
            updated,
            text,
            if (moved.second == 0) null else "${state.resident.name} walked to ${target.name}.",
        )
    }

    /**
     * Follow another resident. The call walks near the target and sets a persistent Following
     * activity. Each later round moves the follower near the target again until another action
     * stops it. Both the plain perception name and the known name resolve.
     */
    private fun handleFollow(state: WorldState, call: ActionCall): CallResult {
        val raw = call.arguments["target"]?.trim().orEmpty()
        val target = resolveOtherResident(state, raw)
            ?: return refuse(state, "There is no one else here to follow.")
        val label = TalkRules.labelFor(state.resident, target)
        val moved = moveNearResident(state, target)
            ?: return refuse(state, "There is no path to $label.")
        val wasFollowing = (state.resident.activity as? Activity.Following)?.residentId == target.id
        val updatedResident = moved.first.resident.copy(
            activity = Activity.Following(target.id, target.name),
        )
        val updated = moved.first.copy(resident = updatedResident)
        val text = when {
            moved.second == 0 && wasFollowing -> "You stay near $label."
            moved.second == 0 -> "You follow $label."
            else -> "You follow $label. You walk to them."
        }
        val event = if (wasFollowing) null else "${state.resident.name} started following ${target.name}."
        return result(
            state,
            updated,
            text,
            event,
            observerDetail = "follow=${target.id} moved=${moved.second}",
        )
    }

    /** Automatic follow movement for one round. Stops only when another action clears the activity. */
    fun advanceFollowing(state: WorldState): WorldState {
        val activity = state.resident.activity as? Activity.Following ?: return state
        if (state.resident.asleep) return state
        val target = state.residentById(activity.residentId)
        if (target == null) {
            return state.copy(
                resident = state.resident.copy(
                    activity = null,
                    pendingResult = "The resident you followed is gone.",
                ),
            )
        }
        if (state.config.body.energyEnabled && state.resident.energy <= 0) {
            return state.copy(
                resident = state.resident.copy(
                    activity = null,
                    pendingResult = "Your legs will not carry you. You have no energy to walk.",
                ),
            )
        }
        val moved = moveNearResident(state, target) ?: return state
        if (moved.second == 0) return state
        val label = TalkRules.labelFor(state.resident, target)
        val updatedResident = moved.first.resident.copy(
            activity = Activity.Following(target.id, target.name),
            pendingResult = "You follow $label.",
        )
        val updated = moved.first.copy(resident = updatedResident)
        return result(state, updated, "You follow $label.", null).state
    }

    /**
     * Hand a carried item from pack or hand to another resident nearby. Transfer is immediate,
     * the receiver gets a perception note, and the exact item and count move without duplication.
     */
    private fun handleGive(state: WorldState, call: ActionCall): CallResult {
        val rawItem = call.arguments["item"]?.trim().orEmpty()
        val rawTo = call.arguments["to"]?.trim().orEmpty()
        val count = call.arguments["count"]?.trim()?.toInt() ?: 1
        if (count < 1) return refuse(state, "The count must be at least 1.")
        val gen = state.config.generation
        val target = resolveOtherResident(state, rawTo)
            ?: return refuse(state, "There is no one else here to give that to.")
        val found = carriedRaw(state, rawItem)
            ?: return refuse(state, "You do not carry anything like that.")
        val itemId = ItemCatalog.normalizeId(found.first)
        val label = gen.itemLabel(itemId)
        val available = CarryRules.carriedCount(state, itemId)
        if (available < count) return refuse(state, "You do not carry that many $label.")
        val targetLabel = TalkRules.labelFor(state.resident, target)
        val targetLabelCap = targetLabel.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
        val reach = max(1, state.body.takeReachTiles)
        if (residentDistance(state.resident, target) > reach) {
            val prompt = "$targetLabelCap is too far away. Would you like to walk to them?"
            return refuse(
                state,
                prompt,
                offer = RefusalOffer(
                    kind = RefusalOfferKind.WALK_TO_GIVE,
                    prompt = prompt,
                    target = targetLabel,
                    targetId = target.id,
                ),
            )
        }
        val size = CarryRules.effectiveSize(state, itemId)
        if (size == ItemSize.MEDIUM && count != 1) return refuse(state, "You can hand over only one $label at a time.")
        if (size != ItemSize.SMALL && size != ItemSize.MEDIUM) {
            return refuse(state, "${gen.itemCount(itemId, count)} cannot be handed over.")
        }
        val receiverView = state.perspective(target.id)
        if (size == ItemSize.SMALL && !CarryRules.canAddToPack(receiverView, itemId, count)) {
            return refuse(state, "$targetLabelCap cannot carry that right now.")
        }
        if (size == ItemSize.MEDIUM && !CarryRules.handFree(receiverView.resident)) {
            return refuse(state, "${targetLabelCap}'s hands are full.")
        }
        val senderId = state.resident.id
        val senderBody = state.body
        val senderConfig = state.config
        val (afterRemove, removed) = CarryRules.removeCarried(state, itemId, count)
        if (removed != count) return refuse(state, "You do not carry that many $label.")
        val receiverAfter = afterRemove.perspective(target.id)
        val receiverAdded = if (size == ItemSize.SMALL) {
            CarryRules.addToPack(receiverAfter, itemId, count)
        } else {
            CarryRules.addToHand(receiverAfter, itemId)
        }
        var updated = receiverAdded.restorePrimary(senderId, senderBody, senderConfig)
        val receiver = updated.residentById(target.id)
            ?: return refuse(state, "There is no one else here to give that to.")
        val giverLabel = TalkRules.labelFor(receiver, state.resident)
            .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
        val itemCountWords = gen.itemCount(itemId, count)
        updated = updated.updateResident(target.id) {
            it.copy(pendingAlerts = it.pendingAlerts + "$giverLabel handed you $itemCountWords.")
        }
        updated = updated.copy(resident = clearActivity(updated.resident))
        val text = "You give the $label to $targetLabel. ${noLongerInPack(label)}"
        return result(
            state,
            updated,
            text,
            "${state.resident.name} gave $itemCountWords to ${target.name}.",
            observerDetail = "give item=$itemId count=$count to=${target.id}",
        )
    }

    private fun handleSleep(state: WorldState): CallResult {
        val resident = state.resident
        val body = state.body
        val needsCompression = resident.awakeTurnsSinceCompression >= body.compressionBeforeSleepTurns
        if (needsCompression) {
            val updatedResident = clearActivity(resident).copy(
                pendingSleep = SleepKind.LONG_REST,
                zeroEnergyAwakeHours = 0,
            )
            val updated = state.copy(resident = updatedResident)
            return result(
                state,
                updated,
                "You stop before sleep. Your mind turns over what happened.",
                "${resident.name} paused before sleep.",
            )
        }
        return startSleep(state)
    }

    private fun startSleep(state: WorldState): CallResult {
        val resident = clearActivity(state.resident)
        val body = state.body
        val updatedResident = resident.copy(
            activity = Activity.Sleeping(SleepKind.LONG_REST, body.longRestTurns, state.slot),
            asleep = true,
            pendingSleep = null,
            zeroEnergyAwakeHours = 0,
        )
        val updated = state.copy(resident = updatedResident)
        return result(state, updated, "You lie down to sleep.", "${resident.name} began a long rest.")
    }

    /**
     * Save a plain-text compression journal reply verbatim: no trim, no truncation, newlines
     * kept. Used only on JOURNAL turns, which offer no tools and never execute tool calls.
     */
    fun writeCompressionJournal(
        state: WorldState,
        rawText: String,
        nowEpochMs: Long,
        allowBlank: Boolean = false,
    ): CallResult {
        if (rawText.isBlank() && !allowBlank) return refuse(state, "A journal entry cannot be blank.", invalid = true)
        val resident = state.resident
        val day = WorldClock.dayOf(state.slot)
        val map = mapOf(state)
        val nextCount = resident.journalCount + 1
        val entry = JournalEntry(
            id = "journal_${state.worldId}_${resident.id}_s${state.slot}_$nextCount",
            worldId = state.worldId,
            residentId = resident.id,
            day = day,
            slot = state.slot,
            text = rawText,
            createdAtEpochMs = nowEpochMs,
            x = resident.x,
            y = resident.y,
            place = PlaceText.placeForJournal(state, map),
        )
        var updatedResident = resident.copy(
            journaledDay = day,
            journalCount = nextCount,
            lastCompressionSlot = state.slot,
            awakeTurnsSinceCompression = 0,
            pendingCompression = false,
            conversationSeeded = false,
            consecutiveInfoReplies = 0,
            consecutiveRefusals = 0,
            infoCallsThisTurn = emptyList(),
        )
        val sleepKind = resident.pendingSleep
        if (sleepKind != null) {
            val body = state.body
            updatedResident = updatedResident.copy(
                activity = Activity.Sleeping(SleepKind.LONG_REST, body.longRestTurns, state.slot),
                asleep = true,
                pendingSleep = null,
                zeroEnergyAwakeHours = 0,
            )
        }
        val updated = state.copy(resident = updatedResident)
        return result(
            state,
            updated,
            "The journal entry is written.",
            "${resident.name} wrote a prompted journal entry.",
            journalEntry = entry,
            endTurn = true,
            observerDetail = "journal=compression",
        )
    }

    private fun handleWriteJournal(state: WorldState, call: ActionCall, nowEpochMs: Long, turnKind: TurnKind): CallResult {
        val raw = call.arguments.getValue("entry")!!
        val clean = raw.trim()
        if (clean.isEmpty()) return refuse(state, "A journal entry cannot be blank.")
        val resident = state.resident
        val day = WorldClock.dayOf(state.slot)
        val text = if (clean.length > state.body.journalMaxChars) clean.take(state.body.journalMaxChars) else clean
        val map = mapOf(state)
        val nextCount = resident.journalCount + 1
        val entry = JournalEntry(
            id = "journal_${state.worldId}_${resident.id}_s${state.slot}_$nextCount",
            worldId = state.worldId,
            residentId = resident.id,
            day = day,
            slot = state.slot,
            text = text,
            createdAtEpochMs = nowEpochMs,
            x = resident.x,
            y = resident.y,
            place = PlaceText.placeForJournal(state, map),
        )
        if (turnKind == TurnKind.ACTION) {
            // Action-turn journal writing is a normal action: it never resets compression,
            // conversation seeding, refusal state, or a pending sleep.
            val updated = state.copy(
                resident = clearActivity(resident).copy(
                    journaledDay = day,
                    journalCount = nextCount,
                ),
            )
            return result(
                state,
                updated,
                "The journal entry is written.",
                "${resident.name} wrote a journal entry.",
                journalEntry = entry,
                observerDetail = "journal=action",
            )
        }
        var updatedResident = resident.copy(
            journaledDay = day,
            journalCount = nextCount,
            lastCompressionSlot = state.slot,
            awakeTurnsSinceCompression = 0,
            pendingCompression = false,
            conversationSeeded = false,
            consecutiveInfoReplies = 0,
            consecutiveRefusals = 0,
            infoCallsThisTurn = emptyList(),
        )
        val sleepKind = resident.pendingSleep
        if (sleepKind != null) {
            val body = state.body
            updatedResident = updatedResident.copy(
                activity = Activity.Sleeping(SleepKind.LONG_REST, body.longRestTurns, state.slot),
                asleep = true,
                pendingSleep = null,
                zeroEnergyAwakeHours = 0,
            )
        }
        val updated = state.copy(resident = updatedResident)
        return result(
            state,
            updated,
            "The journal entry is written.",
            "${resident.name} wrote a prompted journal entry.",
            journalEntry = entry,
            endTurn = true,
            observerDetail = "journal=compression",
        )
    }

    // -----------------------------------------------------------------------------------------
    // Flat time: 15 minutes per action reply; sleep resolves to wake in one reply.
    // -----------------------------------------------------------------------------------------

    private data class QuarterStep(
        val state: WorldState,
        val woke: Boolean = false,
        val wakeReason: String? = null,
    )

    /**
     * Advance the internal 15-minute time coordinate by one step. This is called only by reply
     * advancement or the internal sleep loop, never by a timer. When [sleepInterruptible] is true
     * and the resident is asleep, a weather change touching the skin or loud thunder wakes her.
     */
    private fun advanceResidentQuarter(
        state: WorldState,
        oldSlot: Long,
        newSlot: Long,
        sleepInterruptible: Boolean = false,
        externalInterruption: String? = null,
    ): QuarterStep {
        var resident = state.resident.copy(infoCallsThisTurn = emptyList())
        var s = state.copy(slot = newSlot)
        val body = s.body
        val cfg = s.config
        val newEvents = ArrayList<String>()
        val oldWeather = WorldWeather.weatherFor(s.seed, oldSlot, cfg.generation.weatherFrequencies, cfg.generation.seasons)
        val newWeather = WorldWeather.weatherFor(s.seed, newSlot, cfg.generation.weatherFrequencies, cfg.generation.seasons)
        val wet = newWeather == Phenomenon.RAIN || newWeather == Phenomenon.STORM || newWeather == Phenomenon.SNOW
        val season = WorldSeasons.seasonForSlot(newSlot, cfg.generation.seasons)
        val cold = newWeather == Phenomenon.COLD_NIGHT || (season == Season.WINTER && newWeather == Phenomenon.SNOW)
        var woke = false
        var wakeReason: String? = null
        var interrupted = false

        if (resident.asleep) {
            val sleep = resident.activity as? Activity.Sleeping
            if (sleep == null) {
                resident = resident.copy(asleep = false, activity = null, restGainUsed = 0, zeroEnergyAwakeHours = 0)
                woke = true
                wakeReason = "sleep ended"
            } else {
                if (sleepInterruptible && sleep.kind != SleepKind.COLLAPSE) {
                    fun openToSky(): Boolean = WeatherExposure.cover(s, mapOf(s)) == WeatherExposure.Cover.OPEN
                    val reason = when {
                        externalInterruption != null -> externalInterruption
                        newWeather != oldWeather && newWeather == Phenomenon.STORM -> "thunder rolls nearby"
                        newWeather != oldWeather && newWeather == Phenomenon.RAIN && openToSky() -> "rain touches your skin"
                        newWeather != oldWeather && newWeather == Phenomenon.SNOW && openToSky() -> "snow touches your skin"
                        newWeather != oldWeather && !s.isAtHome() && newWeather == Phenomenon.COLD_NIGHT && !WeatherExposure.hasFireWarmth(s) -> "cold air bites at your skin"
                        else -> null
                    }
                    if (reason != null) {
                        resident = resident.copy(
                            asleep = false,
                            activity = null,
                            restGainUsed = 0,
                            zeroEnergyAwakeHours = 0,
                        )
                        woke = true
                        interrupted = true
                        wakeReason = reason
                        newEvents += if (reason == "thunder rolls nearby") {
                            "${resident.name} woke from sleep: a loud nearby event ($reason)."
                        } else if (reason == externalInterruption && externalInterruption != "thunder rolls nearby") {
                            "${resident.name} woke from sleep: $reason."
                        } else {
                            "${resident.name} woke from sleep: $reason."
                        }
                    }
                }
                if (resident.asleep) {
                    val atHome = s.isAtHome()
                    val wetExposed = wet && WeatherExposure.cover(s, mapOf(s)) == WeatherExposure.Cover.OPEN
                    val fireWarm = WeatherExposure.hasFireWarmth(s)
                    val hideWarm = WeatherExposure.hasHideWrap(s)
                    var recovery = body.longRestEnergyPerTurn
                    if (!atHome) {
                        recovery -= body.sleepExposedPenaltyPerTurn
                        if (cold && !fireWarm) {
                            var coldPenalty = (body.sleepColdPenaltyPerTurn * cfg.generation.coldEnergyMultiplier).roundToInt()
                            if (hideWarm) {
                                coldPenalty = (coldPenalty * (1.0 - cfg.generation.hunting.hideWrapColdReduction)).roundToInt()
                            }
                            recovery -= coldPenalty
                        }
                        if (wetExposed) recovery -= (body.sleepWetPenaltyPerTurn * cfg.generation.wetEnergyMultiplier).roundToInt()
                    }
                    recovery = recovery.coerceAtLeast(0)
                    if (cfg.body.hungerEnabled && resident.hunger >= body.hungerHighThreshold && recovery > 0) {
                        recovery = max(1, recovery / 2)
                    }
                    var energy = resident.energy
                    if (cfg.body.energyEnabled) energy = (energy + recovery).coerceAtMost(100)
                    var healthLoss = 0
                    val coldHealthExposed = !atHome && cold && !fireWarm && !hideWarm
                    if ((coldHealthExposed || wetExposed) && WorldClock.isHourStart(newSlot)) {
                        healthLoss = body.sleepExposedHealthLossPerHour
                    }
                    val health = (resident.health - healthLoss).coerceAtLeast(body.healthFloor)
                    when (sleep.kind) {
                        SleepKind.COLLAPSE -> {
                            // A collapse with no possible recovery still ends in one step, never a stuck loop.
                            val wake = !cfg.body.energyEnabled || energy >= body.collapseWakeEnergy || recovery <= 0
                            if (wake) {
                                val start = if (sleep.startedSlot >= 0L) sleep.startedSlot else newSlot
                                val minutes = ((newSlot - start).coerceAtLeast(0L) * WorldClock.MINUTES_PER_TURN)
                                resident = resident.copy(
                                    energy = energy,
                                    health = health,
                                    asleep = false,
                                    activity = null,
                                    restGainUsed = 0,
                                    zeroEnergyAwakeHours = 0,
                                )
                                woke = true
                                wakeReason = "collapse recovery complete"
                                newEvents += "${resident.name} woke from collapse after $minutes minutes."
                            } else {
                                resident = resident.copy(energy = energy, health = health, activity = sleep.copy(turnsRemaining = 0))
                            }
                        }
                        SleepKind.NAP, SleepKind.LONG_REST -> {
                            val remaining = sleep.turnsRemaining - 1
                            if (remaining <= 0) {
                                resident = resident.copy(
                                    energy = energy,
                                    health = health,
                                    asleep = false,
                                    activity = null,
                                    restGainUsed = 0,
                                    zeroEnergyAwakeHours = 0,
                                )
                                woke = true
                                wakeReason = "long rest complete"
                                newEvents += "${resident.name} woke from a long rest."
                            } else {
                                resident = resident.copy(energy = energy, health = health, activity = sleep.copy(turnsRemaining = remaining))
                            }
                        }
                    }
                }
            }
        } else {
            if (cfg.body.hungerEnabled && body.hungerGainEveryTurns > 0 && newSlot % body.hungerGainEveryTurns == 0L) {
                resident = resident.copy(hunger = (resident.hunger + body.hungerPerTurn).coerceAtMost(100))
            }
            if (cfg.body.energyEnabled && body.awakeEnergyDrainEveryTurns > 0 && newSlot % body.awakeEnergyDrainEveryTurns == 0L) {
                resident = resident.copy(energy = (resident.energy - body.awakeEnergyDrain).coerceAtLeast(0))
            }
            resident = resident.copy(
                known = WorldGenerator.revealKnown(
                    resident.x,
                    resident.y,
                    WorldGenerator.sightRadiusAt(s, TilePos(resident.x, resident.y), mapOf(s)),
                    resident.known,
                ),
            )
            if (cfg.body.energyEnabled && resident.energy <= 0) {
                val atHome = s.isAtHome()
                val place = PlaceText.placeForJournal(s.copy(resident = resident), mapOf(s))
                val where = if (atHome) "at the ${PlaceText.START_NAME}" else place
                resident = resident.copy(
                    asleep = true,
                    activity = Activity.Sleeping(SleepKind.COLLAPSE, 0, newSlot),
                    restGainUsed = 0,
                    zeroEnergyAwakeHours = 0,
                )
                newEvents += "${resident.name} collapses from weariness $where."
            }
        }

        val alerts = ArrayList<String>()
        if (!resident.asleep && !interrupted) {
            alerts += AlertRules.bodyAlerts(state.resident, resident, body, cfg.body)
            if (newWeather != oldWeather) {
                alerts += AlertRules.weatherAlerts(oldWeather, newWeather, s.copy(resident = resident))
            }
            alerts += AlertRules.darknessAlert(oldSlot, newSlot)
        }
        if (alerts.isNotEmpty()) {
            resident = resident.copy(pendingAlerts = resident.pendingAlerts + alerts)
        }

        s = s.copy(resident = resident)
        for (text in newEvents) {
            s = appendEvent(s, text, newSlot)
        }
        return QuarterStep(s, woke, wakeReason)
    }

    /**
     * Advance one 15-minute step for every resident, then tick the shared world once. World and
     * animal changes never tick once per resident.
     */
    private fun advanceQuarter(
        state: WorldState,
        sleepInterruptible: Boolean = false,
        externalInterruption: String? = null,
    ): QuarterStep {
        val oldSlot = state.slot
        val newSlot = oldSlot + 1
        val primaryId = state.resident.id
        val worldBody = state.body
        val worldConfig = state.config
        var s = state.copy(slot = newSlot)
        var primaryWoke = false
        var primaryWakeReason: String? = null
        val ids = state.allResidents().map { it.id }
        for (rid in ids) {
            val perspective = s.perspective(rid)
            val step = advanceResidentQuarter(
                perspective,
                oldSlot,
                newSlot,
                sleepInterruptible,
                if (rid == primaryId) externalInterruption else null,
            )
            s = step.state.restorePrimary(primaryId, worldBody, worldConfig)
            if (rid == primaryId) {
                primaryWoke = step.woke
                primaryWakeReason = step.wakeReason
            }
        }
        val cfg = state.config
        val oldWeather = WorldWeather.weatherFor(state.seed, oldSlot, cfg.generation.weatherFrequencies, cfg.generation.seasons)
        val newWeather = WorldWeather.weatherFor(state.seed, newSlot, cfg.generation.weatherFrequencies, cfg.generation.seasons)
        if (WorldClock.isWakeSlot(newSlot)) s = appendEvent(s, "A new day begins.", newSlot)
        if (newWeather != oldWeather) {
            s = appendEvent(s, "The weather changes to ${cfg.phenomena.labelFor(newWeather)}.", newSlot)
        }
        s = WorldTick.tick(s, newSlot)
        return QuarterStep(s, primaryWoke, primaryWakeReason)
    }

    /** Advance one action reply by 15 minutes; if weariness causes collapse, resolve that sleep. */
    fun advanceActionTime(state: WorldState): TimeResult {
        val startSlot = state.slot
        val steps = (state.config.generation.minutesPerActionReply / WorldClock.MINUTES_PER_TURN).coerceAtLeast(1)
        var s = state
        var text = ""
        var reason: String? = null
        var remaining = steps
        while (remaining-- > 0) {
            val step = advanceQuarter(s, sleepInterruptible = false)
            s = step.state
            val activity = s.resident.activity as? Activity.Sleeping
            if (s.resident.asleep && activity?.kind == SleepKind.COLLAPSE) {
                val resolved = completeSleep(s)
                s = resolved.state
                text = resolved.resultText
                reason = resolved.wakeReason
                if (!s.resident.asleep) break
            }
        }
        return TimeResult(s, text, reason, ((s.slot - startSlot) * WorldClock.MINUTES_PER_TURN).toInt())
    }

    /**
     * Resolve a started sleep in one reply: advance internally in 15-minute steps until natural
     * wake or interruption. The wake reason is logged and returned as a sensation line, not as
     * clock time. [externalInterruption] lets tests or later residents wake her at the first step.
     */
    fun completeSleep(state: WorldState, externalInterruption: String? = null): SleepResult {
        if (!state.resident.asleep) {
            return SleepResult(state, "You are awake.", null, 0)
        }
        val startSlot = state.slot
        val sleepKind = (state.resident.activity as? Activity.Sleeping)?.kind ?: SleepKind.LONG_REST
        var s = state
        var reason: String? = null
        var first = true
        var guard = 0
        while (s.resident.asleep && guard++ < 1000) {
            val step = advanceQuarter(
                s,
                sleepInterruptible = true,
                externalInterruption = if (first) externalInterruption else null,
            )
            s = step.state
            if (step.wakeReason != null) reason = step.wakeReason
            first = false
        }
        val before = state.resident
        val after = s.resident
        val elapsed = ((s.slot - startSlot) * WorldClock.MINUTES_PER_TURN).toInt()
        if (s.resident.asleep) {
            // Never claim a wake while still asleep, even if a future sleep path reaches the guard.
            return SleepResult(s, "You are still asleep.", null, elapsed)
        }
        val delta = BodySensations.energyDeltaLine(before.energy, after.energy, state.body, state.config.body.energyEnabled)
        val base = when {
            reason == "long rest complete" -> "You wake from your sleep."
            reason == "collapse recovery complete" -> "You wake from collapse."
            reason != null -> {
                when (reason) {
                    "thunder rolls nearby" -> "You wake as thunder rolls nearby."
                    "rain touches your skin" -> "You wake as rain touches your skin."
                    "snow touches your skin" -> "You wake as snow touches your skin."
                    "cold air bites at your skin" -> "You wake as cold air bites at your skin."
                    else -> "You wake. $reason"
                }
            }
            else -> "You wake."
        }
        val parts = ArrayList<String>()
        parts += base
        if (reason == "long rest complete") parts += "The light has changed."
        if (delta != null) parts += delta
        if (WeatherExposure.cover(s, mapOf(s)) == WeatherExposure.Cover.OPEN &&
            (WorldWeather.weatherAt(s) in setOf(Phenomenon.RAIN, Phenomenon.STORM, Phenomenon.SNOW, Phenomenon.COLD_NIGHT))
        ) {
            parts += "The air is wet and cold."
        }
        return SleepResult(s, parts.joinToString(" "), reason, elapsed)
    }

    /** Wake a sleeping resident immediately for an external reason (for example another resident). */
    fun interruptSleep(state: WorldState, reason: String): SleepResult = completeSleep(state, reason)

    /** Marks all current public events as shown. */
    fun markEventsSeen(state: WorldState): WorldState {
        val lastId = state.nextEventId - 1
        if (state.resident.eventsSeen >= lastId) return state
        return state.copy(resident = state.resident.copy(eventsSeen = lastId))
    }

    // -----------------------------------------------------------------------------------------
    // Descriptive replies. These report facts and sensations only, never advice or a goal.
    // -----------------------------------------------------------------------------------------

    fun activityLine(state: WorldState, map: WorldMap = mapOf(state)): String? = when (val activity = state.resident.activity) {
        Activity.Resting -> "You are resting. Any other action ends the rest."
        is Activity.Walking -> {
            val path = Pathfinder.find(map, state.resident.pos, TilePos(activity.targetX, activity.targetY))
            val left = if (path != null) path.size - 1 else null
            val targetName = if (activity.target.isNotBlank()) {
                activity.target
            } else {
                placeNameAt(state, TilePos(activity.targetX, activity.targetY))
            }
            val remain = if (left != null) {
                " $left ${if (left == 1) "step remains" else "steps remain"}."
            } else {
                ""
            }
            "You are walking to $targetName.$remain Any other action stops the walk where you are."
        }
        is Activity.Sleeping -> when (activity.kind) {
            SleepKind.NAP, SleepKind.LONG_REST -> "You are sleeping."
            SleepKind.COLLAPSE -> "You are collapsed in sleep."
        }
        is Activity.Following -> {
            val target = state.residentById(activity.residentId)
            val label = target?.let { TalkRules.labelFor(state.resident, it) }
                ?: activity.targetName.ifBlank { "the other resident" }
            "You are following $label. Any other action stops the follow."
        }
        null -> null
    }

    /** Visible other residents within sight radius, nearest first. */
    fun visibleResidents(state: WorldState, map: WorldMap = mapOf(state)): List<ResidentState> {
        val radius = effectiveSightRadius(state, map)
        return state.residents
            .filter { other ->
                val dx = other.x - state.resident.x
                val dy = other.y - state.resident.y
                dx * dx + dy * dy <= radius * radius
            }
            .sortedWith(
                compareBy<ResidentState> { max(abs(it.x - state.resident.x), abs(it.y - state.resident.y)) }
                    .thenBy { it.id },
            )
    }

    /** Ambient perception for awake action turns: place, weather/light/plant state, and visible things/animals in distance bands. */
    fun ambientPerceptionLines(state: WorldState, map: WorldMap = mapOf(state)): List<String> {
        val lines = ArrayList<String>()
        lines += PlaceText.whereYouAre(state, map)
        lines += SkyText.lightLine(state)
        lines += SkyText.weatherOnSkinLines(state)
        val terrain = map.terrainAt(state.resident.x, state.resident.y)
        lines += WorldSeasons.plantStateLine(WorldSeasons.seasonAt(state), terrain)
        val seen = ArrayList<String>()
        visibleResidents(state, map).forEach { seen += PlaceText.residentLine(state, it) }
        visibleNodes(state).forEach { seen += PlaceText.nodeLine(state, it) }
        val radius = effectiveSightRadius(state, map)
        seen += state.placed
            .filter { placed ->
                val dx = placed.x - state.resident.x
                val dy = placed.y - state.resident.y
                dx * dx + dy * dy <= radius * radius
            }
            .sortedBy { it.id }
            .mapNotNull { PlaceText.placedLine(state, it) }
        WorldAnimals.visibleAnimals(state).forEach { seen += PlaceText.animalLine(state, it) }
        for (effect in state.effects) {
            if (effect.roundsLeft <= 0) continue
            val dx = effect.x - state.resident.x
            val dy = effect.y - state.resident.y
            if (dx * dx + dy * dy > radius * radius) continue
            seen += when (effect.kind) {
                EffectKind.SPARKS -> "Small sparks jump in the air."
                EffectKind.SMOKE -> "A thin thread of smoke rises."
                EffectKind.HEAT -> "The air shimmers with heat."
                EffectKind.TRACKS -> "Small animal tracks press into the ground ${PlaceText.lookRelation(dx, dy)}."
            }
        }
        if (seen.isEmpty()) {
            lines += "Nothing comes into view."
        } else {
            lines += seen
        }
        lines += packPerceptionLine(state)
        lines += bodyPerceptionLine(state)
        return lines
    }

    /** Look result: place, nearby things without use-labels, placed things, animals, light, and weather on skin. */
    fun describeLookAround(state: WorldState, map: WorldMap = mapOf(state)): String {
        return buildString {
            appendLine("Where you are")
            PlaceText.whereYouAre(state, map).forEach { appendLine(it) }
            appendLine(SkyText.lightLine(state))
            SkyText.weatherOnSkinLines(state).forEach { appendLine(it) }
            appendLine(WorldSeasons.plantStateLine(WorldSeasons.seasonAt(state), map.terrainAt(state.resident.x, state.resident.y)))
            appendLine("What you see")
            val lines = visibleResidents(state, map).map { PlaceText.residentLine(state, it) }.toMutableList()
            lines += visibleNodes(state).map { PlaceText.nodeLine(state, it) }
            val radius = effectiveSightRadius(state, map)
            val placedLines = state.placed.filter { placed ->
                val dx = placed.x - state.resident.x
                val dy = placed.y - state.resident.y
                dx * dx + dy * dy <= radius * radius
            }.sortedBy { it.id }.mapNotNull { PlaceText.placedLine(state, it) }
            lines += placedLines
            WorldAnimals.visibleAnimals(state).forEach { lines += PlaceText.animalLine(state, it) }
            for (effect in state.effects) {
                if (effect.roundsLeft <= 0) continue
                val dx = effect.x - state.resident.x
                val dy = effect.y - state.resident.y
                if (dx * dx + dy * dy > radius * radius) continue
                lines += when (effect.kind) {
                    EffectKind.SPARKS -> "Small sparks jump in the air."
                    EffectKind.SMOKE -> "A thin thread of smoke rises."
                    EffectKind.HEAT -> "The air shimmers with heat."
                    EffectKind.TRACKS -> "Small animal tracks press into the ground ${PlaceText.lookRelation(dx, dy)}."
                }
            }
            if (lines.isEmpty()) appendLine("- Nothing comes into view.") else lines.forEach { appendLine("- $it") }
        }.trimEnd()
    }

    internal fun refusePublic(state: WorldState, reason: String, observerDetail: String = ""): CallResult =
        refuse(state, reason, observerDetail = observerDetail)

    internal fun resultPublic(
        before: WorldState,
        after: WorldState,
        resultText: String,
        eventText: String,
        observerDetail: String = "",
    ): CallResult = result(before, after, resultText, eventText, observerDetail = observerDetail)

    internal fun effortEnergyPublic(state: WorldState, cost: Int, rainExtra: Boolean = false): Int =
        effortEnergy(state, cost, rainExtra)

    /** Body sensations and current activity in plain words. No numbers, no clock. */
    fun describeSelf(state: WorldState): String {
        val map = mapOf(state)
        return buildString {
            val lines = BodySensations.lines(state)
            if (lines.isEmpty()) {
                appendLine("You feel fine.")
            } else {
                lines.forEach { appendLine(it) }
            }
            activityLine(state, map)?.let { appendLine(it) }
        }.trimEnd()
    }

    private val COUNT_WORDS: List<String> = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
    )

    private fun plainItemCount(state: WorldState, itemId: String, count: Int): String {
        if (count <= 0) return ""
        val gen = state.config.generation
        val singular = gen.itemCount(itemId, 1).removePrefix("1 ")
        val plural = gen.itemCount(itemId, 2).removePrefix("2 ")
        val word = COUNT_WORDS.getOrNull(count) ?: "many"
        return "$word ${if (count == 1) singular else plural}"
    }

    /** Plain inventory words with no digits, such as "one berry, two pieces of wood". */
    fun plainInventorySummary(state: WorldState): String {
        val parts = ArrayList<String>()
        val seen = HashSet<String>()
        // Hand item first, then pack stacks, then any leftover legacy inventory.
        state.resident.hand?.let { stack ->
            if (stack.count > 0) {
                val id = ItemCatalog.normalizeId(stack.itemId)
                parts += plainItemCount(state, id, stack.count)
                seen += id
                seen += stack.itemId
            }
        }
        for (stack in CarryRules.packStacks(state.resident)) {
            if (stack.count <= 0) continue
            val id = ItemCatalog.normalizeId(stack.itemId)
            parts += plainItemCount(state, id, stack.count)
            seen += id
        }
        for ((key, count) in state.resident.inventory) {
            if (count <= 0) continue
            val norm = ItemCatalog.normalizeId(key)
            if (key in seen || norm in seen) continue
            parts += plainItemCount(state, key, count)
        }
        if (parts.isEmpty()) return "nothing"
        return parts.joinToString(", ")
    }

    /** Plain carrying line for perception text. No digits or raw ids. */
    fun packPerceptionLine(state: WorldState): String = "You are carrying: ${plainInventorySummary(state)}."

    /** One plain body sensation line. "You feel fine." when nothing feels wrong. */
    fun bodyPerceptionLine(state: WorldState): String =
        BodySensations.short(state).ifBlank { "You feel fine." }

    /** Plain counted inventory words, such as "2 berries, 1 piece of wood". No raw ids. */
    fun inventorySummary(state: WorldState): String {
        val gen = state.config.generation
        val parts = ArrayList<String>()
        val seen = HashSet<String>()
        // Hand item first, then pack stacks, then any leftover legacy inventory.
        state.resident.hand?.let { stack ->
            if (stack.count > 0) {
                val id = ItemCatalog.normalizeId(stack.itemId)
                parts += gen.itemCount(id, stack.count)
                seen += id
                seen += stack.itemId
            }
        }
        for (stack in CarryRules.packStacks(state.resident)) {
            if (stack.count <= 0) continue
            val id = ItemCatalog.normalizeId(stack.itemId)
            parts += gen.itemCount(id, stack.count)
            seen += id
        }
        for ((key, count) in state.resident.inventory) {
            if (count <= 0) continue
            val norm = ItemCatalog.normalizeId(key)
            if (key in seen || norm in seen) continue
            parts += gen.itemCount(key, count)
        }
        if (parts.isEmpty()) return "nothing"
        return parts.joinToString(", ")
    }

    fun describeInventory(state: WorldState): String = packPerceptionLine(state)

    /** Current perception and body for a compression prompt. No clock numbers. */
    fun perceptionAndBodyLines(state: WorldState, map: WorldMap = mapOf(state)): List<String> {
        val lines = ArrayList<String>()
        val packLine = packPerceptionLine(state)
        val bodyLine = bodyPerceptionLine(state)
        lines += "Body"
        lines += bodyLine
        lines += "In your pack"
        lines += packLine
        activityLine(state, map)?.let { lines += it }
        lines += ambientPerceptionLines(state, map).filterNot { it == packLine || it == bodyLine }
        return lines
    }
}
