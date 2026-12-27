package com.gemmavillage.core.config

import com.gemmavillage.core.prompt.BodyState
import com.gemmavillage.core.prompt.PromptComposer
import com.gemmavillage.core.prompt.PromptSections
import com.gemmavillage.core.prompt.ToolText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldConfigTest {
    private fun sections(weather: Phenomenon = Phenomenon.RAIN): PromptSections = PromptSections(
        worldRules = listOf("Energy costs effort.", "Rest and sleep always work."),
        tools = listOf(ToolText("rest", "", "Rest for a while.")),
        body = BodyState(energy = 25, hunger = 70, health = 80),
        weather = weather,
        isNight = false,
        perception = listOf("A berry bush is 2 tiles east."),
        ownJournal = listOf("A quiet morning."),
    )

    @Test
    fun defaultsMatchTheBaselineRules() {
        val config = WorldConfig.DEFAULT
        assertTrue(config.body.energyEnabled)
        assertTrue(config.body.hungerEnabled)
        assertEquals("rain", config.phenomena.labelFor(Phenomenon.RAIN))
        assertEquals("cold night", config.phenomena.labelFor(Phenomenon.COLD_NIGHT))
        assertEquals(1, config.configVersion)
    }

    @Test
    fun morningQuestionIsExactAndHasNoToday() {
        assertEquals("What do you do?", PromptComposer.MORNING_QUESTION)
        val prompt = PromptComposer.morning(WorldConfig.DEFAULT, sections())
        assertTrue(prompt.endsWith("What do you do?"))
        assertFalse("Morning prompt must not suggest a goal with the word today", prompt.contains("today", ignoreCase = true))
        assertEquals(
            "What happened, and what do you want to remember?",
            PromptComposer.EVENING_QUESTION,
        )
        assertTrue(PromptComposer.evening(WorldConfig.DEFAULT, sections()).endsWith(PromptComposer.EVENING_QUESTION))
    }

    @Test
    fun renamingAPhenomenonChangesEveryResidentFacingUse() {
        val config = WorldConfig.DEFAULT.withPhenomenonLabel(Phenomenon.RAIN, "falling water")
        val prompt = PromptComposer.morning(config, sections(Phenomenon.RAIN))
        assertTrue(prompt.contains("Weather: falling water"))
        assertFalse("The old label must not leak into the prompt", prompt.contains("Weather: rain"))
        assertEquals(2, config.configVersion)
        assertEquals("falling water", config.phenomena.labelFor(Phenomenon.RAIN))
        assertEquals("clear sky", config.phenomena.labelFor(Phenomenon.CLEAR))
    }

    @Test
    fun configRoundTripsThroughJsonAndKeepsRenames() {
        val config = WorldConfig.DEFAULT
            .withPhenomenonLabel(Phenomenon.RAIN, "falling water")
            .withBodyRules(BodyRuleToggles(energyEnabled = false, hungerEnabled = true))
        val restored = WorldConfig.fromJson(config.toJson())
        assertEquals(config, restored)
        assertEquals("falling water", restored.phenomena.labelFor(Phenomenon.RAIN))
        assertFalse(restored.body.energyEnabled)
        assertTrue(restored.body.hungerEnabled)
    }

    @Test
    fun bodyTogglesRemoveTheMatchingLinesFromPromptsAndHideNumbers() {
        val base = PromptComposer.morning(WorldConfig.DEFAULT, sections())
        assertTrue(base.contains("Your limbs feel heavy. Your thoughts slow."))
        assertTrue(base.contains("Your stomach feels empty."))
        assertTrue(base.contains("You are a little sore."))
        assertFalse("No numeric body stats in a resident template", base.contains("/100"))

        val noEnergy = PromptComposer.morning(WorldConfig.DEFAULT.withBodyRules(BodyRuleToggles(energyEnabled = false, hungerEnabled = true)), sections())
        assertFalse(noEnergy.contains("Your limbs feel heavy"))
        assertTrue(noEnergy.contains("Your stomach feels empty."))
        assertTrue(noEnergy.contains("You are a little sore."))

        val noHunger = PromptComposer.morning(WorldConfig.DEFAULT.withBodyRules(BodyRuleToggles(energyEnabled = true, hungerEnabled = false)), sections())
        assertTrue(noHunger.contains("Your limbs feel heavy"))
        assertFalse(noHunger.contains("Your stomach feels empty."))

        val none = PromptComposer.morning(WorldConfig.DEFAULT.withBodyRules(BodyRuleToggles(energyEnabled = false, hungerEnabled = false)), sections())
        assertFalse(none.contains("Your limbs feel heavy"))
        assertFalse(none.contains("Your stomach"))
        assertTrue("Health always stays visible", none.contains("You are a little sore."))
    }

    @Test
    fun blankPhenomenonLabelIsRejected() {
        try {
            WorldConfig.DEFAULT.withPhenomenonLabel(Phenomenon.RAIN, "   ")
            throw AssertionError("Blank label should fail")
        } catch (expected: IllegalArgumentException) {
            // expected
        }
    }

    @Test
    fun promptUsesOnlyTheAllowedSections() {
        val prompt = PromptComposer.morning(WorldConfig.DEFAULT, sections())
        val lines = prompt.lines()
        val expectedHeaders = listOf("World rules", "Body", "Tools", "Perception", PromptComposer.JOURNAL_HEADER)
        assertEquals("You wrote down (other residents cannot read this)", PromptComposer.JOURNAL_HEADER)
        val positions = expectedHeaders.map { header ->
            val index = lines.indexOf(header)
            assertTrue("Missing header: $header", index >= 0)
            index
        }
        assertEquals("Headers must stay in allowlist order", positions.sorted(), positions)
        assertTrue(prompt.startsWith("World rules\n"))
        assertFalse(prompt.contains("PERSONA", ignoreCase = true))
        assertFalse(prompt.contains("GOAL", ignoreCase = true))
        assertFalse(prompt.contains("TRAIT", ignoreCase = true))
        assertFalse("Journal header must not claim privacy from everyone", prompt.contains("private", ignoreCase = true))
        assertFalse(prompt.contains("unread", ignoreCase = true))
    }
}
