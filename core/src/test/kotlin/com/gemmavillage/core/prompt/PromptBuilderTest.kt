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
    fun sectionsAreSeparateEditableToggledAndLegacyFieldsStayReadable() {
        val prompts = PromptConfig(
            sections = section(
                name = PromptSection("Called {name}."),
                worldRules = PromptSection("Rule one.\nRule two."),
                energy = PromptSection("Energy custom."),
                hunger = PromptSection("Hunger custom."),
                journalPrompt = PromptSection("Journal custom."),
                autonomy = PromptSection("Autonomy custom.", included = true),
            ),
            orderLine = "Pick one.",
            journalQuestion = "Legacy question?",
            journalHonestyLine = "Custom honesty line.",
            triggerText = "Custom trigger.",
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
        assertTrue(frame.text.endsWith("Pick one."))
        assertEquals("Custom trigger.", frame.triggerText)
        assertFalse(frame.text.contains("Effort uses energy."))

        // Each include toggle removes only its own section.
        val off = prompts.copy(
            sections = section(
                name = PromptSection("Called {name}.", included = false),
                worldRules = PromptSection("Rule one.\nRule two.", included = false),
                energy = PromptSection("Energy custom.", included = false),
                hunger = PromptSection("Hunger custom.", included = false),
                journalPrompt = PromptSection("Journal custom.", included = false),
                autonomy = PromptSection("Autonomy custom.", included = false),
            ),
        )
        val offFrame = ResidentPrompts.buildSeedFrame(world(off), own).text
        for (gone in listOf("Called ", "How things work", "Rule one.", "Energy custom.", "Hunger custom.", "Journal custom.", "Autonomy custom.")) {
            assertFalse("Toggle off removes \"$gone\": $offFrame", offFrame.contains(gone))
        }

        // Legacy honesty applies to the default world-rules section, and legacy seed override still works.
        val legacyHonesty = ResidentPrompts.buildSeedFrame(world(PromptConfig(journalHonestyLine = "Custom honesty line.")), emptyList()).text
        assertTrue(legacyHonesty.contains("Custom honesty line."))
        val legacyOverride = ResidentPrompts.buildSeedFrame(
            world(PromptConfig(seedFrameOverride = "Legacy {name}.\n{journal}")),
            own,
        ).text
        assertTrue(legacyOverride.contains("Legacy ${state.resident.name}."))
        assertTrue(legacyOverride.contains("A memory line."))

        val customCompression = ResidentPrompts.buildCompressionFrame(world(prompts), emptyList()).text
        assertTrue(customCompression.endsWith("\n\nJournal custom."))
        val legacyCompression = ResidentPrompts.buildCompressionFrame(
            world(PromptConfig(journalQuestion = "Legacy question?")),
            emptyList(),
        ).text
        assertTrue("Legacy journal question stays readable when the journal section text is blank", legacyCompression.endsWith("\n\nLegacy question?"))
    }

    @Test
    fun livePreviewEqualsRuntimeSeedAndUsesBuiltInSectionDefaults() {
        val custom = PromptConfig(
            sections = section(
                energy = PromptSection("Preview energy text."),
                autonomy = PromptSection(included = true),
            ),
        )
        val state = world(custom)
        val defaults = ResidentPrompts.promptSectionDefaults(state)
        assertEquals("Your name is ${state.resident.name}.", defaults.name)
        assertTrue(defaults.worldRules.contains("Time passes because you act."))
        assertTrue(defaults.energy.contains("Effort uses energy."))
        assertTrue(defaults.hunger.contains("Hunger grows while you are awake."))
        assertEquals(PromptConfig.DEFAULT_JOURNAL_PROMPT, defaults.journalPrompt)
        assertEquals(PromptConfig.DEFAULT_AUTONOMY_LINE, defaults.autonomy)

        val preview = ResidentPrompts.buildSeedFrame(state, emptyList()).text
        assertTrue(preview.contains("Preview energy text."))
        assertFalse(preview.contains("Effort uses energy."))
        assertTrue(preview.contains(PromptConfig.DEFAULT_AUTONOMY_LINE))
        val runtimeState = WorldGenerator.create(
            "test_world",
            WorldKind.TEST,
            7L,
            WorldConfig.DEFAULT.withPrompts(custom),
        )
        assertEquals(preview, ResidentPrompts.buildSeedFrame(runtimeState, emptyList()).text)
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
