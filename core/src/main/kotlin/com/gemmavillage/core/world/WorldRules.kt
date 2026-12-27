package com.gemmavillage.core.world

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
 * energy, and time before it changes anything. Refusals carry a physics fact and change nothing.
 * Resident-facing text is plain words: no raw coordinates, no tile counts, no numeric body stats.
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
        startJournalTurn: Boolean = false,
        endTurn: Boolean = false,
    ): CallResult {
        if (!applied) return CallResult(original, false, text)
        var state = updated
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
            startJournalTurn = startJournalTurn,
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

    /**
     * Validate and apply one tool call for a turn. A call that does not act in this turn or fails
     * validation changes nothing.
     */
    fun apply(state: WorldState, turnKind: TurnKind, call: ActionCall, nowEpochMs: Long = 0L): CallResult {
        V1Tools.BY_NAME[call.tool]
            ?: return refuse(state, "There is no action named \"${call.tool}\".", invalid = true)
        if (call.tool !in V1Tools.activeIn(turnKind)) {
            val text = if (turnKind == TurnKind.ACTION && call.tool == "write_journal") {
                "A journal entry is written only when night sleep starts."
            } else if (turnKind == TurnKind.JOURNAL) {
                "Nothing happens. This turn is only for writing in the journal."
            } else {
                "Nothing happens. That act does nothing here."
            }
            return refuse(state, text, invalid = true)
        }
        validateArgs(call)?.let { return refuse(state, it, invalid = true) }

        // Tool availability is physics: a verb not offered for this situation is refused with
        // a plain state fact and changes nothing.
        if (turnKind == TurnKind.ACTION && call.tool !in V1Tools.offeredIn(state, turnKind)) {
            return refuse(state, notOfferedFact(call.tool))
        }

        // Zero energy stops effort verbs, never rest, sleep, check verbs, or journal writing.
        zeroEnergyRefusal(state, call.tool)?.let { return refuse(state, it) }

        return when (call.tool) {
            "look_around" -> handleLookAround(state)
            "check_self" -> handleCheckSelf(state)
            "check_inventory" -> handleCheckInventory(state)
            "walk_to" -> handleWalkTo(state, call)
            "take" -> handleTake(state, call)
            "eat" -> handleEat(state, call)
            "rest" -> handleRest(state)
            "sleep" -> handleSleep(state)
            "write_journal" -> handleWriteJournal(state, call, nowEpochMs)
            else -> refuse(state, "Nothing happens. That act does nothing here.")
        }
    }

    /** Plain state fact for a verb that the current situation does not offer. */
    private fun notOfferedFact(tool: String): String = when (tool) {
        "take" -> "Nothing is within reach to take."
        "eat" -> "You are not carrying anything to eat."
        "walk_to" -> "There is no place you know how to walk to."
        "check_self" -> "You cannot check your body right now."
        "check_inventory" -> "You cannot check your pack right now."
        else -> "Nothing happens. That act does nothing here."
    }

    private fun handleLookAround(state: WorldState): CallResult {
        val map = mapOf(state)
        val resident = clearActivity(state.resident)
        val updated = state.copy(resident = resident)
        val text = describeLookAround(updated, map)
        return result(
            state,
            updated,
            text,
            "${resident.name} looked around.",
        )
    }

    private fun handleCheckSelf(state: WorldState): CallResult {
        val resident = clearActivity(state.resident)
        val updated = state.copy(resident = resident)
        return result(state, updated, describeSelf(updated), "${resident.name} checked their body.")
    }

    private fun handleCheckInventory(state: WorldState): CallResult {
        val resident = clearActivity(state.resident)
        val updated = state.copy(resident = resident)
        return result(state, updated, describeInventory(state), "${resident.name} checked their pack.")
    }

    /** Resolves a walk target name: home, a node id, or a unique visible thing kind label. */
    fun resolveWalkTarget(state: WorldState, raw: String): WalkTarget? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        val lower = clean.lowercase(Locale.US).removePrefix("the ").trim()
        if (lower == "home" || lower == "shelter" || lower == "home shelter" || lower == "my home") {
            return WalkTarget(state.home, "home")
        }
        state.nodes.firstOrNull { it.id.equals(clean, ignoreCase = true) }?.let { node ->
            return WalkTarget(node.pos, "the ${node.kind.label}")
        }
        val labelMatches = state.nodes.filter {
            it.kind.label.equals(lower, ignoreCase = true) ||
                it.kind.label.replace(" ", "_").equals(lower.replace(" ", "_"), ignoreCase = true)
        }
        if (labelMatches.size == 1) {
            val node = labelMatches.first()
            return WalkTarget(node.pos, "the ${node.kind.label}")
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
        val moved = min(remainingBefore, body.walkTilesPerHour)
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
            "You walked to ${target.label}. ${BodySensations.short(updated)}"
        } else {
            val left = remainingBefore - moved
            val where = PlaceText.whereYouAre(updated, map).firstOrNull().orEmpty()
            "You walked toward ${target.label}. $where $left ${if (left == 1) "step remains" else "steps remain"}. ${BodySensations.short(updated)}"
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
        val text = "You took ${item.plainCount(taken)} from the ${node.kind.label}. $leftPhrase ${BodySensations.short(updated)}"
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
            val updatedResident = resident.copy(inventory = inventory.toMap(), hunger = hunger, health = health)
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
        if (state.config.body.energyEnabled) {
            var gain = body.restEnergyPerHour
            if (state.config.body.hungerEnabled && resident.hunger >= body.hungerHighThreshold) {
                gain /= 2
            }
            energy = (energy + gain).coerceAtMost(100)
        }
        val updatedResident = resident.copy(energy = energy, activity = Activity.Resting, zeroEnergyAwakeHours = 0)
        val updated = state.copy(resident = updatedResident)
        val base = if (wasResting) "You keep resting." else "You rest for the hour."
        val text = "$base ${BodySensations.short(updated)}"
        return result(state, updated, text, "${resident.name} rested for an hour.")
    }

    private fun handleSleep(state: WorldState): CallResult {
        val resident = state.resident
        val body = state.body
        val hour = WorldClock.hourOf(state.slot)
        val day = WorldClock.dayOf(state.slot)
        val atHome = state.isAtHome()

        if (!WorldClock.isNightSleepHour(hour)) {
            // One hour nap by day. Wakes next hour, no ongoing activity.
            var energy = resident.energy
            if (state.config.body.energyEnabled) {
                var gain = body.napEnergy
                if (state.config.body.hungerEnabled && resident.hunger >= body.hungerHighThreshold) gain /= 2
                energy = (energy + gain).coerceAtMost(100)
            }
            val updatedResident = clearActivity(resident).copy(energy = energy, zeroEnergyAwakeHours = 0)
            val updated = state.copy(resident = updatedResident)
            return result(
                state,
                updated,
                "You nap for an hour. ${BodySensations.short(updated)}",
                "${resident.name} napped for an hour.",
            )
        }

        val untilSlot = WorldClock.sleepUntilSlot(state.slot)
        val hours = (untilSlot - state.slot).toInt().coerceAtLeast(1)
        var energy = resident.energy
        var healthLoss = 0
        for (s in state.slot until untilSlot) {
            when (WorldWeather.weatherFor(state.seed, s)) {
                Phenomenon.RAIN -> if (state.config.body.energyEnabled) energy -= body.rainSleepEnergyPerHour
                Phenomenon.COLD_NIGHT -> {
                    if (state.config.body.energyEnabled) energy -= body.coldNightSleepEnergyPerHour
                    if (!atHome) healthLoss += body.coldNightOutsideHealthPerHour
                }
                else -> Unit
            }
        }
        if (state.config.body.energyEnabled) {
            var base = hours * body.nightSleepEnergyPerHour
            if (state.config.body.hungerEnabled && resident.hunger >= body.hungerHighThreshold) base /= 2
            energy = (energy + base).coerceIn(0, 100)
        }
        val previousHealth = resident.health
        val health = (previousHealth - healthLoss).coerceAtLeast(body.healthFloor)
        val updatedResident = clearActivity(resident).copy(
            energy = energy,
            health = health,
            asleep = true,
            zeroEnergyAwakeHours = 0,
        )
        val updated = state.copy(resident = updatedResident)
        val wake = String.format(Locale.US, "%02d:00", body.wakeHour)
        val text = buildString {
            if (atHome) {
                append("You sleep at home in the dry shelter for $hours hours, until $wake.")
            } else {
                append("You sleep on the ground outside for $hours hours, until $wake.")
            }
            if (health < previousHealth) append(" The cold night leaves you sore.")
            append(" ")
            append(BodySensations.short(updated))
        }
        val event = buildString {
            if (atHome) {
                append("${resident.name} slept at home in the shelter for $hours hours, ${WorldClock.hourLabel(hour)} to $wake.")
            } else {
                append("${resident.name} slept on the ground outside for $hours hours, ${WorldClock.hourLabel(hour)} to $wake.")
            }
            if (health < previousHealth) append(" Health fell in the cold night.")
        }
        val needsJournal = resident.journaledDay != day
        return result(
            state,
            updated,
            text,
            event,
            startJournalTurn = needsJournal,
        )
    }

    private fun handleWriteJournal(state: WorldState, call: ActionCall, nowEpochMs: Long): CallResult {
        val raw = call.arguments.getValue("entry")!!
        val clean = raw.trim()
        if (clean.isEmpty()) return refuse(state, "A journal entry cannot be blank.")
        val resident = state.resident
        val day = WorldClock.dayOf(state.slot)
        if (resident.journaledDay == day) {
            return refuse(state, "You already wrote a journal entry today.")
        }
        val text = if (clean.length > state.body.journalMaxChars) clean.take(state.body.journalMaxChars) else clean
        val map = mapOf(state)
        val entry = JournalEntry(
            id = "journal_${state.worldId}_${resident.id}_day$day",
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
        val updated = state.copy(resident = resident.copy(journaledDay = day))
        return result(
            state,
            updated,
            "The journal entry is written.",
            "${resident.name} wrote in the journal.",
            journalEntry = entry,
            endTurn = true,
        )
    }

    /**
     * Move the clock to the next hourly slot and apply body facts for the new hour. The caller
     * runs an action turn when [SlotResult.actionTurnDue] is true.
     */
    fun advanceSlot(state: WorldState): SlotResult {
        val newSlot = state.slot + 1
        var s = state.copy(slot = newSlot)
        var resident = s.resident
        val hour = WorldClock.hourOf(newSlot)
        val day = WorldClock.dayOf(newSlot)
        val body = s.body

        val newEvents = ArrayList<String>()
        var woke = false
        if (resident.asleep && hour == body.wakeHour) {
            resident = resident.copy(asleep = false, activity = null, zeroEnergyAwakeHours = 0)
            woke = true
        }
        if (WorldClock.isWakeSlot(newSlot)) newEvents += "Day $day begins."
        val weather = WorldWeather.weatherFor(s.seed, newSlot)
        if (weather != WorldWeather.weatherFor(s.seed, state.slot)) {
            newEvents += "The weather changes to ${s.config.phenomena.labelFor(weather)}."
        }

        val awake = !resident.asleep
        if (awake) {
            if (s.config.body.hungerEnabled) {
                resident = resident.copy(hunger = (resident.hunger + body.hungerPerHour).coerceAtMost(100))
            }
            if (s.config.body.energyEnabled) {
                if (resident.energy == 0) {
                    val streak = resident.zeroEnergyAwakeHours + 1
                    val newHealth = if (streak > body.zeroEnergyHealthCap) {
                        (resident.health - 1).coerceAtLeast(body.healthFloor)
                    } else {
                        resident.health
                    }
                    if (newHealth < resident.health) {
                        newEvents += "${resident.name}'s health is falling after hours with no strength."
                    }
                    resident = resident.copy(zeroEnergyAwakeHours = streak, health = newHealth)
                } else {
                    resident = resident.copy(zeroEnergyAwakeHours = 0)
                }
            } else {
                resident = resident.copy(zeroEnergyAwakeHours = 0)
            }
            resident = resident.copy(known = WorldGenerator.revealKnown(resident.x, resident.y, body.sightRadius, resident.known))
        }

        s = s.copy(resident = resident)
        for (text in newEvents) {
            val id = s.nextEventId
            s = s.copy(nextEventId = id + 1, events = s.events + PublicEvent(id, newSlot, text))
        }
        return SlotResult(state = s, actionTurnDue = awake, woke = woke)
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
        null -> null
    }

    fun describeLookAround(state: WorldState, map: WorldMap = mapOf(state)): String {
        val resident = state.resident
        val hour = WorldClock.hourOf(state.slot)
        val weather = state.config.phenomena.labelFor(WorldWeather.weatherAt(state))
        return buildString {
            appendLine("WHERE YOU ARE")
            PlaceText.whereYouAre(state, map).forEach { appendLine(it) }
            appendLine("${WorldClock.clockLabel(state.slot)} (${WorldClock.periodLabel(hour)}). Weather: $weather.")
            activityLine(state, map)?.let { appendLine(it) }
            appendLine("WHAT YOU SEE")
            val lines = visibleNodes(state).map { PlaceText.nodeLine(state, it) }
            if (lines.isEmpty()) appendLine("- Nothing comes into view.") else lines.forEach { appendLine("- $it") }
            append(BodySensations.lines(state).joinToString("\n"))
            appendLine()
            append(describeInventory(state))
        }
    }

    /** Sensations, place, activity, and pack in plain words. No numbers. */
    fun describeSelf(state: WorldState): String {
        val map = mapOf(state)
        return buildString {
            BodySensations.lines(state).forEach { appendLine(it) }
            PlaceText.whereYouAre(state, map).firstOrNull()?.let { appendLine(it) }
            val activity = activityLine(state, map)
            appendLine(activity ?: "You are standing.")
            append(describeInventory(state))
        }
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
}
