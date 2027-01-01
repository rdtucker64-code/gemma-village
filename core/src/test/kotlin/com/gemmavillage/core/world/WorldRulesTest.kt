package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WorldConfig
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

    private fun ambient(state: WorldState): String =
        WorldRules.ambientPerceptionLines(state).joinToString("\n") { "- $it" }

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

    private fun quietSlot(seed: Long, turns: Int, predicate: (Phenomenon) -> Boolean): Long {
        for (start in 1L until WorldClock.TURNS_PER_DAY * 60L) {
            if ((start until start + turns).all { predicate(WorldWeather.weatherFor(seed, it)) && WorldWeather.weatherFor(seed, it - 1) == WorldWeather.weatherFor(seed, it) }) {
                return start
            }
        }
        throw AssertionError("No quiet $turns-turn window found")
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
    fun residentFacingTextNeverShowsClockTimesDayNumbersNumbersBodyStatsOrHome() {
        var state = world()
        val texts = ArrayList<String>()
        texts += ambient(state)
        texts += WorldRules.bodyPerceptionLine(state)
        texts += WorldRules.describeInventory(state)
        texts += act(state, "rest").resultText
        texts += act(state, "rest").resultText
        texts += act(state, "do_nothing").resultText
        texts += act(state, "walk_to", "target" to "the shelter").resultText
        texts += act(state, "walk_to", "target" to "bush").resultText
        texts += act(state, "take", "target" to "bush", "count" to "2").resultText
        texts += act(state, "eat", "item" to "berries").resultText
        val ready = state.copy(resident = state.resident.copy(energy = 40))
        val resting = act(ready, "rest")
        texts += resting.resultText
        val sleepResult = act(ready, "sleep")
        texts += sleepResult.resultText
        texts += WorldRules.completeSleep(sleepResult.state).resultText
        texts += WorldRules.activityLine(world().copy(resident = world().resident.copy(activity = Activity.Resting))).orEmpty()
        texts += WorldRules.activityLine(world().copy(resident = world().resident.copy(activity = Activity.Walking(28, 32, "the shelter")))).orEmpty()
        for (text in texts) {
            if (text.isNotBlank()) {
                assertNoClock(text)
                assertFalse("Resident-facing text says home: $text", text.contains("home", ignoreCase = true))
                assertFalse("Resident-facing text shows numeric body stats: $text", text.contains("/100"))
                assertFalse("Resident-facing text shows a health floor number", text.contains("25"))
            }
        }
        assertFalse(act(world(), "rest").resultText.contains("hour", ignoreCase = true))
        assertEquals("You stay still. Nothing happens.", act(world(), "do_nothing").resultText)
    }

    @Test
    fun lookResultHasShelterPlaceThingsLightAndWeatherWithoutInventoryOrBody() {
        val state = world()
        val text = ambient(state)
        assertTrue(text.contains("You are in the small hole in the rocks, dry."))
        assertTrue("Perception lists visible things", text.contains("- "))
        assertFalse(
            "Generated resources keep the start hole clear",
            text.lines().filter { it.startsWith("- ") && it.contains("at your feet") }
                .any { !it.contains("The worn ground") },
        )
        assertFalse("Ambient perception has no internal ids", text.contains("berry_bush_1"))
        assertFalse("Ambient perception has no node counts", text.contains("with 5"))
        assertTrue(
            "Perception lists visible things",
            text.lines().any { it.startsWith("- A ") && (it.contains("away") || it.contains("at your feet")) },
        )
        assertTrue(text.contains("The sun is") || text.contains("It is dark."))
        assertTrue("Perception includes the carrying line: $text", text.contains("- You are carrying: nothing."))
        assertTrue("Perception includes the body line: $text", text.contains("- ${WorldRules.bodyPerceptionLine(state)}"))
        assertFalse(text.contains("home", ignoreCase = true))
        assertNoClock(text)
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
        val lookRain = ambient(base.copy(slot = noonRain))
        val lookClear = ambient(base.copy(slot = noonClear))
        assertTrue(lookRain.contains(lines[noonRain]!!))
        assertTrue(lookClear.contains("The sun is high."))
        assertTrue(lookRain.contains("Rain falls outside the small hole in the rocks, dry."))
        assertTrue(lookClear.contains("The air feels mild on your skin."))
        for (line in lines.values) assertNoClock(line)
    }

    @Test
    fun infoCallsAlwaysWorkAndOnlyTheFirstInARowIsFreeInTurnLoop() {
        val start = world(body = BodyRuleConfig(restRefusalAboveEnergy = 100)).withNearbyBush()
        val rest = act(start, "rest")
        assertTrue(rest.applied)
        assertEquals(Activity.Resting, rest.state.resident.activity)
        val info1 = act(rest.state, "examine", "target" to "bush")
        assertTrue(info1.applied)
        assertEquals(rest.state.slot, info1.state.slot)
        assertEquals(Activity.Resting, info1.state.resident.activity)
        val info2 = act(info1.state, "examine", "target" to "bush")
        assertTrue("Repeated info calls are allowed; flat time charges them in TurnLoop", info2.applied)
        assertFalse(info2.invalid)
        assertEquals(info1.state.resident.activity, info2.state.resident.activity)
        val info3 = act(info2.state, "examine", "target" to "bush")
        assertTrue(info3.applied)
        assertEquals("Info calls themselves do not advance time", info1.state.slot, info3.state.slot)
    }

    @Test
    fun contextualTakeAndWalkKeyOffLastLookAndStaleTargetsRefuseWithPhysics() {
        val start = world()
        val hidden = ResourceNode("berry_bush_hidden", NodeKind.BERRY_BUSH, start.resident.x + 1, start.resident.y, 5)
        val barren = start.copy(nodes = listOf(hidden), resident = start.resident.copy(perception = null))
        // Internal ids are never ambient perception, so they are refused as hidden aliases.
        val takeHidden = act(barren, "take", "target" to "berry_bush_hidden")
        assertFalse(takeHidden.applied)
        assertFalse(takeHidden.invalid)
        assertEquals("Nothing is within reach to take.", takeHidden.resultText)
        assertEquals(barren, takeHidden.state)
        val walkHidden = act(barren, "walk_to", "target" to "berry_bush_hidden")
        assertFalse(walkHidden.applied)
        assertEquals(barren, walkHidden.state)
        assertTrue(walkHidden.resultText.contains("do not know"))
        // Plain names still resolve; stale distances refuse with a physics fact.
        val adjacent = act(barren, "take", "target" to "bush", "count" to "1")
        assertTrue(adjacent.applied)
        val moved = barren.copy(resident = barren.resident.copy(x = start.resident.x + 4, y = start.resident.y))
        val stale = act(moved, "take", "target" to "bush", "count" to "1")
        assertFalse(stale.applied)
        assertFalse(stale.invalid)
        assertEquals(moved, stale.state)
        assertTrue(stale.resultText.contains("out of reach"))
    }

    @Test
    fun walkArrivesInOneTurnAndRestingContinuesAcrossRepliesUntilVerbSwitches() {
        val start = world(body = BodyRuleConfig(restRefusalAboveEnergy = 100))
        val away = start.copy(resident = start.resident.copy(x = WorldGenerator.HOME_X + 3, y = WorldGenerator.HOME_Y))
        val path = Pathfinder.find(WorldRules.mapOf(away), away.resident.pos, away.home)
        assertNotNull(path)
        assertTrue((path!!.size - 1) > 2)
        val walk1 = act(away, "walk_to", "target" to "the shelter")
        assertTrue(walk1.applied)
        assertEquals(away.home, walk1.state.resident.pos)
        assertFalse("Walking finishes in one turn", walk1.state.resident.activity is Activity.Walking)
        assertEquals(99, walk1.state.resident.energy)
        val rest1 = act(walk1.state, "rest")
        assertTrue(rest1.applied)
        val rest2 = act(rest1.state, "rest")
        assertEquals(Activity.Resting, rest2.state.resident.activity)
        assertTrue(rest2.resultText.contains("keep resting"))
    }

    @Test
    fun walkSpeedAndDurationsComeFromConfig() {
        val body = BodyRuleConfig(walkTilesPerTurn = 1, walkTilesPerEnergyUnit = 5, walkMaxEnergy = 3, vantageSightRadius = 36)
        val world = world(body = body)
        assertEquals(1, world.body.walkTilesPerTurn)
        assertEquals(5, world.body.walkTilesPerEnergyUnit)
        assertEquals(3, world.body.walkMaxEnergy)
        assertEquals(36, world.body.vantageSightRadius)
        assertEquals(1, world.body.takeDurationTurns)
        assertEquals(1, world.body.eatDurationTurns)
        assertEquals(2, world.body.combineDurationTurns)
        assertEquals(1, world.body.placeDurationTurns)
        val away = world.copy(resident = world.resident.copy(x = WorldGenerator.HOME_X + 3, y = WorldGenerator.HOME_Y))
        val walk1 = act(away, "walk_to", "target" to "the shelter")
        assertTrue(walk1.applied)
        assertEquals(away.home, walk1.state.resident.pos)
        assertEquals(99, walk1.state.resident.energy)
        assertEquals(0, WorldRules.walkEnergyCost(world, 0))
        assertEquals(1, WorldRules.walkEnergyCost(world, 1))
        assertEquals(1, WorldRules.walkEnergyCost(world, 5))
        assertEquals(2, WorldRules.walkEnergyCost(world, 6))
        assertEquals(3, WorldRules.walkEnergyCost(world, 11))
    }

    @Test
    fun stayingUpAllNightIsAllowedBecauseNoClockTriggersSleep() {
        var state = world()
        for (i in 1..WorldClock.TURNS_PER_DAY) {
            state = WorldRules.advanceActionTime(state).state
            assertFalse("No clock-triggered sleep at reply $i", state.resident.asleep)
        }
        assertEquals(96L, state.slot)
        assertEquals(2, WorldClock.dayOf(state.slot))
        assertEquals(6, WorldClock.hourOf(state.slot))
        assertTrue("Baseline drain alone leaves energy above zero after 24h", state.resident.energy > 0)
        assertTrue("No collapse event", state.events.none { "collapses" in it.text })
    }

    @Test
    fun actionReplyToZeroEnergyCollapsesAndWakesAtThresholdWithoutFixedJournal() {
        val base = world()
        val state0 = base.copy(slot = 1L, resident = base.resident.copy(energy = 1))
        val time = WorldRules.advanceActionTime(state0)
        val state = time.state
        assertTrue("Collapse resolves to wake in the same reply", !state.resident.asleep)
        assertTrue("Energy reached the wake threshold", state.resident.energy >= state.body.collapseWakeEnergy)
        assertFalse("Collapse wake no longer sets a fixed journal round", state.resident.pendingCompression)
        assertEquals("Collapse wake continues with a normal action round", TurnKind.ACTION, WorldRules.turnKindDue(state))
        val collapseEvent = state.events.first { "collapses from weariness" in it.text }
        assertTrue("Collapse location names the start hole, not home", collapseEvent.text.contains("small hole in the rocks, dry"))
        assertFalse(collapseEvent.text.contains("home"))
        assertTrue(state.events.any { "woke from collapse after" in it.text && it.text.contains("minutes") })
        assertTrue("Wake is reported as sensation, not clock time", time.resultText.contains("You wake from collapse."))
        assertTrue(time.minutes > 15)
        assertNoClock(time.resultText)
    }

    @Test
    fun collapseInColdOutsideRespectsHealthFloorAndRecoversToThreshold() {
        val base = world()
        val coldStart = slotWithWeather(7L, Phenomenon.COLD_NIGHT)
        val outside = base.copy(
            slot = coldStart - 1,
            resident = base.resident.copy(
                x = WorldGenerator.HOME_X + 1,
                y = WorldGenerator.HOME_Y,
                energy = 0,
                health = 25,
                asleep = true,
                activity = Activity.Sleeping(SleepKind.COLLAPSE, 0, coldStart - 1),
            ),
        )
        val result = WorldRules.completeSleep(outside)
        assertTrue(!result.state.resident.asleep)
        assertTrue(result.state.resident.energy >= result.state.body.collapseWakeEnergy)
        assertEquals("Health never goes below the stored floor", 25, result.state.resident.health)
        assertEquals("collapse recovery complete", result.wakeReason)
        assertTrue(result.resultText.contains("You wake from collapse."))
    }

    @Test
    fun sleepRecoveryPerTurnTableMatchesConfigAndHungerHalving() {
        val base = world()
        val clearStart = quietSlot(7L, 1) { it == Phenomenon.CLEAR && WorldClock.hourOf(0) >= 0 }.let {
            (1L until WorldClock.TURNS_PER_DAY * 60L).first { s ->
                WorldWeather.weatherFor(7L, s) == Phenomenon.CLEAR && WorldWeather.weatherFor(7L, s - 1) == Phenomenon.CLEAR
            }
        }
        val seasons = com.gemmavillage.core.config.SeasonConfig()
        val coldStart = (1L until WorldClock.TURNS_PER_DAY * 120L).first { s ->
            WorldWeather.weatherFor(7L, s, seasons = seasons) == Phenomenon.COLD_NIGHT &&
                WorldWeather.weatherFor(7L, s - 1, seasons = seasons) == Phenomenon.COLD_NIGHT
        }
        fun oneSleepTurn(atShelter: Boolean, hunger: Int, slot: Long): Int {
            val start = base.copy(
                slot = slot - 1,
                resident = base.resident.copy(
                    x = if (atShelter) base.homeX else base.homeX + 1,
                    y = base.homeY,
                    energy = 0,
                    hunger = hunger,
                    asleep = true,
                    activity = Activity.Sleeping(SleepKind.LONG_REST, 1, slot - 1),
                    pendingCompression = false,
                    pendingSleep = null,
                ),
            )
            return WorldRules.completeSleep(start).state.resident.energy
        }
        assertEquals("Shelter dry warm: +4", 4, oneSleepTurn(true, 30, clearStart))
        assertEquals("Outside clear: 4 - 1 exposed = +3", 3, oneSleepTurn(false, 30, clearStart))
        assertEquals("Outside cold: 4 - 1 - 2 = +1", 1, oneSleepTurn(false, 30, coldStart))
        assertEquals("Shelter hungry: 4 / 2 = +2", 2, oneSleepTurn(true, 95, clearStart))
        val rainStart = slotWithWeather(7L, Phenomenon.RAIN)
        // A wet exposed turn when weather is stable on the preceding quarter.
        val stableRain = (1L until WorldClock.TURNS_PER_DAY * 60L).first { s ->
            WorldWeather.weatherFor(7L, s) == Phenomenon.RAIN && WorldWeather.weatherFor(7L, s - 1) == Phenomenon.RAIN
        }
        assertEquals("Outside wet: 4 - 1 - 2 = +1", 1, oneSleepTurn(false, 30, stableRain))
        assertTrue(rainStart >= 0)
    }

    @Test
    fun voluntaryLongRestRestoresFullyAtShelterAndLessOutside() {
        val base = world()
        val quiet = quietSlot(7L, base.body.longRestTurns) { it != Phenomenon.STORM }
        val atShelter = base.copy(
            slot = quiet - 1,
            resident = base.resident.copy(energy = 20, hunger = 30, pendingCompression = false, pendingSleep = null, awakeTurnsSinceCompression = 0),
        )
        val start = act(atShelter, "sleep")
        assertTrue(start.applied)
        assertTrue(start.state.resident.asleep)
        val finish = WorldRules.completeSleep(start.state)
        assertFalse(finish.state.resident.asleep)
        assertEquals(100, finish.state.resident.energy)
        assertEquals("long rest complete", finish.wakeReason)
        assertTrue(finish.resultText.contains("You wake from your sleep."))
        assertTrue(finish.resultText.contains("energy has returned") || finish.resultText.contains("energy returns"))
        assertNoClock(finish.resultText)
        assertEquals(32 * 15, finish.minutes)
        // A hungry exposed sleep restores less than a full one.
        val hungryOutside = base.copy(
            slot = quiet - 1,
            resident = base.resident.copy(x = base.homeX + 1, energy = 0, hunger = 95, pendingCompression = false, pendingSleep = null, awakeTurnsSinceCompression = 0),
        )
        val started = act(hungryOutside, "sleep")
        val ended = WorldRules.completeSleep(started.state)
        assertTrue("Exposed hungry sleep is much less restful", ended.state.resident.energy < 100)
    }

    @Test
    fun restAndSleepAreRefusedAboveTheEnergyThresholdAsPhysicsRefusals() {
        val base = world()
        assertEquals("Default rest/sleep refusal threshold", 50, base.body.restRefusalAboveEnergy)
        val high = base.copy(resident = base.resident.copy(energy = 51, hunger = 20, awakeTurnsSinceCompression = 0))
        for (tool in listOf("rest", "sleep")) {
            val refused = act(high, tool)
            assertFalse("$tool is refused above the threshold", refused.applied)
            assertFalse("$tool refusal is a physics refusal, not invalid", refused.invalid)
            assertEquals(
                "Refusal offers the nearest valid alternative",
                "You have too much energy to rest.",
                refused.resultText,
            )
            assertFalse("Refusal has no numbers", refused.resultText.any { it.isDigit() })
            assertEquals("Refusal changes nothing", high, refused.state)
        }
        val atThreshold = high.copy(resident = high.resident.copy(energy = 50))
        val rest = act(atThreshold, "rest")
        assertTrue("Rest works at the threshold", rest.applied)
        assertEquals(Activity.Resting, rest.state.resident.activity)
        val sleep = act(atThreshold, "sleep")
        assertTrue("Sleep works at the threshold", sleep.applied)
        assertTrue(sleep.state.resident.asleep)
        val custom = world(body = base.body.withRestRefusalAboveEnergy(30))
        val highForCustom = custom.copy(resident = custom.resident.copy(energy = 31, awakeTurnsSinceCompression = 0))
        assertFalse("Editable threshold refuses above 30", act(highForCustom, "rest").applied)
        val lowForCustom = custom.copy(resident = custom.resident.copy(energy = 30, awakeTurnsSinceCompression = 0))
        assertTrue("Editable threshold allows 30", act(lowForCustom, "rest").applied)
        val energyOff = high.copy(config = high.config.withBodyRules(high.config.body.copy(energyEnabled = false)))
        assertTrue("With energy off, rest is not gated", act(energyOff, "rest").applied)
        assertTrue("With energy off, sleep is not gated", act(energyOff, "sleep").applied)
        val nap = act(atThreshold, "nap")
        assertFalse("Nap verb is gone", nap.applied)
        assertTrue("Unknown nap call is invalid, not a physics refusal", nap.invalid)
    }

    @Test
    fun spentRestBecomesLongSleepBelowThresholdWithSensationOnlyWake() {
        val base = world()
        assertEquals("Chosen spent threshold", 20, base.body.spentEnergyThreshold)
        val quiet = quietSlot(7L, base.body.longRestTurns) { it != Phenomenon.STORM }
        val spentState = base.copy(
            slot = quiet - 1,
            resident = base.resident.copy(
                energy = base.body.spentEnergyThreshold - 1,
                hunger = 20,
                awakeTurnsSinceCompression = 0,
                pendingCompression = false,
                pendingSleep = null,
            ),
        )
        val rest = act(spentState, "rest")
        assertTrue("A spent rest starts sleep", rest.applied)
        assertTrue(rest.state.resident.asleep)
        val restActivity = rest.state.resident.activity as Activity.Sleeping
        assertEquals("Spent rest takes the long sleep", SleepKind.LONG_REST, restActivity.kind)
        assertEquals(base.body.longRestTurns, restActivity.turnsRemaining)
        val woke = WorldRules.completeSleep(rest.state)
        assertEquals("long rest complete", woke.wakeReason)
        assertEquals(quiet - 1 + base.body.longRestTurns, woke.state.slot)
        assertTrue(woke.resultText.contains("You wake from your sleep."))
        assertTrue("Wake names the changed light", woke.resultText.contains("The light has changed."))
        assertTrue("Wake names the rested body", woke.resultText.contains("energy has returned") || woke.resultText.contains("energy returns"))
        for (explanation in listOf("rest", "nap", "body decided", "too tired", "because", "forced")) {
            assertFalse("Wake is sensation only, not mechanic explanation: $explanation", woke.resultText.contains(explanation, ignoreCase = true))
        }
        assertNoClock(woke.resultText)

        val atThreshold = spentState.copy(resident = spentState.resident.copy(energy = base.body.spentEnergyThreshold))
        val normalRest = act(atThreshold, "rest")
        assertEquals("At the threshold rest stays rest", Activity.Resting, normalRest.state.resident.activity)
        assertTrue(normalRest.resultText.contains("You rest a while."))
        val normalSleep = act(atThreshold, "sleep")
        assertEquals("Sleep always starts the long rest", SleepKind.LONG_REST, (normalSleep.state.resident.activity as Activity.Sleeping).kind)
    }

    @Test
    fun spentRestBeforeSleepStillPausesForCompressionLikeSleep() {
        val base = world()
        val state = base.copy(
            slot = 1L,
            resident = base.resident.copy(
                energy = base.body.spentEnergyThreshold - 1,
                awakeTurnsSinceCompression = 4,
                pendingCompression = false,
            ),
        )
        val paused = act(state, "rest")
        assertTrue(paused.applied)
        assertFalse("Pre-sleep compression runs before sleep, same as sleep", paused.state.resident.asleep)
        assertEquals(SleepKind.LONG_REST, paused.state.resident.pendingSleep)
        assertEquals(TurnKind.JOURNAL, WorldRules.turnKindDue(paused.state))
    }

    @Test
    fun restLoopingIsCappedAndSleepResetsIt() {
        val base = world(body = BodyRuleConfig(restRefusalAboveEnergy = 100))
        val start = base.copy(resident = base.resident.copy(energy = 50, hunger = 20))
        val r1 = act(start, "rest")
        val r2 = act(r1.state, "rest")
        val r3 = act(r2.state, "rest")
        assertEquals(51, r1.state.resident.energy)
        assertEquals(52, r2.state.resident.energy)
        assertEquals("Third rest gives nothing until sleep", 52, r3.state.resident.energy)
        assertEquals(2, r3.state.resident.restGainUsed)
        assertTrue(r1.resultText.contains("You rest a while."))
        assertFalse(r3.resultText.contains("energy returns"))
        val quiet = quietSlot(7L, 40) { it != Phenomenon.STORM }
        val sleepStart = act(r3.state.copy(slot = quiet - 1, resident = r3.state.resident.copy(pendingCompression = false, pendingSleep = null, awakeTurnsSinceCompression = 0)), "sleep")
        val woke = WorldRules.completeSleep(sleepStart.state).state
        assertEquals(0, woke.resident.restGainUsed)
    }

    @Test
    fun eatingHungryGivesDeltaSensationEvenWithoutThresholdCrossingAndSettledGivesNoRelief() {
        val base = world()
        val hungrySameBand = base.copy(resident = base.resident.copy(hunger = 90, inventory = mapOf("berries" to 1)))
        val same = act(hungrySameBand, "eat", "item" to "berries")
        assertTrue(same.applied)
        assertEquals("You ate the berries. The ache in your stomach eases a little.", same.resultText)
        assertEquals(78, same.state.resident.hunger)
        val crossing = act(
            base.copy(resident = base.resident.copy(hunger = 30, inventory = mapOf("berries" to 1))),
            "eat", "item" to "berries",
        )
        assertTrue(crossing.resultText.contains("The hollow feeling fades."))
        val settled = act(
            base.copy(resident = base.resident.copy(hunger = 5, inventory = mapOf("berries" to 1))),
            "eat", "item" to "berries",
        )
        assertEquals("You ate the berries.", settled.resultText)
        assertFalse(settled.resultText.contains("eases"))
        assertFalse(settled.resultText.contains("fades"))
        assertFalse(settled.resultText.contains("settled"))
        assertFalse(settled.resultText.any { it.isDigit() })
    }

    @Test
    fun weatherInterruptionWakesSleeperWithSensationAndLogsReason() {
        val base = world()
        val rainTransition = (2L until WorldClock.TURNS_PER_DAY * 60L).first { s ->
            WorldWeather.weatherFor(7L, s) == Phenomenon.RAIN && WorldWeather.weatherFor(7L, s - 1) != Phenomenon.RAIN
        }
        val outside = base.copy(
            slot = rainTransition - 1,
            resident = base.resident.copy(
                x = base.homeX + 1,
                y = base.homeY,
                energy = 40,
                asleep = true,
                activity = Activity.Sleeping(SleepKind.LONG_REST, 20, rainTransition - 1),
                awakeTurnsSinceCompression = 0,
                pendingCompression = false,
            ),
        )
        val result = WorldRules.completeSleep(outside)
        assertFalse(result.state.resident.asleep)
        assertEquals("rain touches your skin", result.wakeReason)
        assertTrue(result.resultText.contains("You wake as rain touches your skin."))
        assertFalse(result.resultText.any { it.isDigit() })
        assertTrue(result.state.events.any { it.slot == rainTransition && "woke from sleep: rain touches your skin" in it.text })
        assertTrue("Only one quarter passed before the interruption", result.minutes == 15)
    }

    @Test
    fun loudThunderWakesShelteredSleeperAndAnotherResidentCanInterrupt() {
        val base = world()
        val stormTransition = (2L until WorldClock.TURNS_PER_DAY * 60L).first { s ->
            WorldWeather.weatherFor(7L, s) == Phenomenon.STORM && WorldWeather.weatherFor(7L, s - 1) != Phenomenon.STORM
        }
        val atShelter = base.copy(
            slot = stormTransition - 1,
            resident = base.resident.copy(
                energy = 40,
                asleep = true,
                activity = Activity.Sleeping(SleepKind.LONG_REST, 20, stormTransition - 1),
                awakeTurnsSinceCompression = 0,
                pendingCompression = false,
            ),
        )
        val loud = WorldRules.completeSleep(atShelter)
        assertEquals("thunder rolls nearby", loud.wakeReason)
        assertTrue(loud.resultText.contains("You wake as thunder rolls nearby."))
        val quiet = quietSlot(7L, 20) { it != Phenomenon.STORM }
        val sleeper = base.copy(
            slot = quiet - 1,
            resident = base.resident.copy(
                energy = 40,
                asleep = true,
                activity = Activity.Sleeping(SleepKind.LONG_REST, 20, quiet - 1),
                awakeTurnsSinceCompression = 0,
                pendingCompression = false,
            ),
        )
        val interrupted = WorldRules.interruptSleep(sleeper, "Another resident calls out to you.")
        assertFalse(interrupted.state.resident.asleep)
        assertEquals("Another resident calls out to you.", interrupted.wakeReason)
        assertTrue(interrupted.resultText.contains("Another resident calls out to you."))
        assertTrue(interrupted.state.events.any { "Another resident calls out to you." in it.text && "woke from sleep" in it.text })
    }

    @Test
    fun preSleepCompressionAndPromptedJournalResetBeforeSleepRuns() {
        val base = world()
        val quiet = quietSlot(7L, 10) { it != Phenomenon.STORM }
        val state = base.copy(
            slot = quiet - 1,
            resident = base.resident.copy(energy = 40, awakeTurnsSinceCompression = 4, pendingCompression = false),
        )
        assertEquals(TurnKind.ACTION, WorldRules.turnKindDue(state))
        val sleep = act(state, "sleep")
        assertTrue(sleep.applied)
        assertFalse("Sleep pauses for compression", sleep.state.resident.asleep)
        assertEquals(SleepKind.LONG_REST, sleep.state.resident.pendingSleep)
        assertEquals(TurnKind.JOURNAL, WorldRules.turnKindDue(sleep.state))
        val journal = WorldRules.writeCompressionJournal(sleep.state, "I paused to remember.", 1L)
        assertTrue(journal.applied)
        assertTrue(journal.state.resident.asleep)
        assertEquals(0, journal.state.resident.awakeTurnsSinceCompression)
        assertFalse(journal.state.resident.pendingCompression)
        assertFalse(journal.state.resident.conversationSeeded)
        assertTrue(journal.event!!.text.contains("prompted"))
        val woke = WorldRules.completeSleep(journal.state).state
        assertFalse(woke.resident.asleep)
    }

    @Test
    fun energyHiddenRulesContainNoNumbersOrHomeAndExactJournalLine() {
        val state = world()
        val seed = com.gemmavillage.core.prompt.ResidentPrompts.buildSeedFrame(state, emptyList()).text
        val compression = com.gemmavillage.core.prompt.ResidentPrompts.buildCompressionFrame(state, emptyList()).text
        val exact = "Other residents cannot read your journal. Someone outside this place can."
        assertTrue(seed.contains(exact))
        assertTrue(compression.contains(exact))
        assertTrue(com.gemmavillage.core.tools.V1Tools.BY_NAME.getValue("write_journal").description.contains(exact))
        for (text in listOf(seed, compression)) {
            assertFalse("No digits in rules/state frame", text.any { it.isDigit() })
            assertFalse("No health floor number in rules", text.contains("floor"))
            assertFalse("No home wording", text.contains("home", ignoreCase = true))
            assertFalse("No 'there is no user' seed text", text.contains("there is no user", ignoreCase = true))
            assertFalse("No shelter handout in rules", text.contains("shelter is dry", ignoreCase = true))
            assertFalse("No warm/dry/sheltered sleep handout", text.contains("warm, dry", ignoreCase = true))
            assertFalse("No nap cap rulebook line", text.contains("two naps", ignoreCase = true))
            if (text == seed) {
                assertTrue("Softened seed order line is used", text.endsWith("Choose a tool to use."))
            } else {
                assertTrue("Compression ends with the journal shape prompt", text.endsWith("Write what happened, what you noticed, and what you want to do next."))
            }
            assertFalse("Old order line is gone", text.contains("Call exactly one tool now"))
            assertNoClock(text)
        }
        val settled = state.copy(resident = state.resident.copy(hunger = 10, energy = 100, health = 90))
        assertEquals("You feel fine.", WorldRules.bodyPerceptionLine(settled))
        val hungry = WorldRules.bodyPerceptionLine(state.copy(resident = state.resident.copy(hunger = 30)))
        assertTrue(hungry.contains("Your stomach feels hollow."))
        assertFalse(hungry.any { it.isDigit() })
    }
}
