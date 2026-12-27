package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.BodyRuleToggles
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.tools.V1Tools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class WorldRulesTest {
    private fun newWorld(
        kind: WorldKind = WorldKind.TEST,
        seed: Long = 7L,
        config: WorldConfig = WorldConfig.DEFAULT,
        body: BodyRuleConfig = BodyRuleConfig(),
    ): WorldState = WorldGenerator.create(
        worldId = if (kind == WorldKind.TEST) "test_world" else "living",
        kind = kind,
        seed = seed,
        config = config,
        body = body,
    )

    private fun stateAtSlot(slot: Long, config: WorldConfig = WorldConfig.DEFAULT): WorldState {
        var state = newWorld(config = config)
        while (state.slot < slot) state = WorldRules.advanceSlot(state).state
        return state
    }

    private fun call(tool: String, vararg args: Pair<String, String?>): ActionCall =
        ActionCall(tool, mapOf(*args))

    private fun act(state: WorldState, tool: String, vararg args: Pair<String, String?>): CallResult =
        WorldRules.apply(state, TurnKind.ACTION, call(tool, *args))

    private fun findSlot(seed: Long, match: (Long) -> Boolean): Long {
        for (s in 0L until 24L * 120L) if (match(s)) return s
        fail("No matching slot found")
        return 0L
    }

    /** Weather at the hours of the night from 21:00 to 05:59 of world day [day]. */
    private fun nightWeather(seed: Long, day: Int): Map<Int, Phenomenon> =
        listOf(21, 22, 23, 0, 1, 2, 3, 4, 5).associateWith { WorldWeather.weatherFor(seed, day, it) }

    private fun findDayWithFullColdNight(seed: Long): Int {
        for (day in 1..200) {
            if (nightWeather(seed, day).values.count { it == Phenomenon.COLD_NIGHT } == 8) return day
        }
        fail("No full cold night found")
        return 1
    }

    /** A reachable main-island node more than 10 tiles from home. */
    private fun farNode(state: WorldState): ResourceNode {
        val map = WorldRules.mapOf(state)
        return state.nodes
            .filter { it.x < 55 }
            .map { node -> node to ((Pathfinder.find(map, state.resident.pos, node.pos)?.size ?: 0) - 1) }
            .filter { (_, steps) -> steps > 10 }
            .minByOrNull { it.second }!!
            .first
    }

    // ---------------------------------------------------------------------------------------
    // Clock and schedule
    // ---------------------------------------------------------------------------------------

    @Test
    fun clockMapsSlotsToDaysAndHours() {
        assertEquals(1, WorldClock.dayOf(0))
        assertEquals(6, WorldClock.hourOf(0))
        assertEquals(1, WorldClock.dayOf(17))
        assertEquals(23, WorldClock.hourOf(17))
        assertEquals(1, WorldClock.dayOf(18))
        assertEquals(0, WorldClock.hourOf(18))
        assertEquals(1, WorldClock.dayOf(23))
        assertEquals(5, WorldClock.hourOf(23))
        assertEquals(2, WorldClock.dayOf(24))
        assertEquals(6, WorldClock.hourOf(24))
        assertEquals(0L, WorldClock.slotOf(1, 6))
        assertEquals(15L, WorldClock.slotOf(1, 21))
        assertEquals(24L, WorldClock.slotOf(2, 6))
        assertEquals(39L, WorldClock.slotOf(2, 21))
        assertEquals(24L, WorldClock.sleepUntilSlot(15))
        assertEquals(24L, WorldClock.sleepUntilSlot(18))
        assertTrue(WorldClock.isNightSleepHour(21))
        assertTrue(WorldClock.isNightSleepHour(0))
        assertTrue(WorldClock.isNightSleepHour(5))
        assertFalse(WorldClock.isNightSleepHour(6))
        assertFalse(WorldClock.isNightSleepHour(20))
    }

    @Test
    fun realSlotLengthIsThirtySecondsAndFastClockOnlyFitsTestWorlds() {
        assertEquals(30L * 1000L, WorldClock.slotDurationRealMs(WorldKind.LIVING, false))
        assertEquals(30L * 1000L, WorldClock.slotDurationRealMs(WorldKind.TEST, false))
        assertEquals(20L * 1000L, WorldClock.slotDurationRealMs(WorldKind.TEST, true))
        try {
            WorldClock.slotDurationRealMs(WorldKind.LIVING, true)
            fail("The fast clock must be refused for living worlds")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun normalClockRunsADayInTwelveMinutesAndFastClockInEight() {
        assertEquals(8L * 60L * 1000L, WorldClock.FAST_SLOT_REAL_MS * WorldClock.SLOTS_PER_DAY)
        assertEquals(12L * 60L * 1000L, WorldClock.NORMAL_SLOT_REAL_MS * WorldClock.SLOTS_PER_DAY)
    }

    private fun countDayOneTurns(bedtimeHour: Int?): Int {
        var state = newWorld()
        var turns = 0
        while (true) {
            if (!state.resident.asleep && WorldClock.dayOf(state.slot) == 1) {
                turns++
                val hour = WorldClock.hourOf(state.slot)
                state = if (bedtimeHour != null && hour == bedtimeHour) {
                    val res = act(state, "sleep")
                    assertTrue("Sleep at $hour should apply", res.applied)
                    res.state
                } else {
                    act(state, "look_around").state
                }
            }
            state = WorldRules.advanceSlot(state).state
            if (WorldClock.dayOf(state.slot) == 2) break
        }
        return turns
    }

    @Test
    fun dayOneHasExactlySixteenSeventeenOrEighteenActionTurnsByBedtime() {
        assertEquals("Sleep at 21:00 gives 16 turns", 16, countDayOneTurns(21))
        assertEquals("Sleep at 22:00 gives 17 turns", 17, countDayOneTurns(22))
        assertEquals("Sleep at 23:00 gives 18 turns", 18, countDayOneTurns(23))
    }

    @Test
    fun nightSleepSkipsNightTurnsAndWakesAtSix() {
        var state = newWorld()
        val sleep = WorldRules.apply(state, TurnKind.ACTION, call("sleep"), nowEpochMs = 1L)
        assertFalse(sleep.startJournalTurn)
        assertFalse(sleep.state.resident.asleep)

        state = stateAtSlot(WorldClock.slotOf(1, 21))
        val night = act(state, "sleep")
        assertTrue(night.applied)
        assertTrue(night.state.resident.asleep)
        assertTrue(night.startJournalTurn)

        var s = night.state
        for (i in 0 until 8) {
            val next = WorldRules.advanceSlot(s)
            assertFalse("No turn while asleep at slot ${next.state.slot}", next.actionTurnDue)
            assertTrue(next.state.resident.asleep)
            s = next.state
        }
        assertEquals(23L, s.slot)
        val morning = WorldRules.advanceSlot(s)
        assertEquals(24L, morning.state.slot)
        assertEquals(6, WorldClock.hourOf(morning.state.slot))
        assertEquals(2, WorldClock.dayOf(morning.state.slot))
        assertFalse(morning.state.resident.asleep)
        assertTrue(morning.actionTurnDue)
    }

    @Test
    fun thereIsNoForcedSleepAndStayingUpAllNightIsAllowed() {
        var state = newWorld()
        var turns = 0
        val nightHours = ArrayList<Int>()
        for (i in 0 until 24) {
            val next = WorldRules.advanceSlot(state)
            if (state.slot in 18L..23L) {
                assertEquals("Night hour turn is due", true, next.actionTurnDue)
                assertFalse("The world never puts the resident to sleep", next.state.resident.asleep)
                nightHours += WorldClock.hourOf(state.slot)
            }
            if (next.actionTurnDue) {
                turns++
                state = act(next.state, "look_around").state
            } else {
                state = next.state
            }
        }
        assertEquals(24, turns)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), nightHours)
        assertEquals(24L, state.slot)
        assertEquals(2, WorldClock.dayOf(state.slot))
        assertEquals(6, WorldClock.hourOf(state.slot))
        assertFalse(state.resident.asleep)
    }

    @Test
    fun stayingUpPastMidnightAtZeroEnergyIsAllowedAndLogged() {
        var state = newWorld()
        while (state.slot < 18L) state = WorldRules.advanceSlot(state).state
        state = state.copy(resident = state.resident.copy(energy = 0, health = 90))
        val check = WorldRules.apply(state, TurnKind.ACTION, call("look_around"))
        assertTrue(check.applied)
        assertFalse(check.state.resident.asleep)
        val failedWalk = WorldRules.apply(check.state, TurnKind.ACTION, call("walk_to", "target" to "berry_bush_1"))
        assertFalse(failedWalk.applied)
        assertEquals("Your legs will not carry you. You have no strength to walk.", failedWalk.resultText)
        assertFalse(failedWalk.state.resident.asleep)
        assertEquals(0, failedWalk.state.resident.energy)
    }

    // ---------------------------------------------------------------------------------------
    // Zero energy rules
    // ---------------------------------------------------------------------------------------

    @Test
    fun zeroEnergyBlocksEveryEffortVerbWithPhysicsFactsAndNoStateChange() {
        assertTrue(V1Tools.EFFORT_VERBS.containsAll(listOf("take", "combine", "place", "put_in_ground", "walk_to", "eat")))
        val base = newWorld().let { world ->
            world.copy(resident = world.resident.copy(energy = 0, inventory = mapOf("berries" to 1)))
        }
        val walk = act(base, "walk_to", "target" to "berry_bush_1")
        assertFalse(walk.applied)
        assertTrue(walk.resultText.contains("legs will not carry you"))
        assertEquals(base, walk.state)

        val take = act(base, "take", "target" to "berry_bush_1")
        assertFalse(take.applied)
        assertTrue(take.resultText.contains("arms will not lift"))
        assertEquals(base, take.state)

        val eat = act(base, "eat", "item" to "berries")
        assertFalse(eat.applied)
        assertTrue(eat.resultText.contains("arms will not lift"))
        assertEquals(base, eat.state)

        for (tool in listOf("combine", "place", "put_in_ground")) {
            val res = act(base, tool, "a" to "wood", "b" to "stone")
            assertFalse("$tool must not act in the slice", res.applied)
            assertEquals(base, res.state)
        }
    }

    @Test
    fun restSleepChecksAndJournalAlwaysWorkAtZeroEnergy() {
        val base = newWorld().let { world ->
            world.copy(resident = world.resident.copy(energy = 0, health = 90))
        }
        val rest = act(base, "rest")
        assertTrue(rest.applied)
        assertEquals(8, rest.state.resident.energy)
        assertEquals(Activity.Resting, rest.state.resident.activity)
        val take = act(rest.state, "take", "target" to "berry_bush_1")
        assertTrue(take.applied)
        assertEquals(1, take.state.resident.inventory["berries"])
        assertEquals(6, take.state.resident.energy)

        val look = act(base, "look_around")
        assertTrue("look_around works at zero energy", look.applied)
        for (tool in listOf("check_self", "check_inventory")) {
            val res = act(base, tool)
            assertFalse("$tool is not offered in an action turn", res.applied)
            assertEquals(base, res.state)
        }

        val journalTurn = WorldRules.apply(base, TurnKind.JOURNAL, call("write_journal", "entry" to "A tired night."))
        assertTrue(journalTurn.applied)
        assertNotNull(journalTurn.journalEntry)

        val night = stateAtSlot(WorldClock.slotOf(1, 21)).let { world ->
            world.copy(resident = world.resident.copy(energy = 0, hunger = 30))
        }
        val sleep = act(night, "sleep")
        assertTrue(sleep.applied)
        assertTrue(sleep.state.resident.asleep)
        // 9 hours * 8 = 72 base, minus seeded rain and cold night hours.
        val seededNight = nightWeather(7L, 1)
        val rainHours = seededNight.values.count { it == Phenomenon.RAIN }
        val coldHours = seededNight.values.count { it == Phenomenon.COLD_NIGHT }
        assertEquals((72 - 2 * rainHours - 2 * coldHours).coerceIn(0, 100), sleep.state.resident.energy)
    }

    @Test
    fun effortVerbsWorkAtZeroEnergyWhenEnergyIsOff() {
        val config = WorldConfig.DEFAULT.withBodyRules(BodyRuleToggles(energyEnabled = false, hungerEnabled = true))
        val base = newWorld(config = config).let { world ->
            world.copy(resident = world.resident.copy(energy = 0, inventory = mapOf("berries" to 1)))
        }
        val take = act(base, "take", "target" to "berry_bush_1")
        assertTrue(take.applied)
        assertEquals(0, take.state.resident.energy)
        assertEquals(2, take.state.resident.inventory["berries"])

        val eat = act(take.state, "eat", "item" to "berries")
        assertTrue(eat.applied)
        assertEquals(0, eat.state.resident.energy)
        assertEquals(1, eat.state.resident.inventory["berries"])

        val walk = act(eat.state, "walk_to", "target" to "berry_bush_1")
        assertTrue(walk.applied)
        assertEquals(29, walk.state.resident.x)
        assertEquals(0, walk.state.resident.energy)
    }

    @Test
    fun zeroEnergyHoursTickHealthOnlyAfterTheCapAndStopAtTheFloor() {
        val start = newWorld(body = BodyRuleConfig(startEnergy = 0))
            .copy(resident = newWorld(body = BodyRuleConfig(startEnergy = 0)).resident.copy(energy = 0, health = 90))
        var state = start
        for (i in 0 until 3) {
            state = WorldRules.advanceSlot(state).state
            assertEquals("No health loss inside the cap (hour ${i + 1})", 90, state.resident.health)
            assertEquals(i + 1, state.resident.zeroEnergyAwakeHours)
        }
        state = WorldRules.advanceSlot(state).state
        assertEquals("First tick after the cap", 89, state.resident.health)
        state = WorldRules.advanceSlot(state).state
        assertEquals(88, state.resident.health)
        state = WorldRules.advanceSlot(state).state
        assertEquals(87, state.resident.health)
        assertTrue(state.events.last().text.contains("health is falling"))

        val rested = act(state, "rest").state
        assertEquals(0, rested.resident.zeroEnergyAwakeHours)
        val afterRest = WorldRules.advanceSlot(rested).state
        assertEquals(87, afterRest.resident.health)
        assertEquals(0, afterRest.resident.zeroEnergyAwakeHours)

        var floorState = state.copy(resident = state.resident.copy(energy = 0, health = 26, zeroEnergyAwakeHours = 3))
        repeat(40) { floorState = WorldRules.advanceSlot(floorState).state }
        assertEquals(25, floorState.resident.health)
    }

    @Test
    fun hungerRisesEachWakingHourUnlessHungerIsOff() {
        val state = newWorld()
        val next = WorldRules.advanceSlot(state).state
        assertEquals(32, next.resident.hunger)

        val off = newWorld(config = WorldConfig.DEFAULT.withBodyRules(BodyRuleToggles(energyEnabled = true, hungerEnabled = false)))
        var s = off
        repeat(5) { s = WorldRules.advanceSlot(s).state }
        assertEquals(30, s.resident.hunger)
    }

    // ---------------------------------------------------------------------------------------
    // Walking by target name
    // ---------------------------------------------------------------------------------------

    @Test
    fun walkToStarterBushByNameMovesOneTileForOneEnergy() {
        val start = newWorld()
        val res = act(start, "walk_to", "target" to "berry_bush_1")
        assertTrue(res.applied)
        assertEquals(29, res.state.resident.x)
        assertEquals(32, res.state.resident.y)
        assertEquals(79, res.state.resident.energy)
        assertNull("A one-tile walk finishes in its slot", res.state.resident.activity)
        assertTrue(res.resultText.startsWith("You walked to the berry bush."))
        assertEquals("Resident 1 walked to the berry bush.", res.event!!.text)
        assertFalse("Walk result has no numeric body stats", res.resultText.contains("/100"))
        assertFalse("Walk result has no raw coordinates", Regex("""\(\d+, \d+\)""").containsMatchIn(res.resultText))
    }

    @Test
    fun walkHomeFromHomeIsAlreadyThereAndCostsNothing() {
        val start = newWorld()
        val already = act(start, "walk_to", "target" to "home")
        assertTrue(already.applied)
        assertEquals(80, already.state.resident.energy)
        assertEquals("You are already at home.", already.resultText)
    }

    @Test
    fun walkingMovesEightTilesPerHourAndContinuesByCallingTheSameTarget() {
        val start = newWorld()
        val target = farNode(start)
        val path = Pathfinder.find(WorldRules.mapOf(start), start.resident.pos, target.pos)!!
        val steps = path.size - 1
        assertTrue("Need a multi-hour destination, got $steps", steps > 8)

        val first = act(start, "walk_to", "target" to target.id)
        assertTrue(first.applied)
        assertEquals(path[8], first.state.resident.pos)
        assertEquals(80 - 8, first.state.resident.energy)
        val walking = first.state.resident.activity
        assertTrue(walking is Activity.Walking)
        val targetName = "the ${target.kind.label}"
        assertEquals(targetName, (walking as Activity.Walking).target)
        assertTrue((walking as Activity.Walking).let { it.targetX == target.x && it.targetY == target.y })
        assertTrue(first.resultText.contains("walked toward $targetName"))

        var state = first.state
        var guard = 0
        while (state.resident.activity is Activity.Walking && guard++ < 30) {
            val res = act(state, "walk_to", "target" to target.id)
            assertTrue(res.applied)
            state = res.state
        }
        assertNull(state.resident.activity)
        assertEquals(target.x, state.resident.x)
        assertEquals(target.y, state.resident.y)
        assertEquals(80 - steps, state.resident.energy)
    }

    @Test
    fun rainAddsOneEnergyToWalking() {
        val rainSlot = findSlot(7L) { WorldWeather.weatherFor(7L, it) == Phenomenon.RAIN }
        val state = stateAtSlot(rainSlot).let { it.copy(resident = it.resident.copy(energy = 80)) }
        assertEquals(Phenomenon.RAIN, WorldWeather.weatherAt(state))
        val walk = act(state, "walk_to", "target" to "berry_bush_1")
        assertTrue(walk.applied)
        assertEquals(78, walk.state.resident.energy)
    }

    @Test
    fun walkRefusesUnknownPlacesUnreachableFarSideAndLegacyCoordinates() {
        val start = newWorld()
        val moon = act(start, "walk_to", "target" to "moon")
        assertFalse(moon.applied)
        assertTrue(moon.resultText.contains("no place called"))
        assertEquals(start, moon.state)

        val farSide = start.nodes.first { it.x >= 55 }
        val far = act(start, "walk_to", "target" to farSide.id)
        assertFalse(far.applied)
        assertTrue(far.resultText.contains("no path", ignoreCase = true))
        assertEquals(start, far.state)

        val legacy = act(start, "walk_to", "x" to "29", "y" to "32")
        assertFalse(legacy.applied)
        assertTrue(legacy.invalid)
        assertTrue(legacy.resultText.contains("does not take"))
        assertEquals(start, legacy.state)
    }

    // ---------------------------------------------------------------------------------------
    // Take and eat
    // ---------------------------------------------------------------------------------------

    @Test
    fun takeUsesReachStockAndFiniteNodes() {
        val start = newWorld()
        val node = start.nodes.first { it.id == "berry_bush_1" }
        assertEquals(29, node.x)
        assertEquals(32, node.y)

        val two = act(start, "take", "target" to "berry_bush_1", "count" to "2")
        assertTrue(two.applied)
        assertEquals(2, two.state.resident.inventory["berries"])
        assertEquals(3, two.state.nodes.first { it.id == "berry_bush_1" }.amount)
        assertEquals(78, two.state.resident.energy)
        assertTrue(two.resultText.startsWith("You took 2 berries from the berry bush. 3 berries remain."))
        assertFalse(two.resultText.contains("berry_bush_1"))

        val rest = act(two.state, "take", "target" to "berry_bush_1", "count" to "10")
        assertTrue(rest.applied)
        assertEquals(5, rest.state.resident.inventory["berries"])
        assertEquals(0, rest.state.nodes.first { it.id == "berry_bush_1" }.amount)

        val empty = act(rest.state, "take", "target" to "berry_bush_1")
        assertFalse(empty.applied)
        assertTrue(empty.resultText.contains("nothing left"))
        assertEquals(rest.state, empty.state)

        var state = rest.state
        repeat(10) {
            state = act(state, "take", "target" to "berry_bush_1").state
        }
        assertEquals(0, state.nodes.first { it.id == "berry_bush_1" }.amount)
        assertTrue(state.nodes.all { it.amount >= 0 })

        val farNode = start.nodes.first { maxOf(kotlin.math.abs(it.x - start.resident.x), kotlin.math.abs(it.y - start.resident.y)) > 1 }
        val outOfReach = act(start, "take", "target" to farNode.id)
        assertFalse(outOfReach.applied)
        assertTrue(outOfReach.resultText.contains("out of reach"))
        assertEquals(start, outOfReach.state)

        val unknown = act(start, "take", "target" to "no_such_node")
        assertFalse(unknown.applied)
        assertEquals(start, unknown.state)

        val zeroCount = act(start, "take", "target" to "berry_bush_1", "count" to "0")
        assertFalse(zeroCount.applied)
        assertEquals(start, zeroCount.state)
    }

    @Test
    fun rainAddsOneEnergyToTaking() {
        val rainSlot = findSlot(7L) { WorldWeather.weatherFor(7L, it) == Phenomenon.RAIN }
        val state = stateAtSlot(rainSlot).let { it.copy(resident = it.resident.copy(energy = 80)) }
        assertEquals(Phenomenon.RAIN, WorldWeather.weatherAt(state))
        val take = act(state, "take", "target" to "berry_bush_1")
        assertTrue(take.applied)
        assertEquals(77, take.state.resident.energy)
    }

    @Test
    fun eatLowersHungerForBerriesAndIsMildForEverythingElse() {
        val base = newWorld().let { it.copy(resident = it.resident.copy(inventory = mapOf("berries" to 2, "wood" to 1))) }
        val berries = act(base, "eat", "item" to "berries")
        assertTrue(berries.applied)
        assertEquals(18, berries.state.resident.hunger)
        assertEquals(91, berries.state.resident.health)
        assertEquals(1, berries.state.resident.inventory["berries"])
        assertEquals(80, berries.state.resident.energy)
        assertFalse("Eat result has no numeric body stats", berries.resultText.contains("/100"))

        val wood = act(base, "eat", "item" to "wood")
        assertTrue(wood.applied)
        assertEquals(78, wood.state.resident.energy)
        assertEquals(30, wood.state.resident.hunger)
        assertEquals(90, wood.state.resident.health)
        assertEquals(1, wood.state.resident.inventory["wood"])
        assertTrue(wood.resultText.contains("hard"))
        assertTrue(wood.resultText.contains("stays"))
        assertEquals("Resident 1 tried to eat wood.", wood.event?.text)

        val missing = act(base, "eat", "item" to "stone")
        assertFalse(missing.applied)
        assertTrue(missing.resultText.contains("do not carry"))
        assertEquals(base, missing.state)

        val unknown = act(base, "eat", "item" to "cake")
        assertFalse(unknown.applied)
        assertEquals(base, unknown.state)
    }

    // ---------------------------------------------------------------------------------------
    // Rest and sleep
    // ---------------------------------------------------------------------------------------

    @Test
    fun restRestoresEightEnergyAndHalvesAtHighHunger() {
        val start = newWorld()
        val one = act(start, "rest")
        assertTrue(one.applied)
        assertEquals(88, one.state.resident.energy)
        assertEquals(Activity.Resting, one.state.resident.activity)
        assertTrue(one.resultText.startsWith("You rest for the hour."))
        assertFalse(one.resultText.contains("/100"))

        val two = act(one.state, "rest")
        assertTrue(two.applied)
        assertEquals(96, two.state.resident.energy)
        assertTrue(two.resultText.startsWith("You keep resting."))

        val hungry = start.copy(resident = start.resident.copy(hunger = 90, energy = 40))
        val half = act(hungry, "rest")
        assertTrue(half.applied)
        assertEquals(44, half.state.resident.energy)

        val full = start.copy(resident = start.resident.copy(energy = 100))
        val capped = act(full, "rest")
        assertEquals(100, capped.state.resident.energy)
    }

    @Test
    fun daySleepIsAOneHourNapWithoutAJournalTurn() {
        val state = stateAtSlot(WorldClock.slotOf(1, 20)).let { it.copy(resident = it.resident.copy(energy = 40)) }
        val nap = act(state, "sleep")
        assertTrue(nap.applied)
        assertFalse(nap.state.resident.asleep)
        assertFalse(nap.startJournalTurn)
        assertEquals(55, nap.state.resident.energy)
        assertTrue(nap.resultText.contains("nap for an hour"))
    }

    @Test
    fun nightSleepCountsHoursWeatherAndTheHomeShelter() {
        // Pick a seeded night where all 8 night hours are cold. Seeded rain and cold hours decide
        // the energy and health effects.
        val day = findDayWithFullColdNight(7L)
        val night = nightWeather(7L, day)
        val rainHours = night.values.count { it == Phenomenon.RAIN }
        val coldHours = night.values.count { it == Phenomenon.COLD_NIGHT }
        assertEquals(8, coldHours)
        val atHome = stateAtSlot(WorldClock.slotOf(day, 21)).let {
            it.copy(resident = it.resident.copy(energy = 10, hunger = 30, health = 90))
        }
        val expectedEnergy = (10 + 9 * 8 - 2 * rainHours - 2 * coldHours).coerceIn(0, 100)
        val sleep = act(atHome, "sleep")
        assertTrue(sleep.applied)
        assertTrue(sleep.state.resident.asleep)
        assertEquals(expectedEnergy, sleep.state.resident.energy)
        assertEquals(90, sleep.state.resident.health)
        assertTrue(sleep.resultText.contains("for 9 hours"))
        assertTrue(sleep.resultText.contains("dry shelter"))
        assertFalse("Sleep result has no numeric body stats", sleep.resultText.contains("/100"))
        assertTrue(sleep.startJournalTurn)

        // Outside home, each cold hour costs 1 health; the floor still protects.
        val outside = atHome.copy(resident = atHome.resident.copy(x = WorldGenerator.HOME_X + 1, y = WorldGenerator.HOME_Y))
        val outsideSleep = act(outside, "sleep")
        assertTrue(outsideSleep.applied)
        assertEquals(expectedEnergy, outsideSleep.state.resident.energy)
        assertEquals(90 - coldHours, outsideSleep.state.resident.health)
        assertTrue(outsideSleep.resultText.contains("on the ground"))
        assertTrue(outsideSleep.event!!.text.contains("Health fell in the cold night."))

        // The health floor protects.
        val hurt = outside.copy(resident = outside.resident.copy(health = 27))
        val guarded = act(hurt, "sleep")
        assertEquals(25, guarded.state.resident.health)

        // Hunger at the high mark halves the base recovery.
        val hungry = atHome.copy(resident = atHome.resident.copy(hunger = 90))
        val hungrySleep = act(hungry, "sleep")
        val hungryEnergy = (10 + (9 * 8) / 2 - 2 * rainHours - 2 * coldHours).coerceIn(0, 100)
        assertEquals(hungryEnergy, hungrySleep.state.resident.energy)
    }

    @Test
    fun nightSleepAt22And23SleepsToSix() {
        val day = findDayWithFullColdNight(7L)
        val night = nightWeather(7L, day)
        val at22 = stateAtSlot(WorldClock.slotOf(day, 22)).let { it.copy(resident = it.resident.copy(energy = 10, hunger = 30, health = 90)) }
        val sleep22 = act(at22, "sleep")
        val hours22 = listOf(22, 23, 0, 1, 2, 3, 4, 5)
        val rain22 = hours22.count { night[it] == Phenomenon.RAIN }
        val cold22 = hours22.count { night[it] == Phenomenon.COLD_NIGHT }
        assertEquals((10 + 8 * 8 - 2 * rain22 - 2 * cold22).coerceIn(0, 100), sleep22.state.resident.energy)
        assertTrue(sleep22.resultText.contains("for 8 hours"))

        val at23 = stateAtSlot(WorldClock.slotOf(day, 23)).let { it.copy(resident = it.resident.copy(energy = 10, hunger = 30, health = 90)) }
        val sleep23 = act(at23, "sleep")
        val hours23 = listOf(23, 0, 1, 2, 3, 4, 5)
        val rain23 = hours23.count { night[it] == Phenomenon.RAIN }
        val cold23 = hours23.count { night[it] == Phenomenon.COLD_NIGHT }
        assertEquals((10 + 7 * 8 - 2 * rain23 - 2 * cold23).coerceIn(0, 100), sleep23.state.resident.energy)
        assertTrue(sleep23.resultText.contains("for 7 hours"))
    }

    @Test
    fun sleepWithEnergyOffKeepsEnergyAndHungerOffKeepsHunger() {
        val config = WorldConfig.DEFAULT.withBodyRules(BodyRuleToggles(energyEnabled = false, hungerEnabled = false))
        val state = stateAtSlot(WorldClock.slotOf(1, 21), config = config).let {
            it.copy(resident = it.resident.copy(energy = 40, hunger = 30, health = 90))
        }
        val sleep = act(state, "sleep")
        assertTrue(sleep.applied)
        assertEquals(40, sleep.state.resident.energy)
        assertEquals(30, sleep.state.resident.hunger)
    }

    // ---------------------------------------------------------------------------------------
    // Journal
    // ---------------------------------------------------------------------------------------

    @Test
    fun journalIsOnlyWrittenInTheJournalTurnOncePerDayAndNeverLeaksIntoThePublicLog() {
        val marker = "UNIQUE_JOURNAL_MARKER_9271"
        val state = stateAtSlot(WorldClock.slotOf(1, 21))
        val early = WorldRules.apply(state, TurnKind.ACTION, call("write_journal", "entry" to marker))
        assertFalse(early.applied)
        assertTrue(early.resultText.contains("only when night sleep starts"))
        assertEquals(state, early.state)

        val sleep = act(state, "sleep")
        assertTrue(sleep.startJournalTurn)
        val sleeping = sleep.state

        val wrongVerb = WorldRules.apply(sleeping, TurnKind.JOURNAL, call("check_self"))
        assertFalse(wrongVerb.applied)
        assertTrue(wrongVerb.resultText.contains("only for writing in the journal"))
        assertEquals(sleeping, wrongVerb.state)

        val blank = WorldRules.apply(sleeping, TurnKind.JOURNAL, call("write_journal", "entry" to "   "))
        assertFalse(blank.applied)
        assertEquals(sleeping, blank.state)

        val written = WorldRules.apply(sleeping, TurnKind.JOURNAL, call("write_journal", "entry" to "  $marker  "), nowEpochMs = 123L)
        assertTrue(written.applied)
        assertTrue(written.endTurn)
        assertEquals(marker, written.journalEntry!!.text)
        assertEquals(1, written.state.resident.journaledDay)
        assertEquals("Resident 1 wrote in the journal.", written.event!!.text)
        assertEquals(sleeping.resident.x, written.journalEntry!!.x)
        assertEquals(sleeping.resident.y, written.journalEntry!!.y)
        assertEquals("in a meadow", written.journalEntry!!.place)
        assertFalse("Journal text never enters the public log", written.state.events.any { it.text.contains(marker) })

        val again = WorldRules.apply(written.state, TurnKind.JOURNAL, call("write_journal", "entry" to "Second entry"))
        assertFalse(again.applied)
        assertTrue(again.resultText.contains("already wrote"))
        assertEquals(written.state, again.state)

        val long = WorldRules.apply(sleeping, TurnKind.JOURNAL, call("write_journal", "entry" to "x".repeat(1500)))
        assertTrue(long.applied)
        assertEquals(1200, long.journalEntry!!.text.length)
    }

    @Test
    fun journalTurnStartsOnlyWhenNightSleepStartsForADayWithoutAnEntry() {
        val dayTwo = stateAtSlot(WorldClock.slotOf(2, 21))
        assertEquals(2, WorldClock.dayOf(dayTwo.slot))
        assertEquals(0, dayTwo.resident.journaledDay)
        val fresh = act(dayTwo, "sleep")
        assertTrue(fresh.startJournalTurn)

        val already = dayTwo.copy(resident = dayTwo.resident.copy(journaledDay = 2))
        val skipped = act(already, "sleep")
        assertFalse(skipped.startJournalTurn)
    }

    // ---------------------------------------------------------------------------------------
    // Body calibration, events, generation, snapshot
    // ---------------------------------------------------------------------------------------

    @Test
    fun bodyDefaultsAreRealButGentle() {
        val body = BodyRuleConfig()
        assertEquals(2, body.hungerPerHour)
        assertEquals(12, body.berryHungerDelta)
        assertEquals(1, body.walkEnergyPerTile)
        assertEquals(2, body.takeEnergy)
        assertEquals(8, body.restEnergyPerHour)
        assertEquals(15, body.napEnergy)
        assertEquals(8, body.nightSleepEnergyPerHour)
        assertEquals(1, body.coldNightOutsideHealthPerHour)
        val bush = newWorld().nodes.first { it.id == "berry_bush_1" }
        assertEquals("A full 5-berry bush covers 60 hunger, about two days of hunger rise", 60, bush.amount * body.berryHungerDelta)
        assertTrue("A 9-hour night returns less than a full refill", 9 * body.nightSleepEnergyPerHour < 100)
    }

    @Test
    fun everyAppliedVerbAddsAPublicEvent() {
        val start = newWorld().let { it.copy(resident = it.resident.copy(inventory = mapOf("berries" to 1))) }
        for ((tool, args) in listOf(
            "look_around" to emptyArray<Pair<String, String?>>(),
            "rest" to emptyArray(),
            "take" to arrayOf("target" to "berry_bush_1"),
            "eat" to arrayOf("item" to "berries"),
            "walk_to" to arrayOf("target" to "berry_bush_1"),
        )) {
            val before = start.nextEventId
            val res = act(start, tool, *args)
            assertTrue("$tool should apply", res.applied)
            assertEquals("$tool adds one event", before + 1, res.state.nextEventId)
            assertNotNull(res.event)
            assertFalse("Public event has no raw coordinates", Regex("""\(\d+, \d+\)""").containsMatchIn(res.event!!.text))
        }
    }

    @Test
    fun generatorIsDeterministicAndHasHomeShoreWaterAndBrokenBridge() {
        val a = WorldGenerator.terrain(7L)
        val b = WorldGenerator.terrain(7L)
        val c = WorldGenerator.terrain(8L)
        assertEquals(4096, a.length)
        assertEquals(a, b)
        assertTrue("Different seeds should differ", a != c)

        val map = WorldMap(a)
        assertEquals(Terrain.MEADOW, map.terrainAt(WorldGenerator.HOME_X, WorldGenerator.HOME_Y))
        assertEquals(Terrain.BROKEN_BRIDGE, map.terrainAt(50, 32))
        assertEquals(Terrain.BROKEN_BRIDGE, map.terrainAt(54, 32))
        assertTrue("Far side land exists", map.terrainAt(59, 32).walkable)
        assertFalse("Water blocks the crossing", map.isWalkable(51, 31))
        assertTrue("The island has water", a.contains(Terrain.WATER.code))
        assertTrue("The island has shore", a.contains(Terrain.SHORE.code))
        assertTrue("The island has woods", a.contains(Terrain.WOODS.code))

        val world = WorldGenerator.create("test_world", WorldKind.TEST, 7L)
        val ids = world.nodes.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(world.nodes.all { it.amount > 0 })
        assertTrue(world.nodes.none { it.x == WorldGenerator.HOME_X && it.y == WorldGenerator.HOME_Y })
        val starter = world.nodes.filter { maxOf(kotlin.math.abs(it.x - WorldGenerator.HOME_X), kotlin.math.abs(it.y - WorldGenerator.HOME_Y)) <= 1 }
        assertTrue("Starter nodes must be within reach", starter.size >= 4)
        assertEquals(world, WorldGenerator.create("test_world", WorldKind.TEST, 7L))
        assertTrue(world.resident.known.contains(WorldGenerator.HOME_Y * WORLD_SIZE + WorldGenerator.HOME_X))
        assertEquals(1, world.events.size)
        assertEquals("Day 1 begins.", world.events.first().text)
    }

    @Test
    fun snapshotRoundTripKeepsTheStateHashAndJournalsChangeIt() {
        val world = stateAtSlot(6L)
        val journals = listOf(
            JournalEntry("j1", "test_world", "resident_1", 1, 6L, "A calm morning."),
        )
        val json = WorldSnapshot.encode(world)
        val restored = WorldSnapshot.decode(json)
        assertEquals(world, restored)
        assertEquals(WorldSnapshot.stateHash(world, journals), WorldSnapshot.stateHash(restored, journals))
        assertTrue(WorldSnapshot.stateHash(world, journals) != WorldSnapshot.stateHash(world, emptyList()))
        assertTrue(
            WorldSnapshot.stateHash(world, journals) !=
                WorldSnapshot.stateHash(world, listOf(journals.first().copy(text = "A different line."))),
        )
        assertTrue(WorldSnapshot.stateHash(world, journals) != WorldSnapshot.stateHash(world.copy(slot = 7L), journals))
    }

    @Test
    fun seasonalEventTextUsesTheConfiguredPhenomenonName() {
        val transition = findSlot(7L) { s ->
            s > 0L && WorldWeather.weatherFor(7L, s) == Phenomenon.RAIN &&
                WorldWeather.weatherFor(7L, s - 1) != Phenomenon.RAIN
        }
        val renamed = WorldConfig.DEFAULT.withPhenomenonLabel(Phenomenon.RAIN, "falling water")
        val state = stateAtSlot(transition - 1, config = renamed)
        val next = WorldRules.advanceSlot(state).state
        assertTrue(next.events.last().text.contains("falling water"))
        assertFalse("The old word must not leak into the event", next.events.last().text.contains("rain"))
        val plain = WorldRules.advanceSlot(stateAtSlot(transition - 1)).state
        assertTrue(plain.events.last().text.contains("rain"))
        assertEquals(WorldWeather.weatherFor(7L, transition), WorldWeather.weatherFor(7L, transition))
    }

    @Test
    fun markEventsSeenAdvancesOnlyForward() {
        var state = newWorld()
        state = act(state, "check_self").state
        val marked = WorldRules.markEventsSeen(state)
        assertEquals(state.nextEventId - 1, marked.resident.eventsSeen)
        assertEquals(marked, WorldRules.markEventsSeen(marked))
    }
}
