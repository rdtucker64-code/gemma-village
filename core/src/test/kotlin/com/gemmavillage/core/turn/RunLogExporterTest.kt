package com.gemmavillage.core.turn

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
        replyDelayMs = 5_000L,
        tickMs = 1000L,
        worldCreatedAtMs = 0L,
        runStartedAtMs = 0L,
        runEndedAtMs = 5_000L,
        modelSha256 = "abc123",
        promptVersion = "phase4-15min-test",
        bodyConfig = "thresholds: hunger >=75 aching; pressures: ...",
        weatherConfig = "model seeded-weather-v1 | version 1 | 4-hour blocks",
        nextSlotRule = "missed turn starts are not replayed and are logged",
        clockConfig = "480 real minutes per in-world day | 96 turns per day | 300 s per turn | configurable",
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
        bodyStats = "Energy 100/100 | Hunger 30/100 | Health 90/100",
        perceptionSummary = "Time: Day 1, 06:00 (morning) | Weather: clear sky | Place: You are in a dry shelter.",
        thought = "I look first and then choose.",
        modelText = "I will take two berries.",
        calls = listOf(
            RunLogCall("look_around", "{}", true, "You are in a dry shelter."),
            RunLogCall("take", "{\"target\":\"berry_bush_1\",\"count\":2}", true, "You took 2 berries."),
        ),
        noActionReason = null,
        warnings = listOf("possible loop: take called 3 turns in a row"),
        journalEntries = emptyList(),
        durationMs = 2500L,
        promptLayerTokens = mapOf("rules" to 120, "journal" to 80, "state" to 30, "alerts" to 0),
        promptTotalTokens = 230,
        attempts = listOf("attempt 1: thinking budget 512, output budget 1024, end info_call"),
        rawOutput = "line one\nline two · with dot",
        finishReason = "STOP",
        thinkingTokens = 140,
        outputTokens = 22,
        conversationMode = "seed",
        contextSeedTokens = 230,
        contextUpdateTokens = 0,
        contextReplyTokens = 162,
        contextTotalTokens = 392,
        windowReplies = 1,
        timeAdvancedMinutes = 15,
        promptText = "HOW THINGS WORK\n- A rule.\n\nChoose a tool to use.",
        triggerText = "You are awake.",
    )

    private fun noActionRound() = RunLogRound(
        order = 2,
        turnId = "t_living_1_s1_action",
        createdAtMs = 5000L,
        completedAtMs = 6000L,
        slot = 1L,
        day = 1,
        hour = 6,
        kind = "ACTION",
        status = "FAILED",
        endReason = TurnPolicy.END_NO_TOOL_CALL,
        bodyStats = "Energy 100/100 | Hunger 30/100 | Health 90/100",
        perceptionSummary = "Time: Day 1, 06:15 (morning) | Weather: clear sky | Place: You are in a dry shelter.",
        thought = null,
        modelText = "",
        calls = emptyList(),
        noActionReason = "model replied without a tool call",
        warnings = listOf("attempt 1 failed (no_tool_call); retrying with thinking budget 256"),
        journalEntries = emptyList(),
        durationMs = 1000L,
        promptLayerTokens = mapOf("result" to 48, "alerts" to 12),
        promptTotalTokens = 60,
        attempts = listOf("attempt 1: finish LENGTH, end no_tool_call"),
        rawOutput = "Still thinking...",
        finishReason = "LENGTH",
        thinkingTokens = 256,
        outputTokens = 5,
        conversationMode = "update",
        contextSeedTokens = 230,
        contextUpdateTokens = 60,
        contextReplyTokens = 423,
        contextTotalTokens = 713,
        windowReplies = 2,
        timeAdvancedMinutes = 15,
        promptText = "RESULT\nYou rest a while.",
    )

    @Test
    fun logHasUtf8BomAsciiSeparatorsAndNoMiddleDots() {
        val round = appliedRound().copy(modelText = "line one\nline two · with dot", rawOutput = "line one\nline two · with dot")
        val text = RunLogExporter.build(meta, listOf(round), emptyList(), emptyList())
        assertTrue("Log starts with the UTF-8 BOM", text.startsWith("\uFEFF"))
        assertTrue(text.contains("GEMMA VILLAGE RUN LOG"))
        assertFalse("No middle dot survives", text.contains("·"))
        assertTrue("Actual output keeps its lines whole and middle dots become ASCII pipes", text.contains("Actual output: line one\nline two | with dot"))
    }

    @Test
    fun headerLogsModelPromptVersionSamplingContextThinkingSeedClockAndLayout() {
        val text = RunLogExporter.build(meta, emptyList(), emptyList(), emptyList())
        assertTrue(text.contains("World: living_1 (LIVING)"))
        assertTrue(text.contains("Seed: 3"))
        assertTrue(text.contains("Prompt version: phase4-15min-test"))
        assertTrue(text.contains("Thinking: enabled | budget 512 tokens per round"))
        assertTrue(text.contains("Context: 8192 tokens"))
        assertTrue(text.contains("Flat time: 15 in-world minutes per action reply"))
        assertTrue(text.contains("Conversation: one persistent conversation per resident"))
        assertTrue(text.contains("Clock config: 480 real minutes per in-world day | 96 turns per day | 300 s per turn | configurable"))
        assertTrue(text.contains("Body config: thresholds: hunger >=75 aching; pressures: ..."))
        assertTrue(text.contains("Weather config: model seeded-weather-v1 | version 1 | 4-hour blocks"))
        assertTrue(text.contains("Reply pacing: 5 s after each reply ends before the next prompt | range 1-60 s, step 1 s | real time only; advances no in-world time"))
        assertTrue(text.contains("Clock: NORMAL | 5 s reply delay after each reply ends | observer poll 1000 ms (1 Hz) | missed turn starts are not replayed and are logged"))
        assertTrue(text.contains("(no rounds)"))
        assertTrue(text.contains("Rendered chat template text: not exposed by LiteRT-LM 0.21.0"))
        assertFalse("Header does not advertise adapter diagnostics", text.contains("Adapter diagnostics"))
        assertFalse("Header does not describe Attempt logging", text.contains("each Attempt logs"))
    }

    @Test
    fun fastClockHeaderRecordsTheNoSkipRule() {
        val fast = meta.copy(clockSpeed = "FAST", replyDelayMs = 5_000L, nextSlotRule = "")
        val text = RunLogExporter.build(fast, emptyList(), emptyList(), emptyList())
        assertTrue(
            text.contains(
                "Clock: FAST | 5 s reply delay after each reply ends | observer poll 1000 ms (1 Hz) | next prompt starts after the configured reply delay; no reply is skipped",
            ),
        )
    }

    @Test
    fun everyRoundLogsReadablePromptActionOutputAndFailedRoundsAreOnePlainLine() {
        val update = appliedRound().copy(
            order = 3,
            status = "COMPLETED",
            conversationMode = "update",
            promptText = "RESULT\nYou rest a while.",
            triggerText = "",
            rawOutput = "",
            modelText = "I stay still.",
            thought = "I stay here.",
            calls = listOf(RunLogCall("do_nothing", "{}", true, "You stay still. Nothing happens.")),
            warnings = emptyList(),
            journalEntries = emptyList(),
        )
        val text = RunLogExporter.build(meta, listOf(noActionRound(), appliedRound(), update), emptyList(), emptyList())
        val r1 = text.substringAfter("==== ROUND 1 ====").substringBefore("==== ROUND 2 ====")
        assertTrue(r1.contains("Clock: Day 1, 06:00 (slot 0) | action | DONE | action_applied | time advanced 15 min"))
        assertTrue(r1.contains("Action taken: look_around"))
        assertTrue(r1.contains("Action taken: take target=berry_bush_1 count=2"))
        assertTrue(r1.contains("World result: You took 2 berries."))
        assertTrue(r1.contains("Warnings / loop flags:"))
        assertTrue(r1.contains("Chain of thought: I look first and then choose."))
        assertTrue(r1.contains("Actual output: I will take two berries."))
        assertTrue(r1.contains("Prompt sent (seed system frame):\nHOW THINGS WORK\n- A rule.\n\nChoose a tool to use."))
        assertTrue(r1.contains("Trigger sent: You are awake."))
        for (absent in listOf("Conversation:", "context seed", "Message tokens", "Finish reason", "Tokens: thinking", "Raw model output", "Attempts:", "Raw output:")) {
            assertFalse("Adapter plumbing must not be exported: $absent\n$r1", r1.contains(absent))
        }

        val r2 = text.substringAfter("==== ROUND 2 ====").substringBefore("==== ROUND 3 ====")
        assertTrue(r2.contains("Failed: no_tool_call | model replied without a tool call | attempts 1"))
        assertFalse("Failed round is one plain line: no prompt", r2.contains("Prompt sent"))
        assertFalse("Failed round has no chain of thought", r2.contains("Chain of thought"))
        assertFalse("Failed round has no actual output", r2.contains("Actual output"))
        assertFalse("Failed round has no world-state block", r2.contains("World-state change"))
        assertFalse("Failed round has no attempt dump", r2.contains("Attempts:"))

        val r3 = text.substringAfter("==== ROUND 3 ====").substringBefore("==== JOURNALS")
        assertTrue(r3.contains("Prompt sent (environment update):\nRESULT\nYou rest a while."))
        assertFalse("Update round does not repeat the seed system frame", r3.contains("HOW THINGS WORK"))
        assertFalse("Update round has no trigger", r3.contains("Trigger sent"))
        assertTrue(r3.contains("Chain of thought: I stay here."))
        assertTrue(r3.contains("Actual output: I stay still."))
    }

    @Test
    fun journalsAndWarningsComeAfterTheRoundsAndUseAsciiPipes() {
        val text = RunLogExporter.build(
            meta,
            emptyList(),
            listOf(RunLogJournal("resident_1", 1, 16L, "Today I ate berries.\nIt rained · then turned cold.")),
            listOf(RunLogIntervention(7000L, "TURN_FAILED", 2L, "no valid tool call after 3 attempts")),
        )
        assertTrue(text.contains("==== JOURNALS (observer only; written when prompted; private from other residents) ===="))
        assertTrue(text.contains("[Day 1 | slot 16] resident_1: Today I ate berries. It rained | then turned cold."))
        assertTrue(text.contains("==== 2. ALL INTERRUPTIONS AND THEIR REASONS ===="))
        assertTrue(text.contains(" | TURN_FAILED | slot 2 | reason: no valid tool call after 3 attempts"))
        assertFalse(text.contains("·"))
    }

    @Test
    fun journalTextAppearsOnlyInJournalSectionsAndNeverInPublicEventLines() {
        val secret = "SECRET_JOURNAL_LINE_ONLY_OBSERVER"
        val rounds = listOf(
            appliedRound().copy(journalEntries = listOf(secret)),
            noActionRound().copy(journalEntries = emptyList()),
        )
        val text = RunLogExporter.build(
            meta,
            rounds,
            listOf(RunLogJournal("resident_1", 1, 16L, secret)),
            emptyList(),
        )
        val journalsAt = text.indexOf("==== JOURNALS")
        assertTrue(journalsAt > 0)
        val beforeJournals = text.substring(0, journalsAt)
        val journalRound = beforeJournals.substringAfter("==== ROUND 1 ====").substringBefore("==== ROUND 2 ====")
        assertTrue("Journal round can show its own prompted entry", journalRound.contains(secret))
        val nonJournalRound = beforeJournals.substringAfter("==== ROUND 2 ====")
        assertFalse("Journal text never leaks into another round/public log line", nonJournalRound.contains(secret))
        assertFalse("Journal text is not in world result lines", journalRound.contains("World result: $secret"))
    }

    @Test
    fun replyPacingHeaderAndSummaryCountThoughtMentionsFramesWakeReasonsAndCompressionEntries() {
        val seed = appliedRound().copy(
            thought = "Maybe the user wants berries. The user is quiet.",
            conversationMode = "seed",
            contextTotalTokens = 392,
        )
        val compressor = appliedRound().copy(
            order = 3,
            thought = "I choose what to remember.",
            conversationMode = "compression",
            journalEntries = listOf("resident_1: COMPRESSION_ENTRY"),
            contextTotalTokens = 520,
            wakeReason = null,
        )
        val napWake = appliedRound().copy(
            order = 4,
            thought = null,
            conversationMode = "update",
            wakeReason = "nap complete",
            contextTotalTokens = 710,
        )
        val sleeper = appliedRound().copy(
            order = 5,
            thought = "I wake from a long rest.",
            conversationMode = "update",
            wakeReason = "long rest complete",
            contextTotalTokens = 900,
        )
        val text = RunLogExporter.build(meta.copy(replyDelayMs = 5_000L), listOf(seed, compressor, napWake, sleeper), emptyList(), emptyList())
        assertTrue(text.contains("Reply pacing: 5 s after each reply ends before the next prompt | range 1-60 s, step 1 s | real time only; advances no in-world time"))
        assertTrue(text.contains("==== SUMMARY ===="))
        assertTrue(text.contains("Thought mentions of \"the user\": 2 across 3 chain-of-thought lines"))
        assertTrue(text.contains("Conversation frames: seed frames 1 | updates 2 | compression prompts 1"))
        assertTrue(text.contains("Wake reasons: nap complete x1 | long rest complete x1"))
        assertTrue(text.contains("Compression entries: 1 written (listed in JOURNALS)"))
        assertTrue(text.contains("Wake reason: nap complete"))
        assertTrue(text.contains("Chain of thought: I choose what to remember."))
        assertFalse("Summary has no runtime context token totals", text.contains("Context tokens: max context total"))
        assertFalse("Export has no context token plumbing", text.contains("context seed"))
        assertFalse("Export has no context token plumbing", text.contains("context total"))
    }

    @Test
    fun savedReplyRecordLogsExactPromptThoughtAndWholeReplyButNoAttemptOrRawPlumbing() {
        val longThought = "T".repeat(5000)
        val longText = "P".repeat(5000)
        val longRaw = "R".repeat(9000)
        val attemptBlock = "Attempt 1: no_tool_call\nRaw output:\n$longRaw\nChain of thought:\n$longThought"
        val round = appliedRound().copy(
            promptText = "Your name is Mara.\n\nHow things work\n- A rule.\n\nChoose a tool to use.",
            triggerText = "You are awake.",
            rawOutput = longRaw,
            thought = longThought,
            modelText = longText,
            attempts = listOf(attemptBlock),
        )
        val text = RunLogExporter.build(meta.copy(residentName = "Mara"), listOf(round), emptyList(), emptyList())
        assertTrue(text.contains("Resident: Mara"))
        assertTrue(text.contains("Prompt sent (seed system frame):\nYour name is Mara."))
        assertTrue(text.contains("Trigger sent: You are awake."))
        assertTrue(text.contains("Chain of thought: $longThought"))
        assertTrue(text.contains("Actual output: $longText"))
        assertFalse("Raw stream text is not exported", text.contains(longRaw))
        assertFalse("Attempt blocks are not exported", text.contains("Attempt 1:"))
        assertFalse("Raw output label is removed", text.contains("Raw output:"))
        assertFalse("Raw model output line is removed", text.contains("Raw model output:"))
        assertFalse("Model text duplicate is removed", text.contains("Model text:"))

        val emptyAdapter = appliedRound().copy(
            order = 2,
            rawOutput = "",
            thought = null,
            modelText = "",
            attempts = listOf("Attempt 1: no_tool_call | finish STOP | error none"),
        )
        val emptyText = RunLogExporter.build(meta, listOf(emptyAdapter), emptyList(), emptyList())
        assertTrue(emptyText.contains("Actual output: (none)"))
        assertFalse(emptyText.contains("adapter returned no raw output"))
        assertFalse(emptyText.contains("Attempt 1:"))

        val noReply = appliedRound().copy(order = 3, rawOutput = "", thought = null, modelText = "", attempts = emptyList())
        val noReplyText = RunLogExporter.build(meta, listOf(noReply), emptyList(), emptyList())
        assertTrue(noReplyText.contains("Actual output: (none)"))
    }

    @Test
    fun adapterDiagnosticsAndPerAttemptPlumbingAreNotExported() {
        val block = "Attempt 1: no_tool_call | thinking budget 256 | max output 1024 | finish stop | thinking tokens 0 | output tokens 0 | valid false | duration 104 ms\n" +
            "Raw output:\n(adapter returned no raw output; finish reason stop; thinking none; plain text none; tool call none; error none)\n" +
            "Chain of thought:\n(none recorded)\n" +
            "Model text:\n(none)\n" +
            "Tool call:\n(none)\n" +
            "Generation diagnostics:\n" +
            "Conversation: #3 | REBUILT conversation from clean saved transcript (failed conversation discarded, never reused) | reused previous conversation: no (new conversation object)\n" +
            "Role sequence check: OK (no two tool turns in a row, no empty model turn, no duplicated trigger)\n" +
            "Raw LiteRT-LM callback sequence (3 callbacks, 0 onMessage chunks):\n" +
            "  (adapter received NO onMessage chunks; generation produced no token or text chunk)\n" +
            "  +104 ms (1104) onDone: callback completed"
        val warnings = listOf(
            "attempt 1 failed (no_tool_call); retrying with thinking budget 256",
            "conversation role problem: role sequence mismatch",
            "possible loop: take called 3 turns in a row",
        )
        val text = RunLogExporter.build(
            meta,
            listOf(appliedRound().copy(attempts = listOf(block), warnings = warnings)),
            emptyList(),
            emptyList(),
        )
        for (absent in listOf(
            "Adapter diagnostics", "Attempts:", "Attempt 1:", "Generation diagnostics", "Raw LiteRT-LM",
            "Role sequence", "onDone", "+104 ms", "thinking tokens", "output tokens", "finish reason",
            "conversation role problem", "retrying with thinking budget", "each Attempt logs",
        )) {
            assertFalse("Diagnostic text must not be exported: $absent\n$text", text.contains(absent))
        }
        assertTrue("Readable loop flags stay", text.contains("Warnings / loop flags:\n  - possible loop: take called 3 turns in a row"))
        assertFalse("Per-attempt retry warning is filtered", text.contains("attempt 1 failed"))
    }

    @Test
    fun fuzzyFormatHeaderLogsRolePlanUserTriggerAndExistingFormatsDefaultToNative() {
        val fuzzy = RunLogExporter.build(
            meta.copy(actionFormat = "FUZZY_TEXT"),
            listOf(appliedRound().copy(promptText = "HOW YOU ACT\nYou act by writing what you do in plain words.", calls = emptyList())),
            emptyList(),
            emptyList(),
        )
        assertTrue(fuzzy.contains("Model: gemma4-e2b-abliterated | backend GPU | format FUZZY_TEXT | sha256 abc123"))
        assertTrue(fuzzy.contains("Action format: FUZZY_TEXT (Fuzzy text) | No tool declarations are sent."))
        assertTrue(fuzzy.contains("Environment updates arrive as plain text in a user turn, not tool responses. Roles: system frame, then user/model turns."))
        assertTrue(fuzzy.contains("Rendered chat template text: not exposed by LiteRT-LM 0.21.0"))
        assertTrue(fuzzy.contains("Trigger sent: You are awake."))
        assertFalse("Old role-labelled trigger line is not exported", fuzzy.contains("First message (role user"))
        assertTrue(fuzzy.contains("Prompt sent (seed system frame):\nHOW YOU ACT"))

        val native = RunLogExporter.build(meta, listOf(appliedRound()), emptyList(), emptyList())
        assertTrue(native.contains("Action format: native_function_calling (Native tool calls) | Tool declarations are sent to the model"))
        assertTrue(native.contains("Trigger sent: You are awake."))
        assertFalse("Old role-labelled trigger line is not exported", native.contains("First tool message (role tool)"))

        // Existing or unknown stored formats default to the current native behavior.
        assertEquals(com.gemmavillage.core.world.ResidentActionFormat.NATIVE_TOOL_CALLS, com.gemmavillage.core.world.ResidentActionFormat.fromStored("TEXT_LINES"))
        assertEquals(com.gemmavillage.core.world.ResidentActionFormat.NATIVE_TOOL_CALLS, com.gemmavillage.core.world.ResidentActionFormat.fromStored(null))
        assertEquals(com.gemmavillage.core.world.ResidentActionFormat.FUZZY_TEXT, com.gemmavillage.core.world.ResidentActionFormat.fromStored("FUZZY_TEXT"))
        assertTrue(
            RunLogExporter.build(meta.copy(actionFormat = "TEXT_LINES"), emptyList(), emptyList(), emptyList())
                .contains("Action format: TEXT_LINES (Native tool calls)"),
        )
    }

    @Test
    fun updateVoiceIsRecordedInHeaderAndObserverLogKeepsItsOwnVoice() {
        val defaultLog = RunLogExporter.build(meta, emptyList(), emptyList(), emptyList())
        assertTrue(defaultLog.contains("Update voice: SECOND_PERSON (Second person) | Updates address her as \"you\""))

        val first = RunLogExporter.build(
            meta.copy(updateVoice = "FIRST_PERSON"),
            listOf(
                appliedRound().copy(
                    promptText = "RESULT\nI am carrying: 2 berries.",
                    triggerText = "I am awake.",
                ),
            ),
            emptyList(),
            emptyList(),
        )
        assertTrue(first.contains("Update voice: FIRST_PERSON (First-person sensation) | Updates are written as her own experience"))
        assertTrue(first.contains("Trigger sent: I am awake."))
        assertTrue(first.contains("Prompt sent (seed system frame):\nRESULT\nI am carrying: 2 berries."))
        // Observer log voice stays as written: world result, body stats, and perception summary.
        assertTrue(first.contains("World result: You took 2 berries."))
        assertTrue(first.contains("Body: Energy 100/100 | Hunger 30/100 | Health 90/100"))
        assertTrue(first.contains("Perception: Time: Day 1, 06:00 (morning) | Weather: clear sky | Place: You are in a dry shelter."))

        val named = RunLogExporter.build(
            meta.copy(updateVoice = "NAME_ADDRESSED"),
            listOf(appliedRound().copy(promptText = "RESULT\nCalla — you took 2 berries.", triggerText = "Calla, you are awake.")),
            emptyList(),
            emptyList(),
        )
        assertTrue(named.contains("Update voice: NAME_ADDRESSED (Name-addressed) | Updates start with her recorded name"))
        assertTrue(named.contains("Trigger sent: Calla, you are awake."))

        // Unknown or missing stored voice defaults to second person in the header.
        val old = RunLogExporter.build(meta.copy(updateVoice = "OLD_UNKNOWN"), emptyList(), emptyList(), emptyList())
        assertTrue(old.contains("Update voice: OLD_UNKNOWN (Second person)"))
    }

    @Test
    fun defaultSamplingMatchesTheTestDefaults() {
        val defaults = ModelRunSettings()
        assertEquals(0.8, defaults.temperature, 0.0)
        assertEquals(0.95, defaults.topP, 0.0)
        assertEquals(40, defaults.topK)
        val text = RunLogExporter.build(meta, emptyList(), emptyList(), emptyList())
        assertTrue(text.contains("Sampling: temperature 0.80 | top_p 0.95 | top_k 40"))
    }
}
