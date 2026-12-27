package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.BodyRuleToggles
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.prompt.PromptBudget
import com.gemmavillage.core.prompt.PromptComposer
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.prompt.PromptLimits
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.V1Tools
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResidentPromptsTest {
    private fun world(
        config: WorldConfig = WorldConfig.DEFAULT,
        body: BodyRuleConfig = BodyRuleConfig(),
    ): WorldState = WorldGenerator.create("test_world", WorldKind.TEST, 7L, config, body)

    private val prescriptive = listOf(
        "should", "ought", "you must", "you need", "make sure", "recommend",
        "suggest", "it is best", "better to", "good idea", "remember to", "don't forget",
    )

    private val coordPair = Regex("""\(\d+, \d+\)""")

    private val bannedGameWords = listOf(
        "simulation", "simulate", "game", "player", "user", "observer", "assistant",
        "system", "prompt", "score", "reward", "turn", "round", "tool", "AI",
    )

    private fun schemaNames(kind: TurnKind, state: WorldState = world()): Set<String> =
        V1Tools.schemaJsonFor(state, kind).map { json ->
            Json.parseToJsonElement(json).jsonObject.getValue("name").jsonPrimitive.content
        }.toSet()

    private fun bodyOf(prompt: String): String =
        prompt.substringAfter("\n").substringBefore("OWN JOURNAL (other residents cannot read this)")

    @Test
    fun toolCatalogMatchesTheV1TableAndWalkTakesTargetNotCoordinates() {
        val expected = listOf(
            "look_around", "check_self", "check_inventory", "walk_to", "take", "eat", "rest", "sleep",
            "write_journal", "examine", "read", "make_camp", "mark_place", "choose_name", "place",
            "put_in_ground", "combine", "talk_to", "leave_note", "give", "invite", "decline",
            "share_journal", "write_book", "name_animal", "compose",
        )
        assertEquals(expected, V1Tools.ALL.map { it.name })
        assertEquals(9, V1Tools.PHASE_1_LIVE_VERBS.size)
        assertEquals(setOf("look_around", "rest", "sleep"), V1Tools.PHASE_1_ALWAYS_OFFERED_ACTION_VERBS)
        assertEquals(
            setOf("look_around", "rest", "sleep", "walk_to", "take", "eat"),
            V1Tools.PHASE_1_OFFERED_ACTION_VERBS,
        )
        assertEquals(setOf("write_journal"), V1Tools.offeredIn(world(), TurnKind.JOURNAL))
        val walk = V1Tools.BY_NAME.getValue("walk_to")
        assertEquals(listOf("target"), walk.params.map { it.name })
        val walkSchema = V1Tools.schemaJson(walk)
        assertTrue(walkSchema.contains("\"target\""))
        assertFalse("walk_to no longer takes x or y", walkSchema.contains("\"x\""))
        assertFalse(walkSchema.contains("\"y\""))
        for (banned in V1Tools.EXCLUDED) {
            assertFalse("Banned verb $banned must not exist", banned in V1Tools.NAMES)
        }
        // At home with starter nodes in reach and an empty pack: take and walk_to are offered, eat is not.
        val offeredAction = setOf("look_around", "rest", "sleep", "walk_to", "take")
        assertEquals(offeredAction, schemaNames(TurnKind.ACTION))
        assertEquals(setOf("write_journal"), schemaNames(TurnKind.JOURNAL))
    }

    @Test
    fun onlyOfferedToolsAppearAndIdsOnlyNameArguments() {
        val distinctiveInactive = listOf(
            "look_around", "check_self", "check_inventory", "write_journal", "examine", "make_camp",
            "mark_place", "choose_name", "put_in_ground", "combine", "talk_to", "leave_note", "give",
            "invite", "decline", "share_journal", "write_book", "name_animal", "compose",
        )
        for (kind in listOf(TurnKind.ACTION, TurnKind.JOURNAL)) {
            val prompt = ResidentPrompts.build(world(), emptyList(), kind)
            val offered = V1Tools.offeredIn(world(), kind)
            assertFalse("Prompt must not have a TOOLS section", prompt.lines().any { it == "TOOLS" })
            assertFalse("Prompt must not contain tool usage lines", prompt.lines().any { it.contains("=<") })
            for (name in V1Tools.NAMES - offered) {
                assertFalse(
                    "Inactive verb $name must not be listed as a tool",
                    prompt.lines().any { it.startsWith("- $name ") || it.startsWith("- $name:") },
                )
            }
            for (name in distinctiveInactive) {
                if (name in offered) continue
                assertFalse(
                    "Inactive verb $name must not appear in the ${kind.name} prompt",
                    Regex("\\b$name\\b").containsMatchIn(prompt),
                )
            }
        }
        val actionPrompt = ResidentPrompts.build(world(), emptyList(), TurnKind.ACTION)
        assertFalse("write_journal is not offered in an action turn", Regex("\\bwrite_journal\\b").containsMatchIn(actionPrompt))
        val journalPrompt = ResidentPrompts.build(world(), emptyList(), TurnKind.JOURNAL)
        for (name in listOf("walk_to", "take", "eat", "rest", "sleep", "look_around")) {
            assertFalse("$name is not offered in the journal turn", Regex("\\b$name\\b").containsMatchIn(journalPrompt))
        }
    }

    @Test
    fun actionPromptUsesLayeredSectionsAndTheExactQuestionAndCallEnding() {
        val state = world()
        val prompt = ResidentPrompts.build(state, emptyList(), TurnKind.ACTION)
        val headers = listOf(
            "HOW THINGS WORK", "BODY", "IN YOUR PACK", "WHERE YOU ARE", "WHAT YOU SEE",
            ResidentPrompts.JOURNAL_HEADER,
        )
        val positions = headers.map { header ->
            val index = prompt.lines().indexOf(header)
            assertTrue("Missing header: $header", index >= 0)
            index
        }
        assertEquals("Headers stay in layer order", positions.sorted(), positions)
        assertTrue(prompt.startsWith("HOW THINGS WORK\n"))
        assertTrue(prompt.contains("\nWhat do you do?\nCall exactly one tool now."))
        assertEquals(1, prompt.lines().count { it == "What do you do?" })
        assertEquals(1, prompt.lines().count { it == "Call exactly one tool now." })
        assertEquals("What do you do?", ResidentPrompts.ACTION_QUESTION)
        assertTrue(prompt.contains("Home is a dry shelter. Sleeping at home keeps out the cold night. Sleeping outside on a cold night hurts your health, never below 25."))
        assertTrue(prompt.contains("A sleep from 21:00 on lasts until 06:00. The journal is written when night sleep begins."))
        assertTrue(prompt.contains("Other residents cannot read your journal. You can read only your own journal."))
        assertFalse("No LAST FEW HOURS layer when no history exists", prompt.contains("LAST FEW HOURS"))
        assertFalse("No EARLIER TODAY layer when no history exists", prompt.contains("EARLIER TODAY"))

        // No game, simulation, or user framing outside the runtime call line.
        val bodyLines = prompt.lines().filterNot { it == "Call exactly one tool now." }.joinToString("\n")
        for (word in bannedGameWords) {
            assertFalse(
                "Resident text must not use framing word \"$word\"",
                Regex("\\b${Regex.escape(word)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(bodyLines),
            )
        }
        assertFalse(Regex("\\bworld\\b", RegexOption.IGNORE_CASE).containsMatchIn(bodyLines))
    }

    @Test
    fun bodyIsSensationNotNumbers() {
        val state = world()
        val prompt = ResidentPrompts.build(state, emptyList(), TurnKind.ACTION)
        assertFalse("Resident prompt has no Energy numbers", prompt.contains("Energy:"))
        assertFalse("Resident prompt has no Hunger numbers", prompt.contains("Hunger:"))
        assertFalse("Resident prompt has no Health numbers", prompt.contains("Health:"))
        assertFalse("Resident prompt has no /100 stats", prompt.contains("/100"))
        assertTrue(prompt.contains("You feel strong and rested."))
        assertTrue(prompt.contains("Your stomach feels hollow."))
        assertTrue(prompt.contains("You feel well."))
        val hungry = state.copy(resident = state.resident.copy(hunger = 90, energy = 5, health = 40))
        val hungryPrompt = ResidentPrompts.build(hungry, emptyList(), TurnKind.ACTION)
        assertTrue(hungryPrompt.contains("Your limbs feel very heavy."))
        assertTrue(hungryPrompt.contains("Your stomach aches with hunger."))
        assertTrue(hungryPrompt.contains("You ache and feel worn."))
        assertFalse(hungryPrompt.contains("/100"))
        // Numbers remain in the observer helpers.
        assertTrue(ResidentPrompts.bodyStatsLine(hungry).contains("Energy 5/100 | Hunger 90/100 | Health 40/100"))
    }

    @Test
    fun perceptionShowsPlacePlainThingsAndCarriedInventory() {
        val state = world()
        val prompt = ResidentPrompts.build(state, emptyList(), TurnKind.ACTION)
        val weatherLabel = state.config.phenomena.labelFor(WorldWeather.weatherAt(state))
        assertTrue(prompt.contains("Day 1, 06:00 (morning). Weather: $weatherLabel."))
        assertTrue(prompt.contains("You are at home, a dry shelter in a meadow."))
        assertTrue(prompt.contains("A berry bush is at your feet, with 5 berries. Its name is berry_bush_1."))
        assertTrue(prompt.contains("A wood pile is at your feet, with 5 pieces of wood. Its name is wood_pile_1."))
        assertTrue(prompt.contains("You are carrying: nothing."))
        assertFalse("Resident prompt has no raw coordinates", coordPair.containsMatchIn(prompt))
        assertFalse("Perception uses no tile counts", Regex("\\btiles?\\b", RegexOption.IGNORE_CASE).containsMatchIn(prompt))
        assertFalse("Perception does not list ids as separate lines", prompt.lines().any { it.startsWith("- berry_bush_1") })

        val carrying = state.copy(resident = state.resident.copy(inventory = mapOf("berries" to 2, "wood" to 1)))
        assertTrue(ResidentPrompts.build(carrying, emptyList(), TurnKind.ACTION).contains("You are carrying: 2 berries, 1 piece of wood."))
        assertTrue(WorldRules.describeInventory(carrying).contains("You are carrying: 2 berries, 1 piece of wood."))
        assertTrue(WorldRules.inventorySummary(carrying).contains("2 berries"))
    }

    @Test
    fun senseOfPlaceGivesDirectionDistanceAndNearbyLandmarks() {
        val base = world()
        val east = base.copy(resident = base.resident.copy(x = base.resident.x + 6, y = base.resident.y))
        val map = WorldRules.mapOf(east)
        val where = PlaceText.whereYouAre(east, map)
        assertTrue(where.first().contains("a short walk east of home"))
        assertTrue(where.first().contains(PlaceText.terrainPhrase(map.terrainAt(east.resident.x, east.resident.y))))
        val nearbyHome = base.copy(resident = base.resident.copy(x = base.resident.x + 1))
        assertTrue(PlaceText.whereYouAre(nearbyHome, map).first().contains("just east of home"))
        assertEquals("north", PlaceText.directionWord(0, -3))
        assertEquals("south-east", PlaceText.directionWord(3, 4))
        assertEquals("west", PlaceText.directionWord(-5, 0))

        // Find a meadow tile with woods inside sight range and check the landmark sentence.
        var found: TilePos? = null
        outer@ for (y in 24..40) {
            for (x in 20..36) {
                if (WorldRules.mapOf(base).terrainAt(x, y) != Terrain.MEADOW) continue
                val candidate = base.copy(resident = base.resident.copy(x = x, y = y))
                val lines = PlaceText.whereYouAre(candidate, WorldRules.mapOf(candidate))
                if (lines.any { it.startsWith("Woods begin to the ") }) {
                    found = TilePos(x, y)
                    break@outer
                }
            }
        }
        if (found != null) {
            val candidate = base.copy(resident = base.resident.copy(x = found.x, y = found.y))
            assertTrue(PlaceText.whereYouAre(candidate, WorldRules.mapOf(candidate)).any { it.startsWith("Woods begin to the ") })
        }
    }

    @Test
    fun historyMakesRecentHoursAndTodaysEventsWithWeatherAndBodyChanges() {
        val state = world().copy(slot = 16L, resident = world().resident.copy(hunger = 60, energy = 30))
        val history = listOf(
            PromptHistoryEntry(1, 6, 0L, TurnKind.ACTION, "take", "You took 2 berries from the berry bush. 3 berries remain.", 78, 30, 90),
            PromptHistoryEntry(1, 7, 1L, TurnKind.ACTION, "eat", "You ate the berries. Your stomach feels settled.", 78, 18, 91),
            PromptHistoryEntry(1, 8, 2L, TurnKind.ACTION, "rest", "You rest for the hour. Your limbs feel heavy.", 86, 20, 91),
            PromptHistoryEntry(1, 12, 6L, TurnKind.ACTION, "walk_to", "You walked to the berry bush. You feel a little tired.", 60, 30, 91),
            PromptHistoryEntry(1, 15, 9L, TurnKind.ACTION, "rest", "You rest for the hour. Your limbs feel heavy.", 50, 40, 91),
            PromptHistoryEntry(1, 20, 14L, TurnKind.ACTION, "rest", "You rest for the hour. Your limbs feel heavy.", 40, 50, 91),
        )
        val built = ResidentPrompts.buildLayered(state, emptyList(), TurnKind.ACTION, history)
        val prompt = built.text
        val recent = prompt.substringAfter("LAST FEW HOURS\n").substringBefore("\nEARLIER TODAY")
        assertTrue(recent.contains("- 12:00 You walked to the berry bush."))
        assertTrue(recent.contains("- 15:00 You rest for the hour."))
        assertTrue(recent.contains("- 20:00 You rest for the hour."))
        assertFalse("Older than the last four hours are not in the detail layer", recent.contains("- 06:00"))

        val today = prompt.substringAfter("EARLIER TODAY\n").substringBefore("\nOWN JOURNAL")
        assertTrue(today.contains("- 06:00 The day began."))
        assertTrue(today.contains("You took 2 berries from the berry bush."))
        val expectedWeatherLines = (1L..state.slot)
            .filter { WorldWeather.weatherFor(state.seed, it) != WorldWeather.weatherFor(state.seed, it - 1) }
            .map { slot ->
                val hour = String.format(java.util.Locale.US, "%02d:00", WorldClock.hourOf(slot))
                val label = state.config.phenomena.labelFor(WorldWeather.weatherFor(state.seed, slot))
                "- $hour The weather changed to $label."
            }
        assertTrue("Seeded weather changes appear today", expectedWeatherLines.isNotEmpty())
        for (line in expectedWeatherLines) assertTrue("Missing weather change $line", today.contains(line))
        assertTrue("Body changes appear as sensation lines", today.contains("Your stomach feels empty."))
        assertTrue(today.contains("Your limbs feel heavy."))
        assertFalse(today.contains("/100"))
        assertFalse(today.contains("(29, 32)"))

        // The journal prompt carries the day's events too, not only current perception.
        val journal = ResidentPrompts.buildLayered(state, emptyList(), TurnKind.JOURNAL, history)
        assertTrue(journal.text.contains("EARLIER TODAY"))
        assertTrue(journal.text.contains("You took 2 berries from the berry bush."))
        for (line in expectedWeatherLines) assertTrue("Missing weather change in journal prompt $line", journal.text.contains(line))
        assertTrue(journal.text.endsWith("\nWhat happened today, and what do you want to remember?\nCall exactly one tool now."))
        assertEquals("What happened today, and what do you want to remember?", PromptComposer.EVENING_QUESTION)
        assertFalse("Journal turn has no walk or action offers", journal.text.contains("WALK TARGETS"))
    }

    @Test
    fun journalLayerIsChronologicalDropsOldestFirstAndKeepsWholeEntriesOnly() {
        val state = world().copy(slot = 100L, resident = world().resident.copy(x = 28, y = 32))
        val entries = ArrayList<JournalEntry>()
        entries += JournalEntry("near", "test_world", "resident_1", 1, 1L, "OLDEST_MARKER " + "n".repeat(70), x = 28, y = 32)
        for (i in 0 until 40) {
            val slot = 2L + i
            entries += JournalEntry(
                "far$i", "test_world", "resident_1", 1 + (slot / 24L).toInt(), slot,
                "FAR_MARKER_$i " + "f".repeat(70), x = 60, y = 5,
            )
        }
        entries += JournalEntry("recent1", "test_world", "resident_1", 4, 96L, "RECENT_MARKER_ONE " + "a".repeat(60), x = 60, y = 5)
        entries += JournalEntry("recent2", "test_world", "resident_1", 4, 99L, "RECENT_MARKER_TWO " + "b".repeat(60), x = 60, y = 5)
        entries += JournalEntry("other", "test_world", "resident_2", 4, 99L, "OTHER_RESIDENT_SECRET")

        val built = ResidentPrompts.buildLayered(state, entries, TurnKind.ACTION)
        val layer = built.text.substringAfter("OWN JOURNAL (other residents cannot read this)\n").substringBefore("\n\nWhat do you do?")
        assertTrue("Newest entry kept whole", layer.contains("RECENT_MARKER_TWO " + "b".repeat(60)))
        assertTrue("Second newest entry kept whole", layer.contains("RECENT_MARKER_ONE " + "a".repeat(60)))
        assertTrue("A whole older entry fits and is kept", layer.contains("FAR_MARKER_39 " + "f".repeat(70)))
        assertFalse("The oldest entry is shed first", layer.contains("OLDEST_MARKER"))
        assertFalse("Older entries beyond the cap are shed whole", layer.contains("FAR_MARKER_0 "))
        assertFalse("Another resident's journal never enters the prompt", layer.contains("OTHER_RESIDENT_SECRET"))
        val farOrder = Regex("FAR_MARKER_(\\d+)").findAll(layer).map { it.value.removePrefix("FAR_MARKER_").toInt() }.toList()
        assertTrue("Older kept entries stay chronological", farOrder.size >= 2 && farOrder.zipWithNext().all { (a, b) -> a < b })
        val oneIndex = layer.indexOf("RECENT_MARKER_ONE")
        val twoIndex = layer.indexOf("RECENT_MARKER_TWO")
        assertTrue("Kept journal entries are chronological oldest to newest", farOrder.isNotEmpty() && oneIndex > layer.indexOf("FAR_MARKER_${farOrder.last()}") && twoIndex > oneIndex)
        for (line in layer.lines().filter { it.startsWith("- Day ") }) {
            assertTrue(
                "Every journal line is a whole entry: $line",
                line.contains("f".repeat(70)) || line.contains("a".repeat(60)) || line.contains("b".repeat(60)),
            )
        }
        assertTrue(
            "Journal layer respects its token cap: ${built.layerTokens["journal"]}",
            (built.layerTokens["journal"] ?: 0) <= PromptBudget.JOURNAL_TOKENS,
        )
        assertTrue("Normal limits never overflow", built.budgetOverflows.isEmpty())
    }

    @Test
    fun everyLayerRespectsItsHardTokenCap() {
        val state = world().copy(slot = 40L)
        val longHistory = (0 until 40).map { i ->
            PromptHistoryEntry(
                day = 1, hour = (6 + i) % 24, slot = i.toLong(), kind = TurnKind.ACTION,
                action = "rest",
                result = "You rest for the hour. " + "x".repeat(500),
                energy = 80, hunger = 30, health = 90,
            )
        }
        val journals = (1..8).map { i ->
            JournalEntry("j$i", "test_world", "resident_1", i, i * 20L, "ENTRY_$i " + "j".repeat(1500))
        }
        val built = ResidentPrompts.buildLayered(state, journals, TurnKind.ACTION, longHistory)
        val tokens = built.layerTokens
        assertTrue((tokens["rules"] ?: 9999) <= PromptBudget.RULES_TOKENS)
        assertTrue((tokens["body"] ?: 9999) <= PromptBudget.BODY_TOKENS)
        assertTrue((tokens["recent"] ?: 9999) <= PromptBudget.RECENT_TOKENS)
        assertTrue((tokens["today"] ?: 9999) <= PromptBudget.TODAY_TOKENS)
        assertTrue((tokens["journal"] ?: 9999) <= PromptBudget.JOURNAL_TOKENS)
        assertTrue(tokens.values.all { it > 0 })
        assertTrue("Total stays bounded: ${built.totalTokens}", built.totalTokens <= PromptBudget.TOTAL_TOKENS)
        assertTrue("Mandatory layers fit and nothing overflows", built.budgetOverflows.isEmpty())
        assertTrue(built.version.contains("phase1-layered"))
        assertTrue(built.text.contains("OWN JOURNAL (other residents cannot read this)"))
        assertTrue(built.text.endsWith("\nWhat do you do?\nCall exactly one tool now."))
    }

    @Test
    fun journalWordingAndQuestionsStayNeutralAndPrivateFromOtherResidentsOnly() {
        val state = world()
        for (kind in listOf(TurnKind.ACTION, TurnKind.JOURNAL)) {
            val prompt = ResidentPrompts.build(state, emptyList(), kind)
            assertTrue(prompt.contains("OWN JOURNAL (other residents cannot read this)"))
            for (bad in listOf("private from everyone", "private from all", "unread", "no one can read", "only you can read", "secret")) {
                assertFalse("Prompt must not say \"$bad\"", prompt.contains(bad, ignoreCase = true))
            }
        }
        val journal = ResidentPrompts.build(state, emptyList(), TurnKind.JOURNAL)
        for (banned in listOf("learn", "goal", "goals", "plan tomorrow", "want to achieve", "wish")) {
            assertFalse("Journal prompt must stay neutral (found $banned)", journal.contains(banned, ignoreCase = true))
        }
        for (tool in V1Tools.ALL) {
            for (bad in listOf("private from everyone", "unread", "only you can read", "no one can read")) {
                assertFalse("${tool.name} description must not say \"$bad\"", tool.description.contains(bad, ignoreCase = true))
            }
        }
    }

    @Test
    fun templatesNeverGiveAdviceOrGoals() {
        val state = world().copy(resident = world().resident.copy(inventory = mapOf("berries" to 2, "wood" to 1)))
        val texts = ArrayList<String>()
        texts += ResidentPrompts.build(state, emptyList(), TurnKind.ACTION)
        texts += ResidentPrompts.build(state, emptyList(), TurnKind.JOURNAL)
        texts += WorldRules.describeLookAround(state)
        texts += WorldRules.describeSelf(state)
        texts += WorldRules.describeInventory(state)
        for (tool in listOf("look_around", "check_self", "check_inventory")) {
            texts += WorldRules.apply(state, TurnKind.ACTION, ActionCall(tool, emptyMap())).resultText
        }
        texts += WorldRules.apply(state, TurnKind.ACTION, ActionCall("eat", mapOf("item" to "wood"))).resultText
        texts += WorldRules.apply(state, TurnKind.ACTION, ActionCall("walk_to", mapOf("target" to "moon"))).resultText
        texts += WorldRules.apply(state, TurnKind.ACTION, ActionCall("take", mapOf("target" to "no_such_node"))).resultText
        texts += WorldRules.apply(state, TurnKind.ACTION, ActionCall("eat", mapOf("item" to "cake"))).resultText
        texts += WorldRules.apply(state, TurnKind.ACTION, ActionCall("rest", emptyMap())).resultText
        val joined = texts.joinToString("\n")
        for (word in prescriptive) {
            assertFalse("Found prescriptive wording \"$word\"", joined.contains(word, ignoreCase = true))
        }
    }

    @Test
    fun bodyTogglesReachTheLivePrompt() {
        val noEnergy = world(config = WorldConfig.DEFAULT.withBodyRules(BodyRuleToggles(energyEnabled = false, hungerEnabled = true)))
        val p1 = ResidentPrompts.build(noEnergy, emptyList(), TurnKind.ACTION)
        assertFalse(p1.contains("You feel strong and rested."))
        assertFalse(p1.contains("Energy is spent on effort"))
        assertTrue(p1.contains("Energy does not change here."))
        assertTrue(p1.contains("Your stomach feels hollow."))

        val noHunger = world(config = WorldConfig.DEFAULT.withBodyRules(BodyRuleToggles(energyEnabled = true, hungerEnabled = false)))
        val p2 = ResidentPrompts.build(noHunger, emptyList(), TurnKind.ACTION)
        assertTrue(p2.contains("You feel strong and rested."))
        assertFalse(p2.contains("Your stomach"))
        assertTrue(p2.contains("Hunger stays fixed here."))
        assertTrue(p2.contains("You feel well."))
    }

    @Test
    fun activityFactTellsHowToContinueOrSwitchWithoutRawCoordinates() {
        val resting = WorldRules.apply(world(), TurnKind.ACTION, ActionCall("rest", emptyMap())).state
        val restPrompt = ResidentPrompts.build(resting, emptyList(), TurnKind.ACTION)
        assertTrue(restPrompt.contains("You are resting. Any other action ends the rest."))

        val walking = world().copy(resident = world().resident.copy(activity = Activity.Walking(27, 32, "the wood pile")))
        val walkPrompt = ResidentPrompts.build(walking, emptyList(), TurnKind.ACTION)
        assertTrue(walkPrompt.contains("You are walking to the wood pile."))
        assertTrue(walkPrompt.contains("1 step remains"))
        assertTrue(walkPrompt.contains("Any other action stops the walk where you are."))
        assertFalse(coordPair.containsMatchIn(walkPrompt))
    }

    @Test
    fun mandatoryPerceptionAndRulesSurviveTinyBudgetAndOptionalLayersShedFirst() {
        val state = world().copy(slot = 30L)
        val journals = listOf(
            JournalEntry("j1", "test_world", "resident_1", 1, 15L, "OLD_JOURNAL_MARKER one."),
            JournalEntry("j2", "test_world", "resident_1", 2, 27L, "NEW_JOURNAL_MARKER two."),
        )
        val history = listOf(
            PromptHistoryEntry(2, 6, 24L, TurnKind.ACTION, "rest", "You rested in the morning.", 88, 32, 90),
            PromptHistoryEntry(2, 8, 26L, TurnKind.ACTION, "take", "You took berries today.", 86, 36, 90),
        )
        val tiny = PromptLimits(
            rulesTokens = 5,
            bodyTokens = 5,
            recentTokens = 5,
            todayTokens = 5,
            journalTokens = 5,
            totalTokens = 300,
        )
        val built = ResidentPrompts.buildLayered(state, journals, TurnKind.ACTION, history, tiny)
        val prompt = built.text

        // Mandatory layers are kept whole even when their budget is tiny.
        assertTrue(prompt.contains(ResidentPrompts.RULES_HEADER))
        assertTrue(prompt.contains("Energy is spent on effort. At zero energy, walking, taking, and eating fail."))
        assertTrue(prompt.contains("Home is a dry shelter. Sleeping at home keeps out the cold night."))
        assertTrue(prompt.contains("BODY"))
        assertTrue(prompt.contains("IN YOUR PACK"))
        assertTrue(prompt.contains("WHERE YOU ARE"))
        assertTrue(prompt.contains("WHAT YOU SEE"))
        assertTrue(prompt.contains("A berry bush is at your feet, with 5 berries. Its name is berry_bush_1."))

        // Optional layers are shed first.
        assertFalse(prompt.contains("OLD_JOURNAL_MARKER"))
        assertFalse(prompt.contains("NEW_JOURNAL_MARKER"))
        assertFalse(prompt.contains("You rested in the morning."))
        assertFalse(prompt.contains("You took berries today."))
        assertFalse(prompt.contains("LAST FEW HOURS"))
        assertFalse(prompt.contains("EARLIER TODAY"))

        // The overflow is surfaced, not hidden.
        assertTrue(built.budgetOverflows.any { it.startsWith("rules layer") })
        assertTrue(built.budgetOverflows.any { it.startsWith("body layer") })
        assertTrue(built.budgetOverflows.any { it.startsWith("total prompt") })
    }

    @Test
    fun totalBudgetShedsOlderJournalThenTodayThenRecent() {
        val state = world().copy(slot = 30L)
        val journals = listOf(
            JournalEntry("j1", "test_world", "resident_1", 1, 15L, "JOURNAL_ONE_MARKER first."),
            JournalEntry("j2", "test_world", "resident_1", 2, 20L, "JOURNAL_TWO_MARKER second."),
            JournalEntry("j3", "test_world", "resident_1", 2, 22L, "JOURNAL_THREE_MARKER third."),
        )
        val history = listOf(
            PromptHistoryEntry(2, 6, 24L, TurnKind.ACTION, "rest", "TODAY_EVENT_MARKER You rested.", 88, 32, 90),
            PromptHistoryEntry(2, 8, 26L, TurnKind.ACTION, "rest", "TODAY_EVENT_MARKER You rested again.", 96, 36, 90),
        )
        val roomy = PromptLimits(totalTokens = 100_000)
        val full = ResidentPrompts.buildLayered(state, journals, TurnKind.ACTION, history, roomy)
        assertTrue(full.budgetOverflows.isEmpty())
        assertTrue(full.text.contains("JOURNAL_ONE_MARKER") && full.text.contains("JOURNAL_THREE_MARKER"))
        assertTrue(full.text.contains("EARLIER TODAY"))
        assertTrue(full.text.contains("LAST FEW HOURS"))

        // 1. One token short: the oldest journal entry is shed first; today and recent stay.
        val shedJournal = ResidentPrompts.buildLayered(
            state, journals, TurnKind.ACTION, history,
            PromptLimits(totalTokens = full.totalTokens - 1),
        )
        assertFalse("Oldest journal entry goes first", shedJournal.text.contains("JOURNAL_ONE_MARKER"))
        assertTrue(shedJournal.text.contains("JOURNAL_TWO_MARKER"))
        assertTrue(shedJournal.text.contains("JOURNAL_THREE_MARKER"))
        assertTrue(shedJournal.text.contains("EARLIER TODAY"))
        assertTrue(shedJournal.text.contains("LAST FEW HOURS"))
        assertTrue(shedJournal.budgetOverflows.isEmpty())

        // 2. Total fits mandatory plus recent hours but no journal entries: all journal entries go,
        // and today plus recent are still intact.
        val baseNoJournal = ResidentPrompts.buildLayered(
            state, journals, TurnKind.ACTION, history,
            PromptLimits(journalTokens = 0, totalTokens = 100_000),
        )
        val shedAllJournal = ResidentPrompts.buildLayered(
            state, journals, TurnKind.ACTION, history,
            PromptLimits(totalTokens = baseNoJournal.totalTokens),
        )
        assertFalse(shedAllJournal.text.contains("JOURNAL_ONE_MARKER"))
        assertFalse(shedAllJournal.text.contains("JOURNAL_TWO_MARKER"))
        assertFalse(shedAllJournal.text.contains("JOURNAL_THREE_MARKER"))
        assertTrue(shedAllJournal.text.contains("EARLIER TODAY"))
        assertTrue(shedAllJournal.text.contains("LAST FEW HOURS"))
        assertTrue(shedAllJournal.budgetOverflows.isEmpty())

        // 3. Total fits mandatory plus recent hours only: earlier-today detail is shed before recent.
        val baseNoToday = ResidentPrompts.buildLayered(
            state, journals, TurnKind.ACTION, history,
            PromptLimits(journalTokens = 0, todayTokens = 0, totalTokens = 100_000),
        )
        val shedToday = ResidentPrompts.buildLayered(
            state, journals, TurnKind.ACTION, history,
            PromptLimits(totalTokens = baseNoToday.totalTokens),
        )
        assertFalse("Journal is shed before today", shedToday.text.contains("JOURNAL_THREE_MARKER"))
        assertFalse("Earlier-today detail is shed before recent hours", shedToday.text.contains("EARLIER TODAY"))
        assertTrue("Recent hours stay last", shedToday.text.contains("LAST FEW HOURS"))
        assertTrue(shedToday.text.contains("- 08:00 TODAY_EVENT_MARKER You rested again."))
        assertTrue(shedToday.text.contains("WHAT YOU SEE"))
        assertTrue(shedToday.budgetOverflows.isEmpty())
    }

    @Test
    fun noPromptLineIsCutMidSentenceByTruncation() {
        val state = world().copy(slot = 40L)
        val sentence = "Sentence one is here. Sentence two is here. Sentence three is here. "
        val history = (0 until 30).map { i ->
            PromptHistoryEntry(
                day = 1, hour = 6 + (i % 12), slot = i.toLong(), kind = TurnKind.ACTION,
                action = "rest", result = "HISTORY_LINE_$i " + sentence.repeat(4) + "HISTORY_END_$i.",
                energy = 80, hunger = 30, health = 90,
            )
        }
        val journals = (1..8).map { i ->
            JournalEntry(
                "j$i", "test_world", "resident_1", i, i * 12L,
                "JOURNAL_ENTRY_$i " + sentence.repeat(3) + "ENTRY_END_$i.",
            )
        }
        val structural = setOf(
            ResidentPrompts.RULES_HEADER, "BODY", "IN YOUR PACK", "WHERE YOU ARE", "WHAT YOU SEE",
            "LAST FEW HOURS", "EARLIER TODAY", "OWN JOURNAL (other residents cannot read this)",
            "(none)", "What do you do?", "Call exactly one tool now.",
            "What happened today, and what do you want to remember?",
        )
        val limitsList = listOf(
            PromptLimits(),
            PromptLimits(recentTokens = 60, todayTokens = 80, journalTokens = 90),
            PromptLimits(recentTokens = 25, todayTokens = 25, journalTokens = 25, totalTokens = 900),
        )
        for (limits in limitsList) {
            val built = ResidentPrompts.buildLayered(state, journals, TurnKind.ACTION, history, limits)
            for (line in built.text.lines()) {
                if (line.isBlank() || line in structural) continue
                if (line.startsWith("-") && !line.startsWith("- Day ")) {
                    assertTrue("History line must end a whole sentence: $line", line.endsWith("."))
                    continue
                }
                if (line.startsWith("- Day ")) {
                    assertTrue("Journal line must hold a whole entry: $line", line.contains("ENTRY_END_") && line.endsWith("."))
                    continue
                }
                assertTrue(
                    "Prompt line must not end mid-sentence: $line",
                    line.endsWith(".") || line.endsWith(")"),
                )
            }
            // Every journal line is exactly one full entry from the input, never a cut prefix.
            for (line in built.text.lines().filter { it.startsWith("- Day ") }) {
                val body = line.substringAfter(": ")
                val original = journals.firstOrNull { it.text == body }
                assertTrue("Journal line is not a whole original entry: $line", original != null)
            }
        }
    }

    @Test
    fun normalTwoDayTestWorldPromptFitsBudgetsWithMandatoryLayersIntact() {
        val state = world().copy(slot = WorldClock.slotOf(2, 21))
        val journalDay1 = JournalEntry(
            "journal_test_world_resident_1_day1", "test_world", "resident_1", 1, WorldClock.slotOf(1, 21),
            "I walked between home and the berry bush, gathered and ate berries, rested, and slept at home.",
            x = WorldGenerator.HOME_X, y = WorldGenerator.HOME_Y, place = "in a meadow",
        )
        val history = ArrayList<PromptHistoryEntry>()
        for (slot in 0L until 15L) {
            history += PromptHistoryEntry(
                day = 1, hour = WorldClock.hourOf(slot), slot = slot, kind = TurnKind.ACTION,
                action = "rest", result = "You rest for the hour. Your stomach feels hollow.",
                energy = (80 + (slot % 5) * 4).toInt().coerceAtMost(100), hunger = 30 + slot.toInt() * 2, health = 90,
            )
        }
        for (slot in 24L until 39L) {
            history += PromptHistoryEntry(
                day = 2, hour = WorldClock.hourOf(slot), slot = slot, kind = TurnKind.ACTION,
                action = "walk_to", result = "You walked to the berry bush. You feel a little tired.",
                energy = (80 - (slot - 24L)).toInt(), hunger = 30 + (slot - 24L).toInt() * 2, health = 90,
            )
        }
        val action = ResidentPrompts.buildLayered(state, listOf(journalDay1), TurnKind.ACTION, history)
        val journal = ResidentPrompts.buildLayered(state, listOf(journalDay1), TurnKind.JOURNAL, history)
        for (built in listOf(action, journal)) {
            assertTrue("No budget overflow in a normal two-day prompt", built.budgetOverflows.isEmpty())
            assertTrue((built.layerTokens["rules"] ?: 9999) <= PromptBudget.RULES_TOKENS)
            assertTrue((built.layerTokens["body"] ?: 9999) <= PromptBudget.BODY_TOKENS)
            assertTrue((built.layerTokens["recent"] ?: 9999) <= PromptBudget.RECENT_TOKENS)
            assertTrue((built.layerTokens["today"] ?: 9999) <= PromptBudget.TODAY_TOKENS)
            assertTrue((built.layerTokens["journal"] ?: 9999) <= PromptBudget.JOURNAL_TOKENS)
            assertTrue(built.totalTokens <= PromptBudget.TOTAL_TOKENS)
            assertTrue(built.text.contains(ResidentPrompts.RULES_HEADER))
            assertTrue(built.text.contains("Other residents cannot read your journal. You can read only your own journal."))
            assertTrue(built.text.contains("BODY"))
            assertTrue(built.text.contains("IN YOUR PACK"))
            assertTrue(built.text.contains("WHERE YOU ARE"))
            assertTrue(built.text.contains("WHAT YOU SEE"))
            assertTrue(built.text.contains("A berry bush is at your feet, with 5 berries. Its name is berry_bush_1."))
            assertTrue(built.text.contains("- Day 1: I walked between home and the berry bush, gathered and ate berries, rested, and slept at home."))
            assertTrue(built.text.contains("LAST FEW HOURS"))
            assertTrue(built.text.contains("EARLIER TODAY"))
        }
        assertTrue(action.text.contains("Energy is spent on effort. At zero energy, walking, taking, and eating fail."))
        assertTrue(action.text.contains("Home is a dry shelter. Sleeping at home keeps out the cold night."))
        assertTrue(action.text.contains("A sleep from 21:00 on lasts until 06:00. The journal is written when night sleep begins."))
        assertTrue(action.text.endsWith("\nWhat do you do?\nCall exactly one tool now."))
        assertTrue(journal.text.endsWith("\nWhat happened today, and what do you want to remember?\nCall exactly one tool now."))
    }

    @Test
    fun observerHelpersUseAsciiSeparatorsAndNoCoordinates() {
        val state = world()
        val summary = ResidentPrompts.perceptionSummary(state)
        val label = state.config.phenomena.labelFor(WorldWeather.weatherAt(state))
        assertTrue(summary.contains("Time: Day 1, 06:00 (morning) | Weather: $label | Place: You are at home, a dry shelter in a meadow."))
        assertTrue(summary.contains("berry bush at your feet (berry_bush_1)"))
        assertFalse(coordPair.containsMatchIn(summary))
        assertFalse(summary.contains("·"))
        assertEquals("Energy 80/100 | Hunger 30/100 | Health 90/100", ResidentPrompts.bodyStatsLine(state))
    }
}
