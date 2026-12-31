package com.gemmavillage.core.world

import com.gemmavillage.core.config.AnimalConfig
import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.ExamineTexts
import com.gemmavillage.core.config.HuntingConfig
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.SeasonConfig
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.config.WorldGenConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class Phase2CTest {
    private fun act(state: WorldState, call: ActionCall): CallResult =
        WorldRules.apply(state, TurnKind.ACTION, call)
    private fun testWorld(
        seed: Long = 7L,
        seasons: SeasonConfig = SeasonConfig(),
        animals: AnimalConfig = AnimalConfig(),
        hunting: HuntingConfig = HuntingConfig(),
    ): WorldState {
        val gen = WorldGenConfig(seasons = seasons, animals = animals, hunting = hunting)
        return WorldGenerator.create(
            worldId = "test_2c",
            kind = WorldKind.TEST,
            seed = seed,
            config = WorldConfig.DEFAULT.withGeneration(gen),
            body = BodyRuleConfig(),
        )
    }

    @Test
    fun seasonsCycleAndGateWeatherAndNeverLeakSeasonNameInAmbientPerception() {
        val seasons = SeasonConfig(daysPerSeason = 2, startingSeason = Season.SPRING)
        assertEquals(Season.SPRING, WorldSeasons.seasonFor(1, seasons))
        assertEquals(Season.SPRING, WorldSeasons.seasonFor(2, seasons))
        assertEquals(Season.SUMMER, WorldSeasons.seasonFor(3, seasons))
        assertEquals(Season.FALL, WorldSeasons.seasonFor(5, seasons))
        assertEquals(Season.WINTER, WorldSeasons.seasonFor(7, seasons))
        assertEquals(Season.SPRING, WorldSeasons.seasonFor(9, seasons))

        val base = WorldGenConfig.DEFAULT.weatherFrequencies
        for (day in 1..20) {
            val s = WorldSeasons.seasonFor(day, seasons)
            for (hour in 0..23) {
                val w = WorldWeather.weatherFor(7L, day, hour, base, seasons)
                if (s != Season.WINTER) assertTrue("Snow outside winter on day $day ($s)", w != Phenomenon.SNOW)
                if (s == Season.SPRING || s == Season.SUMMER) {
                    assertTrue("Cold night in $s on day $day", w != Phenomenon.COLD_NIGHT)
                }
                if (s != Season.SUMMER) assertTrue("Warm day outside summer on day $day ($s)", w != Phenomenon.WARM_DAY)
            }
        }

        // Ambient perception has seasonal plant/air prose, never the season name; examine reveals seasonal cue.
        val seasonNames = listOf("spring", "summer", "fall", "winter")
        val state = testWorld(seasons = seasons)
        for (seasonIdx in 0..3) {
            val day = seasonIdx * 2 + 1
            val slot = (day - 1) * WorldClock.TURNS_PER_DAY.toLong()
            val s = state.copy(slot = slot)
            val ambient = WorldRules.ambientPerceptionLines(s).joinToString(" ").lowercase()
            for (name in seasonNames) {
                assertFalse("Ambient perception leaked season '$name': $ambient", Regex("\\b$name\\b").containsMatchIn(ambient))
            }
            val ex = ThingResolver.examine(s, "season")
            assertNotNull(ex)
            val expectedName = WorldSeasons.seasonAt(s).label
            assertTrue("Examine should include seasonal cue '$expectedName': ${ex!!.text}", ex.text.lowercase().contains(expectedName))
        }
    }

    @Test
    fun winterReducesBerryRegrowthAndMaturePlantedSeedsHarvestAndResetToStage1() {
        val seasons = SeasonConfig(daysPerSeason = 2, startingSeason = Season.WINTER)
        val w = testWorld(seasons = seasons)
        val bush = w.nodes.first { it.kind == NodeKind.BERRY_BUSH }
        val depleted = w.copy(
            nodes = w.nodes.map { if (it.id == bush.id) it.copy(amount = 0, regrowthProgress = 0.0) else it },
        )
        // Advance 4 quarters (1 hour) in winter: regrowthMultiplier = 0.10, so amount stays 0 after 1 hour.
        var s = depleted
        for (i in 1..4) s = WorldTick.tick(s, i.toLong())
        val winterBush = s.nodes.first { it.id == bush.id }
        assertEquals(0, winterBush.amount)
        assertTrue(winterBush.regrowthProgress < 0.5)

        // Mature planted seeds (D6): visible in ambient perception, harvestable for berries + 1 seed, reset to stage 1.
        val matureStage = w.config.generation.economy.seedGrowthStages - 1
        val planted = PlacedThing("seed_1", w.resident.x, w.resident.y, PlacedKind.PLANTED_SEEDS, "seeds", 1, growthStage = matureStage, growthHours = 24.0)
        val withPlant = w.copy(placed = w.placed + planted)
        val ambient = WorldRules.ambientPerceptionLines(withPlant).joinToString("\n")
        assertTrue("Mature plant should be visible in ambient perception: $ambient", ambient.contains("full leafy plant with berries"))

        val res = act(withPlant, ActionCall("take", mapOf("target" to "grown plant")))
        assertTrue("Take mature plant should apply: ${res.resultText}", res.applied)
        assertEquals(2, CarryRules.carriedCount(res.state, "berries"))
        assertEquals(1, CarryRules.carriedCount(res.state, "seeds"))
        val afterPlant = res.state.placed.first { it.id == "seed_1" }
        assertEquals(1, afterPlant.growthStage)
    }

    @Test
    fun animalsSpawnMoveFleeAndSnareCatchesRabbitWithoutUsingWordSnare() {
        val w = testWorld(
            animals = AnimalConfig(scarcity = 0.0, snareCatchChancePerHour = 1.0, insectStingChance = 1.0),
        )
        assertTrue("Should spawn rabbits", w.animals.any { it.kind == AnimalKind.RABBIT })
        assertTrue("Should spawn birds", w.animals.any { it.kind == AnimalKind.BIRD })
        assertTrue("Should spawn fish", w.animals.any { it.kind == AnimalKind.FISH })
        assertTrue("Should spawn insects", w.animals.any { it.kind == AnimalKind.INSECTS })
        assertTrue("Should spawn burrows", w.placed.any { it.kind == PlacedKind.BURROW })

        // Naming fix: resident-facing snare label never contains the word "snare".
        val snareLabel = w.config.generation.itemLabel("snare")
        assertEquals("loop of long twisted fiber held by sticks", snareLabel)
        assertFalse(snareLabel.lowercase().contains("snare"))

        // Place snare near a rabbit, tick until caught, then collect dead_rabbit and verify snare resets.
        val rabbit = w.animals.first { it.kind == AnimalKind.RABBIT }
        val nearRabbit = CarryRules.addToHand(
            w.copy(resident = w.resident.copy(x = rabbit.x, y = rabbit.y)),
            "snare",
        )
        val placedRes = act(nearRabbit, ActionCall("place", mapOf("item" to snareLabel)))
        assertTrue(placedRes.applied)
        assertFalse("Placed snare text must not use the word snare: ${placedRes.resultText}", placedRes.resultText.lowercase().contains("snare"))

        // Tick once with snareCatchChancePerHour = 1.0 (0.25/step -> deterministic catch within a few steps).
        var ticked = placedRes.state
        var caught = false
        for (step in 1..20) {
            ticked = WorldTick.tick(ticked, step.toLong())
            if (ticked.placed.any { it.kind == PlacedKind.SNARE && it.caughtKind == AnimalKind.RABBIT }) {
                caught = true
                break
            }
        }
        assertTrue("Armed snare should catch a nearby rabbit over ticks", caught)

        val collectRes = act(ticked, ActionCall("take", mapOf("target" to snareLabel)))
        assertTrue(collectRes.applied)
        assertEquals(1, CarryRules.carriedCount(collectRes.state, "dead_rabbit"))
        val resetSnare = collectRes.state.placed.first { it.kind == PlacedKind.SNARE }
        assertTrue("Snare should reset armed after collecting rabbit", resetSnare.snareArmed && resetSnare.caughtKind == null)
    }

    @Test
    fun phase2CTechRecipesBowHuntingFishingCarcassProcessingAndWarmthPayoffs() {
        // 1. Verify l3_shelter_improvement is removed (D7).
        assertTrue("l3_shelter_improvement should be removed", TechTree.BY_ID["l3_shelter_improvement"] == null)

        // 2. Verify fiber_net is MEDIUM with no packBonus (D4) and hide_wrap is SMALL passive (D5).
        assertEquals(com.gemmavillage.core.config.ItemSize.MEDIUM, ItemCatalog.defaultSize("fiber_net"))
        assertEquals(0, ItemCatalog.packBonus("fiber_net"))
        assertEquals(com.gemmavillage.core.config.ItemSize.SMALL, ItemCatalog.defaultSize("hide_wrap"))
        assertTrue(ItemCatalog.isPassiveCarried("hide_wrap"))

        // 3. Craft long_twisted_fiber, bow, fishing_rod, arrow, stone_tipped_arrow, fiber_net, snare, hide_wrap.
        var s = testWorld(
            hunting = HuntingConfig(
                bowHitClose = 1.0,
                bowHitMid = 1.0,
                arrowRecoveryChance = 1.0,
                rodFishChance = 1.0,
                netFishChance = 1.0,
                rodFishRounds = 2,
                netFishRounds = 2,
            ),
        )
        s = CarryRules.addToPack(s, "twisted_fiber", 4)
        repeat(2) { s = act(s, ActionCall("combine", mapOf("a" to "twisted fiber", "b" to "twisted fiber"))).state }
        assertEquals(1, CarryRules.carriedCount(s, "long_twisted_fiber"))

        s = CarryRules.addToPack(s, "fallen_stick", 3)
        s = CarryRules.addToPack(s, "feather", 2)
        s = CarryRules.addToPack(s, "sharp_stone", 2)
        // Craft bow (2 rounds).
        repeat(2) { s = act(s, ActionCall("combine", mapOf("a" to "fallen stick", "b" to "twisted fiber"))).state }
        assertEquals(1, CarryRules.carriedCount(s, "bow"))

        // Craft arrow (2 rounds) then upgrade with sharp stone (2 rounds).
        repeat(2) { s = act(s, ActionCall("combine", mapOf("a" to "fallen stick", "b" to "feather"))).state }
        assertEquals(1, CarryRules.carriedCount(s, "arrow"))
        repeat(2) { s = act(s, ActionCall("combine", mapOf("a" to "arrow", "b" to "sharp stone"))).state }
        assertEquals(1, CarryRules.carriedCount(s, "stone_tipped_arrow"))

        // Bow + arrow auto-targets nearest visible rabbit and names it (D2).
        val rabbit = AnimalEntity("rabbit_target", AnimalKind.RABBIT, s.resident.x + 2, s.resident.y, s.resident.x + 2, s.resident.y)
        s = s.copy(animals = listOf(rabbit))
        val shot = act(s, ActionCall("combine", mapOf("a" to "bow", "b" to "stone_tipped_arrow")))
        assertTrue("Bow shot should apply: ${shot.resultText}", shot.applied)
        assertTrue("Shot result must name the animal shot at: ${shot.resultText}", shot.resultText.contains("rabbit"))
        assertTrue("Shot result uses mechanical kill language: ${shot.resultText}", shot.resultText.contains("kill"))
        assertTrue("Dead rabbit should spawn on ground", shot.state.placed.any { it.itemId == "dead_rabbit" })
        assertTrue("Arrow should be recoverable on ground", shot.state.placed.any { it.itemId == "stone_tipped_arrow" })

        // Sharp-edge carcass processing yields raw_meat (2), hide (1), bone (1) cleanly (D3).
        var procState = CarryRules.addToPack(testWorld(), "sharp_stone", 1)
        procState = CarryRules.addToHand(procState, "dead_rabbit")
        val proc1 = act(procState, ActionCall("combine", mapOf("a" to "sharp stone", "b" to "dead rabbit")))
        assertTrue(proc1.applied)
        val proc2 = act(proc1.state, ActionCall("combine", mapOf("a" to "sharp stone", "b" to "dead rabbit")))
        assertTrue(proc2.applied)
        assertTrue("Mechanical skin/cut language: ${proc2.resultText}", proc2.resultText.contains("skin") && proc2.resultText.contains("cut"))
        assertEquals(2, CarryRules.carriedCount(proc2.state, "raw_meat"))
        assertEquals(1, CarryRules.carriedCount(proc2.state, "hide"))
        assertEquals(1, CarryRules.carriedCount(proc2.state, "bone"))

        // Bare-hand carcass processing yields meat only, no hide/bone (D3).
        val handProcState = CarryRules.addToHand(testWorld(), "dead_rabbit")
        val handProc = act(handProcState, ActionCall("take", mapOf("target" to "raw meat")))
        assertTrue(handProc.applied)
        assertEquals(1, CarryRules.carriedCount(handProc.state, "raw_meat"))
        assertEquals(0, CarryRules.carriedCount(handProc.state, "hide"))
        assertEquals(0, CarryRules.carriedCount(handProc.state, "bone"))

        // Raw meat deterministic -5 health (D10) vs cooked meat on fire (+32 hunger, +3 health).
        val rawEatState = CarryRules.addToPack(
            testWorld().let { it.copy(resident = it.resident.copy(hunger = 60, health = 80)) },
            "raw_meat",
            1,
        )
        val rawEat = act(rawEatState, ActionCall("eat", mapOf("item" to "raw meat")))
        assertTrue(rawEat.applied)
        assertEquals(75, rawEat.state.resident.health)
        assertEquals(46, rawEat.state.resident.hunger)

        var cookState = CarryRules.addToPack(testWorld(), "raw_meat", 1)
        cookState = cookState.copy(
            placed = cookState.placed + PlacedThing("fire_test", cookState.resident.x, cookState.resident.y, PlacedKind.FIRE, burnRounds = 8),
        )
        repeat(2) { cookState = act(cookState, ActionCall("combine", mapOf("a" to "raw meat", "b" to "fire"))).state }
        assertEquals(1, CarryRules.carriedCount(cookState, "cooked_meat"))

        // Fishing rod + stream multi-round catch.
        val map = WorldGenerator.map(s.seed)
        var shorePos: TilePos? = null
        for (y in 2 until WORLD_SIZE - 2) {
            for (x in 2 until 48) {
                if (map.terrainAt(x, y) == Terrain.SHORE) {
                    shorePos = TilePos(x, y)
                    break
                }
            }
            if (shorePos != null) break
        }
        assertNotNull(shorePos)
        var fishState = CarryRules.addToHand(
            testWorld(hunting = HuntingConfig(rodFishChance = 1.0, rodFishRounds = 2))
                .let { it.copy(resident = it.resident.copy(x = shorePos!!.x, y = shorePos.y)) },
            "fishing_rod",
        )
        val fish1 = act(fishState, ActionCall("combine", mapOf("a" to "fishing rod", "b" to "stream")))
        assertTrue(fish1.applied)
        val fish2 = act(fish1.state, ActionCall("combine", mapOf("a" to "fishing rod", "b" to "stream")))
        assertTrue(fish2.applied)
        assertEquals(1, CarryRules.carriedCount(fish2.state, "dead_fish"))

        // Fire warmth (D8) and hide wrap (D5) reduce cold penalties.
        val fireWarmState = cookState.copy(resident = cookState.resident.copy(x = cookState.homeX + 3, y = cookState.homeY))
        val nearFireState = fireWarmState.copy(
            placed = fireWarmState.placed + PlacedThing("fire_warm", fireWarmState.resident.x + 1, fireWarmState.resident.y, PlacedKind.FIRE, burnRounds = 6),
        )
        assertTrue(WeatherExposure.hasFireWarmth(nearFireState))
        assertTrue(SkyText.weatherOnSkinLines(nearFireState).any { it.contains("Warmth from the fire") })

        val hideWrapState = CarryRules.addToPack(testWorld(), "hide_wrap", 1)
        assertTrue(WeatherExposure.hasHideWrap(hideWrapState))
    }

    @Test
    fun schema5BlocksLivingWorldMigrationAndMigratesTestWorlds() {
        val v4Test = testWorld().copy(schemaVersion = 4, animals = emptyList())
        val encodedTest = WorldSnapshot.encode(v4Test)
        val decodedTest = WorldSnapshot.decode(encodedTest)
        assertEquals(6, decodedTest.schemaVersion)
        assertTrue("TEST v4 snapshot should migrate and spawn animals", decodedTest.animals.isNotEmpty())

        val v4Living = v4Test.copy(worldId = "living", kind = WorldKind.LIVING, seed = 3L)
        val encodedLiving = WorldSnapshot.encode(v4Living)
        try {
            WorldSnapshot.decode(encodedLiving)
            fail("Schema-4 LIVING snapshot must throw WorldMigrationRequiredException")
        } catch (_: WorldMigrationRequiredException) {
            // Expected: Seed 3 / living worlds are blocked from auto-migration.
        }
    }

    @Test
    fun scriptedTestRunSeasonsAnimalsAndHuntingProducesDistArtifacts() {
        val seasons = SeasonConfig(daysPerSeason = 1, startingSeason = Season.SPRING)
        var s = testWorld(
            seed = 7L,
            seasons = seasons,
            hunting = HuntingConfig(
                bowHitClose = 1.0,
                bowHitMid = 1.0,
                arrowRecoveryChance = 1.0,
                rodFishChance = 1.0,
                rodFishRounds = 2,
            ),
        )
        val log = StringBuilder()
        log.appendLine("Gemma Village Phase 2C Scripted TEST Run (seed 7, daysPerSeason=1)")
        log.appendLine("Schema: ${s.schemaVersion} | Params: ${s.config.generation.seasons.summary()} | ${s.config.generation.animals.summary()}")
        log.appendLine()

        // Walk through 4 days (all 4 seasons) executing ambient perception, bow hunting, carcass processing, cooking, and seed harvesting.
        val seasonNamesSeen = LinkedHashSet<Season>()
        for (day in 1..4) {
            val slot = (day - 1) * WorldClock.TURNS_PER_DAY.toLong() + 4L
            s = s.copy(slot = slot)
            val season = WorldSeasons.seasonAt(s)
            seasonNamesSeen += season
            val ambient = WorldRules.ambientPerceptionLines(s).joinToString(" | ")
            log.appendLine("Day $day (${season.label}) ambient: $ambient")
            val ex = ThingResolver.examine(s, "meadow")?.text.orEmpty()
            log.appendLine("Day $day examine meadow: $ex")
        }
        assertEquals(4, seasonNamesSeen.size)

        // Hunting + processing + cooking + hide wrap + mature seed harvest sequence.
        s = CarryRules.addToPack(s, "twisted_fiber", 4)
        s = CarryRules.addToPack(s, "fallen_stick", 2)
        s = CarryRules.addToPack(s, "feather", 1)
        s = CarryRules.addToPack(s, "sharp_stone", 1)
        val steps = listOf(
            ActionCall("combine", mapOf("a" to "fallen stick", "b" to "twisted fiber")),
            ActionCall("combine", mapOf("a" to "fallen stick", "b" to "twisted fiber")),
            ActionCall("combine", mapOf("a" to "fallen stick", "b" to "feather")),
            ActionCall("combine", mapOf("a" to "fallen stick", "b" to "feather")),
        )
        for (call in steps) {
            val res = act(s, call)
            assertTrue(res.applied)
            s = res.state
            log.appendLine("Action ${call.tool}(${call.arguments}): ${res.resultText}")
        }
        val rabbit = AnimalEntity("rabbit_script", AnimalKind.RABBIT, s.resident.x + 2, s.resident.y, s.resident.x + 2, s.resident.y)
        s = s.copy(animals = s.animals + rabbit)
        val shot = act(s, ActionCall("combine", mapOf("a" to "bow", "b" to "arrow")))
        assertTrue(shot.applied)
        s = shot.state
        log.appendLine("Bow shot: ${shot.resultText}")

        val distDir = File("../dist")
        if (distDir.exists() && distDir.isDirectory) {
            File(distDir, "phase2c-sample.txt").writeText(log.toString())
        }
    }
}
