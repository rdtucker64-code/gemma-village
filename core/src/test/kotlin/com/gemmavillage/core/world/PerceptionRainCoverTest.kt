package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.FuzzyActionParser
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Perception distance bands, rain exposure cover, and rain/snow cover transitions. TEST worlds only. */
class PerceptionRainCoverTest {
    private fun world(
        seed: Long = 7L,
        slot: Long = 0L,
        body: BodyRuleConfig = BodyRuleConfig(),
    ): WorldState = WorldGenerator.create("perception_rain", WorldKind.TEST, seed, WorldConfig.DEFAULT, body).copy(slot = slot)

    private fun act(state: WorldState, tool: String, vararg args: Pair<String, String?>): CallResult =
        WorldRules.apply(state, TurnKind.ACTION, ActionCall(tool, mapOf(*args)))

    private fun slotWithWeather(seed: Long, weather: Phenomenon, hourRange: IntRange = 0..23): Long {
        val seasons = com.gemmavillage.core.config.SeasonConfig()
        for (s in 1L until WorldClock.TURNS_PER_DAY * 120L) {
            if (WorldClock.hourOf(s) in hourRange && WorldWeather.weatherFor(seed, s, seasons = seasons) == weather) return s
        }
        throw AssertionError("No slot for $weather in $hourRange")
    }

    private fun stableRainHourStart(seed: Long): Long {
        for (s in 4L until WorldClock.TURNS_PER_DAY * 60L) {
            if (WorldClock.isHourStart(s) &&
                WorldWeather.weatherFor(seed, s) == Phenomenon.RAIN &&
                WorldWeather.weatherFor(seed, s - 1) == Phenomenon.RAIN
            ) return s
        }
        throw AssertionError("No stable rain hour start found")
    }

