package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.BodyRuleToggles
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.tools.V1Tools
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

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
)

data class SlotResult(
    val state: WorldState,
    val actionTurnDue: Boolean,
    val woke: Boolean,
)

/** A resolved walk destination. */
data class WalkTarget(val pos: TilePos, val label: String)

/**
 * The only code that changes world state. Every verb checks range, terrain, stock, inventory,
 * energy, and perceived knowledge before it changes anything. Refusals carry a descriptive
 * physics fact and change nothing. Resident-facing text is plain prose: no clock times, no day
 * numbers, no turn counts, no raw coordinates, and no numeric body stats.
 */
object WorldRules {
    fun mapOf(state: WorldState): WorldMap = WorldGenerator.map(state.seed)

    private fun refuse(state: WorldState, text: String, invalid: Boolean = false): CallResult =
        CallResult(state, false, text, invalid = invalid)

    private fun result(
        original: WorldState,
        updated: WorldState,
        text: String,
        eventText: String?,
        applied: Boolean = true,
        journalEntry: JournalEntry? = null,
        endTurn: Boolean = false,
    ): CallResult {
        if (!applied) return CallResult(original, false, text)
        var state = updated
        val alerts = AlertRules.bodyAlerts(
            original.resident,
            updated.resident,
            updated.body,
            updated.config.body,
        )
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
        )
    }

    private fun clearActivity(resident: ResidentState): ResidentState =
        if (resident.activity == null) resident else resident.copy(activity = null)

    private fun zeroEnergyRefusal(state: WorldState, tool: String): String? {
        if (!state.config.body.energyEnabled) return null
        if (state.resident.energy > 0) return null
        if (tool !in V1Tools.EFFORT_VERBS) return null
        return when (tool) {
            "walk_to" -> "Your legs will not carry you. You have no strength to walk."
            "eat" -> "Your arms will not lift the food to your mouth."
            else -> "Your arms will not lift. You have no strength for that."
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

    /** True when a compression round, a pre-sleep compression, or a collapse-wake entry is due. */
    fun compressionDue(state: WorldState): Boolean =
        state.resident.pendingCompression ||
            state.resident.pendingSleep != null ||
            state.resident.awakeTurnsSinceCompression >= state.body.compressionIntervalTurns

    /** The kind of turn due next for an awake resident. */
    fun turnKindDue(state: WorldState): TurnKind =
        if (compressionDue(state)) TurnKind.JOURNAL else TurnKind.ACTION

    /**
     * Validate and apply one tool call. Info calls (look_around, check_body, check_pack) are free,
     * once each per action turn, and do not advance time or end the current activity.
     */
    fun apply(state: WorldState, turnKind: TurnKind, call: ActionCall, nowEpochMs: Long = 0L): CallResult {
        V1Tools.BY_NAME[call.tool]
            ?: return refuse(state, "There is no action named \"${call.tool}\".", invalid = true)
        if (call.tool !in V1Tools.activeIn(turnKind)) {
            val text = if (turnKind == TurnKind.ACTION && call.tool == "write_journal") {
                "A journal entry is written only when asked what happened and what you want to remember."
            } else if (turnKind == TurnKind.JOURNAL) {
                "Nothing happens. This turn is only for writing in the journal."
            } else {
                "Nothing happens. That act does nothing here."
            }
            return refuse(state, text, invalid = true)
        }
        validateArgs(call)?.let { return refuse(state, it, invalid = true) }

        if (state.resident.asleep) return refuse(state, "You are asleep.")

        if (turnKind == TurnKind.ACTION && call.tool !in V1Tools.offeredIn(state, turnKind)) {
            return refuse(state, notOfferedFact(call.tool))
        }

        if (turnKind == TurnKind.ACTION && call.tool in V1Tools.INFO_VERBS) {
            if (call.tool in state.resident.infoCallsThisTurn) {
                return refuse(state, repeatInfoFact(call.tool))
            }
            return when (call.tool) {
                "look_around" -> handleLookAround(state)
                "check_body" -> handleCheckBody(state)
                "check_pack" -> handleCheckPack(state)
                else -> refuse(state, "Nothing happens. That act does nothing here.")
            }
        }

        zeroEnergyRefusal(state, call.tool)?.let { return refuse(state, it) }

        return when (call.tool) {
            "walk_to" -> handleWalkTo(state, call)
            "take" -> handleTake(state, call)
            "eat" -> handleEat(state, call)
            "rest" -> handleRest(state)
            "nap" -> handleSleep(state, SleepKind.NAP)
            "sleep" -> handleSleep(state, SleepKind.LONG_REST)
            "write_journal" -> handleWriteJournal(state, call, nowEpochMs)
            else -> refuse(state, "Nothing happens. That act does nothing here.")
        }
    }

    /** Plain state fact for a verb that the current situation does not offer. */
    private fun notOfferedFact(tool: String): String = when (tool) {
        "take" -> "You have not seen anything within reach to take."
        "eat" -> "You are not carrying anything to eat."
        "walk_to" -> "There is no place you know how to walk to."
        else -> "Nothing happens. That act does nothing here."
    }

    private fun repeatInfoFact(tool: String): String = when (tool) {
        "look_around" -> "You already looked around just now. You see the same things."
        "check_body" -> "You already checked your body just now. Nothing has changed."
        "check_pack" -> "You already checked your pack just now. Nothing has changed."
        else -> "Nothing happens. That act does nothing here."
    }

    private fun visibleNodes(state: WorldState, max: Int = 12): List<ResourceNode> {
        val resident = state.resident
        val radius = state.body.sightRadius
        return state.nodes
            .filter {
                val dx = it.x - resident.x
                val dy = it.y - resident.y
                dx * dx + dy * dy <= radius * radius
            }
            .sortedWith(compareBy({ max(abs(it.x - resident.x), abs(it.y - resident.y)) }, { it.id }))
            .take(max)
    }

    /** Snapshot of what the resident sees now. Tool availability later reads this snapshot. */
    private fun perceptionSnapshot(state: WorldState): List<PerceivedNode> {
        val resident = state.resident
        val reach = state.body.takeReachTiles
        return visibleNodes(state, max = 16).map { node ->
            val distance = max(abs(node.x - resident.x), abs(node.y - resident.y))
            PerceivedNode(
                id = node.id,
                kind = node.kind,
                x = node.x,
                y = node.y,
                amount = node.amount,
                inReach = distance <= reach,
            )
        }
    }

    private fun handleLookAround(state: WorldState): CallResult {
        val map = mapOf(state)
        val resident = state.resident.copy(
            perception = PerceptionMemory(state.slot, perceptionSnapshot(state)),
            infoCallsThisTurn = state.resident.infoCallsThisTurn + "look_around",
        )
        val updated = state.copy(resident = resident)
        return result(
            state,
            updated,
            describeLookAround(updated, map),
            "${resident.name} looked around.",
        )
    }

    private fun handleCheckBody(state: WorldState): CallResult {
        val resident = state.resident.copy(
            infoCallsThisTurn = state.resident.infoCallsThisTurn + "check_body",
        )
        val updated = state.copy(resident = resident)
        return result(state, updated, describeSelf(updated), "${resident.name} checked their body.")
    }

    private fun handleCheckPack(state: WorldState): CallResult {
        val resident = state.resident.copy(
            infoCallsThisTurn = state.resident.infoCallsThisTurn + "check_pack",
        )
        val updated = state.copy(resident = resident)
        return result(state, updated, describeInventory(updated), "${resident.name} checked their pack.")
    }

    /**
     * Resolves a walk target from memory: home, or a thing remembered from the last look.
     * Live node positions never resolve a target the resident has not perceived.
     */
    fun resolveWalkTarget(state: WorldState, raw: String): WalkTarget? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        val lower = clean.lowercase(Locale.US).removePrefix("the ").trim()
        if (lower == "home" || lower == "shelter" || lower == "home shelter" || lower == "my home") {
            return WalkTarget(state.home, "home")
        }
        val perceived = state.resident.perception?.nodes.orEmpty()
        perceived.firstOrNull { it.id.equals(clean, ignoreCase = true) }?.let { node ->
            return WalkTarget(TilePos(node.x, node.y), "the ${node.kind.label}")
        }
        val labelMatches = perceived.filter {
            it.kind.label.equals(lower, ignoreCase = true) ||
                it.kind.label.replace(" ", "_").equals(lower.replace(" ", "_"), ignoreCase = true)
        }
        if (labelMatches.size == 1) {
            val node = labelMatches.first()
            return WalkTarget(TilePos(node.x, node.y), "the ${node.kind.label}")
        }
        return null
    }

    /** Plain name for a tile: home, the thing there, or the terrain. */
    fun placeNameAt(state: WorldState, pos: TilePos): String {
        if (pos == state.home) return "home"
        state.nodes.firstOrNull { it.x == pos.x && it.y == pos.y }?.let { return "the ${it.kind.label}" }
        val terrain = mapOf(state).terrainAt(pos.x, pos.y)
        return PlaceText.terrainPhrase(terrain).removePrefix("in ").removePrefix("on ")
    }

    private fun handleWalkTo(state: WorldState, call: ActionCall): CallResult {
        val raw = call.arguments.getValue("target")!!
        val target = resolveWalkTarget(state, raw)
            ?: return refuse(state, "There is no place called \"${raw.trim()}\" that you know.")
        val x = target.pos.x
        val y = target.pos.y
        val map = mapOf(state)
        val terrain = map.terrainAt(x, y)
        if (terrain == Terrain.WATER) return refuse(state, "That place is water. It cannot be walked to.")
        if (terrain == Terrain.BROKEN_BRIDGE) return refuse(state, "That is the broken bridge. It cannot be crossed.")

        val resident = clearActivity(state.resident)
        val path = Pathfinder.find(map, resident.pos, target.pos)
            ?: return refuse(state, "There is no path from here to ${target.label}. The water is too deep to cross.")
        val remainingBefore = path.size - 1
        if (remainingBefore == 0) {
            val updated = state.copy(resident = resident)
            return result(
                state,
                updated,
                "You are already at ${target.label}.",
                "${resident.name} stood at ${target.label}.",
            )
        }

        val body = state.body
        val moved = min(remainingBefore, body.walkTilesPerTurn)
        val destination = path[moved]
        var energy = resident.energy
        if (state.config.body.energyEnabled) {
            var cost = max(body.walkMinEnergy, moved * body.walkEnergyPerTile)
            if (WorldWeather.weatherAt(state) == Phenomenon.RAIN) cost += body.rainEffortExtra
            energy = (energy - cost).coerceAtLeast(0)
        }
        val arrived = moved == remainingBefore
        val activity = if (arrived) null else Activity.Walking(x, y, target.label)
        val movedResident = resident.copy(
            x = destination.x,
            y = destination.y,
            energy = energy,
            activity = activity,
            known = WorldGenerator.revealKnown(destination.x, destination.y, body.sightRadius, resident.known),
        )
        val updated = state.copy(resident = movedResident)
        val text = if (arrived) {
            "You walk to ${target.label}. ${BodySensations.short(updated)}"
        } else {
            val left = remainingBefore - moved
            val where = PlaceText.whereYouAre(updated, map).firstOrNull().orEmpty()
            "You walk toward ${target.label}. $where $left ${if (left == 1) "step remains" else "steps remain"}. ${BodySensations.short(updated)}"
        }
        val event = if (arrived) {
            "${resident.name} walked to ${target.label}."
        } else {
            "${resident.name} walked toward ${target.label}."
        }
        return result(state, updated, text, event)
    }

    private fun handleTake(state: WorldState, call: ActionCall): CallResult {
        val target = call.arguments.getValue("target")!!.trim()
        val count = call.arguments["count"]?.trim()?.toInt() ?: 1
        if (count < 1) return refuse(state, "The count must be at least 1.")
        val remembered = state.resident.perception?.nodes?.firstOrNull { it.id.equals(target, ignoreCase = true) }
            ?: return refuse(state, "You have not seen anything called \"$target\" nearby.")
        if (!remembered.inReach) {
            return refuse(state, "The ${remembered.kind.label} was not within reach when you last looked.")
        }
        val node = state.nodes.firstOrNull { it.id.equals(target, ignoreCase = true) }
            ?: return refuse(state, "There is no thing called \"$target\" within reach.")
        val resident = state.resident
        val reach = state.body.takeReachTiles
        val distance = max(abs(node.x - resident.x), abs(node.y - resident.y))
        if (distance > reach) {
            return refuse(state, "The ${node.kind.label} is $distance ${if (distance == 1) "step" else "steps"} away. It is out of reach.")
        }
        if (node.amount <= 0) {
            return refuse(state, "The ${node.kind.label} has nothing left to take.")
        }
        val taken = min(count, node.amount)
        val left = node.amount - taken
        val item = node.kind.item
        val inventory = resident.inventory.toMutableMap()
        inventory[item.id] = (inventory[item.id] ?: 0) + taken

        var energy = resident.energy
        if (state.config.body.energyEnabled) {
            val rainExtra = if (WorldWeather.weatherAt(state) == Phenomenon.RAIN) state.body.rainEffortExtra else 0
            energy = (energy - state.body.takeEnergy - rainExtra).coerceAtLeast(0)
        }
        val updatedResident = clearActivity(resident).copy(
            energy = energy,
            inventory = inventory.toMap(),
        )
        val updatedNodes = state.nodes.map { if (it.id == node.id) it.copy(amount = left) else it }
        val updated = state.copy(resident = updatedResident, nodes = updatedNodes)
        val leftPhrase = if (left <= 0) "None remain." else "${item.plainCount(left).replaceFirstChar { it.uppercase() }} ${if (left == 1) "remains" else "remain"}."
        val text = "You take ${item.plainCount(taken)} from the ${node.kind.label}. $leftPhrase ${BodySensations.short(updated)}"
        return result(
            state,
            updated,
            text,
            "${resident.name} took ${item.plainCount(taken)} from the ${node.kind.label} (${node.kind.amountWords(left)}).",
        )
    }

    private fun handleEat(state: WorldState, call: ActionCall): CallResult {
        val raw = call.arguments.getValue("item")!!.trim()
        val kind = ItemKind.byName(raw) ?: return refuse(state, "You do not carry anything called \"$raw\".")
        val resident = clearActivity(state.resident)
        val held = resident.inventory[kind.id] ?: 0
        if (held <= 0) return refuse(state, "You do not carry any ${kind.label}.")

        if (kind.edible) {
            val inventory = resident.inventory.toMutableMap()
            if (held == 1) inventory.remove(kind.id) else inventory[kind.id] = held - 1
            var hunger = resident.hunger
            if (state.config.body.hungerEnabled) {
                hunger = (hunger - state.body.berryHungerDelta).coerceAtLeast(0)
            }
            val health = (resident.health + state.body.berryHealthDelta).coerceAtMost(100)
            var energy = resident.energy
            if (state.config.body.energyEnabled) {
                energy = (energy - state.body.eatEnergy).coerceAtLeast(0)
            }
            val updatedResident = resident.copy(
                inventory = inventory.toMap(),
                hunger = hunger,
                health = health,
                energy = energy,
            )
            val updated = state.copy(resident = updatedResident)
            val text = "You ate the ${kind.label}. ${BodySensations.short(updated)}"
            return result(state, updated, text, "${resident.name} ate ${kind.label}.")
        }

        // Non-food: a mild fact and a small energy cost. The item stays. No health loss.
        var energy = resident.energy
        if (state.config.body.energyEnabled) {
            energy = (energy - state.body.nonFoodEatEnergy).coerceAtLeast(0)
        }
        val updated = state.copy(resident = resident.copy(energy = energy))
        val text = "You bite the ${kind.label}. It is ${kind.property}; your teeth do not break it. It stays in your pack. ${BodySensations.short(updated)}"
        return result(state, updated, text, "${resident.name} tried to eat ${kind.label}.")
    }

    private fun handleRest(state: WorldState): CallResult {
        val resident = state.resident
        val body = state.body
        val wasResting = resident.activity == Activity.Resting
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
        val text = "$base ${BodySensations.short(updated)}"
        return result(state, updated, text, "${resident.name} rested a while.")
    }

    private fun handleSleep(state: WorldState, kind: SleepKind): CallResult {
        val resident = state.resident
        val body = state.body
        if (kind == SleepKind.NAP && resident.napsSinceLongRest >= body.maxNapsBetweenLongRests) {
            return refuse(
                state,
                "You have already napped twice since your last long rest. Your body will not settle for another nap.",
            )
        }
        val needsCompression = resident.pendingCompression ||
            resident.awakeTurnsSinceCompression >= body.compressionBeforeSleepTurns
        if (needsCompression) {
            val updatedResident = clearActivity(resident).copy(
                pendingSleep = kind,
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
        return startSleep(state, kind)
    }

    private fun startSleep(state: WorldState, kind: SleepKind): CallResult {
        val resident = clearActivity(state.resident)
        val body = state.body
        val turns = if (kind == SleepKind.NAP) body.napTurns else body.longRestTurns
        val usedNaps = if (kind == SleepKind.NAP) resident.napsSinceLongRest + 1 else resident.napsSinceLongRest
        val updatedResident = resident.copy(
            activity = Activity.Sleeping(kind, turns, state.slot),
            asleep = true,
            pendingSleep = null,
            napsSinceLongRest = usedNaps,
            zeroEnergyAwakeHours = 0,
        )
        val updated = state.copy(resident = updatedResident)
        val text = if (kind == SleepKind.NAP) "You nap for a while." else "You sleep until you wake."
        val event = if (kind == SleepKind.NAP) {
            "${resident.name} took a nap."
        } else {
            "${resident.name} began a long rest."
        }
        return result(state, updated, text, event)
    }

    private fun handleWriteJournal(state: WorldState, call: ActionCall, nowEpochMs: Long): CallResult {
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
        var updatedResident = resident.copy(
            journaledDay = day,
            journalCount = nextCount,
            lastCompressionSlot = state.slot,
            awakeTurnsSinceCompression = 0,
            pendingCompression = false,
            infoCallsThisTurn = emptyList(),
        )
        var resultText = "The journal entry is written."
        val sleepKind = resident.pendingSleep
        if (sleepKind != null) {
            val body = state.body
            val turns = if (sleepKind == SleepKind.NAP) body.napTurns else body.longRestTurns
            val usedNaps = if (sleepKind == SleepKind.NAP) {
                updatedResident.napsSinceLongRest + 1
            } else {
                updatedResident.napsSinceLongRest
            }
            updatedResident = updatedResident.copy(
                activity = Activity.Sleeping(sleepKind, turns, state.slot),
                asleep = true,
                pendingSleep = null,
                napsSinceLongRest = usedNaps,
                zeroEnergyAwakeHours = 0,
            )
            resultText += if (sleepKind == SleepKind.NAP) " You lie down for a nap." else " You lie down to sleep."
        }
        val updated = state.copy(resident = updatedResident)
        return result(
            state,
            updated,
            resultText,
            "${resident.name} wrote in the journal.",
            journalEntry = entry,
            endTurn = true,
        )
    }

    /**
     * Move the clock to the next 15-minute turn and apply body, sleep, weather, and alert facts.
     * The caller runs a turn when [SlotResult.actionTurnDue] is true; while asleep, turns pass
     * with sleep recovery and no model call.
     */
    fun advanceSlot(state: WorldState): SlotResult {
        val oldSlot = state.slot
        val newSlot = oldSlot + 1
        var resident = state.resident.copy(infoCallsThisTurn = emptyList())
        var s = state.copy(slot = newSlot)
        val body = s.body
        val cfg = s.config
        val newEvents = ArrayList<String>()
        val oldWeather = WorldWeather.weatherFor(s.seed, oldSlot)
        val newWeather = WorldWeather.weatherFor(s.seed, newSlot)
        val wet = newWeather == Phenomenon.RAIN || newWeather == Phenomenon.STORM || newWeather == Phenomenon.SNOW
        val cold = newWeather == Phenomenon.COLD_NIGHT
        var woke = false

        if (resident.asleep) {
            val sleep = resident.activity as? Activity.Sleeping
            if (sleep == null) {
                resident = resident.copy(asleep = false, activity = null, restGainUsed = 0, zeroEnergyAwakeHours = 0)
                woke = true
            } else {
                val atHome = s.isAtHome()
                var recovery = if (sleep.kind == SleepKind.NAP) body.napEnergyPerTurn else body.longRestEnergyPerTurn
                if (!atHome) {
                    recovery -= body.sleepExposedPenaltyPerTurn
                    if (cold) recovery -= body.sleepColdPenaltyPerTurn
                    if (wet) recovery -= body.sleepWetPenaltyPerTurn
                }
                recovery = recovery.coerceAtLeast(0)
                if (cfg.body.hungerEnabled && resident.hunger >= body.hungerHighThreshold && recovery > 0) {
                    recovery = if (sleep.kind == SleepKind.NAP) recovery / 2 else max(1, recovery / 2)
                }
                var energy = resident.energy
                if (cfg.body.energyEnabled) energy = (energy + recovery).coerceAtMost(100)
                var healthLoss = 0
                if (!atHome && (cold || wet) && WorldClock.isHourStart(newSlot)) {
                    healthLoss = body.sleepExposedHealthLossPerHour
                }
                val health = (resident.health - healthLoss).coerceAtLeast(body.healthFloor)
                when (sleep.kind) {
                    SleepKind.COLLAPSE -> {
                        val wake = !cfg.body.energyEnabled || energy >= body.collapseWakeEnergy
                        if (wake) {
                            val start = if (sleep.startedSlot >= 0L) sleep.startedSlot else newSlot
                            val minutes = ((newSlot - start).coerceAtLeast(0L) * WorldClock.MINUTES_PER_TURN)
                            resident = resident.copy(
                                energy = energy,
                                health = health,
                                asleep = false,
                                activity = null,
                                pendingCompression = true,
                                restGainUsed = 0,
                                zeroEnergyAwakeHours = 0,
                            )
                            woke = true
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
                                napsSinceLongRest = if (sleep.kind == SleepKind.LONG_REST) 0 else resident.napsSinceLongRest,
                            )
                            woke = true
                            newEvents += if (sleep.kind == SleepKind.NAP) {
                                "${resident.name} woke from a nap."
                            } else {
                                "${resident.name} woke from a long rest."
                            }
                        } else {
                            resident = resident.copy(energy = energy, health = health, activity = sleep.copy(turnsRemaining = remaining))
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
                known = WorldGenerator.revealKnown(resident.x, resident.y, body.sightRadius, resident.known),
            )
            if (cfg.body.energyEnabled && resident.energy <= 0) {
                val atHome = s.isAtHome()
                val place = PlaceText.placeForJournal(s.copy(resident = resident), mapOf(s))
                val where = if (atHome) "at home" else place
                resident = resident.copy(
                    asleep = true,
                    activity = Activity.Sleeping(SleepKind.COLLAPSE, 0, newSlot),
                    zeroEnergyAwakeHours = 0,
                )
                newEvents += "${resident.name} collapses from weariness $where."
            }
        }

        if (WorldClock.isWakeSlot(newSlot)) newEvents += "A new day begins."
        if (newWeather != oldWeather) {
            newEvents += "The weather changes to ${cfg.phenomena.labelFor(newWeather)}."
        }

        val alerts = ArrayList<String>()
        if (!resident.asleep) {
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
            val id = s.nextEventId
            s = s.copy(nextEventId = id + 1, events = s.events + PublicEvent(id, newSlot, text))
        }
        return SlotResult(state = s, actionTurnDue = !resident.asleep, woke = woke)
    }

    /** Marks all current public events as shown, so the next prompt lists only newer ones. */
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
            SleepKind.NAP -> "You are napping."
            SleepKind.LONG_REST -> "You are sleeping."
            SleepKind.COLLAPSE -> "You are collapsed in sleep."
        }
        null -> null
    }

    /** Look result: place, nearby things without use-labels, light, and weather on skin. */
    fun describeLookAround(state: WorldState, map: WorldMap = mapOf(state)): String {
        return buildString {
            appendLine("WHERE YOU ARE")
            PlaceText.whereYouAre(state, map).forEach { appendLine(it) }
            appendLine(SkyText.lightLine(state))
            SkyText.weatherOnSkinLines(state).forEach { appendLine(it) }
            appendLine("WHAT YOU SEE")
            val lines = visibleNodes(state).map { PlaceText.nodeLine(state, it) }
            if (lines.isEmpty()) appendLine("- Nothing comes into view.") else lines.forEach { appendLine("- $it") }
        }.trimEnd()
    }

    /** Body sensations and current activity in plain words. No numbers, no clock. */
    fun describeSelf(state: WorldState): String {
        val map = mapOf(state)
        return buildString {
            BodySensations.lines(state).forEach { appendLine(it) }
            activityLine(state, map)?.let { appendLine(it) }
        }.trimEnd()
    }

    /** Plain counted inventory words, such as "2 berries, 1 piece of wood". No raw ids. */
    fun inventorySummary(state: WorldState): String {
        val byId = HashMap<String, Int>()
        for ((key, count) in state.resident.inventory) {
            val kind = ItemKind.byName(key) ?: continue
            byId[kind.id] = (byId[kind.id] ?: 0) + count
        }
        val parts = ItemKind.entries.mapNotNull { kind ->
            val count = byId[kind.id] ?: 0
            if (count > 0) kind.plainCount(count) else null
        }
        if (parts.isEmpty()) return "nothing"
        return parts.joinToString(", ")
    }

    fun describeInventory(state: WorldState): String = "You are carrying: ${inventorySummary(state)}."

    /** Current perception and body for a compression prompt. No clock numbers. */
    fun perceptionAndBodyLines(state: WorldState, map: WorldMap = mapOf(state)): List<String> {
        val lines = ArrayList<String>()
        lines += "BODY"
        lines += BodySensations.lines(state)
        lines += "IN YOUR PACK"
        lines += describeInventory(state)
        lines += "WHERE YOU ARE"
        lines += PlaceText.whereYouAre(state, map)
        lines += SkyText.lightLine(state)
        lines += SkyText.weatherOnSkinLines(state)
        activityLine(state, map)?.let { lines += it }
        lines += "WHAT YOU SEE"
        val nearby = visibleNodes(state)
        if (nearby.isEmpty()) {
            lines += "- Nothing comes into view."
        } else {
            nearby.forEach { lines += "- ${PlaceText.nodeLine(state, it)}" }
        }
        return lines
    }
}
