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
        body = BodyState(energy = 40, hunger = 70, health = 80),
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
            "What happened today, and what do you want to remember?",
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
    fun bodyTogglesRemoveTheMatchingLinesFromPrompts() {
        val base = PromptComposer.morning(WorldConfig.DEFAULT, sections())
        assertTrue(base.contains("Energy: 40/100"))
        assertTrue(base.contains("Hunger: 70/100"))
        assertTrue(base.contains("Health: 80/100"))

        val noEnergy = PromptComposer.morning(WorldConfig.DEFAULT.withBodyRules(BodyRuleToggles(energyEnabled = false, hungerEnabled = true)), sections())
        assertFalse(noEnergy.contains("Energy: 40/100"))
        assertTrue(noEnergy.contains("Hunger: 70/100"))
        assertTrue(noEnergy.contains("Health: 80/100"))

        val noHunger = PromptComposer.morning(WorldConfig.DEFAULT.withBodyRules(BodyRuleToggles(energyEnabled = true, hungerEnabled = false)), sections())
        assertTrue(noHunger.contains("Energy: 40/100"))
        assertFalse(noHunger.contains("Hunger: 70/100"))

        val none = PromptComposer.morning(WorldConfig.DEFAULT.withBodyRules(BodyRuleToggles(energyEnabled = false, hungerEnabled = false)), sections())
        assertFalse(none.contains("Energy:"))
        assertFalse(none.contains("Hunger:"))
        assertTrue("Health always stays visible", none.contains("Health: 80/100"))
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
        val expectedHeaders = listOf("WORLD RULES", "BODY", "TOOLS", "PERCEPTION", PromptComposer.JOURNAL_HEADER)
        assertEquals("OWN JOURNAL (other residents cannot read this)", PromptComposer.JOURNAL_HEADER)
        val positions = expectedHeaders.map { header ->
            val index = lines.indexOf(header)
            assertTrue("Missing header: $header", index >= 0)
            index
        }
        assertEquals("Headers must stay in allowlist order", positions.sorted(), positions)
        assertTrue(prompt.startsWith("WORLD RULES\n"))
        assertFalse(prompt.contains("PERSONA", ignoreCase = true))
        assertFalse(prompt.contains("GOAL", ignoreCase = true))
        assertFalse(prompt.contains("TRAIT", ignoreCase = true))
        assertFalse("Journal header must not claim privacy from everyone", prompt.contains("private", ignoreCase = true))
        assertFalse(prompt.contains("unread", ignoreCase = true))
    }
}
