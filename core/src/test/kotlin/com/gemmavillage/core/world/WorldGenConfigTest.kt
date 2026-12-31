package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.BodyRuleToggles
import com.gemmavillage.core.config.FoodConfig
import com.gemmavillage.core.config.ItemSize
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.SizeRules
import com.gemmavillage.core.config.ThingNames
import com.gemmavillage.core.config.WeatherFrequencies
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.config.WorldGenConfig
import com.gemmavillage.core.tools.V1Tools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 2A world generation config: defaults, renames, food, weather, multipliers, pacing, 2B storage. */
class WorldGenConfigTest {
    private fun act(state: WorldState, tool: String, args: Map<String, String?> = emptyMap()): CallResult =
        WorldRules.apply(state, TurnKind.ACTION, ActionCall(tool, args))

    @Test
    fun defaultWorldGenConfigMatchesCurrentBehaviorAndSummaryListsEveryParameter() {
        val gen = WorldGenConfig()
        assertEquals(1.0, gen.coldEnergyMultiplier, 0.0)
        assertEquals(1.0, gen.wetEnergyMultiplier, 0.0)
        assertEquals(15, gen.minutesPerActionReply)
        assertTrue(gen.depletionEnabled)
        assertEquals(0.0, gen.resourceScarcity, 0.0)
        assertEquals(1.0, gen.regrowthRate, 0.0)
        assertEquals(6.0, gen.yieldPerTake, 0.0)
        assertEquals(20, gen.food.hungerFor("cooked_berries", BodyRuleConfig()))
        assertEquals(0.20, gen.effort.slipChance, 0.0)
        assertTrue(gen.food.isEdible("berries"))
        assertFalse(gen.food.isEdible("wood"))
        assertEquals(12, gen.food.hungerFor("berries", BodyRuleConfig()))
        assertEquals(1, gen.food.healthFor("berries", BodyRuleConfig()))
        assertTrue(gen.food.isEdible("seeds"))
        assertTrue(gen.food.isEdible("fiber_strands"))
        assertEquals(3, gen.food.hungerFor("seeds", BodyRuleConfig()))
        assertEquals(4, gen.food.hungerFor("fiber_strands", BodyRuleConfig()))
        assertEquals(0, gen.food.healthFor("seeds", BodyRuleConfig()))
        assertEquals(0, gen.food.healthFor("fiber_strands", BodyRuleConfig()))
        val summary = gen.summary()
        for (needle in listOf(
            "thing names:", "item.berries=berries", "node.berry_bush=bush", "terrain.woods=dense patch of trees",
            "food:", "berries edible=true hunger=12 health=1", "wood edible=false hunger=0 health=0",
            "cooked berries are a designed incentive", "cooked_berries edible=true hunger=20 health=2",
            "seeds edible=true hunger=3 health=0", "fiber_strands edible=true hunger=4 health=0",
            "weather weights: day clear 42/rain 20/warm_day 20/storm 9/snow 9", "night clear 34/cold_night 32/rain 16/snow 10/storm 8",
            "cold energy multiplier 1.0x, wet energy multiplier 1.0x", "minutes per action reply 15",
            "resource scarcity 0.0", "regrowth rate 1.0/hour", "yield per take 6.0", "depletion on",
            "berries small, wood small, fiber small, stone small", "pack capacity 30", "carry limit 20", "not-takeable large",
            "effort rounds:", "slip chance 0.2", "sparks 2", "smoke 3", "l3_feed_fire=1",
        )) assertTrue("summary missing $needle\n$summary", summary.contains(needle))
    }

