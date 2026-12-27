package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelCatalog
import com.gemmavillage.core.model.ModelRunSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunLogExporterTest {
    private val meta = RunLogMeta(
        worldId = "living_1",
        worldKind = "LIVING",
        seed = 3L,
        modelId = "gemma4-e2b-abliterated",
        backend = "GPU",
        actionFormat = "native_function_calling",
        thinkingEnabled = true,
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
        temperature = 0.8,
        topP = 0.95,
        topK = 40,
        contextTokens = 8192,
        clockSpeed = "NORMAL",
        slotDurationMs = 20_000L,
        tickMs = 1000L,
        worldCreatedAtMs = 0L,
        runStartedAtMs = 0L,
        runEndedAtMs = 5_000L,
        modelSha256 = "abc123",
        promptVersion = "phase1-layered-test",
        bodyConfig = "thresholds: hunger >=75 aching; pressures: hunger +2/hour",
        weatherConfig = "model seeded-weather-v1 | version 1 | 4-hour blocks",
        nextSlotRule = "missed slot starts are not replayed and are logged",
    )

    private fun appliedRound() = RunLogRound(
        order = 1,
        turnId = "t_living_1_s0_action",
        createdAtMs = 0L,
        completedAtMs = 2500L,
        slot = 0L,
        day = 1,
        hour = 6,
        kind = "ACTION",
        status = "DONE",
        endReason = TurnPolicy.END_ACTION_APPLIED,
        bodyStats = "Energy 80/100 | Hunger 30/100 | Health 90/100",
        perceptionSummary = "Time: Day 1, 06:00 (morning) | Weather: clear sky | Place: You are at home, a dry shelter in a meadow.",
        thought = "I am rested and the berry bush is close.",
        modelText = "I will take two berries.",
        calls = listOf(RunLogCall("take", "{\"target\":\"berry_bush_1\",\"count\":2}", true, "You took 2 berries.")),
        noActionReason = null,
        warnings = listOf("possible loop: take called 3 rounds in a row"),
        journalEntries = emptyList(),
        durationMs = 2500L,
        promptLayerTokens = mapOf("rules" to 120, "body" to 210, "recent" to 0, "today" to 0, "journal" to 0),
        promptTotalTokens = 345,
        attempts = listOf("attempt 1: thinking budget 512, output budget 1024, finish STOP, end action_applied"),
        rawOutput = "line one\nline two · with dot",
        finishReason = "STOP",
        thinkingTokens = 140,
        outputTokens = 22,
    )

    private fun noActionRound() = RunLogRound(
        order = 2,
        turnId = "t_living_1_s1_action",
        createdAtMs = 5000L,
        completedAtMs = 6000L,
        slot = 1L,
        day = 1,
        hour = 7,
        kind = "ACTION",
        status = "FAILED",
        endReason = TurnPolicy.END_NO_TOOL_CALL,
        bodyStats = "Energy 78/100 | Hunger 32/100 | Health 90/100",
        perceptionSummary = "Time: Day 1, 07:00 (morning) | Weather: clear sky | Place: You are at home.",
        thought = null,
        modelText = "",
        calls = emptyList(),
        noActionReason = "model replied without a tool call",
        warnings = listOf("attempt 1 failed (no_tool_call); retrying with thinking budget 256"),
        journalEntries = emptyList(),
        durationMs = 1000L,
        promptLayerTokens = mapOf("rules" to 120, "body" to 210, "recent" to 140, "today" to 40, "journal" to 0),
        promptTotalTokens = 525,
        attempts = listOf("attempt 1: finish LENGTH, end no_tool_call", "attempt 2: finish LENGTH, end no_tool_call"),
        rawOutput = "Still thinking...",
        finishReason = "LENGTH",
        thinkingTokens = 256,
        outputTokens = 5,
    )

    @Test
    fun logHasUtf8BomAsciiSeparatorsAndNoMiddleDots() {
        val text = RunLogExporter.build(meta, listOf(appliedRound()), emptyList(), emptyList())
        assertTrue("Log starts with the UTF-8 BOM", text.startsWith("\uFEFF"))
        assertTrue(text.contains("GEMMA VILLAGE RUN LOG"))
        assertFalse("No middle dot survives", text.contains("·"))
        assertTrue("Middle dots in raw output become ASCII pipes", text.contains("line one line two | with dot"))
    }

    @Test
    fun headerLogsModelPromptVersionSamplingContextThinkingSeedAndClockPolicy() {
        val text = RunLogExporter.build(meta, emptyList(), emptyList(), emptyList())
        assertTrue(text.contains("World: living_1 (LIVING)"))
        assertTrue(text.contains("Seed: 3"))
        assertTrue(text.contains("Model: gemma4-e2b-abliterated | backend ${meta.backend} | format native_function_calling | sha256 abc123"))
        assertTrue(text.contains("Prompt version: phase1-layered-test"))
        assertTrue(text.contains("Thinking: enabled | budget 512 tokens per round"))
        assertTrue(text.contains("Max output: 1024 tokens (action rounds), 1280 tokens (journal round)"))
        assertTrue(text.contains("Sampling: temperature 0.80 | top_p 0.95 | top_k 40"))
        assertTrue(text.contains("Context: 8192 tokens"))
        assertTrue(text.contains("Body config: thresholds: hunger >=75 aching; pressures: hunger +2/hour"))
        assertTrue(text.contains("Weather config: model seeded-weather-v1 | version 1 | 4-hour blocks"))
        assertTrue(text.contains("Clock: NORMAL | 20 s per slot | tick 1000 ms (1 Hz) | missed slot starts are not replayed and are logged"))
        assertTrue(text.contains("(no rounds)"))
    }

    @Test
    fun fastClockHeaderRecordsTheNoSkipRule() {
        val fast = meta.copy(clockSpeed = "FAST", slotDurationMs = 20_000L, nextSlotRule = "")
        val text = RunLogExporter.build(fast, emptyList(), emptyList(), emptyList())
        assertTrue(
            text.contains(
                "Clock: FAST | 20 s per slot | tick 1000 ms (1 Hz) | next slot starts after the previous round ends (+1000 ms); no hour is skipped",
            ),
        )
    }

    @Test
    fun everyRoundLogsPromptTokenCountsRawOutputFinishThinkingOutputAndAttempts() {
        val text = RunLogExporter.build(
            meta,
            listOf(noActionRound(), appliedRound()),
            emptyList(),
            emptyList(),
        )
        val r1 = text.substringAfter("==== ROUND 1 ====").substringBefore("==== ROUND 2 ====")
        assertTrue(r1.contains("Clock: Day 1, 06:00 (slot 0) | action | DONE | action_applied"))
        assertTrue(r1.contains("Body: Energy 80/100 | Hunger 30/100 | Health 90/100"))
        assertTrue(r1.contains("Perception: Time: Day 1, 06:00 (morning) | Weather: clear sky"))
        assertTrue(r1.contains("Prompt tokens: rules 120 | body 210 | recent 0 | today 0 | journal 0 | total 345"))
        assertTrue(r1.contains("Finish reason: STOP"))
        assertTrue(r1.contains("Tokens: thinking 140 | output 22"))
        assertTrue(r1.contains("Raw model output: line one line two | with dot"))
        assertTrue(r1.contains("Attempts:"))
        assertTrue(r1.contains("  - attempt 1: thinking budget 512, output budget 1024, finish STOP, end action_applied"))
        assertTrue(r1.contains("Chain of thought: I am rested and the berry bush is close."))
        assertTrue(r1.contains("Model text: I will take two berries."))
        assertTrue(r1.contains("Action taken: take target=berry_bush_1 count=2"))
        assertTrue(r1.contains("World result: You took 2 berries."))
        assertTrue(r1.contains("Warnings / loop flags:"))
        assertTrue(r1.contains("  - possible loop: take called 3 rounds in a row"))

        val r2 = text.substringAfter("==== ROUND 2 ====").substringBefore("==== JOURNALS")
        assertTrue(r2.contains("Clock: Day 1, 07:00 (slot 1) | action | FAILED | no_tool_call"))
        assertTrue(r2.contains("Prompt tokens: rules 120 | body 210 | recent 140 | today 40 | journal 0 | total 525"))
        assertTrue(r2.contains("Finish reason: LENGTH"))
        assertTrue(r2.contains("Tokens: thinking 256 | output 5"))
        assertTrue(r2.contains("Raw model output: Still thinking..."))
        assertTrue(r2.contains("No action: model replied without a tool call"))
        assertTrue(r2.contains("Chain of thought: (none recorded)"))
    }

    @Test
    fun journalsAndWarningsComeAfterTheRoundsAndUseAsciiPipes() {
        val text = RunLogExporter.build(
            meta,
            emptyList(),
            listOf(RunLogJournal("resident_1", 1, 16L, "Today I ate berries.\nIt rained · then turned cold.")),
            listOf(RunLogIntervention(7000L, "TURN_FAILED", 2L, "no valid tool call after 3 attempts")),
        )
        assertTrue(text.contains("==== JOURNALS (observer only; private from other residents) ===="))
        assertTrue(text.contains("[Day 1 | slot 16] resident_1: Today I ate berries. It rained | then turned cold."))
        assertTrue(text.contains("==== INTERVENTIONS ===="))
        assertTrue(text.contains(" | TURN_FAILED | slot 2 | no valid tool call after 3 attempts"))
        assertFalse(text.contains("·"))
    }

    @Test
    fun defaultSamplingMatchesTheTestDefaults() {
        val defaults = ModelRunSettings()
        assertEquals(0.8, defaults.temperature, 0.0)
        assertEquals(0.95, defaults.topP, 0.0)
        assertEquals(40, defaults.topK)
        val text = RunLogExporter.build(
            meta.copy(temperature = defaults.temperature, topP = defaults.topP, topK = defaults.topK),
            emptyList(), emptyList(), emptyList(),
        )
        assertTrue(text.contains("Sampling: temperature 0.80 | top_p 0.95 | top_k 40"))
    }
}
