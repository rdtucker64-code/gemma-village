package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WorldConfig
import java.util.Locale
import kotlin.math.min
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldRulesTest {
    private fun world(
        seed: Long = 7L,
        config: WorldConfig = WorldConfig.DEFAULT,
        body: BodyRuleConfig = BodyRuleConfig(),
    ): WorldState = WorldGenerator.create("test_world", WorldKind.TEST, seed, config, body)

    private fun call(tool: String, vararg args: Pair<String, String?>): ActionCall =
        ActionCall(tool, mapOf(*args))

    private fun act(state: WorldState, tool: String, vararg args: Pair<String, String?>): CallResult =
        WorldRules.apply(state, TurnKind.ACTION, call(tool, *args))

    private fun looked(state: WorldState): WorldState = act(state, "look_around").state

    private fun assertNoClock(text: String) {
        assertFalse("Clock time leaked: $text", Regex("\\b\\d{1,2}:\\d{2}\\b").containsMatchIn(text))
        assertFalse("Day number leaked: $text", Regex("(?i)\\bDay\\s+\\d+").containsMatchIn(text))
        assertFalse("Slot number leaked: $text", Regex("(?i)\\bslot\\s+\\d+").containsMatchIn(text))
        assertFalse("Turn count leaked: $text", Regex("(?i)\\bturn\\s+\\d+").containsMatchIn(text))
    }

    private fun slotWithWeather(seed: Long, weather: Phenomenon, hourRange: IntRange = 0..23): Long {
        for (s in 1L until WorldClock.TURNS_PER_DAY * 60L) {
            if (WorldClock.hourOf(s) in hourRange && WorldWeather.weatherFor(seed, s) == weather) return s
        }
        throw AssertionError("No slot for $weather in $hourRange")
    }

    @Test
    fun clockMaps96TurnsToDaysHoursAndMinutes() {
        assertEquals(4, WorldClock.TURNS_PER_HOUR)
        assertEquals(96, WorldClock.TURNS_PER_DAY)
        assertEquals(15, WorldClock.MINUTES_PER_TURN)
        assertEquals(1, WorldClock.dayOf(0))
        assertEquals(6, WorldClock.hourOf(0))
        assertEquals(0, WorldClock.minuteOf(0))
        assertEquals(1, WorldClock.dayOf(95))
        assertEquals(5, WorldClock.hourOf(95))
        assertEquals(45, WorldClock.minuteOf(95))
        assertEquals(2, WorldClock.dayOf(96))
        assertEquals(6, WorldClock.hourOf(96))
        assertEquals(0L, WorldClock.slotOf(1, 6, 0))
        assertEquals(1L, WorldClock.slotOf(1, 6, 15))
        assertEquals(60L, WorldClock.slotOf(1, 21, 0))
        assertEquals(96L, WorldClock.slotOf(2, 6, 0))
        assertEquals("Day 1, 06:15", WorldClock.clockLabel(1L))
        assertEquals("Day 1, 21:45", WorldClock.clockLabel(63L))
    }

    @Test
    fun livingClockMappingIsConfigurableAndFastClockOnlyForTestWorlds() {
        assertEquals(5L * 60L * 1000L, WorldClock.slotDurationRealMs(WorldKind.LIVING, false))
        assertEquals(8L * 60L * 60L * 1000L, WorldClock.slotDurationRealMs(WorldKind.LIVING, false) * WorldClock.TURNS_PER_DAY)
        assertEquals(150_000L, WorldClock.slotDurationRealMs(WorldKind.LIVING, false, 240))
        assertEquals(5_000L, WorldClock.slotDurationRealMs(WorldKind.TEST, true))
        try {
            WorldClock.slotDurationRealMs(WorldKind.LIVING, true)
            throw AssertionError("Fast clock must not be allowed on a living world")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun residentFacingTextNeverShowsClockTimesDayNumbersOrTurnCounts() {
        var state = world()
        val texts = ArrayList<String>()
        texts += act(state, "look_around").resultText
        texts += act(state, "check_body").resultText
        texts += act(state, "check_pack").resultText
        state = looked(state)
        texts += act(state, "rest").resultText
        texts += act(state, "rest").resultText
        texts += act(state, "walk_to", "target" to "home").resultText
        texts += act(state, "walk_to", "target" to "berry_bush_1").resultText
        texts += act(state, "take", "target" to "berry_bush_1", "count" to "2").resultText
        texts += act(state, "eat", "item" to "berries").resultText
        val nap = act(state, "nap")
        texts += nap.resultText
        val sleeping = nap.state.copy(resident = nap.state.resident.copy(activity = null, asleep = false))
        texts += act(sleeping, "sleep").resultText
        texts += WorldRules.activityLine(world().copy(resident = world().resident.copy(activity = Activity.Resting))).orEmpty()
        texts += WorldRules.activityLine(world().copy(resident = world().resident.copy(activity = Activity.Walking(28, 32, "home")))).orEmpty()
        for (text in texts) {
            if (text.isNotBlank()) assertNoClock(text)
        }
        // Raw tool result for rest never says "hour" or a clock.
        assertFalse(act(world(), "rest").resultText.contains("hour", ignoreCase = true))
        assertTrue(nap.resultText.contains("nap", ignoreCase = true))
    }

    @Test
    fun lookResultHasPlaceThingsLightAndWeatherOnSkinButNoInventoryOrBodyList() {
        val state = world()
        val result = act(state, "look_around")
        assertTrue(result.applied)
        assertEquals("Look does not advance time", state.slot, result.state.slot)
        assertTrue(result.resultText.contains("WHERE YOU ARE"))
        assertTrue(result.resultText.contains("You are at home, a dry shelter in a meadow."))
        assertTrue(result.resultText.contains("Its name is berry_bush_1."))
        assertTrue(result.resultText.contains("WHAT YOU SEE"))
        assertFalse("Look result has no pack list", result.resultText.contains("You are carrying:"))
        assertFalse("Look result has no body panel", result.resultText.contains("Your stomach"))
        val stripped = result.resultText.replace(Regex("Its name is [a-z_0-9]+\\."), "")
        assertNoClock(result.resultText)
    }

    @Test
    fun sunAndLightProseChangesAcrossTheDayAndWithSeededWeather() {
        val seed = 7L
        val base = world(seed)
        val dawnClear = slotWithWeather(seed, Phenomenon.CLEAR, 6..7)
        val noonClear = slotWithWeather(seed, Phenomenon.CLEAR, 12..15)
        val duskClear = slotWithWeather(seed, Phenomenon.CLEAR, 19..20)
        val nightClear = slotWithWeather(seed, Phenomenon.CLEAR, 21..23)
        val noonRain = slotWithWeather(seed, Phenomenon.RAIN, 12..15)
        val noonStorm = slotWithWeather(seed, Phenomenon.STORM, 12..15)
        val lines = listOf(dawnClear, noonClear, duskClear, nightClear, noonRain, noonStorm).associateWith {
            SkyText.lightLine(base.copy(slot = it))
        }
        assertEquals("The sun is low in the east.", lines[dawnClear])
        assertEquals("The sun is high.", lines[noonClear])
        assertEquals("Dusk is falling.", lines[duskClear])
        assertEquals("It is dark.", lines[nightClear])
        assertTrue(lines[noonRain]!!.contains("Grey daylight"))
        assertTrue(lines[noonStorm]!!.contains("under the"))
        assertEquals(lines.size, lines.values.toSet().size)
        val lookRain = act(base.copy(slot = noonRain), "look_around").resultText
        val lookClear = act(base.copy(slot = noonClear), "look_around").resultText
        assertTrue(lookRain.contains(lines[noonRain]!!))
        assertTrue(lookClear.contains("The sun is high."))
        assertTrue(lookRain.contains("Rain falls outside the dry shelter."))
        assertTrue(lookClear.contains("The air feels mild on your skin."))
        for (line in lines.values) assertNoClock(line)
    }

    @Test
    fun infoCallsAreFreeOnceEachAndDoNotEndActivity() {
        val start = world()
        val rest = act(start, "rest")
        assertTrue(rest.applied)
        assertEquals(Activity.Resting, rest.state.resident.activity)
        val look1 = act(rest.state, "look_around")
        assertTrue(look1.applied)
        assertEquals(rest.state.slot, look1.state.slot)
        assertEquals(Activity.Resting, look1.state.resident.activity)
        val look2 = act(look1.state, "look_around")
        assertFalse(look2.applied)
        assertFalse(look2.invalid)
        assertEquals(look1.state, look2.state)
        val body = act(look1.state, "check_body")
        assertTrue(body.applied)
        val pack = act(body.state, "check_pack")
        assertTrue(pack.applied)
        assertEquals(look1.state.slot, pack.state.slot)
        assertEquals(Activity.Resting, pack.state.resident.activity)
    }

    @Test
    fun contextualTakeAndWalkKeyOffLastLookAndStaleTargetsRefuseWithoutChange() {
        val start = world()
        val hidden = ResourceNode("berry_bush_hidden", NodeKind.BERRY_BUSH, start.resident.x + 1, start.resident.y, 5)
        val barren = start.copy(nodes = listOf(hidden), resident = start.resident.copy(perception = null))
        assertEquals(emptySet<String>(), V1ToolsLike.takeWalk(barren))
        val look = act(barren, "look_around")
        assertTrue(look.applied)
        assertTrue("take" in V1ToolsLike.offered(look.state))
        assertTrue("walk_to" in V1ToolsLike.offered(look.state))
        val moved = look.state.copy(resident = look.state.resident.copy(x = start.resident.x + 3))
        assertTrue("stale snapshot still offers take", "take" in V1ToolsLike.offered(moved))
        val stale = act(moved, "take", "target" to "berry_bush_hidden")
        assertFalse(stale.applied)
        assertFalse(stale.invalid)
        assertEquals(moved, stale.state)
        val walkHiddenBeforeLook = act(barren, "walk_to", "target" to "berry_bush_hidden")
        assertFalse(walkHiddenBeforeLook.applied)
        assertEquals(barren, walkHiddenBeforeLook.state)
    }

    private object V1ToolsLike {
        fun offered(state: WorldState): Set<String> = com.gemmavillage.core.tools.V1Tools.offeredIn(state, TurnKind.ACTION)
        fun takeWalk(state: WorldState): Set<String> = offered(state).intersect(setOf("take", "walk_to"))
    }

    @Test
    fun ongoingWalkingAndRestingContinueAcrossTurnsUntilSwitched() {
        val start = world()
        val awayX = WorldGenerator.HOME_X + 3
        val away = start.copy(resident = start.resident.copy(x = awayX, y = WorldGenerator.HOME_Y))
        val path = Pathfinder.find(WorldRules.mapOf(away), away.resident.pos, away.home)
        assertNotNull("Test position must have a path home", path)
        assertTrue((path!!.size - 1) > 2)
        val walk1 = act(away, "walk_to", "target" to "home")
        assertTrue(walk1.applied)
        assertTrue(walk1.state.resident.activity is Activity.Walking)
        val stoppedAt = walk1.state.resident.x to walk1.state.resident.y
        val rest = act(walk1.state, "rest")
        assertTrue(rest.applied)
        assertEquals(Activity.Resting, rest.state.resident.activity)
        assertEquals("Switching verb stops the walk where it is", stoppedAt, rest.state.resident.x to rest.state.resident.y)
        val walkAgain = act(walk1.state, "walk_to", "target" to "home")
        assertTrue(walkAgain.applied)
        var state = walkAgain.state
        var guard = 0
        while (state.resident.activity is Activity.Walking && guard++ < 10) {
            state = act(state, "walk_to", "target" to "home").state
        }
        assertEquals(walkAgain.state.slot, state.slot)
        assertTrue(state.resident.x == WorldGenerator.HOME_X && state.resident.y == WorldGenerator.HOME_Y)
        val rest1 = act(state, "rest")
        val rest2 = act(rest1.state, "rest")
        assertEquals(Activity.Resting, rest2.state.resident.activity)
        assertTrue(rest2.resultText.contains("keep resting"))
    }

    @Test
    fun walkSpeedAndDurationsComeFromConfig() {
        val body = BodyRuleConfig(walkTilesPerTurn = 1)
        val world = world(body = body)
        assertEquals(1, world.body.walkTilesPerTurn)
        assertEquals(1, world.body.takeDurationTurns)
        assertEquals(1, world.body.eatDurationTurns)
        assertEquals(2, world.body.combineDurationTurns)
        assertEquals(1, world.body.placeDurationTurns)
        val away = world.copy(resident = world.resident.copy(x = WorldGenerator.HOME_X + 3, y = WorldGenerator.HOME_Y))
        val path = Pathfinder.find(WorldRules.mapOf(away), away.resident.pos, away.home)!!
        val steps = path.size - 1
        val walk1 = act(away, "walk_to", "target" to "home")
        assertTrue(walk1.applied)
        val moved1 = maxOf(kotlin.math.abs(walk1.state.resident.x - away.resident.x), kotlin.math.abs(walk1.state.resident.y - away.resident.y))
        assertEquals(1, moved1)
        assertTrue(walk1.state.resident.activity is Activity.Walking)
        if (steps > 1) assertTrue("More than one call needed at one tile per turn", walk1.state.resident.activity is Activity.Walking)
    }

    @Test
    fun stayingUpAllNightIsAllowedBecauseNoClockTriggersSleep() {
        var state = world()
        for (i in 1..WorldClock.TURNS_PER_DAY) {
            val result = WorldRules.advanceSlot(state)
            state = result.state
            assertFalse("No clock-triggered sleep at turn $i", state.resident.asleep)
            assertTrue("Action turn due while awake at turn $i", result.actionTurnDue)
        }
        assertEquals(96L, state.slot)
        assertEquals(2, WorldClock.dayOf(state.slot))
        assertEquals(6, WorldClock.hourOf(state.slot))
        assertTrue("Baseline drain alone leaves energy above zero after 24h", state.resident.energy > 0)
        assertTrue("No collapse event", state.events.none { "collapses" in it.text })
    }

    @Test
    fun zeroEnergyCausesCollapseSleepAndWakeAtTheRecoveryThreshold() {
        val base = world()
        var state = base.copy(slot = 1L, resident = base.resident.copy(energy = 1))
        // Next even slot applies baseline drain 1 -> energy 0 -> collapse.
        val step = WorldRules.advanceSlot(state)
        state = step.state
        assertEquals(2L, state.slot)
        assertTrue(state.resident.asleep)
        assertFalse(step.actionTurnDue)
        assertEquals(SleepKind.COLLAPSE, (state.resident.activity as Activity.Sleeping).kind)
        assertEquals(0, state.resident.energy)
        val collapseEvent = state.events.last { it.slot == 2L && "collapses from weariness" in it.text }
        assertTrue("Collapse location logged", collapseEvent.text.contains("at home"))
        var woke = false
        var guard = 0
        while (!woke && guard++ < 40) {
            val next = WorldRules.advanceSlot(state)
            state = next.state
            if (next.woke) {
                woke = true
                assertTrue(state.resident.energy >= state.body.collapseWakeEnergy)
                assertFalse(state.resident.asleep)
                assertTrue("Compression due on waking from collapse", state.resident.pendingCompression)
                assertTrue(WorldRules.turnKindDue(state) == TurnKind.JOURNAL)
                assertTrue(state.events.any { "woke from collapse after" in it.text })
            }
        }
        assertTrue("Collapse must end at the wake threshold", woke)
        assertTrue("Home recovery is fast", guard <= 10)
    }

    @Test
    fun collapseInColdOrWetRecoversLessAndHealthCostsRespectTheFloor() {
        val base = world()
        val coldSlot = slotWithWeather(7L, Phenomenon.COLD_NIGHT)
        // Pick a cold boundary that is an hour start so health loss applies on the tested turn.
        val coldHourStart = (1L until WorldClock.TURNS_PER_DAY * 60L).first {
            WorldWeather.weatherFor(7L, it) == Phenomenon.COLD_NIGHT && WorldClock.isHourStart(it)
        }
        val outside = base.copy(
            slot = coldHourStart - 1,
            resident = base.resident.copy(
                x = WorldGenerator.HOME_X + 1,
                y = WorldGenerator.HOME_Y,
                energy = 0,
                health = 25,
                asleep = true,
                activity = Activity.Sleeping(SleepKind.COLLAPSE, 0, coldHourStart - 1),
            ),
        )
        val coldStep = WorldRules.advanceSlot(outside).state
        assertEquals("Cold outside recovery is 4 - 1 exposed - 2 cold = 1", 1, coldStep.resident.energy)
        assertEquals("Health never goes below the floor", 25, coldStep.resident.health)

        val wetSlot = slotWithWeather(7L, Phenomenon.RAIN)
        val homeWarm = world().copy(
            slot = wetSlot - 1,
            resident = world().resident.copy(
                energy = 0,
                asleep = true,
                activity = Activity.Sleeping(SleepKind.LONG_REST, 5, wetSlot - 1),
            ),
        )
        val outsideWet = homeWarm.copy(resident = homeWarm.resident.copy(x = WorldGenerator.HOME_X + 1))
        val warmStep = WorldRules.advanceSlot(homeWarm).state
        val wetStep = WorldRules.advanceSlot(outsideWet).state
        assertEquals(4, warmStep.resident.energy)
        assertEquals("Wet outside recovery is 4 - 1 exposed - 2 wet = 1", 1, wetStep.resident.energy)
    }

    @Test
    fun longRestRestoresFullyAtHomeAndLessWhenExposedOrHungry() {
        val base = world()
        val clearSlot = slotWithWeather(7L, Phenomenon.CLEAR, 12..15)
        val coldSlot = slotWithWeather(7L, Phenomenon.COLD_NIGHT)
        // Per-turn table checks on a long-rest turn.
        fun oneLongRestTurn(atHome: Boolean, hunger: Int, slot: Long): Int {
            val start = base.copy(
                slot = slot - 1,
                resident = base.resident.copy(
                    x = if (atHome) base.homeX else base.homeX + 1,
                    y = base.homeY,
                    energy = 0,
                    hunger = hunger,
                    asleep = true,
                    activity = Activity.Sleeping(SleepKind.LONG_REST, 10, slot - 1),
                ),
            )
            return WorldRules.advanceSlot(start).state.resident.energy
        }
        assertEquals("Home dry warm: +4", 4, oneLongRestTurn(true, 30, clearSlot))
        assertEquals("Outside clear: 4 - 1 exposed = +3", 3, oneLongRestTurn(false, 30, clearSlot))
        assertEquals("Outside cold night: 4 - 1 - 2 = +1", 1, oneLongRestTurn(false, 30, coldSlot))
        assertEquals("Home hungry: 4 / 2 = +2", 2, oneLongRestTurn(true, 95, clearSlot))
        assertEquals("Outside hungry clear: 3 / 2 = +1", 1, oneLongRestTurn(false, 95, clearSlot))

        // Full long rest at home from 0 restores fully after 32 turns.
        var full = base.copy(
            resident = base.resident.copy(
                energy = 0,
                hunger = 30,
                asleep = true,
                activity = Activity.Sleeping(SleepKind.LONG_REST, base.body.longRestTurns, 0L),
            ),
        )
        var guard = 0
        while (full.resident.asleep && guard++ < 40) full = WorldRules.advanceSlot(full).state
        assertEquals(base.body.longRestTurns, guard)
        assertEquals(100, full.resident.energy)
        assertFalse(full.resident.asleep)
        assertTrue(full.events.any { "woke from a long rest" in it.text })
        assertEquals("Long rest resets the nap counter", 0, full.resident.napsSinceLongRest)
        assertEquals("Long rest resets plain-rest gains", 0, full.resident.restGainUsed)
    }

    @Test
    fun napsRestoreLittleAndCapAtTwoBetweenLongRests() {
        val base = world()
        var state = base.copy(
            slot = slotWithWeather(7L, Phenomenon.CLEAR, 12..15),
            resident = base.resident.copy(energy = 50),
        )
        val nap1 = act(state, "nap")
        assertTrue(nap1.applied)
        assertEquals(1, nap1.state.resident.napsSinceLongRest)
        assertEquals(SleepKind.NAP, (nap1.state.resident.activity as Activity.Sleeping).kind)
        assertEquals(4, (nap1.state.resident.activity as Activity.Sleeping).turnsRemaining)
        var s = nap1.state
        repeat(base.body.napTurns) { s = WorldRules.advanceSlot(s).state }
        assertFalse(s.resident.asleep)
        assertEquals("Nap gain is 3 per turn for 4 turns = 12", 62, s.resident.energy)
        // Awake turns do not reset the nap cap; rest or look between naps does not bypass it.
        s = act(s, "rest").state
        s = act(s, "look_around").state
        val nap2 = act(s, "nap")
        assertTrue(nap2.applied)
        assertEquals(2, nap2.state.resident.napsSinceLongRest)
        var s2 = nap2.state
        repeat(base.body.napTurns) { s2 = WorldRules.advanceSlot(s2).state }
        val nap3 = act(s2, "nap")
        assertFalse(nap3.applied)
        assertFalse(nap3.invalid)
        assertEquals(s2, nap3.state)
        assertTrue(nap3.resultText.contains("napped twice"))
        // A completed long rest resets the cap.
        val longStart = act(s2, "sleep")
        assertTrue(longStart.applied)
        var s3 = longStart.state
        repeat(base.body.longRestTurns) { s3 = WorldRules.advanceSlot(s3).state }
        assertFalse(s3.resident.asleep)
        assertEquals(0, s3.resident.napsSinceLongRest)
        assertTrue(act(s3, "nap").applied)
    }

    @Test
    fun plainRestHasDiminishingReturnsAndCannotReplaceSleep() {
        val start = world()
        val low = start.copy(resident = start.resident.copy(energy = 10))
        val rest1 = act(low, "rest")
        val rest2 = act(rest1.state, "rest")
        val rest3 = act(rest2.state, "rest")
        assertTrue(rest1.applied && rest2.applied && rest3.applied)
        assertEquals(11, rest1.state.resident.energy)
        assertEquals(12, rest2.state.resident.energy)
        assertEquals("Third rest turn gives no more energy", 12, rest3.state.resident.energy)
        assertEquals(2, rest3.state.resident.restGainUsed)
        // Adding other actions between rests does not reset the per-awake-period cap.
        val walked = act(rest3.state, "walk_to", "target" to "home")
        val rest4 = act(walked.state, "rest")
        assertEquals(12, rest4.state.resident.energy)
        // A completed sleep resets the awake period.
        val sleeping = rest4.state.copy(
            resident = rest4.state.resident.copy(
                asleep = true,
                activity = Activity.Sleeping(SleepKind.NAP, 1, rest4.state.slot),
                restGainUsed = 2,
            ),
        )
        val awake = WorldRules.advanceSlot(sleeping).state
        assertEquals(0, awake.resident.restGainUsed)
    }

    @Test
    fun zeroEnergyBlocksEffortButRestSleepLookBodyAndPackRemainAvailable() {
        val start = world()
        val perception = PerceptionMemory(0L, listOf(
            PerceivedNode("berry_bush_1", NodeKind.BERRY_BUSH, WorldGenerator.HOME_X + 1, WorldGenerator.HOME_Y, 5, true),
        ))
        val state = start.copy(
            resident = start.resident.copy(energy = 0, inventory = mapOf("berries" to 1), perception = perception),
        )
        val walk = act(state, "walk_to", "target" to "home")
        assertFalse(walk.applied)
        assertTrue(walk.resultText.contains("no strength"))
        val eat = act(state, "eat", "item" to "berries")
        assertFalse(eat.applied)
        assertTrue(eat.resultText.contains("will not lift"))
        val take = act(state, "take", "target" to "berry_bush_1")
        assertFalse(take.applied)
        assertTrue(take.resultText.contains("no strength"))
        assertTrue(act(state, "look_around").applied)
        assertTrue(act(state, "check_body").applied)
        assertTrue(act(state, "check_pack").applied)
        assertTrue(act(state, "rest").applied)
        assertTrue(act(state, "nap").applied)
        assertTrue(act(state, "sleep").applied)
        val journalState = state.copy(resident = state.resident.copy(pendingCompression = true))
        assertTrue(WorldRules.apply(journalState, TurnKind.JOURNAL, call("write_journal", "entry" to "I rest.")).applied)
    }

    @Test
    fun compressionIsDueEvery24AwakeTurnsBeforeSleepAndOnCollapseWake() {
        val base = world()
        val c23 = base.copy(resident = base.resident.copy(awakeTurnsSinceCompression = 23))
        assertEquals(TurnKind.ACTION, WorldRules.turnKindDue(c23))
        val c24 = base.copy(resident = base.resident.copy(awakeTurnsSinceCompression = 24))
        assertEquals(TurnKind.JOURNAL, WorldRules.turnKindDue(c24))
        assertTrue(WorldRules.compressionDue(c24))
        assertFalse(WorldRules.compressionDue(c23))

        // Before a nap or long rest after significant uncompressed time (4 turns): pause and ask.
        val dueBeforeSleep = base.copy(resident = base.resident.copy(awakeTurnsSinceCompression = 4))
        val nap = act(dueBeforeSleep, "nap")
        assertTrue(nap.applied)
        assertFalse("Nap waits for compression", nap.state.resident.asleep)
        assertEquals(SleepKind.NAP, nap.state.resident.pendingSleep)
        assertEquals(TurnKind.JOURNAL, WorldRules.turnKindDue(nap.state))
        val entry = WorldRules.apply(
            nap.state,
            TurnKind.JOURNAL,
            call("write_journal", "entry" to "I gathered berries before sleeping."),
        )
        assertTrue(entry.applied)
        assertTrue("Sleep starts right after the journal entry", entry.state.resident.asleep)
        assertEquals(SleepKind.NAP, (entry.state.resident.activity as Activity.Sleeping).kind)
        assertEquals(0, entry.state.resident.awakeTurnsSinceCompression)
        assertEquals(entry.state.slot, entry.state.resident.lastCompressionSlot)
        assertNotNull(entry.journalEntry)

        // With little uncompressed time, sleep starts immediately.
        val quick = base.copy(resident = base.resident.copy(awakeTurnsSinceCompression = 3))
        val quickNap = act(quick, "nap")
        assertTrue(quickNap.applied)
        assertTrue(quickNap.state.resident.asleep)
        assertEquals(null, quickNap.state.resident.pendingSleep)

        // write_journal is only active in a compression round.
        val inAction = act(base, "write_journal", "entry" to "not now")
        assertFalse(inAction.applied)
        assertTrue(inAction.invalid)
        // A refused journal write in a compression round changes nothing.
        val blank = WorldRules.apply(c24, TurnKind.JOURNAL, call("write_journal", "entry" to "   "))
        assertFalse(blank.applied)
        assertEquals(c24, blank.state)
    }

    @Test
    fun journalEntriesKeepInternalTimeForObserverButPromptQuestionIsExact() {
        val base = world().copy(resident = world().resident.copy(pendingCompression = true))
        val result = WorldRules.apply(
            base,
            TurnKind.JOURNAL,
            call("write_journal", "entry" to "I carried berries and watched the rain."),
        )
        assertTrue(result.applied)
        val entry = result.journalEntry!!
        assertEquals(WorldClock.dayOf(base.slot), entry.day)
        assertEquals(base.slot, entry.slot)
        assertEquals(base.resident.x, entry.x)
        assertEquals(base.resident.y, entry.y)
        assertTrue(entry.place.isNotBlank())
        assertFalse(result.state.resident.pendingCompression)
        assertEquals(base.slot, result.state.resident.lastCompressionSlot)
        assertEquals(1, result.state.resident.journalCount)
    }

    @Test
    fun alertsFireOnlyOnWorseningThresholdCrossingsWeatherAndDarkness() {
        val body = BodyRuleConfig()
        val toggles = WorldConfig.DEFAULT.body
        fun alerts(before: ResidentState, after: ResidentState) = AlertRules.bodyAlerts(before, after, body, toggles)
        val r = world().resident
        assertEquals(listOf("You feel a little tired."), alerts(r.copy(energy = 100), r.copy(energy = 60)))
        assertTrue("No alert inside same energy band", alerts(r.copy(energy = 60), r.copy(energy = 55)).isEmpty())
        assertEquals(listOf("Your limbs feel heavy. Your thoughts slow."), alerts(r.copy(energy = 55), r.copy(energy = 40)))
        assertEquals(listOf("Your limbs feel very heavy. Your eyes keep closing."), alerts(r.copy(energy = 40), r.copy(energy = 15)))
        assertEquals(listOf("Your body has no strength left. Your eyes keep closing."), alerts(r.copy(energy = 15), r.copy(energy = 0)))
        assertTrue("Recovery does not raise an alert", alerts(r.copy(energy = 40), r.copy(energy = 90)).isEmpty())
        assertEquals(listOf("Your stomach feels hollow."), alerts(r.copy(hunger = 20), r.copy(hunger = 30)))
        assertTrue(alerts(r.copy(hunger = 30), r.copy(hunger = 40)).isEmpty())
        assertEquals(listOf("You are a little sore."), alerts(r.copy(health = 85), r.copy(health = 75)))
        assertTrue(alerts(r.copy(health = 75), r.copy(health = 70)).isEmpty())

        val base = world()
        val weatherState = base.copy(resident = base.resident.copy(x = base.homeX + 1))
        assertEquals(
            listOf("Rain begins to fall on your skin."),
            AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.RAIN, weatherState),
        )
        assertTrue(AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.COLD_NIGHT, base).isEmpty())
        assertEquals(
            listOf("The cold night air bites at you."),
            AlertRules.weatherAlerts(Phenomenon.CLEAR, Phenomenon.COLD_NIGHT, weatherState),
        )
        assertTrue(AlertRules.weatherAlerts(Phenomenon.RAIN, Phenomenon.RAIN, weatherState).isEmpty())

        // Darkness falls once at the 20:45 -> 21:00 crossing.
        val beforeDark = WorldClock.slotOf(1, 20, 45)
        val afterDark = WorldClock.slotOf(1, 21, 0)
        assertEquals(listOf("Darkness falls."), AlertRules.darknessAlert(beforeDark, afterDark))
        assertTrue(AlertRules.darknessAlert(afterDark, afterDark + 1).isEmpty())

        // Energy crossing through advanceSlot queues the alert exactly once.
        val start = world().copy(
            slot = 1L,
            resident = world().resident.copy(energy = 41, pendingAlerts = emptyList()),
        )
        val crossed = WorldRules.advanceSlot(start).state
        assertEquals(40, crossed.resident.energy)
        assertEquals(listOf("Your limbs feel heavy. Your thoughts slow."), crossed.resident.pendingAlerts)
        val next = WorldRules.advanceSlot(start.copy(slot = 2L, resident = crossed.resident.copy(pendingAlerts = emptyList()))).state
        assertEquals("No repeat alert without another crossing", emptyList<String>(), next.resident.pendingAlerts)

        // Weather onset queues an alert once on the transition turn.
        val rainStart = (1L until WorldClock.TURNS_PER_DAY * 120L).first {
            WorldWeather.weatherFor(7L, it) == Phenomenon.RAIN && WorldWeather.weatherFor(7L, it - 1) != Phenomenon.RAIN
        }
        val dryState = world().copy(
            slot = rainStart - 1,
            resident = world().resident.copy(x = WorldGenerator.HOME_X + 1, pendingAlerts = emptyList()),
        )
        val wetState = WorldRules.advanceSlot(dryState).state
        assertTrue(wetState.resident.pendingAlerts.contains("Rain begins to fall on your skin."))
        val cleared = wetState.copy(resident = wetState.resident.copy(pendingAlerts = emptyList()))
        val stillWet = WorldRules.advanceSlot(cleared).state
        assertFalse(stillWet.resident.pendingAlerts.contains("Rain begins to fall on your skin."))
    }

    @Test
    fun lightNormalAndHardProfilesReachZeroEnergyAtDocumentedHours() {
        val body = BodyRuleConfig()
        // Simulated awake profiles using the stored baseline drain and effort costs:
        // light = 1 hour walking per day (4 turns * 2) and rest otherwise;
        // normal = 4 hours walking + 8 takes + 4 eats per day;
        // hard = 12 hours walking per day.
        fun simulate(effort: (Int) -> Int, restGain: (Int) -> Int = { 0 }): Double {
            var energy = body.startEnergy
            var restUsed = 0
            var turn = 0
            while (energy > 0 && turn < 100_000) {
                val nextSlot = (turn + 1).toLong()
                if (nextSlot % body.awakeEnergyDrainEveryTurns == 0L) {
                    energy = (energy - body.awakeEnergyDrain).coerceAtLeast(0)
                }
                val gain = restGain(turn)
                if (gain > 0 && restUsed < body.restMaxEnergyPerAwakePeriod) {
                    val actual = min(gain, body.restMaxEnergyPerAwakePeriod - restUsed)
                    energy = (energy + actual).coerceAtMost(100)
                    restUsed += actual
                }
                energy = (energy - effort(turn)).coerceAtLeast(0)
                turn += 1
            }
            return turn * WorldClock.MINUTES_PER_TURN / 60.0
        }
        val dayTurns = WorldClock.TURNS_PER_DAY
        val light = simulate(
            effort = { t ->
                val inDay = t % dayTurns
                when (inDay) {
                    0, 4, 8, 12 -> body.walkEnergyPerTile * body.walkTilesPerTurn
                    else -> 0
                }
            },
            restGain = { body.restEnergyPerTurn },
        )
        val normal = simulate(
            effort = { t ->
                val inDay = t % dayTurns
                when {
                    inDay < 16 -> body.walkEnergyPerTile * body.walkTilesPerTurn
                    inDay < 24 -> body.takeEnergy
                    inDay < 28 -> body.eatEnergy
                    else -> 0
                }
            },
            restGain = { body.restEnergyPerTurn },
        )
        val hard = simulate(
            effort = { body.walkEnergyPerTile * body.walkTilesPerTurn },
        )
        assertTrue("Light should outlast a full day: $light h", light > 24.0)
        assertTrue("Normal should be roughly a full day: $normal h", normal in 20.0..28.0)
        assertTrue("Hard work shortens the day: $hard h", hard < normal && hard < 24.0)
        println(String.format(Locale.US, "ENERGY_HOURS light=%.2f normal=%.2f hard=%.2f", light, normal, hard))
    }
}