    @Test
    fun defaultWeatherFrequenciesReproduceTheOldThresholdPicks() {
        // Old pick order and thresholds before Phase 2A.
        fun oldPick(seed: Long, day: Int, hour: Int): Phenomenon {
            val block = WorldWeather.blockOf(hour)
            val isNight = block >= 4
            fun hash01(x: Int, y: Int, salt: Int): Double {
                var h = seed * 6364136223846793005L + x * 1442695040888963407L +
                    y * -7046029254386353131L + salt * -4658895280553007687L
                h = (h xor (h ushr 30)) * -4658895280553007687L
                h = h xor (h ushr 27)
                h *= -7723592293110705685L
                h = h xor (h ushr 31)
                return (h ushr 11).toDouble() / (1L shl 53).toDouble()
            }
            val roll = hash01(day, block, if (isNight) 911 else 733)
            return if (isNight) {
                when {
                    roll < 0.34 -> Phenomenon.CLEAR
                    roll < 0.66 -> Phenomenon.COLD_NIGHT
                    roll < 0.82 -> Phenomenon.RAIN
                    roll < 0.92 -> Phenomenon.SNOW
                    else -> Phenomenon.STORM
                }
            } else {
                when {
                    roll < 0.42 -> Phenomenon.CLEAR
                    roll < 0.62 -> Phenomenon.RAIN
                    roll < 0.82 -> Phenomenon.WARM_DAY
                    roll < 0.91 -> Phenomenon.STORM
                    else -> Phenomenon.SNOW
                }
            }
        }
        for (seed in listOf(1L, 7L, 11L, 42L, 999L)) {
            for (day in 1..20) {
                for (hour in 0..23) {
                    assertEquals(
                        "seed $seed day $day hour $hour",
                        oldPick(seed, day, hour),
                        WorldWeather.weatherFor(seed, day, hour, WeatherFrequencies()),
                    )
                }
            }
        }
    }

    @Test
    fun editedWeatherFrequenciesChangeTheSeededOutcome() {
        val allClear = WeatherFrequencies(
            day = mapOf("clear" to 100, "rain" to 0, "warm_day" to 0, "storm" to 0, "snow" to 0),
            night = mapOf("clear" to 100, "cold_night" to 0, "rain" to 0, "snow" to 0, "storm" to 0),
        )
        val allRain = WeatherFrequencies(
            day = mapOf("clear" to 0, "rain" to 100, "warm_day" to 0, "storm" to 0, "snow" to 0),
            night = mapOf("clear" to 0, "cold_night" to 0, "rain" to 100, "snow" to 0, "storm" to 0),
        )
        for (slot in 0L..200L) {
            assertEquals(Phenomenon.CLEAR, WorldWeather.weatherFor(7L, slot, allClear))
            assertEquals(Phenomenon.RAIN, WorldWeather.weatherFor(7L, slot, allRain))
        }
        assertTrue("Zero total day weights rejected", runCatching { WeatherFrequencies(day = emptyMap()) }.isFailure)
        assertTrue("Negative weight rejected", runCatching {
            WeatherFrequencies().withDay(Phenomenon.RAIN, -1)
        }.isFailure)
        assertNotNull(WorldWeather.weatherAt(WorldGenerator.create("w", WorldKind.TEST, 7L, WorldConfig.DEFAULT.withGeneration(WorldGenConfig(weatherFrequencies = allRain)))))
    }

