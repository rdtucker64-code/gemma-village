package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WeatherConfig
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.prompt.ResidentPrompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldWeatherTest {
    private fun world(config: WorldConfig = WorldConfig.DEFAULT): WorldState =
        WorldGenerator.create("test_world", WorldKind.TEST, 7L, config)

    private fun sequence(seed: Long, days: Int = 60): List<Phenomenon> =
        (0L until days * WorldClock.TURNS_PER_DAY).map { WorldWeather.weatherFor(seed, it) }

    private fun dailyPattern(seed: Long, day: Int): List<Phenomenon> =
        (0 until 24).map { hour -> WorldWeather.weatherFor(seed, day, hour) }

    private fun firstRainSlot(seed: Long): Long =
        (0L until WorldClock.TURNS_PER_DAY * 120L).first { WorldWeather.weatherFor(seed, it) == Phenomenon.RAIN }

    private fun step(state: WorldState): WorldState =
        WorldRules.advanceActionTime(state.copy(resident = state.resident.copy(energy = 1000))).state

    @Test
    fun sameSeedDayAndHourGiveSameWeatherAndDifferentSeedsDiverge() {
        for (slot in listOf(0L, 7L, 73L, 155L, 480L, 9600L)) {
            val day = WorldClock.dayOf(slot)
            val hour = WorldClock.hourOf(slot)
            assertEquals(WorldWeather.weatherFor(7L, day, hour), WorldWeather.weatherFor(7L, slot))
            assertEquals(WorldWeather.weatherFor(7L, slot), WorldWeather.weatherFor(7L, slot))
        }
        val a = sequence(7L)
        val b = sequence(7L)
        assertEquals("Replay with the same seed is identical", a, b)
        val c = sequence(8L)
        val d = sequence(99L)
        assertNotEquals("Different seeds must diverge", a, c)
        assertNotEquals(a, d)
        assertNotEquals(c, d)
        assertTrue(
            "Different seeds differ often",
            a.zip(c).count { (x, y) -> x != y } > a.size / 4,
        )
    }

    @Test
    fun sixtyDaysVaryAndDistributionIsSane() {
        val seq = sequence(7L, 60)
        val patterns = (1..60).map { dailyPattern(7L, it) }
        assertTrue("Not the same daily pattern repeated", patterns.toSet().size > 10)
        val counts = seq.groupingBy { it }.eachCount()
        val total = seq.size.toDouble()
        fun fraction(p: Phenomenon) = (counts[p] ?: 0) / total
        assertTrue("Not permanent clear", fraction(Phenomenon.CLEAR) < 0.75)
        assertTrue("Not permanent rain", fraction(Phenomenon.RAIN) < 0.5)
        assertTrue("Some clear weather exists", fraction(Phenomenon.CLEAR) > 0.10)
        assertTrue("Some rain exists", fraction(Phenomenon.RAIN) > 0.02)
        assertTrue("Cold nights exist", fraction(Phenomenon.COLD_NIGHT) > 0.02)
        assertTrue("Varied phenomena", counts.size >= 4)
        val changes = (1 until seq.size).count { seq[it] != seq[it - 1] }
        assertTrue("Weather changes over 60 days", changes > 60)
        for (slot in 0L until 60L * WorldClock.TURNS_PER_DAY) {
            val hour = WorldClock.hourOf(slot)
            val weather = WorldWeather.weatherFor(7L, slot)
            if (hour in 22..23 || hour in 0..5) {
                assertTrue("Night hour got day-only phenomenon $weather at $slot", weather != Phenomenon.WARM_DAY)
            } else {
                assertTrue("Day hour got night-only phenomenon $weather at $slot", weather != Phenomenon.COLD_NIGHT)
            }
        }
    }

    @Test
    fun weatherConfigAndVersionAreRecordedInTheWorldRecordWithoutMigratingOldOnes() {
        val state = world()
        assertEquals(WeatherConfig.MODEL, state.config.weather.model)
        assertEquals(WeatherConfig.SCHEMA_VERSION, state.config.weather.schemaVersion)
        assertEquals(WeatherConfig.BLOCK_HOURS, state.config.weather.blockHours)
        assertTrue(WorldWeather.configSummary(state.config.weather).contains("model seeded-weather-v1"))
        assertTrue(WorldWeather.configSummary().contains("version 1"))

        val json = WorldSnapshot.encode(state)
        val restored = WorldSnapshot.decode(json)
        assertEquals(state.config.weather, restored.config.weather)

        // Old snapshot without weather still decodes to the default version; never rewritten.
        val oldJson = json.replace(Regex(",\"weather\":\\{[^}]*\\}"), "")
        assertNotEquals(json, oldJson)
        assertFalse(oldJson.contains("\"weather\":"))
        val oldDecoded = WorldSnapshot.decode(oldJson)
        assertEquals(WeatherConfig.CURRENT, oldDecoded.config.weather)
        assertEquals(state, oldDecoded)
        assertEquals(json, WorldSnapshot.encode(oldDecoded))
    }

    @Test
    fun renamingALabelChangesWordsOnlyNotTimingOrBodyEffects() {
        val renamedConfig = WorldConfig.DEFAULT.withPhenomenonLabel(Phenomenon.RAIN, "falling water")
        val rainSlot = firstRainSlot(7L)
        val plainBase = world().withNearbyBush()
        val renamedBase = world(renamedConfig).withNearbyBush()
        val plainState = plainBase.copy(
            slot = rainSlot,
            resident = plainBase.resident.copy(energy = 80, perception = PerceptionMemory(rainSlot, listOf(
                PerceivedNode("berry_bush_1", NodeKind.BERRY_BUSH, WorldGenerator.HOME_X + 1, WorldGenerator.HOME_Y, 5, true),
            ))),
        )
        val renamedState = renamedBase.copy(
            slot = rainSlot,
            resident = renamedBase.resident.copy(energy = 80, perception = PerceptionMemory(rainSlot, listOf(
                PerceivedNode("berry_bush_1", NodeKind.BERRY_BUSH, WorldGenerator.HOME_X + 1, WorldGenerator.HOME_Y, 5, true),
            ))),
        )

        for (slot in 0L until 10L * WorldClock.TURNS_PER_DAY) {
            assertEquals(
                WorldWeather.weatherFor(plainState.seed, slot),
                WorldWeather.weatherFor(renamedState.seed, slot),
            )
        }
        assertEquals("rain", PlaceText.weatherLabel(plainState))
        assertEquals("falling water", PlaceText.weatherLabel(renamedState))
        assertFalse(PlaceText.weatherLabel(renamedState).contains("rain"))
        val plainOpen = plainState.copy(resident = plainState.resident.copy(x = WorldGenerator.HOME_X + 1))
        val renamedOpen = renamedState.copy(resident = renamedState.resident.copy(x = WorldGenerator.HOME_X + 1))
        assertTrue(BodySensations.weatherLines(renamedOpen).any { it.contains("You feel falling water on your skin.") })
        assertTrue(BodySensations.weatherLines(plainOpen).any { it.contains("You feel rain on your skin.") })

        val plainWalk = WorldRules.apply(plainState, TurnKind.ACTION, ActionCall("walk_to", mapOf("target" to "berry_bush_1")))
        val renamedWalk = WorldRules.apply(renamedState, TurnKind.ACTION, ActionCall("walk_to", mapOf("target" to "berry_bush_1")))
        assertTrue(plainWalk.applied)
        assertTrue(renamedWalk.applied)
        assertEquals(plainWalk.state.resident.energy, renamedWalk.state.resident.energy)
        assertEquals(plainWalk.state.resident.x, renamedWalk.state.resident.x)
        val plainTake = WorldRules.apply(plainState, TurnKind.ACTION, ActionCall("take", mapOf("target" to "berry_bush_1")))
        val renamedTake = WorldRules.apply(renamedState, TurnKind.ACTION, ActionCall("take", mapOf("target" to "berry_bush_1")))
        assertTrue(plainTake.applied)
        assertTrue(renamedTake.applied)
        assertEquals(plainTake.state.resident.energy, renamedTake.state.resident.energy)
        assertEquals(plainTake.state.resident.inventory, renamedTake.state.resident.inventory)

        val transition = (1L until WorldClock.TURNS_PER_DAY * 120L).first { slot ->
            WorldWeather.weatherFor(7L, slot) == Phenomenon.RAIN &&
                WorldWeather.weatherFor(7L, slot - 1) != Phenomenon.RAIN
        }
        val plainAt = stateAt(WorldConfig.DEFAULT, transition)
        val renamedAt = stateAt(renamedConfig, transition)
        val plainSummary = ResidentPrompts.perceptionSummary(plainAt)
        val renamedSummary = ResidentPrompts.perceptionSummary(renamedAt)
        assertEquals(plainSummary.replace("Weather: rain", "Weather: falling water"), renamedSummary)
        assertTrue(renamedSummary.contains("Weather: falling water"))
        val plainBefore = stateAt(WorldConfig.DEFAULT, transition - 1)
        val renamedBefore = stateAt(renamedConfig, transition - 1)
        assertTrue(step(plainBefore).events.any { it.slot == transition && it.text == "The weather changes to rain." })
        assertTrue(step(renamedBefore).events.any { it.slot == transition && it.text == "The weather changes to falling water." })
    }

    @Test
    fun weatherChangeEventsFireExactlyWhenSeededWeatherChanges() {
        var state = world().copy(resident = world().resident.copy(energy = 1000))
        val actual = ArrayList<Pair<Long, String>>()
        val expected = ArrayList<Pair<Long, String>>()
        for (reply in 1..WorldClock.TURNS_PER_DAY * 3) {
            val previousSlot = state.slot
            state = WorldRules.advanceActionTime(state).state
            val slotEvents = state.events
                .filter { it.slot == state.slot && it.text.startsWith("The weather changes to ") }
            val seasons = state.config.generation.seasons
            val before = WorldWeather.weatherFor(7L, previousSlot, seasons = seasons)
            val after = WorldWeather.weatherFor(7L, state.slot, seasons = seasons)
            if (after != before) {
                expected += state.slot to "The weather changes to ${WorldConfig.DEFAULT.phenomena.labelFor(after)}."
                assertEquals("Exactly one weather-change event at slot ${state.slot}", 1, slotEvents.size)
                actual += state.slot to slotEvents.single().text
            } else {
                assertEquals("No weather-change event at slot ${state.slot}", 0, slotEvents.size)
            }
        }
        assertEquals(expected, actual)
        assertTrue("Weather changed over three days", actual.size >= 2)
    }

    private fun stateAt(config: WorldConfig, slot: Long): WorldState {
        var state = world(config).copy(resident = world(config).resident.copy(energy = 1000))
        while (state.slot < slot) state = WorldRules.advanceActionTime(state).state
        return state
    }
}
