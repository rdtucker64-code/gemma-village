package com.gemmavillage.core.world

import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.prompt.PromptBudget
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.prompt.PromptLimits
import com.gemmavillage.core.prompt.ResidentPrompts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResidentPromptsTest {
    private fun world(seed: Long = 7L, config: WorldConfig = WorldConfig.DEFAULT): WorldState =
        WorldGenerator.create("test_world", WorldKind.TEST, seed, config)

    private fun assertNoClockOrDay(text: String) {
        assertFalse("Clock time leaked: $text", Regex("\\b\\d{1,2}:\\d{2}\\b").containsMatchIn(text))
        assertFalse("Day number leaked: $text", Regex("(?i)\\bDay\\s+\\d+").containsMatchIn(text))
        assertFalse("Slot/turn number leaked: $text", Regex("(?i)\\b(slot|turn)\\s+\\d+").containsMatchIn(text))
        assertFalse("Hour count leaked: $text", Regex("(?i)\\b\\d+\\s+hours?\\b").containsMatchIn(text))
    }

    private fun hist(slot: Long, result: String, action: String = "rest", energy: Int = 80, hunger: Int = 30, health: Int = 90): PromptHistoryEntry =
        PromptHistoryEntry(
            day = WorldClock.dayOf(slot),
            hour = WorldClock.hourOf(slot),
            slot = slot,
            kind = TurnKind.ACTION,
            action = action,
            result = result,
            energy = energy,
            hunger = hunger,
            health = health,
        )

    private fun journal(slot: Long, text: String, place: String = "in a meadow", residentId: String = "resident_1"): JournalEntry =
        JournalEntry(
            id = "j_${residentId}_$slot",
            worldId = "test_world",
            residentId = residentId,
            day = WorldClock.dayOf(slot),
            slot = slot,
            text = text,
            x = if (place == "in a meadow") WorldGenerator.HOME_X else WorldGenerator.HOME_X + 10,
            y = WorldGenerator.HOME_Y,
            place = place,
        )

    @Test
    fun baseActionPromptCarriesRulesMomentEventsAndJournalButNoAmbientPerception() {
        val state = world().copy(resident = world().resident.copy(inventory = mapOf("berries" to 2)))
        val prompt = ResidentPrompts.build(state, emptyList(), TurnKind.ACTION, listOf(hist(0, "You rested a while.")))
        assertTrue(prompt.startsWith("HOW THINGS WORK\n"))
        assertTrue(prompt.contains("NOW\n- You are not in the middle of anything.\n- Last result: You rested a while."))
        assertTrue(prompt.contains("OWN JOURNAL (other residents cannot read this)\n(none)"))
        assertTrue(prompt.endsWith("What do you do?\nCall exactly one tool now."))
        assertFalse("Base prompt carries no place/surroundings", prompt.contains("You are at home"))
        assertFalse("Base prompt carries no visible things", prompt.contains("berry bush"))
        assertFalse("Base prompt carries no sun/light", prompt.contains("The sun"))
        assertFalse("Base prompt carries no weather report", prompt.contains("Weather:"))
        assertFalse("Base prompt carries no inventory list", prompt.contains("You are carrying:"))
        assertFalse("Base prompt carries no body list", prompt.contains("BODY"))
        assertFalse(prompt.contains("WHAT YOU SEE"))
        assertNoClockOrDay(prompt)
        assertFalse(prompt.contains("private", ignoreCase = true))
        assertFalse(prompt.contains("GOAL", ignoreCase = true))
        assertFalse(prompt.contains("PERSONA", ignoreCase = true))
    }

    @Test
    fun infoPerceptionLayerAppearsOnlyWhenPassedForTheActionFollowUp() {
        val state = world()
        val lookResult = WorldRules.apply(state, TurnKind.ACTION, ActionCall("look_around", emptyMap())).resultText
        val base = ResidentPrompts.buildLayered(state, emptyList(), TurnKind.ACTION, emptyList())
        assertEquals(0, base.layerTokens["perception"])
        val followUp = ResidentPrompts.buildLayered(
            state,
            emptyList(),
            TurnKind.ACTION,
            emptyList(),
            perceptionLines = listOf(lookResult),
        )
        assertTrue(followUp.text.contains("WHAT YOU PERCEIVE"))
        assertTrue(followUp.text.contains("Its name is berry_bush_1."))
        assertTrue(followUp.text.contains("The sun is low in the east.") || followUp.text.contains("Grey daylight") || followUp.text.contains("The sun climbs"))
        assertTrue((followUp.layerTokens["perception"] ?: 0) > 0)
        assertTrue(followUp.totalTokens <= PromptBudget.TOTAL_TOKENS)
        assertNoClockOrDay(followUp.text)
    }

    @Test
    fun compressionPromptHasExactQuestionCurrentPerceptionBodyEventsAndNoClock() {
        val base = world()
        val state = base.copy(
            slot = WorldClock.slotOf(1, 15, 0),
            resident = base.resident.copy(
                inventory = mapOf("berries" to 3),
                energy = 65,
                lastCompressionSlot = -1L,
            ),
        )
        val history = listOf(
            hist(0, "You took 2 berries from the berry bush.", action = "take", energy = 80),
            hist(1, "You walked to home.", action = "walk_to", energy = 78),
        )
        val built = ResidentPrompts.buildLayered(state, listOf(journal(0, "An older memory.")), TurnKind.JOURNAL, history)
        assertTrue(built.text.contains("WHAT YOU PERCEIVE"))
        assertTrue(built.text.contains("BODY"))
        assertTrue(built.text.contains("IN YOUR PACK"))
        assertTrue(built.text.contains("You are carrying: 3 berries."))
        assertTrue(built.text.contains("WHERE YOU ARE"))
        assertTrue(built.text.contains("WHAT YOU SEE"))
        assertTrue(built.text.contains("SINCE YOU LAST REMEMBERED"))
        assertTrue(built.text.contains("- You took 2 berries from the berry bush."))
        assertTrue(built.text.contains("SINCE YOU LAST REMEMBERED"))
        assertTrue(built.text.endsWith("What happened, and what do you want to remember?\nCall exactly one tool now."))
        assertEquals("What happened, and what do you want to remember?", ResidentPrompts.JOURNAL_QUESTION)
        assertTrue(built.text.contains("OWN JOURNAL (other residents cannot read this)\n- An older memory."))
        assertNoClockOrDay(built.text)
        assertTrue((built.layerTokens["perception"] ?: 0) > 0)
    }

    @Test
    fun eventsLayerIsOnlySinceLastCompressionAndWholeJournalReplacesItAfterward() {
        val base = world()
        val history = (0L..9L).map { slot ->
            hist(slot, "Action result number $slot.", action = "rest", energy = 90 - slot.toInt(), hunger = 30, health = 90)
        }
        val afterOld = base.copy(slot = 10L, resident = base.resident.copy(lastCompressionSlot = 5L))
        val withEvents = ResidentPrompts.build(afterOld, emptyList(), TurnKind.ACTION, history)
        assertTrue(withEvents.contains("- Action result number 6."))
        assertTrue(withEvents.contains("- Action result number 9."))
        assertFalse("Events before the last compression stay out", withEvents.contains("Action result number 5."))
        assertFalse(withEvents.contains("Action result number 0."))

        val compressed = base.copy(
            slot = 10L,
            resident = base.resident.copy(lastCompressionSlot = 10L, pendingCompression = true),
        )
        val write = WorldRules.apply(
            compressed,
            TurnKind.JOURNAL,
            ActionCall("write_journal", mapOf("entry" to "I remember resting and eating berries.")),
        )
        assertTrue(write.applied)
        val nextPrompt = ResidentPrompts.build(write.state, listOf(write.journalEntry!!), TurnKind.ACTION, history + hist(10, "You rested a while."))
        assertFalse("Detailed operations list is gone after her entry", nextPrompt.contains("SINCE YOU LAST REMEMBERED"))
        assertFalse(nextPrompt.contains("Action result number 6."))
        assertTrue("Her own entry replaces the detailed layer", nextPrompt.contains("- I remember resting and eating berries."))
        assertFalse("Last result stays in NOW", !nextPrompt.contains("Last result: You rested a while."))
        assertNoClockOrDay(nextPrompt)
    }

    @Test
    fun eventsLayerIsCappedAt24TurnsAndUsesNoTimestamps() {
        val base = world()
        val history = (0L until 30L).map { slot ->
            hist(slot, "Result marker $slot.", action = "rest", energy = 90, hunger = 30, health = 90)
        }
        val state = base.copy(slot = 30L, resident = base.resident.copy(lastCompressionSlot = -1L))
        val prompt = ResidentPrompts.build(state, emptyList(), TurnKind.ACTION, history)
        val eventsBlock = prompt.substringAfter("SINCE YOU LAST REMEMBERED").substringBefore("OWN JOURNAL")
        val lines = eventsBlock.lines().filter { it.startsWith("- Result marker") }
        assertTrue("Events layer capped at 24 turns, got ${lines.size}", lines.size <= 24)
        assertTrue(eventsBlock.contains("Result marker 29."))
        assertTrue(eventsBlock.contains("Result marker 6."))
        assertFalse("Oldest turns beyond 24 are dropped whole", eventsBlock.contains("Result marker 5."))
        assertFalse(Regex("\\b\\d{1,2}:\\d{2}\\b").containsMatchIn(eventsBlock))
        assertFalse(Regex("(?i)\\bDay\\s+\\d+").containsMatchIn(eventsBlock))
    }

    @Test
    fun eventsCoverActionsWeatherAndBodyChangesSinceCompression() {
        val base = world()
        val wind = List(40) { slot -> hist(slot.toLong(), "You rested a while.", action = "rest", energy = 90 - slot, hunger = 30 + slot * 3, health = 90) }
        val state = base.copy(slot = 39L, resident = base.resident.copy(lastCompressionSlot = -1L, energy = 40, hunger = 95, health = 90))
        val prompt = ResidentPrompts.build(state, emptyList(), TurnKind.ACTION, wind)
        assertTrue(prompt.contains("SINCE YOU LAST REMEMBERED"))
        assertTrue(prompt.contains("- You rested a while."))
        val weatherChanges = WorldConfig.DEFAULT.phenomena
        val transitionLines = (1L..39L).filter { WorldWeather.weatherFor(7L, it) != WorldWeather.weatherFor(7L, it - 1) }
            .map { "- The weather changed to ${weatherChanges.labelFor(WorldWeather.weatherFor(7L, it))}." }
        for (line in transitionLines) assertTrue("Missing weather change: $line", prompt.contains(line))
        assertTrue("Body changes appear as words", prompt.contains("You feel a little tired.") || prompt.contains("Your limbs feel heavy. Your thoughts slow."))
    }

    @Test
    fun journalRetrievalKeepsNewestAlwaysAndOlderByPlaceThenRecencyChronologicallyWhole() {
        val state = world()
        val recent1 = journal(100, "R1_SHORT")
        val recent2 = journal(101, "R2_SHORT")
        val placeOld = journal(10, "PLACE_OLD_", place = "in a meadow")
        val farNewer = journal(99, "FAR_NEWER_", place = "in the woods")
        val farLong = journal(50, "LONG_FAR_" + "x".repeat(500), place = "in the woods")
        val journals = listOf(farLong, farNewer, placeOld, recent1, recent2)
        val header = "OWN JOURNAL (other residents cannot read this)"
        val budget = PromptBudget.estimate("$header\n- R1_SHORT\n- R2_SHORT\n- PLACE_OLD_")
        val built = ResidentPrompts.buildLayered(state, journals, TurnKind.ACTION, emptyList(), PromptLimits(journalTokens = budget))
        val layer = built.text.substringAfter("OWN JOURNAL").substringBefore("What do you do?")
        assertTrue("Newest entry always kept", layer.contains("- R2_SHORT"))
        assertTrue("Second newest entry always kept", layer.contains("- R1_SHORT"))
        assertTrue("Place-relevant older entry chosen over newer far entry", layer.contains("- PLACE_OLD_"))
        assertFalse("Newer far entry does not beat place relevance", layer.contains("FAR_NEWER_"))
        assertFalse("Long far entry does not fit", layer.contains("LONG_FAR_"))
        val iPlace = layer.indexOf("- PLACE_OLD_")
        val iR1 = layer.indexOf("- R1_SHORT")
        val iR2 = layer.indexOf("- R2_SHORT")
        assertTrue("Chronological oldest to newest output", iPlace >= 0 && iR1 > iPlace && iR2 > iR1)
        for (line in layer.lines().filter { it.startsWith("- ") }) {
            assertTrue("Whole entry only: $line", line in setOf("- R1_SHORT", "- R2_SHORT", "- PLACE_OLD_"))
        }
        assertFalse(layer.contains("Day "))
    }

    @Test
    fun otherResidentsJournalNeverEntersAndNoEngineSummaryAppears() {
        val state = world()
        val journals = listOf(
            journal(10, "MY_PRIVATE_MEMORY"),
            journal(11, "OTHER_RESIDENT_SECRET", residentId = "resident_2"),
        )
        val prompt = ResidentPrompts.build(state, journals, TurnKind.ACTION, emptyList())
        assertTrue(prompt.contains("MY_PRIVATE_MEMORY"))
        assertFalse("Another resident's journal never enters", prompt.contains("OTHER_RESIDENT_SECRET"))
        assertFalse("No privacy claim from everyone", prompt.contains("private from everyone", ignoreCase = true))
        assertFalse("No summary layer", prompt.contains("SUMMARY", ignoreCase = true))
        assertFalse("No importance ranking", prompt.contains("importance", ignoreCase = true))
    }

    @Test
    fun productionBudgetsHoldByLayerAndMandatoryOverflowIsReportedNotDropped() {
        val base = world()
        val history = (0L until 60L).map { slot ->
            hist(slot, "A long action result line that describes walking, taking berries, resting, and watching weather change. ".repeat(2), energy = 90 - (slot % 40).toInt(), hunger = 30 + (slot % 50).toInt(), health = 90)
        }
        val journals = (1..8).map { i -> journal(i.toLong() * 10, "Journal entry $i " + "with many words ".repeat(60)) }
        val state = base.copy(slot = 60L, resident = base.resident.copy(pendingAlerts = listOf("Your limbs feel heavy. Your thoughts slow.")))
        val built = ResidentPrompts.buildLayered(state, journals, TurnKind.ACTION, history)
        assertTrue(built.budgetOverflows.isEmpty())
        assertTrue((built.layerTokens["rules"] ?: 9999) <= PromptBudget.RULES_TOKENS)
        assertTrue((built.layerTokens["moment"] ?: 9999) <= PromptBudget.MOMENT_TOKENS)
        assertTrue((built.layerTokens["events"] ?: 9999) <= PromptBudget.EVENTS_TOKENS)
        assertTrue((built.layerTokens["journal"] ?: 9999) <= PromptBudget.JOURNAL_TOKENS)
        assertEquals(0, built.layerTokens["perception"])
        assertTrue(built.totalTokens <= PromptBudget.TOTAL_TOKENS)

        val tinyRules = ResidentPrompts.buildLayered(state, journals, TurnKind.ACTION, history, PromptLimits(rulesTokens = 1))
        assertTrue(tinyRules.budgetOverflows.any { "rules layer" in it })
        assertTrue("Mandatory rules are kept whole", tinyRules.text.contains("HOW THINGS WORK") && tinyRules.text.contains("Energy drains"))
        val tinyMoment = ResidentPrompts.buildLayered(state, journals, TurnKind.ACTION, history, PromptLimits(momentTokens = 1))
        assertTrue(tinyMoment.budgetOverflows.any { "moment layer" in it })
        assertTrue(tinyMoment.text.contains("Your limbs feel heavy. Your thoughts slow."))

        val tinyTotal = ResidentPrompts.buildLayered(
            state, journals, TurnKind.ACTION, history,
            PromptLimits(totalTokens = 10),
        )
        assertTrue(tinyTotal.budgetOverflows.any { "total prompt" in it })
        assertTrue("Mandatory layers survive total pressure", tinyTotal.text.contains("HOW THINGS WORK") && tinyTotal.text.contains("NOW"))
        assertTrue(tinyTotal.text.contains("Your limbs feel heavy. Your thoughts slow."))

        // A compression prompt with tiny perception budget reports overflow and keeps perception whole.
        val journalTurn = ResidentPrompts.buildLayered(state, journals, TurnKind.JOURNAL, history, PromptLimits(perceptionTokens = 1))
        assertTrue(journalTurn.budgetOverflows.any { "perception layer" in it })
        assertTrue(journalTurn.text.contains("WHAT YOU SEE"))
    }

    @Test
    fun alertsAppearOnlyWhenQueuedAndActivityPlusLastResultAreInMoment() {
        val base = world()
        val resting = WorldRules.apply(base, TurnKind.ACTION, ActionCall("rest", emptyMap())).state
        val withAlert = resting.copy(resident = resting.resident.copy(pendingAlerts = listOf("Rain begins to fall on your skin.")))
        val prompt = ResidentPrompts.build(
            withAlert,
            emptyList(),
            TurnKind.ACTION,
            listOf(hist(0, "You took 2 berries.", action = "take", energy = 90)),
        )
        assertTrue(prompt.contains("NOW"))
        assertTrue(prompt.contains("- Rain begins to fall on your skin."))
        assertTrue(prompt.contains("You are resting. Any other action ends the rest."))
        assertTrue(prompt.contains("- Last result: You took 2 berries."))
        val noAlert = ResidentPrompts.build(resting, emptyList(), TurnKind.ACTION, emptyList())
        assertFalse(noAlert.contains("Rain begins"))
        assertFalse(noAlert.contains("Alert"))
    }

    @Test
    fun rulesContainNoClockSleepScheduleOrSeedGoals() {
        val prompts = listOf(
            ResidentPrompts.build(world(), emptyList(), TurnKind.ACTION, emptyList()),
            ResidentPrompts.build(world(), emptyList(), TurnKind.JOURNAL, emptyList()),
        )
        val banned = listOf(
            "21:00", "06:00", "o'clock", "midnight", "goal", "goals", "should", "ought", "must",
            "survive", "stay alive", "plan", "suggest", "remember to", "private from everyone",
            "Day 1", "hour", "turn 1",
        )
        for (prompt in prompts) {
            for (word in banned) {
                val hit = Regex("(?i)(?<![a-z])${Regex.escape(word)}(?![a-z])").containsMatchIn(prompt)
                assertFalse("Rules use banned wording \"$word\": $prompt", hit)
            }
            assertNoClockOrDay(prompt)
        }
    }

    @Test
    fun worldEnvelopeAndWeatherLabelRenameStillChangeWordsOnlyInPrompt() {
        val renamed = WorldConfig.DEFAULT.withPhenomenonLabel(Phenomenon.RAIN, "falling water")
        val rainStart = (1L until WorldClock.TURNS_PER_DAY * 60L).first {
            WorldWeather.weatherFor(7L, it) == Phenomenon.RAIN && WorldWeather.weatherFor(7L, it - 1) != Phenomenon.RAIN
        }
        val plain = world().copy(slot = rainStart, resident = world().resident.copy(lastCompressionSlot = rainStart - 2))
        val renamedState = world(config = renamed).copy(slot = rainStart, resident = world(config = renamed).resident.copy(lastCompressionSlot = rainStart - 2))
        val history = listOf(hist(rainStart - 1, "A quiet moment."))
        val plainPrompt = ResidentPrompts.build(plain, emptyList(), TurnKind.ACTION, history)
        val renamedPrompt = ResidentPrompts.build(renamedState, emptyList(), TurnKind.ACTION, history)
        assertTrue(plainPrompt.contains("The weather changed to rain."))
        assertTrue(renamedPrompt.contains("The weather changed to falling water."))
        assertFalse(renamedPrompt.contains("The weather changed to rain."))
    }
}
