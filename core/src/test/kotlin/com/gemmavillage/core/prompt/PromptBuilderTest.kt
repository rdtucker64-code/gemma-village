package com.gemmavillage.core.prompt

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.PromptPreset
import com.gemmavillage.core.config.PromptPresets
import com.gemmavillage.core.config.PromptSection
import com.gemmavillage.core.config.PromptSectionSettings
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptBuilderTest {
    private fun world(prompts: PromptConfig = PromptConfig()): WorldState =
        WorldGenerator.create(
            "test_world",
            WorldKind.TEST,
            7L,
            WorldConfig.DEFAULT.withPrompts(prompts),
        )

    private fun section(
        name: PromptSection = PromptSection(),
        worldRules: PromptSection = PromptSection(),
        energy: PromptSection = PromptSection(),
        hunger: PromptSection = PromptSection(),
        journalPrompt: PromptSection = PromptSection(),
        autonomy: PromptSection = PromptSection(included = false),
    ): PromptSectionSettings = PromptSectionSettings(
        name = name,
        worldRules = worldRules,
        energy = energy,
        hunger = hunger,
        journalPrompt = journalPrompt,
        autonomy = autonomy,
    )

    @Test
    fun sectionsAreSoleSourceAndTogglesRemoveSectionsFromPreviewAndRuntimeSeed() {
        val prompts = PromptConfig(
            sections = section(
                name = PromptSection("Called {name}."),
                worldRules = PromptSection("Rule one.\nRule two."),
                energy = PromptSection("Energy custom."),
                hunger = PromptSection("Hunger custom."),
                journalPrompt = PromptSection("Journal custom."),
                autonomy = PromptSection("Autonomy custom.", included = true),
            ),
        )
        val state = world(prompts)
        val own = listOf(
            JournalEntry(
                id = "j1",
                worldId = state.worldId,
                residentId = state.resident.id,
                day = WorldClock.dayOf(state.slot),
                slot = state.slot,
                text = "A memory line.",
                createdAtEpochMs = 0L,
                x = state.resident.x,
                y = state.resident.y,
                place = "here",
            ),
        )
        val frame = ResidentPrompts.buildSeedFrame(state, own, voice = com.gemmavillage.core.world.ResidentUpdateVoice.SECOND_PERSON)
        val ordered = listOf(
            "Called ${state.resident.name}.",
            "Rule one.",
            "Energy custom.",
            "Hunger custom.",
            "Journal custom.",
            "Autonomy custom.",
            "A memory line.",
            "Right now",
        )
        val positions = ordered.map { frame.text.indexOf(it) }
        assertTrue("Every section appears in assembly order: $positions\n${frame.text}", positions.all { it >= 0 } && positions == positions.sorted())
        assertTrue(frame.text.endsWith(PromptConfig.DEFAULT_ORDER_LINE))
        assertEquals("You are awake.", frame.triggerText)
        assertFalse(frame.text.contains("Effort uses energy."))
        assertFalse("How things work header is not injected outside the world rules section", frame.text.contains("How things work"))

        // Toggle world rules off: both live preview and runtime seed frame lack it.
        val worldRulesOff = prompts.copy(
            sections = prompts.sections.copy(worldRules = prompts.sections.worldRules.copy(included = false)),
        )
        val previewOff = ResidentPrompts.buildSeedFrame(world(worldRulesOff), emptyList()).text
        val runtimeOff = ResidentPrompts.buildSeedFrame(
            WorldGenerator.create("runtime_world", WorldKind.TEST, 7L, WorldConfig.DEFAULT.withPrompts(worldRulesOff)),
            emptyList(),
        ).text
        assertEquals(previewOff, runtimeOff)
        assertFalse("Preview lacks How things work when world rules toggled off", previewOff.contains("How things work"))
        assertFalse("Preview lacks Rule one when world rules toggled off", previewOff.contains("Rule one."))
        assertFalse("Runtime seed lacks How things work when world rules toggled off", runtimeOff.contains("How things work"))

        // Each include toggle removes only its own section.
        val allOff = prompts.copy(
            sections = section(
                name = PromptSection("Called {name}.", included = false),
                worldRules = PromptSection("Rule one.\nRule two.", included = false),
                energy = PromptSection("Energy custom.", included = false),
                hunger = PromptSection("Hunger custom.", included = false),
                journalPrompt = PromptSection("Journal custom.", included = false),
                autonomy = PromptSection("Autonomy custom.", included = false),
            ),
        )
        val offFrame = ResidentPrompts.buildSeedFrame(world(allOff), own).text
        for (gone in listOf("Called ", "How things work", "Rule one.", "Energy custom.", "Hunger custom.", "Journal custom.", "Autonomy custom.")) {
            assertFalse("Toggle off removes \"$gone\": $offFrame", offFrame.contains(gone))
        }

        val customCompression = ResidentPrompts.buildCompressionFrame(world(prompts), emptyList()).text
        assertTrue(customCompression.endsWith("\n\nJournal custom."))
        val defaultCompression = ResidentPrompts.buildCompressionFrame(world(PromptConfig()), emptyList()).text
        assertTrue(defaultCompression.endsWith("\n\n${PromptConfig.DEFAULT_JOURNAL_SECTION}"))
    }

    @Test
    fun editSectionTextChangesPreviewBlankNameOmitsNameLineAndLegacyDefaultsDropOverrides() {
        // Edit section text -> live preview changes immediately and equals runtime seed frame.
        val baselinePreview = ResidentPrompts.buildSeedFrame(world(PromptConfig()), emptyList()).text
        val edited = PromptConfig(
            sections = section(
                worldRules = PromptSection("Edited world rules line."),
                energy = PromptSection("Preview energy text."),
                autonomy = PromptSection(included = true),
            ),
        )
        val state = world(edited)
        val defaults = ResidentPrompts.promptSectionDefaults(state)
        assertEquals("Your name is ${state.resident.name}.", defaults.name)
        assertTrue(defaults.worldRules.contains("Time passes because you act."))
        assertTrue(defaults.energy.contains("Effort uses energy."))
        assertTrue(defaults.hunger.contains("Hunger grows while you are awake."))
        assertEquals(PromptConfig.DEFAULT_JOURNAL_SECTION, defaults.journalPrompt)
        assertEquals(PromptConfig.DEFAULT_AUTONOMY_LINE, defaults.autonomy)

        val preview = ResidentPrompts.buildSeedFrame(state, emptyList()).text
        assertTrue(preview != baselinePreview)
        assertTrue(preview.contains("Edited world rules line."))
        assertTrue(preview.contains("Preview energy text."))
        assertFalse(preview.contains("Effort uses energy."))
        assertTrue(preview.contains(PromptConfig.DEFAULT_AUTONOMY_LINE))
        val runtimeState = WorldGenerator.create(
            "test_world",
            WorldKind.TEST,
            7L,
            WorldConfig.DEFAULT.withPrompts(edited),
        )
        assertEquals(preview, ResidentPrompts.buildSeedFrame(runtimeState, emptyList()).text)

        // Blank resident name -> no name line in defaults, preview, or runtime seed/compression frame.
        val blankState = WorldGenerator.create(
            "blank_name_world",
            WorldKind.TEST,
            7L,
            WorldConfig.DEFAULT.withPrompts(PromptConfig()),
            residentName = "",
        )
        assertEquals("", ResidentPrompts.promptSectionDefaults(blankState).name)
        val blankSeed = ResidentPrompts.buildSeedFrame(blankState, emptyList()).text
        assertFalse("Blank name must omit name line: $blankSeed", blankSeed.contains("Your name is"))
        assertFalse("Blank name must not substitute seeded name: $blankSeed", blankSeed.contains("Calla"))
        val blankCompression = ResidentPrompts.buildCompressionFrame(blankState, emptyList()).text
        assertFalse("Blank name must omit name line in compression: $blankCompression", blankCompression.contains("Your name is"))

        // Migrate saved defaults: drop legacy seedFrameOverride/orderLine/etc., keep section values.
        val legacySavedJson = """
            {
              "seedFrameOverride": "OLD OVERRIDE SHOULD BE DROPPED",
              "orderLine": "OLD ORDER LINE",
              "journalQuestion": "OLD QUESTION",
              "journalHonestyLine": "OLD HONESTY",
              "triggerText": "OLD TRIGGER",
              "verbSetVersion": 2,
              "sections": {
                "worldRules": {"text": "Kept rules section.", "included": false},
                "energy": {"text": "Kept energy section.", "included": true},
                "autonomy": {"text": "Kept autonomy.", "included": true}
              }
            }
        """.trimIndent()
        val migrated = PromptConfig.fromJsonOrFactory(legacySavedJson)
        assertFalse(migrated.sections.worldRules.included)
        assertEquals("Kept rules section.", migrated.sections.worldRules.text)
        assertEquals("Kept energy section.", migrated.sections.energy.text)
        assertTrue(migrated.sections.autonomy.included)
        assertEquals("Kept autonomy.", migrated.sections.autonomy.text)
        val migratedSeed = ResidentPrompts.buildSeedFrame(world(migrated), emptyList()).text
        assertFalse("Legacy override must not appear", migratedSeed.contains("OLD OVERRIDE"))
        assertFalse("Toggled-off worldRules must stay off after migration", migratedSeed.contains("How things work"))
        assertTrue("Kept section values must render", migratedSeed.contains("Kept energy section."))
        assertTrue("Kept autonomy section must render", migratedSeed.contains("Kept autonomy."))
        assertFalse("Re-encoded JSON must not contain legacy seedFrameOverride", migrated.toJson().contains("seedFrameOverride"))
    }

    @Test
    fun allSectionsOffGivesEmptyPreviewAndEmptySeed() {
        val allOff = PromptConfig(
            sections = section(
                name = PromptSection(included = false),
                worldRules = PromptSection(included = false),
                energy = PromptSection(included = false),
                hunger = PromptSection(included = false),
                journalPrompt = PromptSection(included = false),
                autonomy = PromptSection(included = false),
            ),
        )
        val blankState = WorldGenerator.create(
            "empty_seed",
            WorldKind.TEST,
            7L,
            WorldConfig.DEFAULT.withPrompts(allOff),
            residentName = "",
        )
        val preview = ResidentPrompts.buildSeedFrame(blankState, emptyList()).text
        val runtimeState = WorldGenerator.create(
            "runtime_empty_seed",
            WorldKind.TEST,
            7L,
            WorldConfig.DEFAULT.withPrompts(allOff),
            residentName = "",
        )
        val runtime = ResidentPrompts.buildSeedFrame(runtimeState, emptyList()).text
        assertEquals("All section toggles off must give an empty live preview", "", preview)
        assertEquals("Runtime seed must match the empty preview", preview, runtime)
        assertEquals("All section toggles off must give an empty compression frame", "", ResidentPrompts.buildCompressionFrame(blankState, emptyList()).text)
        val namedState = WorldGenerator.create(
            "named_empty_seed",
            WorldKind.TEST,
            7L,
            WorldConfig.DEFAULT.withPrompts(allOff),
            residentName = "Nova",
        )
        assertEquals("All off hides the name line too", "", ResidentPrompts.buildSeedFrame(namedState, emptyList()).text)
        for (forbidden in listOf("How things work", "Effort uses energy", "Hunger grows", PromptConfig.DEFAULT_HONESTY_LINE, "You wrote down", "Right now", "Perception", "Choose a tool")) {
            assertFalse("Empty preview must not contain \"$forbidden\"", preview.contains(forbidden))
        }
    }

    @Test
    fun eachSectionOnAddsOnlyItsText() {
        val allOff = section(
            name = PromptSection(included = false),
            worldRules = PromptSection(included = false),
            energy = PromptSection(included = false),
            hunger = PromptSection(included = false),
            journalPrompt = PromptSection(included = false),
            autonomy = PromptSection(included = false),
        )
        fun previewFor(sections: PromptSectionSettings, residentName: String = ""): String {
            val state = WorldGenerator.create(
                "only_section",
                WorldKind.TEST,
                7L,
                WorldConfig.DEFAULT.withPrompts(PromptConfig(sections = sections)),
                residentName = residentName,
            )
            return ResidentPrompts.buildSeedFrame(state, emptyList()).text
        }
        val nameOnly = allOff.copy(name = PromptSection("Only {name}.", included = true))
        assertEquals("Only Nova.", previewFor(nameOnly, residentName = "Nova"))
        val rulesOnly = allOff.copy(worldRules = PromptSection("Only rules.", included = true))
        assertEquals("Only rules.", previewFor(rulesOnly))
        val energyOnly = allOff.copy(energy = PromptSection("Only energy.", included = true))
        assertEquals("Only energy.", previewFor(energyOnly))
        val hungerOnly = allOff.copy(hunger = PromptSection("Only hunger.", included = true))
        assertEquals("Only hunger.", previewFor(hungerOnly))
        val journalOnly = allOff.copy(journalPrompt = PromptSection("Only journal.", included = true))
        assertEquals("Only journal.", previewFor(journalOnly))
        val autonomyOnly = allOff.copy(autonomy = PromptSection("Only autonomy.", included = true))
        assertEquals("Only autonomy.", previewFor(autonomyOnly))
    }

    @Test
    fun defaultsKeepHeaderInWorldRulesAndHonestyInJournalSection() {
        val state = world(PromptConfig())
        val defaults = ResidentPrompts.promptSectionDefaults(state)
        assertTrue("How things work is part of the world rules section text", defaults.worldRules.startsWith("${ResidentPrompts.RULES_HEADER}\n"))
        assertTrue(defaults.worldRules.contains("Time passes because you act."))
        assertFalse("World rules default must not carry the journal honesty line", defaults.worldRules.contains(PromptConfig.DEFAULT_HONESTY_LINE))
        assertTrue("Journal section default carries the honesty line", defaults.journalPrompt.startsWith(PromptConfig.DEFAULT_HONESTY_LINE))
        assertTrue(defaults.journalPrompt.endsWith(PromptConfig.DEFAULT_JOURNAL_PROMPT))
        val customRules = PromptConfig(sections = section(worldRules = PromptSection("Rule from section only.")))
        val preview = ResidentPrompts.buildSeedFrame(world(customRules), emptyList()).text
        assertTrue(preview.contains("Rule from section only."))
        assertFalse("How things work must not appear when the world rules text does not include it", preview.contains(ResidentPrompts.RULES_HEADER))
        val runtimeState = WorldGenerator.create(
            "runtime_rules",
            WorldKind.TEST,
            7L,
            WorldConfig.DEFAULT.withPrompts(customRules),
        )
        assertEquals(preview, ResidentPrompts.buildSeedFrame(runtimeState, emptyList()).text)
    }

    @Test
    fun togglingJournalOffRemovesJournalHonestyHeaderAndEntries() {
        val prompts = PromptConfig(sections = section(journalPrompt = PromptSection(included = false)))
        val state = world(prompts)
        val entry = JournalEntry(
            id = "j1",
            worldId = state.worldId,
            residentId = state.resident.id,
            day = WorldClock.dayOf(state.slot),
            slot = state.slot,
            text = "A private memory line.",
            createdAtEpochMs = 0L,
            x = state.resident.x,
            y = state.resident.y,
            place = "here",
        )
        val seed = ResidentPrompts.buildSeedFrame(state, listOf(entry)).text
        val compression = ResidentPrompts.buildCompressionFrame(state, listOf(entry)).text
        for (text in listOf(seed, compression)) {
            assertFalse("Journal off removes the honesty line", text.contains(PromptConfig.DEFAULT_HONESTY_LINE))
            assertFalse("Journal off removes the journal header", text.contains("You wrote down"))
            assertFalse("Journal off removes journal entries", text.contains("A private memory line."))
            assertFalse("Journal off removes the past marker", text.contains(ResidentPrompts.EARLIER_WROTE_MARKER))
        }
        val noRules = world(PromptConfig(sections = section(worldRules = PromptSection(included = false))))
        val noRulesSeed = ResidentPrompts.buildSeedFrame(noRules, emptyList()).text
        assertFalse("World rules off removes How things work", noRulesSeed.contains(ResidentPrompts.RULES_HEADER))
        assertFalse("World rules off removes the runtime context that belongs to it", noRulesSeed.contains("Right now") || noRulesSeed.contains("Perception"))
    }

    @Test
    fun presetsSetValuesAndTogglesAndWriteJournalStaysToggleable() {
        val defaultConfig = PromptConfig()
        assertFalse("Autonomy line is off by default", defaultConfig.sections.autonomy.included)
        val defaultSeed = ResidentPrompts.buildSeedFrame(world(defaultConfig), emptyList()).text
        assertFalse(defaultSeed.contains(PromptConfig.DEFAULT_AUTONOMY_LINE))

        val autonomous = defaultConfig.withPreset(PromptPresets.AUTONOMOUS)
        assertTrue(autonomous.sections.autonomy.included)
        assertTrue(ResidentPrompts.buildSeedFrame(world(autonomous), emptyList()).text.contains(PromptConfig.DEFAULT_AUTONOMY_LINE))
        val editedAfterPreset = autonomous.copy(
            sections = autonomous.sections.copy(autonomy = autonomous.sections.autonomy.copy(text = "Edited autonomy.")),
        )
        assertTrue(editedAfterPreset.sections.autonomy.included)
        assertTrue(ResidentPrompts.buildSeedFrame(world(editedAfterPreset), emptyList()).text.contains("Edited autonomy."))

        val noActionJournal = defaultConfig.withPreset(PromptPresets.NO_ACTION_JOURNAL)
        assertFalse("write_journal" in noActionJournal.effectiveActionVerbs())
        assertTrue("write_journal" in noActionJournal.hiddenVerbs)
        assertTrue(noActionJournal.withPreset(PromptPresets.DEFAULT).effectiveActionVerbs().contains("write_journal"))

        val hidden = defaultConfig.hidden("write_journal")
        assertFalse("write_journal" in hidden.effectiveActionVerbs())
        assertTrue("write_journal" in hidden.hidden("write_journal").visible("write_journal").effectiveActionVerbs())
        assertTrue("Baseline write_journal is toggleable, not locked", "write_journal" in defaultConfig.effectiveActionVerbs())
        assertTrue(PromptPresets.DEFAULT.bodyToggles.energyEnabled && PromptPresets.DEFAULT.bodyToggles.hungerEnabled)
        assertEquals(3, PromptPresets.ALL.size)
    }
}