    private fun adjacentPair(seed: Long, first: Terrain, second: Terrain): Pair<TilePos, TilePos> {
        val map = WorldGenerator.map(seed)
        val dirs = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
        for (y in 0 until WORLD_SIZE) {
            for (x in 0 until WORLD_SIZE) {
                if (map.terrainAt(x, y) != first) continue
                for ((dx, dy) in dirs) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx !in 0 until WORLD_SIZE || ny !in 0 until WORLD_SIZE) continue
                    if (map.terrainAt(nx, ny) == second) return TilePos(x, y) to TilePos(nx, ny)
                }
            }
        }
        throw AssertionError("No adjacent $first/$second pair found")
    }

    private fun openMeadow(): TilePos = TilePos(WorldGenerator.HOME_X - 20, WorldGenerator.HOME_Y)

    private fun withMoveTarget(state: WorldState, start: TilePos, target: TilePos, slot: Long): WorldState {
        val node = ResourceNode("move_target", NodeKind.BERRY_BUSH, target.x, target.y, 5)
        return state.copy(
            slot = slot,
            nodes = state.nodes + node,
            resident = state.resident.copy(
                x = start.x,
                y = start.y,
                energy = 100,
                hunger = 30,
                health = 90,
                perception = PerceptionMemory(
                    slot,
                    listOf(PerceivedNode("move_target", NodeKind.BERRY_BUSH, target.x, target.y, 5, false)),
                ),
            ),
        )
    }

    private fun withReachNode(state: WorldState, pos: TilePos, slot: Long): WorldState {
        val node = ResourceNode("test_bush", NodeKind.BERRY_BUSH, pos.x + 1, pos.y, 5)
        return state.copy(
            slot = slot,
            nodes = state.nodes + node,
            resident = state.resident.copy(
                x = pos.x,
                y = pos.y,
                energy = 100,
                hunger = 30,
                health = 90,
                perception = PerceptionMemory(
                    slot,
                    listOf(PerceivedNode("test_bush", NodeKind.BERRY_BUSH, node.x, node.y, 5, true)),
                ),
            ),
        )
    }

    private fun walkToSynthetic(state: WorldState, start: TilePos, target: TilePos, slot: Long): CallResult =
        act(withMoveTarget(state, start, target, slot), "walk_to", "target" to "move_target")

    private fun sleepAt(state: WorldState, pos: TilePos, wakeSlot: Long): SleepResult {
        val start = state.copy(
            slot = wakeSlot - 1,
            resident = state.resident.copy(
                x = pos.x,
                y = pos.y,
                energy = 30,
                hunger = 30,
                health = 90,
                asleep = true,
                activity = Activity.Sleeping(SleepKind.LONG_REST, 1, wakeSlot - 1),
                pendingCompression = false,
                pendingSleep = null,
            ),
        )
        return WorldRules.completeSleep(start)
    }

    @Test
    fun lookDistanceBandsUseFourBoundariesAndDefaultSightIsFifteen() {
        assertEquals(15, BodyRuleConfig().sightRadius)
        val bounds = listOf(
            0 to "at your feet",
            1 to "at your feet",
            2 to "a few steps away",
            4 to "a few steps away",
            5 to "a short distance away",
            9 to "a short distance away",
            10 to "further away",
            15 to "further away",
            16 to "further away",
        )
        for ((distance, expected) in bounds) {
            assertEquals("Band at $distance", expected, PlaceText.distanceBand(distance))
        }

        val distances = listOf(1, 2, 4, 5, 9, 10, 15, 16)
        val state = world().copy(
            nodes = distances.map { d ->
                ResourceNode("band_$d", NodeKind.BERRY_BUSH, WorldGenerator.HOME_X + d, WorldGenerator.HOME_Y, 5)
            },
        )
        val text = WorldRules.ambientPerceptionLines(state).joinToString("\n") { "- $it" }
        val bushLines = text.lines().filter { it.startsWith("- A bush") }
        assertEquals("One thing at your feet", 1, bushLines.count { it == "- A bush at your feet." })
        assertEquals("Distances 2 and 4 share the few-steps band", 2, bushLines.count { it == "- A bush east, a few steps away." })
        assertEquals("Distances 5 and 9 share the short-distance band", 2, bushLines.count { it == "- A bush east, a short distance away." })
        assertEquals("Distances 10 and 15 share the further-away band", 2, bushLines.count { it == "- A bush east, further away." })
        assertEquals("Sight radius 15 shows 7 bushes inside, 16 outside", 7, bushLines.size)
        assertFalse("No internal ids in perception text", text.contains("band_"))
        assertFalse("No item counts in perception text", text.contains("with 5"))
        assertFalse("No tile counts in perception text", Regex("\\b\\d+\\s+(tile|step)").containsMatchIn(text))

        val narrowText = WorldRules.ambientPerceptionLines(state.copy(body = BodyRuleConfig(sightRadius = 2)))
            .joinToString("\n") { "- $it" }
        val narrowBushLines = narrowText.lines().filter { it.startsWith("- A bush") }
        assertEquals("Sight radius 2 shows distances 1 and 2 only", 2, narrowBushLines.size)
        assertEquals("Editable sight radius hides distance 4", 1, narrowBushLines.count { it == "- A bush east, a few steps away." })

        val fuzzy = FuzzyActionParser.parse("I look around.", state, TurnKind.ACTION).action
        assertNull("look_around was removed from fuzzy parsing", fuzzy)
    }

    @Test
    fun lookLandmarksAndAllVoicesUseBandsWhileRememberedPlacesKeepTheirWalkWords() {
        val state = world()
        val lines = PlaceText.whereYouAre(state, WorldRules.mapOf(state))
        assertTrue(lines.first().contains("You are in the small hole in the rocks, dry."))
        val landmarks = lines.drop(1)
        assertTrue("Expected visible landmarks within sight 15", landmarks.isNotEmpty())
        assertTrue(
            "Expected a landmark line",
            landmarks.any {
                it.startsWith("The dense patch of trees") || it.startsWith("The sandy area near water edge") ||
                    it.startsWith("The water") || it.startsWith("The large open grassy area") ||
                    it.startsWith("The worn ground") || it.startsWith("The sheer large rocks") ||
                    it.startsWith("The upper rocks")
            },
        )
        for (line in landmarks) {
            assertFalse("Landmark line has no tile count: $line", line.any { it.isDigit() })
            assertTrue("Landmark line has a distance band: $line", line.contains("away") || line.contains("at your feet"))
        }

        val node = ResourceNode("berry_bush_far", NodeKind.BERRY_BUSH, state.resident.x + 5, state.resident.y, 6)
        val look = WorldRules.ambientPerceptionLines(state.copy(nodes = state.nodes + node)).joinToString("\n")
        assertTrue(look, look.contains("A bush east, a short distance away."))
        val first = ResidentVoice.toFirstPerson(look)
        assertTrue(first, first.contains("I see a bush east, a short distance away."))
        assertTrue("No second-person leftovers in first-person look", ResidentVoice.leftoverSecondPerson(first).isEmpty())
        val named = ResidentVoice.residentText(look, ResidentUpdateVoice.NAME_ADDRESSED, "Calla")
        assertTrue(named, named.contains("A bush east, a short distance away."))
        assertEquals(
            "I see a bush at my feet.",
            ResidentVoice.toFirstPerson("A bush at your feet."),
        )

        // Remembered and known places beyond sight keep the older walk words.
        val remembered = PlaceText.relativeTo(
            TilePos(state.resident.x, state.resident.y),
            TilePos(state.resident.x + 12, state.resident.y),
        )
        assertEquals("a walk east", remembered)
        val away = state.copy(resident = state.resident.copy(x = state.homeX + 12))
        assertEquals("a walk east of the small hole in the rocks, dry", PlaceText.shelterRelation(away))
        assertEquals("further away", PlaceText.distanceBand(12))
    }

    @Test
    fun rainEffortAndSleepPenaltiesApplyOnlyInOpenMeadow() {
        val seed = 7L
        val rainSlot = slotWithWeather(seed, Phenomenon.RAIN)
        val base = world(seed = seed, slot = rainSlot)
        val open = openMeadow()
        assertEquals(Terrain.MEADOW, WorldGenerator.map(seed).terrainAt(open.x, open.y))
        val (woods, woodsEdgeMeadow) = adjacentPair(seed, Terrain.WOODS, Terrain.MEADOW)

        assertEquals(WeatherExposure.Cover.ROCK_HOLE, WeatherExposure.cover(base))
        assertEquals(WeatherExposure.Cover.WOODS, WeatherExposure.cover(base.copy(resident = base.resident.copy(x = woods.x, y = woods.y))))
        assertEquals(WeatherExposure.Cover.OPEN, WeatherExposure.cover(base.copy(resident = base.resident.copy(x = open.x, y = open.y))))

        // Walk: start hole -> open target in one turn, 3 energy cap, no rain extra.
        val shelterWalk = walkToSynthetic(base, base.home, open, rainSlot)
        assertTrue(shelterWalk.applied)
        assertEquals("Start hole walk 100 - 3 = 97", 97, shelterWalk.state.resident.energy)

        // Walk: woods start -> adjacent meadow target, 1 tile base 1, no rain extra.
        val woodsWalk = walkToSynthetic(base, woods, woodsEdgeMeadow, rainSlot)
        assertTrue(woodsWalk.applied)
        assertEquals("Woods walk 100 - 1 = 99", 99, woodsWalk.state.resident.energy)

        // Walk: open meadow -> start hole in one turn, 3 energy cap, no rain extra.
        val openState = base.copy(resident = base.resident.copy(x = open.x, y = open.y, energy = 100, hunger = 30, health = 90))
        val openWalk = act(openState, "walk_to", "target" to "the shelter")
        assertTrue(openWalk.applied)
        assertEquals("Open rain walk 100 - 3 = 97", 97, openWalk.state.resident.energy)

        // Take: base cost 2; rain extra 1 only in the open meadow.
        val shelterTake = act(withReachNode(base, base.home, rainSlot), "take", "target" to "test_bush")
        assertTrue(shelterTake.applied)
        assertEquals("Shelter take 100 - 2 = 98", 98, shelterTake.state.resident.energy)

        val woodsTake = act(withReachNode(base, woods, rainSlot), "take", "target" to "test_bush")
        assertTrue(woodsTake.applied)
        assertEquals("Woods take 100 - 2 = 98", 98, woodsTake.state.resident.energy)

        val openTake = act(withReachNode(base, open, rainSlot), "take", "target" to "test_bush")
        assertTrue(openTake.applied)
        assertEquals("Open rain take 100 - 2 - 1 = 97", 97, openTake.state.resident.energy)

        // Sleep one quarter at a stable rain hour start: base +4, outdoor -1, wet -2 only when open.
        val wakeSlot = stableRainHourStart(seed)
        assertTrue(WorldClock.isHourStart(wakeSlot))
        val shelterSleep = sleepAt(base, base.home, wakeSlot)
        assertEquals("Shelter rain sleep 30 + 4 = 34", 34, shelterSleep.state.resident.energy)
        assertEquals("Shelter rain sleep keeps health", 90, shelterSleep.state.resident.health)

        val woodsSleep = sleepAt(base, woods, wakeSlot)
        assertEquals("Woods rain sleep 30 + 4 - 1 exposed = 33", 33, woodsSleep.state.resident.energy)
        assertEquals("Woods rain sleep has no wet health loss", 90, woodsSleep.state.resident.health)

        val openSleep = sleepAt(base, open, wakeSlot)
        assertEquals("Open rain sleep 30 + 4 - 1 - 2 = 31", 31, openSleep.state.resident.energy)
        assertEquals("Open rain sleep loses 1 health at the hour start", 89, openSleep.state.resident.health)
    }

    @Test
    fun enteringAndLeavingCoverDuringRainAndSnowQueuesOneThresholdAlert() {
        val seed = 7L
        val rainSlot = slotWithWeather(seed, Phenomenon.RAIN)
        val snowSlot = slotWithWeather(seed, Phenomenon.SNOW)
        val rain = world(seed = seed, slot = rainSlot)
        val snow = world(seed = seed, slot = snowSlot)
        val open = openMeadow()
        val (woods, woodsEdgeMeadow) = adjacentPair(seed, Terrain.WOODS, Terrain.MEADOW)

        // Rain: woods enter and leave.
        val rainEnterWoods = walkToSynthetic(rain, woodsEdgeMeadow, woods, rainSlot)
        assertTrue(rainEnterWoods.applied)
        assertEquals(WeatherExposure.Cover.WOODS, WeatherExposure.cover(rainEnterWoods.state))
        assertTrue(rainEnterWoods.state.resident.pendingAlerts.contains("The rain no longer falls on your skin."))

        val rainLeaveWoods = walkToSynthetic(rain, woods, woodsEdgeMeadow, rainSlot)
        assertTrue(rainLeaveWoods.applied)
        assertEquals(WeatherExposure.Cover.OPEN, WeatherExposure.cover(rainLeaveWoods.state))
        assertTrue(rainLeaveWoods.state.resident.pendingAlerts.contains("Rain falls on your skin."))

        // Rain: shelter enter (native and fuzzy formats) and leave.
        val rainOpen = rain.copy(resident = rain.resident.copy(x = open.x, y = open.y, energy = 100, hunger = 30, health = 90))
        val rainEnterShelter = act(rainOpen, "walk_to", "target" to "the shelter")
        assertTrue(rainEnterShelter.applied)
        assertEquals(WeatherExposure.Cover.ROCK_HOLE, WeatherExposure.cover(rainEnterShelter.state))
        assertTrue(rainEnterShelter.state.resident.pendingAlerts.contains("The rain no longer falls on your skin."))

        val fuzzyWalk = FuzzyActionParser.parse("I walk to the shelter.", rainOpen, TurnKind.ACTION).action
        assertNotNull("Fuzzy walk parsed", fuzzyWalk)
        val fuzzyEnterShelter = WorldRules.apply(rainOpen, TurnKind.ACTION, fuzzyWalk!!)
        assertTrue(fuzzyEnterShelter.applied)
        assertTrue(fuzzyEnterShelter.state.resident.pendingAlerts.contains("The rain no longer falls on your skin."))

        val rainLeaveShelter = walkToSynthetic(rain, rain.home, TilePos(WorldGenerator.HOME_X + 1, WorldGenerator.HOME_Y), rainSlot)
        assertTrue(rainLeaveShelter.applied)
        assertEquals(WeatherExposure.Cover.OPEN, WeatherExposure.cover(rainLeaveShelter.state))
        assertTrue(rainLeaveShelter.state.resident.pendingAlerts.contains("Rain falls on your skin."))

        // Snow: woods and shelter enter/leave.
        val snowEnterWoods = walkToSynthetic(snow, woodsEdgeMeadow, woods, snowSlot)
        assertTrue(snowEnterWoods.applied)
        assertTrue(snowEnterWoods.state.resident.pendingAlerts.contains("The snow no longer falls on your skin."))
        val snowLeaveWoods = walkToSynthetic(snow, woods, woodsEdgeMeadow, snowSlot)
        assertTrue(snowLeaveWoods.applied)
        assertTrue(snowLeaveWoods.state.resident.pendingAlerts.contains("Snow falls on your skin."))

        val snowOpen = snow.copy(resident = snow.resident.copy(x = open.x, y = open.y, energy = 100, hunger = 30, health = 90))
        val snowEnterShelter = act(snowOpen, "walk_to", "target" to "the shelter")
        assertTrue(snowEnterShelter.applied)
        assertTrue(snowEnterShelter.state.resident.pendingAlerts.contains("The snow no longer falls on your skin."))
        val snowLeaveShelter = walkToSynthetic(snow, snow.home, TilePos(WorldGenerator.HOME_X + 1, WorldGenerator.HOME_Y), snowSlot)
        assertTrue(snowLeaveShelter.applied)
        assertTrue(snowLeaveShelter.state.resident.pendingAlerts.contains("Snow falls on your skin."))

        // Same cover gives no cover alert (threshold style, not every round).
        val openToOpen = walkToSynthetic(rain, open, TilePos(open.x - 1, open.y), rainSlot)
        assertTrue(openToOpen.applied)
        assertFalse(openToOpen.state.resident.pendingAlerts.any { it.contains("fall") || it.contains("falls") })

        // Weather-change alerts use the same cover words.
        assertEquals(listOf("Rain begins outside the small hole in the rocks, dry."), AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.RAIN, rain))
        val rainWoods = rain.copy(resident = rain.resident.copy(x = woods.x, y = woods.y))
        assertEquals(listOf("Rain begins to fall through the branches."), AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.RAIN, rainWoods))
        assertEquals(listOf("Rain begins to fall on your skin."), AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.RAIN, rainOpen))
        assertEquals(listOf("Snow begins to fall outside the small hole in the rocks, dry."), AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.SNOW, snow))
        val snowWoods = snow.copy(resident = snow.resident.copy(x = woods.x, y = woods.y))
        assertEquals(listOf("Snow begins to fall through the branches."), AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.SNOW, snowWoods))
        assertEquals(listOf("Snow begins to settle on your skin."), AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.SNOW, snowOpen))

        // Both voices deliver the same threshold alert through the environment update.
        val alertState = rain.copy(
            resident = rain.resident.copy(
                name = "Calla",
                pendingAlerts = listOf("The rain no longer falls on your skin.", "Rain falls on your skin."),
            ),
        )
        assertEquals(
            listOf("The rain no longer falls on your skin.", "Rain falls on your skin."),
            ResidentPrompts.buildEnvironmentUpdate(alertState, ResidentUpdateVoice.SECOND_PERSON).alerts,
        )
        assertEquals(
            listOf("The rain no longer falls on my skin.", "Rain falls on my skin."),
            ResidentPrompts.buildEnvironmentUpdate(alertState, ResidentUpdateVoice.FIRST_PERSON).alerts,
        )
        val named = ResidentPrompts.buildEnvironmentUpdate(alertState, ResidentUpdateVoice.NAME_ADDRESSED).alerts
        assertTrue(named[0].startsWith("Calla — the rain no longer falls on your skin."))
        assertTrue(named[1].startsWith("Calla — rain falls on your skin."))
    }

    @Test
    fun rainAndSnowPerceptionTextMatchesRoofTreeCoverAndOpenSky() {
        val seed = 7L
        val rain = world(seed = seed, slot = slotWithWeather(seed, Phenomenon.RAIN))
        val snow = world(seed = seed, slot = slotWithWeather(seed, Phenomenon.SNOW))
        val open = openMeadow()
        val (woods, _) = adjacentPair(seed, Terrain.WOODS, Terrain.MEADOW)
        fun lookAt(state: WorldState, pos: TilePos): String =
            WorldRules.describeLookAround(state.copy(resident = state.resident.copy(x = pos.x, y = pos.y)))

        val shelterRain = lookAt(rain, rain.home)
        assertTrue(shelterRain, shelterRain.contains("Rain falls outside the small hole in the rocks, dry."))
        assertFalse("Shelter rain is not on her skin", shelterRain.contains("rain on your skin"))
        val woodsRain = lookAt(rain, woods)
        assertTrue(woodsRain, woodsRain.contains("Rain falls through the branches."))
        assertFalse("Woods rain is not on her skin", woodsRain.contains("rain on your skin"))
        val openRain = lookAt(rain, open)
        assertTrue(openRain, openRain.contains("You feel rain on your skin."))

        val shelterSnow = lookAt(snow, snow.home)
        assertTrue(shelterSnow, shelterSnow.contains("Snow falls outside the small hole in the rocks, dry."))
        assertFalse("Shelter snow is not on her skin", shelterSnow.contains("snow on your skin"))
        val woodsSnow = lookAt(snow, woods)
        assertTrue(woodsSnow, woodsSnow.contains("Snow falls through the branches."))
        assertFalse("Woods snow is not on her skin", woodsSnow.contains("snow on your skin"))
        val openSnow = lookAt(snow, open)
        assertTrue(openSnow, openSnow.contains("You feel snow on your skin."))
    }

    @Test
    fun writesSampleLookResultsInRainUnderCoverAndOpen() {
        val seed = 7L
        val rainSlot = slotWithWeather(seed, Phenomenon.RAIN)
        val base = world(seed = seed, slot = rainSlot)
        val open = openMeadow()
        val (woods, _) = adjacentPair(seed, Terrain.WOODS, Terrain.MEADOW)
        fun lookAt(pos: TilePos): String =
            WorldRules.describeLookAround(base.copy(resident = base.resident.copy(x = pos.x, y = pos.y)))

        val bandNodes = listOf(1, 2, 4, 5, 9, 10, 15).map { d ->
            ResourceNode("band_$d", NodeKind.BERRY_BUSH, WorldGenerator.HOME_X + d, WorldGenerator.HOME_Y, 5)
        }
        val bandState = base.copy(nodes = bandNodes)
        val bandLines = bandNodes.joinToString("\n") { PlaceText.nodeLine(bandState, it) }

        val text = buildString {
            appendLine("Perception + rain exposure sample (TEST world, seed 7, default config)")
            appendLine("Sight radius: ${base.body.sightRadius} tiles (editable)")
            appendLine()
            appendLine("== Distance bands (look lines, no tile counts) ==")
            appendLine(bandLines)
            appendLine()
            appendLine("== Look result in rain: under shelter roof (home) ==")
            appendLine(lookAt(base.home))
            appendLine()
            appendLine("== Look result in rain: in woods (tree cover) ==")
            appendLine(lookAt(woods))
            appendLine()
            appendLine("== Look result in rain: open meadow ==")
            appendLine(lookAt(open))
            appendLine()
            appendLine("== Cover threshold alerts ==")
            val (woodsPos, meadowPos) = woods to adjacentPair(seed, Terrain.WOODS, Terrain.MEADOW).second
            val enterWoods = walkToSynthetic(base, meadowPos, woodsPos, rainSlot)
            val leaveWoods = walkToSynthetic(base, woodsPos, meadowPos, rainSlot)
            appendLine("Enter woods in rain: ${enterWoods.state.resident.pendingAlerts.joinToString(" ; ")}")
            appendLine("Leave woods in rain: ${leaveWoods.state.resident.pendingAlerts.joinToString(" ; ")}")
            val rainOpen = base.copy(resident = base.resident.copy(x = open.x, y = open.y, energy = 100, hunger = 30, health = 90))
            val enterShelter = act(rainOpen, "walk_to", "target" to "the shelter")
            appendLine("Enter shelter in rain: ${enterShelter.state.resident.pendingAlerts.joinToString(" ; ")}")
            appendLine("Alerts when rain starts: shelter=\"${AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.RAIN, base).single()}\" | woods=\"${AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.RAIN, base.copy(resident = base.resident.copy(x = woods.x, y = woods.y))).single()}\" | open=\"${AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.RAIN, rainOpen).single()}\"")
            appendLine()
            val wakeSlot = stableRainHourStart(seed)
            appendLine("== One sleep turn in rain (base +4, outdoor -1, wet -2, hour-start wet health -1) ==")
            appendLine("Shelter: energy 30 -> ${sleepAt(base, base.home, wakeSlot).state.resident.energy}, health 90 -> ${sleepAt(base, base.home, wakeSlot).state.resident.health}")
            appendLine("Woods: energy 30 -> ${sleepAt(base, woods, wakeSlot).state.resident.energy}, health 90 -> ${sleepAt(base, woods, wakeSlot).state.resident.health}")
            appendLine("Open meadow: energy 30 -> ${sleepAt(base, open, wakeSlot).state.resident.energy}, health 90 -> ${sleepAt(base, open, wakeSlot).state.resident.health}")
        }
        val sample = File("build/reports/phase2a-perception-rain-sample.txt")
        sample.parentFile.mkdirs()
        sample.writeText(text)
        assertTrue(text.contains("Rain falls outside the small hole in the rocks, dry."))
        assertTrue(text.contains("Rain falls through the branches."))
        assertTrue(text.contains("You feel rain on your skin."))
        println("PERCEPTION_RAIN_SAMPLE lines=${text.lines().size} bytes=${sample.length()}")
    }
}