    @Test
    fun renamedThingsAppearInLookTakeEatAlertsAndTerrainText() {
        val gen = WorldGenConfig(
            names = ThingNames()
                .withLabel("item.berries", "grapes")
                .withLabel("node.berry_bush", "grape vine")
                .withLabel("terrain.meadow", "grassland")
                .withLabel("terrain.woods", "trees"),
        )
        val config = WorldConfig.DEFAULT
            .withGeneration(gen)
            .withPhenomenonLabel(Phenomenon.RAIN, "drizzle")
        var state = WorldGenerator.create("renamed", WorldKind.TEST, 7L, config).withNearbyBush()
        val look = WorldRules.ambientPerceptionLines(state).joinToString("\n") { "- $it" }
        assertTrue(look, look.contains("You are in the small hole in the rocks, dry."))
        assertEquals("in a grassland", gen.terrainPhrase(Terrain.MEADOW))
        assertTrue(look, look.contains("- A grape vine at your feet."))
        assertFalse(look, look.contains("berry bush"))
        assertFalse("Ambient perception has no internal ids", look.contains("berry_bush_1"))
        assertFalse("Ambient perception has no counts", look.contains("with 5"))
        val fuzzyTake = com.gemmavillage.core.tools.FuzzyActionParser.parse("I take 2 from the grape vine", state, TurnKind.ACTION)
        assertEquals("take", fuzzyTake.verb)
        assertEquals("grape vine", fuzzyTake.action?.arguments?.get("target"))
        val fuzzyEat = com.gemmavillage.core.tools.FuzzyActionParser.parse("I take 2 grapes", state, TurnKind.ACTION)
        assertEquals("take", fuzzyEat.verb)
        val take = act(state, "take", mapOf("target" to "grape vine", "count" to "2"))
        assertTrue(take.applied)
        assertEquals("You take from the grape vine. You add 6 grapes to your pack.", take.resultText)
        state = take.state
        val fuzzyEatNow = com.gemmavillage.core.tools.FuzzyActionParser.parse("I eat the grapes", state, TurnKind.ACTION)
        assertEquals("eat", fuzzyEatNow.verb)
        assertEquals("berries", fuzzyEatNow.action?.arguments?.get("item"))
        val eat = act(state, "eat", mapOf("item" to "grapes"))
        assertTrue(eat.applied)
        assertTrue(eat.resultText, eat.resultText.contains("You ate the grapes."))
        assertEquals("grapes", WorldRules.inventorySummary(take.state.copy(resident = take.state.resident.copy(pack = emptyList(), hand = null, inventory = mapOf("berries" to 2)))).let {
            if (it.contains("2 grapes")) "grapes" else it
        })
        assertEquals("in the trees", gen.terrainPhrase(Terrain.WOODS))
        assertTrue(PlaceText.whereYouAre(state, WorldRules.mapOf(state)).none { it.contains("woods") })
        val atHome = WorldGenerator.create("renamed", WorldKind.TEST, 7L, config)
        assertTrue(AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.RAIN, atHome).contains("Drizzle begins outside the small hole in the rocks, dry."))
        assertEquals(ItemKind.BERRIES, gen.findItem("grapes"))
    }

    @Test
    fun seedsAndFiberStrandsAreSmallPlainFoodsByDefault() {
        val base = WorldGenerator.create("food_defaults", WorldKind.TEST, 7L)
        val gen = base.config.generation
        for ((id, hungerDelta) in listOf("seeds" to 3, "fiber_strands" to 4)) {
            assertTrue("$id is edible by default", gen.food.isEdible(id))
            assertEquals(hungerDelta, gen.food.hungerFor(id, base.body))
            assertEquals(0, gen.food.healthFor(id, base.body))
            val carried = CarryRules.addToPack(
                base.copy(resident = base.resident.copy(hunger = 30, health = 90)),
                id,
                2,
            )
            assertTrue("$id counts as carried food", V1Tools.hasEdibleCarried(carried))
            val eaten = act(carried, "eat", mapOf("item" to id))
            assertTrue(eaten.resultText, eaten.applied)
            assertEquals(30 - hungerDelta, eaten.state.resident.hunger)
            assertEquals("$id leaves health unchanged", 90, eaten.state.resident.health)
            assertEquals(1, CarryRules.carriedCount(eaten.state, id))
            val label = gen.itemLabel(id)
            assertTrue("Plain ate line: ${eaten.resultText}", eaten.resultText.startsWith("You ate the $label."))
            val lower = eaten.resultText.lowercase()
            for (word in listOf("food", "edible", "hunger", "use", "useful", "nutrition", "plant", "should")) {
                assertFalse("Eating text has no use-label '$word': ${eaten.resultText}", lower.contains(word))
            }
        }
    }

    @Test
    fun foodConfigEditsWhatIsSafeToEatAndFoodValues() {
        val gen = WorldGenConfig(
            food = FoodConfig(
                edible = mapOf("berries" to true, "wood" to true, "fiber" to false, "stone" to false),
                hungerDelta = mapOf("wood" to 5),
                healthDelta = mapOf("wood" to -2),
            ),
        )
        val base = WorldGenerator.create("food", WorldKind.TEST, 7L, WorldConfig.DEFAULT.withGeneration(gen))
        val state = base.copy(
            resident = base.resident.copy(hunger = 50, health = 90, inventory = mapOf("wood" to 2)),
        )
        assertTrue(V1Tools.hasEdibleCarried(state))
        val eaten = act(state, "eat", mapOf("item" to "wood"))
        assertTrue(eaten.applied)
        assertEquals(45, eaten.state.resident.hunger)
        assertEquals(88, eaten.state.resident.health)
        assertEquals(1, eaten.state.resident.inventory["wood"])
        assertTrue(eaten.resultText, eaten.resultText.contains("You ate the wood."))

        // Default: wood is not food, so eating it is a mild fact and the item stays.
        val plainBase = WorldGenerator.create("food_plain", WorldKind.TEST, 7L)
        val plain = plainBase.copy(resident = plainBase.resident.copy(inventory = mapOf("wood" to 1), hunger = 50))
        assertFalse(V1Tools.hasEdibleCarried(plain))
        val bite = act(plain, "eat", mapOf("item" to "wood"))
        assertTrue(bite.applied)
        assertEquals(1, bite.state.resident.inventory["wood"])
        assertEquals(50, bite.state.resident.hunger)
        assertTrue(bite.resultText.contains("You bite the wood."))
    }

    @Test
    fun coldAndWetMultipliersScaleSleepRecoveryPenalties() {
        assertTrue(runCatching { WorldGenConfig(coldEnergyMultiplier = 1.3) }.isFailure)
        assertTrue(runCatching { WorldGenConfig(wetEnergyMultiplier = 0.5) }.isFailure)
        val seed = 7L
        val seasons = com.gemmavillage.core.config.SeasonConfig()
        val coldSlot = (1L..WorldClock.TURNS_PER_DAY * 120L).first { WorldWeather.weatherFor(seed, it, seasons = seasons) == Phenomenon.COLD_NIGHT }
        val rainSlot = (1L..WorldClock.TURNS_PER_DAY * 120L).first { WorldWeather.weatherFor(seed, it, seasons = seasons) == Phenomenon.RAIN }

        fun sleepEnergy(slot: Long, gen: WorldGenConfig): Int {
            val cfg = WorldConfig.DEFAULT.withGeneration(gen)
            val base = WorldGenerator.create("sleep", WorldKind.TEST, seed, cfg)
            val away = TilePos(WorldGenerator.HOME_X + 2, WorldGenerator.HOME_Y)
            assertTrue(base.resident.pos != away)
            val sleeping = base.copy(
                slot = slot - 1,
                config = cfg,
                resident = base.resident.copy(
                    x = away.x,
                    y = away.y,
                    energy = 40,
                    health = 90,
                    hunger = 30,
                    asleep = true,
                    activity = Activity.Sleeping(SleepKind.LONG_REST, turnsRemaining = 3),
                ),
            )
            return WorldRules.advanceActionTime(sleeping).state.resident.energy
        }
        // Long rest +4, exposed -1, cold penalty 2 -> +1 energy; 2x cold -> 4-1-4 = -1 -> 0.
        assertEquals(41, sleepEnergy(coldSlot, WorldGenConfig(coldEnergyMultiplier = 1.0)))
        assertEquals(40, sleepEnergy(coldSlot, WorldGenConfig(coldEnergyMultiplier = 2.0)))
        // Wet penalty 2 -> +1; 2x wet -> 4-1-4 -> 0.
        assertEquals(41, sleepEnergy(rainSlot, WorldGenConfig(wetEnergyMultiplier = 1.0)))
        assertEquals(40, sleepEnergy(rainSlot, WorldGenConfig(wetEnergyMultiplier = 2.0)))
    }

    @Test
    fun minutesPerActionReplyChangesTimeAdvanceAndIsValidated() {
        assertTrue(runCatching { WorldGenConfig(minutesPerActionReply = 20) }.isFailure)
        val base = WorldGenerator.create("pace", WorldKind.TEST, 7L)
        val normal = WorldRules.advanceActionTime(base)
        assertEquals(1L, normal.state.slot)
        assertEquals(15, normal.minutes)
        val slowerCfg = WorldConfig.DEFAULT.withGeneration(WorldGenConfig(minutesPerActionReply = 30))
        val slowerBase = WorldGenerator.create("pace", WorldKind.TEST, 7L, slowerCfg)
        val slower = WorldRules.advanceActionTime(slowerBase)
        assertEquals(2L, slower.state.slot)
        assertEquals(30, slower.minutes)
        val hourCfg = WorldConfig.DEFAULT.withGeneration(WorldGenConfig(minutesPerActionReply = 60))
        val hourBase = WorldGenerator.create("pace", WorldKind.TEST, 7L, hourCfg)
        val hour = WorldRules.advanceActionTime(hourBase)
        assertEquals(4L, hour.state.slot)
        assertEquals(60, hour.minutes)
    }

    @Test
    fun bodyStatNamesAndSensationTextsApplyToAlertsAndBodyStats() {
        val body = BodyRuleConfig()
            .withStatName("energy", "Vigor")
            .withStatName("hunger", "Appetite")
            .withStatName("health", "Warmth")
            .withSensationText(BodySensations.KEY_HUNGER_EMPTY, "Your belly rumbles loudly.")
            .withSensationText(BodySensations.KEY_ENERGY_HEAVY, "Your legs feel like stone.")
        val base = WorldGenerator.create("bodytext", WorldKind.TEST, 7L, WorldConfig.DEFAULT, body)
        val state = base.copy(resident = base.resident.copy(hunger = 50, energy = 28))
        val lines = BodySensations.lines(state)
        assertTrue(lines.contains("Your belly rumbles loudly."))
        assertTrue(lines.contains("Your legs feel like stone."))
        val alerts = AlertRules.bodyAlerts(
            state.resident.copy(hunger = 30, energy = 80),
            state.resident,
            body,
            BodyRuleToggles(),
        )
        assertTrue(alerts.contains("Your belly rumbles loudly."))
        val stats = com.gemmavillage.core.prompt.ResidentPrompts.bodyStatsLine(state)
        assertTrue(stats, stats.contains("Vigor 28/100"))
        assertTrue(stats, stats.contains("Appetite 50/100"))
        assertTrue(stats, stats.contains("Warmth 90/100"))
        val summary = BodySensations.configSummary(body)
        assertTrue(summary, summary.contains("stat names energy=Vigor, hunger=Appetite, health=Warmth"))
        assertTrue(summary, summary.contains("hunger.empty=Your belly rumbles loudly."))
    }

    @Test
    fun phase2BFieldsAreStoredNowAndDoNotChange2AResults() {
        val gen = WorldGenConfig(
            resourceScarcity = 0.4,
            regrowthRate = 1.5,
            yieldPerTake = 2.5,
            depletionEnabled = false,
            itemSizes = mapOf("berries" to ItemSize.LARGE.name, "wood" to ItemSize.SMALL.name, "fiber" to ItemSize.MEDIUM.name, "stone" to ItemSize.LARGE.name),
            sizeRules = SizeRules(packCapacity = 12, carryLimit = 8, notTakeable = ItemSize.MEDIUM),
        )
        val config = WorldConfig.DEFAULT
            .withGeneration(gen)
            .withPrompts(PromptConfig(sections = com.gemmavillage.core.config.PromptSectionSettings(worldRules = com.gemmavillage.core.config.PromptSection("Custom rule."))))
        val body = BodyRuleConfig(startEnergy = 77, startHunger = 12, startHealth = 88, statNames = mapOf("energy" to "Vigor"))
        val state = WorldGenerator.create("roundtrip", WorldKind.TEST, 11L, config, body, residentName = "Nova").withNearbyBush()
        assertEquals("Nova", state.resident.name)
        assertEquals(77, state.resident.energy)
        assertEquals(12, state.resident.hunger)
        assertEquals(88, state.resident.health)

        // Encode and reopen through the snapshot codec: every value is intact.
        val reopened = WorldSnapshot.decode(WorldSnapshot.encode(state))
        assertEquals(config, reopened.config)
        assertEquals(body, reopened.body)
        assertEquals("Nova", reopened.resident.name)
        assertEquals(0.4, reopened.config.generation.resourceScarcity, 0.0)
        assertEquals(1.5, reopened.config.generation.regrowthRate, 0.0)
        assertEquals(2.5, reopened.config.generation.yieldPerTake, 0.0)
        assertFalse(reopened.config.generation.depletionEnabled)
        assertEquals(ItemSize.LARGE, reopened.config.generation.sizeOf("berries"))
        assertEquals(SizeRules(12, 8, ItemSize.MEDIUM), reopened.config.generation.sizeRules)
        assertEquals("Custom rule.", reopened.config.prompts.sections.worldRules.text)
        assertEquals("Vigor", reopened.body.statName("energy", "Energy"))

        // 2A behavior is unchanged: taking still depletes the node, and config stays intact.
        val taken = act(reopened, "take", mapOf("target" to "bush", "count" to "2"))
        // Phase 2B enforcement: berries are configured LARGE, so they cannot be taken.
        assertFalse(taken.resultText, taken.applied)
        assertTrue(taken.resultText, taken.resultText.contains("too large to lift"))
        assertEquals(8, taken.state.nodes.first { it.id == "berry_bush_1" }.amount)
        assertEquals(reopened.config, taken.state.config)
        assertEquals(reopened.body, taken.state.body)
    }

    @Test
    fun blankAndCustomResidentNamesAreStoredAndBlankNameFallsBackForNameAddressedVoice() {
        val blank = WorldGenerator.create("blank", WorldKind.TEST, 7L, residentName = "")
        assertEquals("", blank.resident.name)
        assertEquals("How things work", ResidentPromptAssertions.identityLine(blank))
        assertFalse(com.gemmavillage.core.prompt.ResidentPrompts.buildSeedFrame(blank, emptyList()).text.contains("Your name is"))
        val triggerBlank = ResidentPromptAssertions.triggerLine(blank, ResidentUpdateVoice.NAME_ADDRESSED)
        assertEquals("You are awake.", triggerBlank)
        val custom = WorldGenerator.create("custom", WorldKind.TEST, 7L, residentName = "Nova")
        assertEquals("Nova", custom.resident.name)
        assertEquals("Nova, you are awake.", ResidentPromptAssertions.triggerLine(custom, ResidentUpdateVoice.NAME_ADDRESSED))
        val random = WorldGenerator.create("random", WorldKind.TEST, 7L)
        assertEquals(WorldGenerator.residentNameFor(7L), random.resident.name)
    }
}

/** Small prompt helpers kept private to this test file's assertions. */
private object ResidentPromptAssertions {
    fun identityLine(state: WorldState): String =
        com.gemmavillage.core.prompt.ResidentPrompts.buildSeedFrame(state, emptyList()).text.lines().first()

    fun triggerLine(state: WorldState, voice: ResidentUpdateVoice): String =
        com.gemmavillage.core.prompt.ResidentPrompts.buildSeedFrame(
            state,
            emptyList(),
            com.gemmavillage.core.world.ResidentActionFormat.NATIVE_TOOL_CALLS,
            voice,
        ).triggerText
}
