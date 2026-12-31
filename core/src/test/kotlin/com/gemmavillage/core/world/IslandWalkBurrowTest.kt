package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.ExamineTexts
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.ThingNames
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.turn.PersistentTestSession
import com.gemmavillage.core.turn.TurnLoop
import com.gemmavillage.core.turn.TurnSpec
import kotlin.math.abs
import kotlin.math.max
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Island redesign, walking rework, and burrow phrase regressions. TEST worlds only. */
class IslandWalkBurrowTest {
    private fun world(
        seed: Long = 7L,
        body: BodyRuleConfig = BodyRuleConfig(),
        config: WorldConfig = WorldConfig.DEFAULT,
    ): WorldState = WorldGenerator.create("island", WorldKind.TEST, seed, config, body)

    private fun act(state: WorldState, tool: String, vararg args: Pair<String, String?>): CallResult =
        WorldRules.apply(state, TurnKind.ACTION, ActionCall(tool, mapOf(*args)))

    private fun ambient(state: WorldState): String =
        WorldRules.ambientPerceptionLines(state).joinToString("\n") { "- $it" }

    private fun slotWithWeather(seed: Long, weather: Phenomenon): Long {
        val seasons = com.gemmavillage.core.config.SeasonConfig()
        for (s in 1L until WorldClock.TURNS_PER_DAY * 120L) {
            if (WorldWeather.weatherFor(seed, s, seasons = seasons) == weather) return s
        }
        throw AssertionError("No slot for $weather")
    }

    private fun firstTerrain(map: WorldMap, terrain: Terrain): TilePos {
        for (y in 0 until WORLD_SIZE) for (x in 0 until WORLD_SIZE) {
            if (map.terrainAt(x, y) == terrain) return TilePos(x, y)
        }
        throw AssertionError("No tile of $terrain")
    }

    private fun straightWalkableRun(map: WorldMap, length: Int): Triple<TilePos, Int, Int> {
        val dirs = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
        for (y in 0 until WORLD_SIZE) {
            for (x in 0 until WORLD_SIZE) {
                if (!map.isWalkable(x, y)) continue
                for ((dx, dy) in dirs) {
                    val ok = (0 until length).all { step ->
                        val nx = x + dx * step
                        val ny = y + dy * step
                        nx in 0 until WORLD_SIZE && ny in 0 until WORLD_SIZE && map.isWalkable(nx, ny)
                    }
                    if (ok) return Triple(TilePos(x, y), dx, dy)
                }
            }
        }
        throw AssertionError("No straight walkable run of $length tiles")
    }

    private fun centralMeadow(map: WorldMap): TilePos {
        for (y in 28..40) for (x in 24..40) {
            if (map.terrainAt(x, y) == Terrain.MEADOW && map.isWalkable(x - 6, y + 6) && map.isWalkable(x + 6, y - 6)) {
                return TilePos(x, y)
            }
        }
        throw AssertionError("No central meadow tile")
    }

    @Test
    fun residentFacingNamesAreExactAndNoResidentFacingTextSaysShelter() {
        assertEquals("dense patch of trees", Terrain.WOODS.label)
        assertEquals("small hole in the rocks, dry", Terrain.ROCK_HOLE.label)
        assertEquals("sheer large rocks", Terrain.CLIFF.label)
        assertEquals("large open grassy area", Terrain.MEADOW.label)
        assertEquals("sandy area near water edge", Terrain.SHORE.label)
        assertEquals("platform above the water, missing middle", Terrain.BROKEN_BRIDGE.label)
        assertEquals("worn ground", Terrain.PATH.label)

        val gen = world().config.generation
        for (terrain in Terrain.entries) assertEquals(terrain.label, gen.terrainLabel(terrain))
        val editable = ThingNames.EDITABLE_LABELS
        assertTrue(editable.contains("terrain.woods" to "dense patch of trees"))
        assertTrue(editable.contains("terrain.meadow" to "large open grassy area"))
        assertTrue(editable.contains("terrain.shore" to "sandy area near water edge"))
        assertTrue(editable.contains("terrain.path" to "worn ground"))
        assertTrue(editable.contains("terrain.cliff" to "sheer large rocks"))
        for ((key, value) in editable) assertFalse("Editable label $key says shelter", value.contains("shelter", ignoreCase = true))

        val base = world(seed = 7L, body = BodyRuleConfig(sightRadius = 16))
        val map = WorldRules.mapOf(base)
        val texts = ArrayList<String>()
        texts += ambient(base)
        texts += WorldRules.describeLookAround(base)
        val seedFrame = ResidentPrompts.buildSeedFrame(base, emptyList()).text
        texts += seedFrame
        val started = base.copy(resident = base.resident.copy(conversationSeeded = true))
        texts += ResidentPrompts.buildEnvironmentUpdate(started).text
        for (terrain in Terrain.entries) {
            val pos = firstTerrain(map, terrain)
            val moved = base.copy(resident = base.resident.copy(x = pos.x, y = pos.y, conversationSeeded = true))
            val text = ambient(moved)
            texts += text
            texts += WorldRules.describeLookAround(moved)
            assertTrue("${terrain.label} appears at its tile", text.lowercase().contains(terrain.label))
            texts += act(moved, "examine", "target" to terrain.label).resultText
            texts += ResidentPrompts.perceptionSummary(moved)
        }
        for (def in ItemCatalog.ALL) {
            texts += def.label
            texts += def.aliases.joinToString(" ")
            texts += ItemCatalog.appearance(def.id).orEmpty()
        }
        for ((_, text) in ExamineTexts.EDITABLE) texts += text
        for (tool in V1Tools.ALL) {
            texts += tool.description
            texts += tool.params.joinToString(" ") { it.description }
        }
        for (text in texts) {
            if (text.isNotBlank()) {
                assertFalse("Resident-facing text says shelter: $text", text.contains("shelter", ignoreCase = true))
            }
        }
    }

