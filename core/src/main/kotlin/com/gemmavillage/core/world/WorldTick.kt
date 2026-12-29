package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon
import kotlin.math.floor
import kotlin.math.max

/**
 * Time-driven world changes. Each 15-minute step inside advanceQuarter calls this once,
 * including sleep and long elapsed time. Fire, smoke, sparks, and heat fade after a few
 * rounds. Resource regrowth and planted-seed growth advance on whole in-world hours.
 */
object WorldTick {
    fun tick(state: WorldState, newSlot: Long): WorldState {
        var s = state
        val gen = s.config.generation
        val fireRules = gen.fire
        val season = WorldSeasons.seasonForSlot(newSlot, gen.seasons)
        val weather = WorldWeather.weatherFor(s.seed, newSlot, gen.weatherFrequencies, gen.seasons)
        val wetWeather = weather == Phenomenon.RAIN || weather == Phenomenon.STORM

        // Fires and ground burning sticks: one round per step, plus rain loss at that tile.
        val removedFires = ArrayList<PlacedThing>()
        val nextPlaced = ArrayList<PlacedThing>()
        for (placed in s.placed) {
            when {
                placed.kind == PlacedKind.FIRE -> {
                    val rainLoss = if (wetWeather) fireRules.rainLossPerRound else 0
                    val left = placed.burnRounds - 1 - rainLoss
                    if (left > 0) {
                        nextPlaced += placed.copy(burnRounds = left)
                    } else {
                        removedFires += placed
                    }
                }
                placed.kind == PlacedKind.GROUND_ITEM && placed.itemId == "burning_stick" && placed.burnRounds > 0 -> {
                    val left = placed.burnRounds - 1 - (if (wetWeather) fireRules.rainLossPerRound else 0)
                    if (left > 0) nextPlaced += placed.copy(burnRounds = left) else removedFires += placed
                }
                else -> nextPlaced += placed
            }
        }
        s = s.copy(placed = nextPlaced)

        // Heat lingers after a fire goes out, then fades.
        val nextEffects = s.effects.mapNotNull { effect ->
            val left = effect.roundsLeft - 1
            if (left > 0) effect.copy(roundsLeft = left) else null
        }.toMutableList()
        if (removedFires.isNotEmpty()) {
            var seq = s.nextThingSeq
            for (fire in removedFires) {
                if (fireRules.heatRounds > 0) {
                    val id = "heat_${seq++}"
                    nextEffects += TimedEffect(id = id, kind = EffectKind.HEAT, x = fire.x, y = fire.y, anchorId = fire.id, roundsLeft = fireRules.heatRounds)
                }
            }
            s = s.copy(nextThingSeq = seq)
        }
        s = s.copy(effects = nextEffects)

        if (WorldClock.isHourStart(newSlot)) {
            val seasonalMult = WorldSeasons.regrowthMultiplier(season, gen.seasons)
            // Regrowth: fractional progress stored on each harvestable node, scaled by season.
            if (gen.regrowthRate > 0.0 && seasonalMult > 0.0) {
                val effectiveRate = gen.regrowthRate * seasonalMult
                val nodes = s.nodes.map { node ->
                    if (node.kind == NodeKind.BOULDER || node.kind == NodeKind.STANDING_TREE) {
                        node
                    } else if (node.amount < node.maxAmount) {
                        val total = node.regrowthProgress + effectiveRate
                        val whole = floor(total).toInt()
                        val nextAmount = (node.amount + whole).coerceAtMost(node.maxAmount)
                        val used = nextAmount - node.amount
                        node.copy(amount = nextAmount, regrowthProgress = (total - used).coerceAtLeast(0.0))
                    } else {
                        node.copy(regrowthProgress = 0.0)
                    }
                }
                s = s.copy(nodes = nodes)
            }
            // Planted seeds grow through stages (slowed/paused in winter). Mature plants can be harvested via take.
            val hoursPerStage = gen.economy.seedGrowthHours / (gen.economy.seedGrowthStages - 1).coerceAtLeast(1)
            val placed = s.placed.map { thing ->
                if (thing.kind == PlacedKind.PLANTED_SEEDS) {
                    val hours = thing.growthHours + seasonalMult
                    val stage = floor(hours / hoursPerStage).toInt().coerceIn(0, gen.economy.seedGrowthStages - 1)
                    thing.copy(growthHours = hours, growthStage = max(thing.growthStage, stage))
                } else thing
            }
            s = s.copy(placed = placed)
        }
        return WorldAnimals.tickAnimals(s, newSlot)
    }
}
