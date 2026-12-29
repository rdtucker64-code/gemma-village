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
            "How things work",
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
        assertTrue(defaultCompression.endsWith("\n\n${PromptConfig.DEFAULT_JOURNAL_TEXT}"))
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
        assertEquals(PromptConfig.DEFAULT_JOURNAL_PROMPT, defaults.journalPrompt)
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