    @Test
    fun startIsDryInRainUnderRockCover() {
        val seed = 7L
        val rainSlot = slotWithWeather(seed, Phenomenon.RAIN)
        val state = world(seed = seed).copy(slot = rainSlot)
        assertEquals(Terrain.ROCK_HOLE, WorldRules.mapOf(state).terrainAt(state.resident.x, state.resident.y))
        assertEquals(WeatherExposure.Cover.ROCK_HOLE, WeatherExposure.cover(state))
        assertFalse(WeatherExposure.isExposedToRain(state))
        val text = ambient(state)
        assertTrue(text, text.contains("Rain falls outside the small hole in the rocks, dry."))
        assertFalse(text, text.contains("rain on your skin"))
        assertEquals(WeatherExposure.Cover.ROCK_HOLE, WeatherExposure.cover(state.copy(resident = state.resident.copy(x = state.homeX, y = state.homeY))))
    }

    @Test
    fun vantageIsReachableHasLargerSightAndSeesFarther() {
        val state = world(seed = 7L)
        val map = WorldRules.mapOf(state)
        val vantage = firstTerrain(map, Terrain.VANTAGE)
        val path = Pathfinder.find(map, state.home, vantage)
        assertNotNull("A path walks up the rocks to the upper rocks", path)
        assertTrue(path!!.size > 2)
        assertEquals(BodyRuleConfig().sightRadius, WorldRules.effectiveSightRadius(state))
        val there = state.copy(resident = state.resident.copy(x = vantage.x, y = vantage.y))
        val vantageSight = WorldRules.effectiveSightRadius(there)
        assertTrue("Vantage sight $vantageSight is larger than ground sight", vantageSight > state.body.sightRadius)
        assertEquals(vantageSight, WorldGenerator.sightRadius(there, map))
        val farX = (vantage.x - 20).coerceAtLeast(1)
        val farNode = ResourceNode("far_bush", NodeKind.BERRY_BUSH, farX, vantage.y, 5)
        val withFar = there.copy(nodes = there.nodes + farNode)
        assertTrue("Vantage sees a thing 20 tiles away", WorldRules.ambientPerceptionLines(withFar).any { it.contains("bush") })
        assertTrue(ResidentPrompts.perceptionSummary(withFar).contains("bush"))
        assertNotNull(ThingResolver.find(withFar, "bush", maxDistance = vantageSight))
    }

    @Test
    fun platformAboveWaterIsHiddenUntilNearTheTrees() {
        val state = world(seed = 7L)
        val map = WorldRules.mapOf(state)
        val fromStart = ambient(state)
        assertFalse(fromStart, fromStart.contains("platform above the water", ignoreCase = true))
        assertFalse(fromStart, fromStart.contains("bridge", ignoreCase = true))
        assertFalse(PlaceText.bridgeRevealed(state, map))

        var near: TilePos? = null
        for (y in 0 until WORLD_SIZE) for (x in 0 until WORLD_SIZE) {
            if (map.terrainAt(x, y) != Terrain.WOODS) continue
            val bridgeInSight = (0 until WORLD_SIZE).any { by ->
                (0 until WORLD_SIZE).any { bx -> map.terrainAt(bx, by) == Terrain.BROKEN_BRIDGE && max(abs(bx - x), abs(by - y)) <= state.body.sightRadius }
            }
            if (bridgeInSight) {
                near = TilePos(x, y)
                break
            }
        }
        assertNotNull("Trees stand within sight of the platform", near)
        val atTrees = state.copy(resident = state.resident.copy(x = near!!.x, y = near.y))
        assertTrue(PlaceText.bridgeRevealed(atTrees, map))
        val text = ambient(atTrees)
        assertTrue(text, text.contains("platform above the water, missing middle"))
    }

