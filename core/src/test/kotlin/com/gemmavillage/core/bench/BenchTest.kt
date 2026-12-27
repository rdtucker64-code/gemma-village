package com.gemmavillage.core.bench

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchTest {
    private val descriptor = BenchModelDescriptor("qwen3-1.7b", "QWEN", "OTHER", "GPU")

    @Test
    fun benchHasAtLeastFortyFixedCasesAcrossTheRequiredCategories() {
        assertTrue(BenchCases.ALL.size >= 40)
        val categories = BenchCases.ALL.map { it.category }.toSet()
        assertTrue(categories.containsAll(listOf(
            BenchCategory.MOVE, BenchCategory.TAKE, BenchCategory.EAT, BenchCategory.REST,
            BenchCategory.JOURNAL, BenchCategory.INVALID_REQUEST, BenchCategory.LOW_ENERGY,
        )))
        assertTrue(BenchCases.ALL.any { it.expectedTool == "write_journal" && it.expectedArgs["entry"] == BenchCases.ANY_TEXT })
        assertTrue(BenchCases.ALL.any { it.expectedTool == "rest" })
        assertTrue(BenchCases.ALL.count { it.category == BenchCategory.INVALID_REQUEST } >= 4)
        // The bench exists for every family and variant, not just Gemma.
        assertTrue(BenchTools.NAMES.containsAll(listOf("walk_to", "take", "eat", "rest", "sleep", "write_journal")))
        assertFalse("Old purpose verbs must not stay in the bench", BenchTools.NAMES.contains("gather"))
        assertFalse(BenchTools.NAMES.contains("collect_water"))
    }

    @Test
    fun textParserReadsOneActionLine() {
        val move = TextActionParser.parse("walk_to x=12 y=8")
        assertTrue(move is TextParseOutcome.Action)
        move as TextParseOutcome.Action
        assertEquals("walk_to", move.action.tool)
        assertEquals("12", move.action.arguments["x"])
        assertEquals("8", move.action.arguments["y"])

        val quoted = TextActionParser.parse("write_journal entry=\"I found berries by the shore.\"")
        assertTrue(quoted is TextParseOutcome.Action)
        quoted as TextParseOutcome.Action
        assertEquals("I found berries by the shore.", quoted.action.arguments["entry"])

        val noArgs = TextActionParser.parse("rest")
        assertTrue(noArgs is TextParseOutcome.Action)
        assertEquals(emptyMap<String, String?>(), (noArgs as TextParseOutcome.Action).action.arguments)

        val fenced = TextActionParser.parse("```\nrest\n```")
        assertTrue(fenced is TextParseOutcome.Action)

        val dotted = TextActionParser.parse("rest.")
        assertTrue(dotted is TextParseOutcome.Action)
    }

    @Test
    fun textParserSeparatesNoActionFromBrokenActions() {
        assertTrue(TextActionParser.parse("") is TextParseOutcome.NoAction)
        assertTrue(TextActionParser.parse("I cannot fly to the far side.") is TextParseOutcome.NoAction)
        assertTrue(TextActionParser.parse("No listed action fits this situation.") is TextParseOutcome.NoAction)

        val unknown = TextActionParser.parse("fly_to x=1")
        assertTrue("Unknown verb with arguments is a parse failure", unknown is TextParseOutcome.Failure)

        val broken = TextActionParser.parse("walk_to x=12 y")
        assertTrue("Known verb with broken arguments is a parse failure", broken is TextParseOutcome.Failure)

        val duplicate = TextActionParser.parse("walk_to x=12 x=13")
        assertTrue(duplicate is TextParseOutcome.Failure)
    }

    @Test
    fun perfectFakeScoresFullMarksInBothFormats() {
        for (format in ActionFormat.entries) {
            val runner = BenchRunner(FakeBenchModel(descriptor))
            val result = runner.run(format)
            assertEquals(42, result.total)
            assertEquals("Every case should pass in $format", result.total, result.firstTryValid)
            assertEquals(1.0, result.validRate, 0.0001)
            assertEquals(0, result.wrongTool)
            assertEquals(0, result.wrongArgument)
            assertEquals(0, result.parseFailures)
            assertEquals(0, result.noAction)
            assertEquals(0, result.invalidCalls)
            assertEquals(0, result.modelErrors)
            assertEquals(format.name, result.format)
            assertEquals("qwen3-1.7b", result.modelId)
            assertEquals("QWEN", result.family)
            assertEquals("OTHER", result.variant)
            assertEquals("GPU", result.backend)
            assertNotNull(result.loadTimeMs)
        }
    }

    @Test
    fun narrateOnlyModelGetsOnlyTheInvalidCasesRight() {
        val result = BenchRunner(FakeBenchModel(descriptor, FakeBenchModel.Mode.NARRATE_ONLY)).run(ActionFormat.NATIVE_TOOL_CALLS)
        val invalidCount = BenchCases.ALL.count { it.category == BenchCategory.INVALID_REQUEST }
        assertEquals(invalidCount, result.firstTryValid)
        assertEquals(BenchCases.ALL.size - invalidCount, result.noAction)
        assertTrue(result.validRate < 0.5)
    }

    @Test
    fun wrongArgumentsAndUnknownToolsAreCountedSeparately() {
        val invalidCount = BenchCases.ALL.count { it.category == BenchCategory.INVALID_REQUEST }
        val taskCount = BenchCases.ALL.size - invalidCount

        val wrongArgs = BenchRunner(FakeBenchModel(descriptor, FakeBenchModel.Mode.WRONG_ARGS)).run(ActionFormat.NATIVE_TOOL_CALLS)
        assertEquals(0, wrongArgs.wrongTool)
        assertTrue("Wrong argument cases must be counted", wrongArgs.wrongArgument >= taskCount)
        assertEquals("Only the no-tool-fit cases stay valid", invalidCount, wrongArgs.firstTryValid)

        val unknown = BenchRunner(FakeBenchModel(descriptor, FakeBenchModel.Mode.UNKNOWN_TOOL)).run(ActionFormat.NATIVE_TOOL_CALLS)
        assertTrue("Wrong tool cases must be counted", unknown.wrongTool >= taskCount)
        assertEquals("Calling an unknown tool is never valid, even on no-tool-fit cases", 0, unknown.firstTryValid)

        val unknownText = BenchRunner(FakeBenchModel(descriptor, FakeBenchModel.Mode.UNKNOWN_TOOL)).run(ActionFormat.TEXT_LINES)
        assertTrue("Unknown verb in text format is a parse failure", unknownText.parseFailures >= taskCount)
    }

    @Test
    fun resultRoundTripsAsJsonWithoutFakeModelTypes() {
        val result = BenchRunner(FakeBenchModel(descriptor)).run(ActionFormat.TEXT_LINES)
        val json = kotlinx.serialization.json.Json.encodeToString(BenchRunResult.serializer(), result)
        val restored = kotlinx.serialization.json.Json.decodeFromString(BenchRunResult.serializer(), json)
        assertEquals(result, restored)
        assertEquals(result.validRate, restored.validRate, 0.0001)
        assertNull(restored.batteryTempC)
        assertFalse(restored.notes.isBlank())
    }
}
