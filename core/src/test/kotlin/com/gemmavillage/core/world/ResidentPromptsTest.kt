package com.gemmavillage.core.world

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.prompt.BodyState
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.PromptBudget
import com.gemmavillage.core.prompt.PromptSections
import com.gemmavillage.core.prompt.ToolText
import com.gemmavillage.core.prompt.PromptComposer
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.V1Tools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResidentPromptsTest {
    private fun world(
        config: WorldConfig = WorldConfig.DEFAULT,
        body: BodyRuleConfig = BodyRuleConfig(),
    ): WorldState = WorldGenerator.create("test_world", WorldKind.TEST, 7L, config, body)

    private fun entry(
        state: WorldState,
        id: String,
        slot: Long,
        text: String,
        x: Int = state.resident.x,
        y: Int = state.resident.y,
        residentId: String = state.resident.id,
        worldId: String = state.worldId,
    ): JournalEntry = JournalEntry(
        id = id,
        worldId = worldId,
        residentId = residentId,
        day = WorldClock.dayOf(slot),
        slot = slot,
        text = text,
        createdAtEpochMs = 0L,
        x = x,
        y = y,
        place = PlaceText.placeForJournal(state.copy(resident = state.resident.copy(x = x, y = y)), WorldRules.mapOf(state)),
    )

    private fun historyEntry(slot: Long, action: String, result: String, energy: Int = 80, hunger: Int = 40, health: Int = 90) =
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

    @Test
    fun seedFrameHasRulesOwnJournalCurrentActivityAndActiveAlertsOnly() {
        val base = world().copy(
            resident = world().resident.copy(pendingAlerts = listOf("Your stomach feels hollow.")),
        )
        val own = listOf(
            entry(base, "j1", 1L, "An older entry from the shelter."),
            entry(base, "j2", 70L, "A recent entry."),
        )
        val frame = ResidentPrompts.buildSeedFrame(base, own)
        assertEquals(FrameKind.SEED, frame.kind)
        assertEquals(PromptBudget.VERSION, frame.version)
        assertTrue(frame.text.startsWith("Your name is ${base.resident.name}.\n\nHow things work\n"))
        assertEquals("Name is stated once in the seed frame", 1, Regex("Your name is ").findAll(frame.text).count())
        assertTrue(frame.text.contains("Other residents cannot read your journal. Someone outside this place can."))
        assertTrue(frame.text.contains("You are not in the middle of anything."))
        assertTrue(frame.text.contains("Alerts\n- Your stomach feels hollow."))
        assertTrue(frame.text.contains("- An older entry from the shelter."))
        assertTrue(frame.text.contains("- A recent entry."))
        assertTrue(frame.text.endsWith("Choose a tool to use."))
        assertFalse(frame.text.contains("Call exactly one tool now."))
        assertEquals(
            setOf("identity", "rules", "energy", "hunger", "journal_prompt", "journal", "state", "perception", "alerts"),
            frame.layerTokens.keys,
        )
        assertTrue("Awake seed includes ambient perception", frame.text.contains("Perception\n- You are in the small hole in the rocks, dry."))
        assertTrue("Perception includes light and weather", frame.text.contains("The sun is ") && frame.text.contains("The air feels "))
        assertTrue("Seed perception includes the carrying line", frame.text.contains("- You are carrying: nothing."))
        assertTrue("Seed perception includes the body line", frame.text.contains("- ${WorldRules.bodyPerceptionLine(base)}"))
        val visibleLines = WorldRules.ambientPerceptionLines(base)
        assertTrue(
            "Perception includes visible things in distance bands: $visibleLines",
            visibleLines.any { it.startsWith("A ") && (it.contains("away") || it.contains("at your feet")) },
        )
        assertFalse("Perception has no internal ids", frame.text.contains("berry_bush_") || frame.text.contains("fallen_log_"))
        assertFalse("Perception has no item counts", Regex("with \\d+ ").containsMatchIn(frame.text))
        assertFalse("Default autonomy line stays off", frame.text.contains("You are autonomous", ignoreCase = true))
        assertTrue(frame.totalTokens > 0)
        assertTrue(frame.budgetOverflows.isEmpty())
        for (forbidden in listOf(
            "You feel strong and rested", "Nothing feels wrong",
            "What do you do?", "there is no user", "home",
        )) {
            assertFalse("Seed must not contain ambient/forbidden text \"$forbidden\": ${frame.text}", frame.text.contains(forbidden, ignoreCase = true))
        }
        assertFalse("Rules contain no digits", frame.text.replace(Regex("Other residents[^\\n]*"), "").any { it.isDigit() })
    }

    @Test
    fun fuzzySeedFrameUsesPlainWordsNoSchemasAndListsVerbs_asOrdinaryWords() {
        val state = world()
        val native = ResidentPrompts.buildSeedFrame(state, emptyList())
        val fuzzy = ResidentPrompts.buildSeedFrame(state, emptyList(), ResidentActionFormat.FUZZY_TEXT)
        assertTrue(native.text.endsWith("Choose a tool to use."))
        assertFalse(native.text.contains("How you act"))
        assertTrue(fuzzy.text.contains("How you act"))
        assertTrue(fuzzy.text.contains("You can write: examine, walk, take, eat, combine, place, put in ground, rest, sleep, do nothing, write journal, talk to, follow, give, accept talk, decline talk."))
        assertTrue(fuzzy.text.contains("On a journal turn, your whole reply is your journal entry, in plain words."))
        assertTrue(fuzzy.text.contains("If you write something that cannot be done here, nothing happens."))
        assertTrue("Fuzzy action layer is counted in layer tokens", fuzzy.layerTokens.containsKey("action"))
        assertFalse("Native seed has no extra action layer", native.layerTokens.containsKey("action"))
        val lower = fuzzy.text.lowercase()
        for (forbidden in listOf("tool", "function", "json", "schema", "choose a tool")) {
            assertFalse("Fuzzy seed must not contain \"$forbidden\": ${fuzzy.text}", lower.contains(forbidden))
        }
        // Two differences: the Call/Writing same-verb rule line and the order-line tail.
        assertTrue(native.text.contains("Calling the same verb again continues an activity. Any other action ends it."))
        assertTrue(fuzzy.text.contains("Writing the same verb again continues an activity. Any other action ends it."))
        val normalizedNative = native.text.replace("Calling the same verb", "Writing the same verb")
        var common = 0
        while (common < normalizedNative.length && common < fuzzy.text.length && normalizedNative[common] == fuzzy.text[common]) common++
        assertEquals("Choose a tool to use.", normalizedNative.substring(common))
        assertTrue(fuzzy.text.substring(common).startsWith("How you act"))
    }

    @Test
    fun fuzzyCompressionFrameAsksPlainWordsJournalEntryWithoutToolLanguage() {
        val state = world()
        val native = ResidentPrompts.buildCompressionFrame(state, emptyList())
        val fuzzy = ResidentPrompts.buildCompressionFrame(state, emptyList(), emptyList(), ResidentActionFormat.FUZZY_TEXT)
        assertTrue(native.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
        assertTrue(fuzzy.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
        assertFalse(fuzzy.text.lowercase().contains("tool"))
        assertFalse(fuzzy.text.lowercase().contains("function"))
        assertFalse(fuzzy.text.lowercase().contains("schema"))
        assertFalse("Compression has no ambient perception", fuzzy.text.contains("Perception\n"))
    }

    @Test
    fun journalSelectionIsMechanicalPrivateToResidentAndWholeEntryOnly() {
        val state = world()
        // Two newest are always kept; among older entries, same place is preferred.
        val own = listOf(
            entry(state, "old_far", 1L, "FAR_PLACE_ENTRY", x = 55, y = 10),
            entry(state, "old_same", 2L, "SAME_PLACE_ENTRY"),
            entry(state, "recent1", 50L, "RECENT_ONE", x = 55, y = 10),
            entry(state, "recent2", 51L, "RECENT_TWO", x = 55, y = 10),
            entry(state, "other_resident", 52L, "OTHER_RESIDENT_SECRET", residentId = "resident_2"),
            entry(state, "other_world", 53L, "OTHER_WORLD_SECRET", worldId = "other_world"),
        )
        val frame = ResidentPrompts.buildSeedFrame(state, own)
        assertTrue(frame.text.contains("SAME_PLACE_ENTRY"))
        assertTrue(frame.text.contains("RECENT_ONE"))
        assertTrue(frame.text.contains("RECENT_TWO"))
        assertFalse(frame.text.contains("OTHER_RESIDENT_SECRET"))
        assertFalse(frame.text.contains("OTHER_WORLD_SECRET"))
        val positions = listOf("RECENT_ONE", "RECENT_TWO").map { frame.text.indexOf(it) }
        assertTrue("Entries stay chronological", positions[0] < positions[1])
        assertEquals("Drop priority keeps newest entries when budget is tiny", 2, state.body.journalAlwaysEntries)
    }

    @Test
    fun environmentUpdateAddsOnlyLastResultAndNewAlertsNeverRulesOrScenery() {
        val base = world()
        val own = listOf(entry(base, "j1", 1L, "A remembered line."))
        val result = "You take 2 berries from the berry bush. None remain."
        val state = base.copy(
            resident = base.resident.copy(
                pendingResult = result,
                pendingAlerts = listOf("Your stomach feels hollow."),
                conversationSeeded = true,
            ),
        )
        val update = ResidentPrompts.buildEnvironmentUpdate(state)
        assertEquals(result, update.result)
        assertEquals(listOf("Your stomach feels hollow."), update.alerts)
        val perception = "Perception\n" + WorldRules.ambientPerceptionLines(state).joinToString("\n") { "- $it" }
        assertEquals("Result\n$result\n\n$perception\n\nAlerts\n- Your stomach feels hollow.", update.text)
        assertEquals(setOf("result", "perception", "alerts"), update.layerTokens.keys)
        for (forbidden in listOf("How things work", "You wrote down", "A remembered line.", "Right now", "You are not in the middle", "berry_bush_1")) {
            assertFalse("Update must not repeat seed content: $forbidden", update.text.contains(forbidden))
        }
        val awakeBase = base.copy(resident = base.resident.copy(pendingResult = "You rest a while."))
        val quiet = ResidentPrompts.buildEnvironmentUpdate(awakeBase)
        val quietPerception = "Perception\n" + WorldRules.ambientPerceptionLines(awakeBase).joinToString("\n") { "- $it" }
        assertEquals("Result\nYou rest a while.\n\n$quietPerception", quiet.text)
        assertTrue(quiet.layerTokens["alerts"] == 0)
        val asleep = awakeBase.copy(resident = awakeBase.resident.copy(asleep = true))
        val sleepingUpdate = ResidentPrompts.buildEnvironmentUpdate(asleep)
        assertEquals("Result\nYou rest a while.", sleepingUpdate.text)
        assertFalse("Sleeping update has no ambient perception", sleepingUpdate.text.contains("Perception"))
        assertEquals(setOf("result", "alerts"), sleepingUpdate.layerTokens.keys)
    }

    @Test
    fun compressionFrameHasRulesJournalEventsStateExactQuestionInSystemVoice() {
        val base = world().copy(
            slot = 10L,
            resident = world().resident.copy(pendingCompression = true, awakeTurnsSinceCompression = 24),
        )
        val own = listOf(entry(base, "j1", 1L, "Earlier memory kept."))
        val history = listOf(
            historyEntry(2L, "take", "You take 2 berries from the berry bush.", energy = 90, hunger = 35),
            historyEntry(4L, "rest", "You rest a while. A little energy returns.", energy = 91, hunger = 36),
        )
        val frame = ResidentPrompts.buildCompressionFrame(base, own, history)
        assertEquals(FrameKind.COMPRESSION, frame.kind)
        assertTrue(frame.text.contains("How things work"))
        assertTrue(
            frame.text.contains(
                "You wrote down (other residents cannot read this)\nEarlier you wrote:\n- Earlier memory kept.",
            ),
        )
        assertTrue(frame.text.contains("Since you last remembered"))
        assertTrue(frame.text.contains("You take 2 berries from the berry bush."))
        assertTrue(frame.text.contains("You rest a while."))
        assertTrue(frame.text.contains("Right now\n- You are not in the middle of anything."))
        assertTrue(frame.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
        assertFalse(frame.text.contains("What happened, and what do you want to remember?"))
        assertFalse(frame.text.contains("Call exactly one tool now."))
        assertFalse("No user speech wrapper", frame.text.contains("USER") || frame.text.contains("user:"))
        assertFalse(frame.text.contains("home", ignoreCase = true))
        assertFalse("Compression has no numeric body stats", frame.text.contains("/100"))
        assertFalse("Compression has no clock number", Regex("\\b\\d{1,2}:\\d{2}\\b").containsMatchIn(frame.text))
        assertFalse("Compression has no ambient perception", frame.text.contains("Perception\n"))
        assertEquals(
            setOf("identity", "rules", "energy", "hunger", "journal", "events", "state", "alerts"),
            frame.layerTokens.keys,
        )
    }

    @Test
    fun freshSeedAfterCompressionHasEntryAndCurrentStateButNoPreCompressionDetail() {
        val base = world()
        val oldDetail = "You take 2 berries from the berry bush. None remain."
        val kept = "I picked berries at the shelter and felt calmer."
        val journal = entry(base, "j1", 10L, kept)
        val post = base.copy(
            resident = base.resident.copy(
                pendingCompression = false,
                awakeTurnsSinceCompression = 0,
                conversationSeeded = false,
                pendingResult = "",
                pendingAlerts = emptyList(),
                lastCompressionSlot = 10L,
            ),
        )
        val seed = ResidentPrompts.buildSeedFrame(post, listOf(journal))
        assertTrue(seed.text.contains(kept))
        assertTrue(seed.text.contains("How things work"))
        assertTrue(seed.text.contains("Right now\n- You are not in the middle of anything."))
        assertFalse("Pre-compression detail is gone except through the entry", seed.text.contains(oldDetail))
        assertFalse(seed.text.contains("Since you last remembered"))
        val beforeCompression = base.copy(
            slot = 10L,
            resident = base.resident.copy(lastCompressionSlot = -1L, pendingCompression = true),
        )
        val compression = ResidentPrompts.buildCompressionFrame(beforeCompression, emptyList(), listOf(historyEntry(9L, "take", oldDetail)))
        assertTrue(compression.text.contains(oldDetail))
    }

    @Test
    fun compressionEventsAreCappedByConfigAndKeptWholeLines() {
        val body = BodyRuleConfig(eventMaxTurns = 2)
        val base = world(body = body).copy(slot = 10L)
        val history = listOf(
            historyEntry(1L, "examine", "FIRST_LINE_SHOULD_DROP"),
            historyEntry(2L, "take", "SECOND_LINE_KEPT"),
            historyEntry(3L, "rest", "THIRD_LINE_KEPT"),
            historyEntry(4L, "eat", "FOURTH_LINE_KEPT"),
        )
        val frame = ResidentPrompts.buildCompressionFrame(base, emptyList(), history)
        assertFalse(frame.text.contains("FIRST_LINE_SHOULD_DROP"))
        assertTrue(frame.text.contains("THIRD_LINE_KEPT"))
        assertTrue(frame.text.contains("FOURTH_LINE_KEPT"))
        assertFalse(frame.text.contains("SECOND_LINE_KEPT"))
    }

    @Test
    fun budgetOverflowIsReportedNotHiddenForOversizedNewestEntries() {
        val base = world(body = BodyRuleConfig(journalAlwaysEntries = 3))
        val huge = "x".repeat(base.body.journalMaxChars)
        val own = listOf(
            entry(base, "j1", 1L, huge),
            entry(base, "j2", 2L, huge),
            entry(base, "j3", 3L, huge),
        )
        val frame = ResidentPrompts.buildSeedFrame(base, own)
        assertTrue("Oversized mandatory journal entries stay whole and report overflow", frame.budgetOverflows.any { it.startsWith("journal layer") })
        assertEquals(3, Regex("x{100,}").findAll(frame.text).count())
    }

    @Test
    fun residentFacingTemplatesContainNoAdviceGoalsNumbersOrHome() {
        val state = world()
        val banned = listOf(
            "should", "ought", "you must", "must ", "need ", "goal", "goals", "survival", "survive",
            "stay alive", "stay safe", "urgent", "important", "make sure", "recommend", "suggest",
            "it is best", "better to", "good idea", "remember to", "don't forget", "purpose", "plan",
        )
        val templates = listOf(
            ResidentPrompts.buildSeedFrame(state, emptyList()).text,
            ResidentPrompts.buildCompressionFrame(state, emptyList()).text,
            ResidentPrompts.buildEnvironmentUpdate(state.copy(resident = state.resident.copy(pendingResult = "You rest a while."))).text,
            ResidentPrompts.textFormatSystemInstruction(V1Tools.PHASE_5_ACTION_VERBS.toList()),
            PromptComposer.morning(state.config, PromptSections(
                worldRules = listOf("World rules come from the rule table."),
                tools = listOf(ToolText("rest", "", "Rest for a while.")),
                body = BodyState(100, 20, 90),
                weather = com.gemmavillage.core.config.Phenomenon.CLEAR,
                isNight = false,
                perception = listOf("A berry bush is nearby."),
                ownJournal = listOf("A quiet morning."),
            )),
        )
        for (text in templates) {
            for (word in banned) {
                val pattern = Regex("(?i)\\b${Regex.escape(word)}\\b")
                assertFalse("Resident-facing template uses advice/goal wording \"$word\": $text", pattern.containsMatchIn(text))
            }
            assertFalse("Resident-facing template says home: $text", text.contains("home", ignoreCase = true))
            assertFalse("Resident-facing template shows numeric body stats: $text", text.contains("/100"))
        }
    }

    @Test
    fun seedNameComesFromWorldSeedAndDeSteeredFactLinesAreGone() {
        val state = world()
        val seed = ResidentPrompts.buildSeedFrame(state, emptyList()).text
        val compression = ResidentPrompts.buildCompressionFrame(state, emptyList()).text
        val namesAcrossSeeds = (1L..200L).map { WorldGenerator.residentNameFor(it) }.toSet()
        assertTrue("Name is drawn randomly per world", namesAcrossSeeds.size > 10)
        assertTrue("Recorded name matches the seed generator", state.resident.name == WorldGenerator.residentNameFor(7L))
        assertTrue("Name is an English-sounding plain name", state.resident.name.matches(Regex("[A-Z][a-z]+")))
        assertEquals("Seed frame states the name once", 1, Regex("Your name is ").findAll(seed).count())
        assertTrue(seed.contains("Your name is ${state.resident.name}."))
        for (forbidden in listOf(
            "shelter is dry", "warm, dry", "At most two naps", "Call rest again", "keep walking",
            "Call exactly one tool now", "there is no user",
        )) {
            assertFalse("Seed must not steer or order her: \"$forbidden\"", seed.contains(forbidden, ignoreCase = true))
            assertFalse("Compression must not steer or order her: \"$forbidden\"", compression.contains(forbidden, ignoreCase = true))
        }
        assertTrue("General repeat-verb rule stays", seed.contains("Calling the same verb again continues an activity. Any other action ends it."))
        assertTrue("Sleep rule no longer hands her shelter or weather", seed.contains("Sleeping restores energy."))
        assertFalse("Strength wording is gone from resident-facing rules", seed.contains("strength", ignoreCase = true))
        for (badRole in listOf("keeper", "guardian", "helper", "assistant", "worker", "maker", "guard")) {
            assertFalse("Name must not imply a role", state.resident.name.lowercase().contains(badRole))
        }
    }

    @Test
    fun observerSummariesStillCarryNumbersForLogsOnly() {
        val base = world()
        val state = base.copy(resident = base.resident.copy(energy = 67, hunger = 41, health = 88))
        val stats = ResidentPrompts.bodyStatsLine(state)
        assertTrue(stats.contains("Energy 67/100"))
        assertTrue(stats.contains("Hunger 41/100"))
        assertTrue(stats.contains("Health 88/100"))
        assertTrue(ResidentPrompts.perceptionSummary(state).contains("Weather:"))
    }
}