    @Test
    fun islandHasAllFeaturesIsLargerAndResourcesStaySpaced() {
        for (seed in listOf(7L, 11L, 42L)) {
            val state = world(seed)
            val map = WorldRules.mapOf(state)
            val counts = HashMap<Terrain, Int>()
            var land = 0
            for (y in 0 until WORLD_SIZE) for (x in 0 until WORLD_SIZE) {
                val t = map.terrainAt(x, y)
                counts[t] = (counts[t] ?: 0) + 1
                if (t != Terrain.WATER) land++
            }
            for (terrain in Terrain.entries) {
                assertTrue("Seed $seed has ${terrain.label}", (counts[terrain] ?: 0) > 0)
            }
            assertTrue("Seed $seed island is larger than the old island (land=$land)", land > 2200)
            assertEquals(Terrain.ROCK_HOLE, map.terrainAt(WorldGenerator.HOME_X, WorldGenerator.HOME_Y))
            assertNotNull(Pathfinder.find(map, state.home, firstTerrain(map, Terrain.VANTAGE)))
            val points = state.nodes.map { Triple(it.x, it.y, it.kind.name) } +
                state.placed.filter { it.kind == PlacedKind.GROUND_ITEM && it.itemId == "fallen_stick" }
                    .map { Triple(it.x, it.y, "fallen_stick") }
            assertEquals(62, points.size)
            for ((x, y, kind) in points) {
                val fromStart = max(abs(x - WorldGenerator.HOME_X), abs(y - WorldGenerator.HOME_Y))
                assertTrue("$kind at ($x,$y) is within 5 tiles of start", fromStart > WorldGenerator.START_CLEARANCE_TILES)
                val terrain = map.terrainAt(x, y)
                assertTrue("$kind is on walkable land at ($x,$y)", terrain.walkable)
                assertFalse("$kind is off the worn ground at ($x,$y)", terrain == Terrain.PATH)
                assertFalse("$kind is off the start rock hole at ($x,$y)", terrain == Terrain.ROCK_HOLE)
                assertFalse("$kind is off the vantage at ($x,$y)", terrain == Terrain.VANTAGE)
            }
            for (i in points.indices) for (j in i + 1 until points.size) {
                val spacing = max(abs(points[i].first - points[j].first), abs(points[i].second - points[j].second))
                assertTrue("Resources are closer than 3 tiles in seed $seed", spacing >= 3)
            }
            val quadrants = points.map { (it.first >= 32) to (it.second >= 32) }.toSet()
            assertEquals("Resources spread across all four island quadrants in seed $seed", 4, quadrants.size)
        }
    }

    @Test
    fun elevenTileWalkArrivesInOneTurnWithNoTimeAndThreeEnergyAtMost() {
        val base = world(seed = 7L)
        val map = WorldRules.mapOf(base)
        val (start, dx, dy) = straightWalkableRun(map, 12)
        val target = TilePos(start.x + dx * 11, start.y + dy * 11)
        val path = Pathfinder.find(map, start, target)
        assertNotNull(path)
        assertEquals(11, path!!.size - 1)
        val targetNode = ResourceNode("walk_target", NodeKind.BERRY_BUSH, target.x, target.y, 5)
        val state = base.copy(
            slot = 12L,
            nodes = base.nodes + targetNode,
            resident = base.resident.copy(
                x = start.x,
                y = start.y,
                energy = 100,
                hunger = 30,
                health = 90,
                perception = PerceptionMemory(12L, listOf(PerceivedNode("walk_target", NodeKind.BERRY_BUSH, target.x, target.y, 5, false))),
            ),
        )
        val result = act(state, "walk_to", "target" to "walk_target")
        assertTrue(result.resultText, result.applied)
        assertEquals(target, result.state.resident.pos)
        assertEquals("Walking costs no time in the rule", 12L, result.state.slot)
        assertEquals("11 tiles cost 3 energy", 97, result.state.resident.energy)
        assertFalse(result.state.resident.activity is Activity.Walking)
        assertFalse(result.resultText.contains("steps remain"))
        assertFalse(result.resultText.contains("step remains"))

        // Through TurnLoop: an applied walk advances 0 minutes and keeps the slot.
        val session = PersistentTestSession()
        session.enqueue(ActionCall("walk_to", mapOf("target" to "walk_target")))
        val outcome = TurnLoop().run(
            initialState = state,
            turn = TurnSpec("t-walk", state.worldId, state.resident.id, state.slot, 1, 6, TurnKind.ACTION),
            ownJournal = emptyList(),
            session = session,
        )
        assertEquals(97, outcome.state.resident.energy)
        assertEquals(target, outcome.state.resident.pos)
        assertEquals("Walk reply advances 0 minutes", 0, outcome.timeAdvancedMinutes)
        assertEquals("Walk reply leaves slot unchanged", 12L, outcome.state.slot)
        assertFalse(outcome.state.resident.activity is Activity.Walking)
    }

    @Test
    fun walkingEnergyIsOnePerFiveTilesAndDirectionWalkUsesSightRadius() {
        val base = world(seed = 7L)
        for (tiles in 1..20) {
            val expected = ((tiles + 4) / 5).coerceIn(1, 3)
            assertEquals("cost for $tiles tiles", expected, WorldRules.walkEnergyCost(base, tiles))
        }
        val map = WorldRules.mapOf(base)
        val (start, dx, dy) = straightWalkableRun(map, 16)
        val state = base.copy(
            resident = base.resident.copy(x = start.x, y = start.y, energy = 100, hunger = 30, health = 90, known = emptyList()),
        )
        val direction = when {
            dx > 0 -> "east"
            dx < 0 -> "west"
            dy > 0 -> "south"
            else -> "north"
        }
        val expectedPos = TilePos(start.x + dx * base.body.sightRadius, start.y + dy * base.body.sightRadius)
        val walked = WorldRules.resolveWalkTarget(state, direction)
        assertNotNull(walked)
        assertEquals(expectedPos, walked!!.pos)
        val result = act(state, "walk_to", "target" to direction)
        assertTrue(result.resultText, result.applied)
        assertEquals(expectedPos, result.state.resident.pos)
        assertEquals(97, result.state.resident.energy)
    }

    @Test
    fun burrowPerceptionPhraseResolvesDirectionWalkAndFarExamineOffersWalk() {
        assertEquals("small burrow", ThingResolver.stripRelation("small burrow in the earth south-west"))
        assertEquals("small burrow", ThingResolver.stripRelation("small burrow in the earth south-west, a short distance away"))
        assertEquals("burrow openings", ThingResolver.stripRelation("burrow openings in the earth north-east"))

        val base = world(seed = 7L)
        val map = WorldRules.mapOf(base)
        val center = centralMeadow(map)
        val sw = PlacedThing("test_burrow_sw", center.x - 6, center.y + 6, PlacedKind.BURROW)
        val ne = PlacedThing("test_burrow_ne", center.x + 6, center.y - 6, PlacedKind.BURROW)
        val state = base.copy(
            resident = base.resident.copy(x = center.x, y = center.y, energy = 100, hunger = 30, health = 90),
            placed = base.placed.filter { it.kind != PlacedKind.BURROW } + sw + ne,
        )
        assertEquals(sw.id, ThingResolver.find(state, "small burrow in the earth south-west")?.id)
        assertEquals(sw.id, ThingResolver.find(state, "small burrow in the earth south-west, a short distance away")?.id)
        assertEquals(sw.id, ThingResolver.find(state, "burrow openings south-west")?.id)
        assertEquals(ne.id, ThingResolver.find(state, "small burrow north-east")?.id)
        assertEquals(sw.pos, WorldRules.resolveWalkTarget(state, "small burrow in the earth south-west")?.pos)

        val walked = act(state, "walk_to", "target" to "small burrow in the earth south-west")
        assertTrue(walked.resultText, walked.applied)
        assertEquals(sw.pos, walked.state.resident.pos)
        assertFalse(walked.resultText.contains("steps remain"))
        assertEquals(97, walked.state.resident.energy)

        val far = act(state, "examine", "target" to "small burrow in the earth south-west")
        assertFalse(far.applied)
        assertTrue(far.resultText, far.resultText.contains("burrow"))
        assertTrue(far.resultText, far.resultText.contains("too far away"))
        assertTrue(far.resultText, far.resultText.contains("walk"))
        val offer = far.offer
        assertNotNull("Far examine offers a walk", offer)
        assertEquals(RefusalOfferKind.WALK_CLOSER_EXAMINE, offer!!.kind)
        assertEquals(sw.id, offer.targetId)
        val accepted = WorldRules.applyFallback(state, offer)
        assertTrue(accepted.resultText, accepted.applied)
        assertEquals(sw.pos, accepted.state.resident.pos)
        assertEquals("Walk to the far burrow accepts in one turn", 97, accepted.state.resident.energy)
    }
}
