package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GenerationDiagnosticsTest {
    private val takeCall = ActionCall("take", mapOf("target" to "berry_bush_1", "count" to "2"))
    private val updateText = "RESULT\nYou take 2 berries from the berry bush."
    private val system = TranscriptMessage(
        TranscriptRole.SYSTEM,
        "system frame (seed/compression; passed as ConversationConfig.systemInstruction)",
        "HOW THINGS WORK\n- A rule.",
    )

    @Test
    fun retryRebuildsFromCleanSavedRepliesWhileSameConversationRetryWouldKeepFailedTurn() {
        val transcript = ConversationTranscript()
        transcript.openWindow(system.text)
        transcript.prepareTrigger("You are awake.")
        transcript.commit(replyText = "", thought = "I take berries.", calls = listOf(takeCall))
        val afterSeed = transcript.savedMessages()
        assertEquals(listOf(TranscriptRole.TOOL, TranscriptRole.MODEL), afterSeed.map { it.role })
        assertEquals("You are awake.", afterSeed[0].text)
        assertEquals("Tool-only reply keeps empty plain text", "", afterSeed[1].text)
        assertEquals("Saved model turn keeps the tool call so a rebuild can replay it", listOf(takeCall), afterSeed[1].toolCalls)
        assertTrue("Saved model turn carries no thought channel", afterSeed[1].channels.isEmpty())
        val savedSummary = afterSeed[1].toSummary()
        assertFalse("A saved tool-only reply with a tool call is not an empty model turn", "EMPTY_MODEL_TURN" in savedSummary.flags)
        assertTrue(savedSummary.flags.contains("TEXT_EMPTY_TOOL_CALL"))
        assertEquals(listOf("take {\"target\":\"berry_bush_1\",\"count\":\"2\"}"), savedSummary.toolCalls)

        transcript.prepareUpdate(updateText)
        // The attempt fails (empty STOP, no tool call): nothing is committed.
        transcript.prepareRetry()
        val clean = transcript.savedMessages()
        assertEquals("Failed attempt never enters the clean saved transcript", afterSeed, clean)
        assertEquals("The same environment update stays pending once", updateText, transcript.updatePending())
        assertEquals("environment update (role tool payload)", transcript.updateLabel())

        val incoming = TranscriptMessage(TranscriptRole.TOOL, transcript.updateLabel(), updateText)
        val rebuiltConversation = listOf(system) + clean + incoming
        val rebuiltSequence = GenerationDiagnosticsText.roleSequence(rebuiltConversation)
        assertTrue("Rebuilt conversation starts with SYSTEM", rebuiltSequence.startsWith("SYSTEM["))
        assertTrue("Then the saved trigger", " -> TOOL[trigger (role tool, environment payload)]" in rebuiltSequence)
        assertTrue("Then the saved model reply", " -> MODEL[saved model reply #1]" in rebuiltSequence)
        assertTrue(
            "Then the one update being sent",
            rebuiltSequence.endsWith("-> TOOL[environment update (role tool payload)]"),
        )
        assertTrue(
            "Rebuilt conversation has a clean alternating role sequence",
            GenerationDiagnosticsText.roleProblems(rebuiltConversation).isEmpty(),
        )
        assertEquals("Rebuilt saved model turn keeps the tool call", listOf(takeCall), clean[1].toolCalls)
        assertTrue(GenerationDiagnosticsText.lastTokensOfContext(rebuiltConversation).endsWith(updateText))

        // What a same-conversation retry would look like: the failed tool message and the empty
        // model turn the engine recorded for it stay in history, then the update is resent.
        val sameConversation = listOf(system) + afterSeed +
            TranscriptMessage(TranscriptRole.TOOL, "environment update (failed attempt)", updateText) +
            TranscriptMessage(TranscriptRole.MODEL, "failed model turn", "", emptyMap(), emptyList()) +
            incoming
        val sameProblems = GenerationDiagnosticsText.roleProblems(sameConversation)
        assertTrue(
            "Same-conversation retry keeps the failed empty model turn in history",
            sameProblems.any { "EMPTY MODEL turn" in it },
        )

        // If the failed attempt left no model turn at all, the same-conversation retry has two
        // tool turns in a row.
        val noModelTurn = listOf(system) + afterSeed +
            TranscriptMessage(TranscriptRole.TOOL, "environment update (failed attempt)", updateText) +
            incoming
        assertTrue(
            "Missing model turn gives two tool turns in a row",
            GenerationDiagnosticsText.roleProblems(noModelTurn).any { "TWO TOOL TURNS IN A ROW" in it },
        )

        // The old rebuild shape wrote an empty model message without the tool call; that history
        // is malformed too. This is what the round 7 adapter would have rebuilt from.
        val oldBuggyRebuild = listOf(
            system,
            afterSeed[0],
            TranscriptMessage(TranscriptRole.MODEL, "saved model reply #1", "", emptyMap(), emptyList()),
            incoming,
        )
        assertTrue(
            "Rebuild without saved tool calls flags the empty model turn",
            GenerationDiagnosticsText.roleProblems(oldBuggyRebuild).any { "EMPTY MODEL turn" in it },
        )

        // Duplicate trigger text anywhere in history is flagged.
        val duplicateTrigger = listOf(
            system,
            afterSeed[0],
            afterSeed[1],
            TranscriptMessage(TranscriptRole.TOOL, "trigger again", "You are awake."),
            incoming,
        )
        assertTrue(
            "Duplicate trigger is flagged",
            GenerationDiagnosticsText.roleProblems(duplicateTrigger).any { "DUPLICATED TRIGGER" in it },
        )
    }

    @Test
    fun formatIncludesConversationRolesTokenCountTailSamplerAndEveryRawChunk() {
        val history = listOf(
            TranscriptMessage(TranscriptRole.TOOL, "trigger (role tool, environment payload)", "You are awake."),
            TranscriptMessage(
                TranscriptRole.MODEL,
                "saved model reply #1",
                text = "",
                channels = mapOf("thought" to "I look."),
                toolCalls = listOf(ActionCall("look_around", emptyMap())),
            ),
        )
        val incoming = TranscriptMessage(TranscriptRole.TOOL, "environment update (role tool payload)", "RESULT\nYou are in a dry shelter.")
        val config = EngineAppliedConfig(
            conversationId = 7,
            path = "REBUILT conversation from clean saved transcript (failed conversation discarded, never reused)",
            reusedConversation = false,
            automaticToolCalling = false,
            toolsOffered = listOf("look_around", "take"),
            systemInstructionChars = 25,
            initialMessagesCount = 2,
            sampler = SamplerValues(temperature = 0.8, topP = 0.95, topK = 40, seed = null),
            thinking = ThinkingValues(enabled = true, budgetTokens = 256),
            maxOutputTokens = 1024,
            perCallExtraContext = mapOf("enable_thinking" to "true"),
            perCallThinking = ThinkingValues(enabled = true, budgetTokens = 256),
            perCallMaxOutputTokens = null,
            engineBackend = "GPU",
            engineContextTokens = 8192,
        )
        val callbacks = listOf(
            RawCallbackEvent(
                0,
                1000,
                "call",
                "Conversation.sendMessageStream(message role=tool, extraContext={enable_thinking=true}, thinkingConfig=(enableThinking=true, thinkingTokenBudget=256))",
            ),
            RawCallbackEvent(3, 1003, "returned", "sendMessageStream returned (async); waiting for callbacks"),
            RawCallbackEvent(
                12,
                1012,
                "onMessage #1",
                "role=assistant | raw contents=<<<Hel>>> | raw channels=<<<{}>>> | raw toolCalls=<<<[]>>> | raw finishReason=<<<(none)>>> | raw executorStats=<<<{}>>>",
            ),
            RawCallbackEvent(
                18,
                1018,
                "onMessage #2",
                "role=assistant | raw contents=<<<lo>>> | raw channels=<<<{thought=I think}>>> | raw toolCalls=<<<[]>>> | raw finishReason=<<<(none)>>> | raw executorStats=<<<{}>>>",
            ),
            RawCallbackEvent(
                25,
                1025,
                "onMessage #3",
                "role=assistant | raw contents=<<<>>> | raw channels=<<<{}>>> | raw toolCalls=<<<[]>>> | raw finishReason=<<<stop>>> | raw executorStats=<<<{decode_token=2}>>>",
            ),
            RawCallbackEvent(26, 1026, "onDone", "callback completed"),
        )
        val messages = listOf(system) + history + incoming
        val diag = GenerationDiagnostics(
            startedAtEpochMs = 1000,
            config = config,
            systemText = system.text,
            historyBeforeSend = history,
            incomingMessage = incoming,
            engineTokenCountBefore = 512,
            shadowTokenEstimateBefore = 480,
            roleSequence = GenerationDiagnosticsText.roleSequence(messages),
            roleProblems = GenerationDiagnosticsText.roleProblems(messages),
            lastTokensOfContext = GenerationDiagnosticsText.lastTokensOfContext(messages),
            callbacks = callbacks,
            chunksReceived = 3,
            accumulatedText = "Hello",
            accumulatedThought = "I think",
            toolCallsSeen = emptyList(),
            finishReason = "stop",
            engineTokenCountAfter = 545,
            error = null,
            keptInCleanTranscript = false,
        )
        val text = GenerationDiagnosticsText.format(diag)
        assertTrue(text.contains("Conversation: #7 | REBUILT conversation from clean saved transcript (failed conversation discarded, never reused) | reused previous conversation: no (new conversation object)"))
        assertTrue(text.contains("Engine: backend GPU | context window 8192 tokens | automaticToolCalling=false"))
        assertTrue(text.contains("System instruction chars: 25 | initialMessages sent: 2 | tools offered (2): look_around, take"))
        assertTrue(text.contains("SamplerConfig sent to engine (exact values passed to ConversationConfig.samplerConfig, not UI settings): temperature 0.80 | top_p 0.95 | top_k 40 | seed (null: model default)"))
        assertTrue(text.contains("ThinkingConfig sent to engine: conversation enableThinking=true thinkingTokenBudget=256 | per-call override enableThinking=true thinkingTokenBudget=256"))
        assertTrue(text.contains("MaxOutputToken sent to engine: conversation 1024 | per-call override (none)"))
        assertTrue(text.contains("Per-call extraContext: {enable_thinking=true}"))
        assertTrue(text.contains("Engine token count before send: 512 | shadow estimate from message text: 480 tokens (4 chars/token)"))
        assertTrue(text.contains("Initial history replayed in this conversation: 1 saved model replies, 1 saved tool calls: look_around {}"))
        assertTrue(text.contains("Conversation role sequence before this generation (system included):"))
        assertTrue(text.contains("  [0] SYSTEM \"system frame (seed/compression; passed as ConversationConfig.systemInstruction)\" chars=25 preview=\"HOW THINGS WORK\\n- A rule.\""))
        assertTrue(text.contains("  [1] TOOL \"trigger (role tool, environment payload)\" chars=14 preview=\"You are awake.\""))
        assertTrue(text.contains("  [2] MODEL \"saved model reply #1\" chars=0 preview=\"(empty)\" channels={thought:7 chars} toolCalls=[look_around {}] flags=[TEXT_EMPTY_TOOL_CALL]"))
        assertTrue(text.contains("Message sent for this generation:"))
        assertTrue(text.contains("  [3] TOOL \"environment update (role tool payload)\" chars=32 preview=\"RESULT\\nYou are in a dry shelter.\""))
        assertTrue(text.contains("Full role sequence including the message to send: SYSTEM["))
        assertTrue(text.contains("Role sequence check: OK (no two tool turns in a row, no empty model turn, no duplicated trigger)"))
        assertTrue(text.contains("Last ~50 tokens of context (last 200 chars, about 50 tokens at 4 chars/token; the engine exposes no token ids):"))
        assertTrue(text.contains("RESULT\nYou are in a dry shelter."))
        assertTrue(text.contains("Raw LiteRT-LM callback sequence (6 callbacks, 3 onMessage chunks):"))
        assertTrue(text.contains("+0 ms (1000) call: Conversation.sendMessageStream(message role=tool, extraContext={enable_thinking=true}, thinkingConfig=(enableThinking=true, thinkingTokenBudget=256))"))
        assertTrue(text.contains("+12 ms (1012) onMessage #1: role=assistant | raw contents=<<<Hel>>>"))
        assertTrue(text.contains("+18 ms (1018) onMessage #2: role=assistant | raw contents=<<<lo>>> | raw channels=<<<{thought=I think}>>>"))
        assertTrue(text.contains("+25 ms (1025) onMessage #3: role=assistant | raw contents=<<<>>> | raw channels=<<<{}>>> | raw toolCalls=<<<[]>>> | raw finishReason=<<<stop>>> | raw executorStats=<<<{decode_token=2}>>>"))
        assertTrue(text.contains("+26 ms (1026) onDone: callback completed"))
        assertTrue(text.contains("Callback summary: onMessage chunks 3 | assembled text chars 5 | assembled thought chars 7 | raw tool calls seen 0 | finish reason stop | error (none)"))
        assertTrue(text.contains("Engine token count after send: 545"))
        assertTrue(text.contains("Kept in clean saved transcript: no"))
        assertTrue(text.contains("Retry path: this failed attempt is NOT reused."))
        assertTrue(text.contains("builds a new conversation (new object) from the clean saved transcript before this update and sends the same update once."))

        val problemDiag = diag.copy(roleProblems = listOf("EMPTY MODEL turn at [2] saved model reply #2 (no text, no channels, no tool call)"))
        val problemText = GenerationDiagnosticsText.format(problemDiag)
        assertTrue(problemText.contains("Role sequence check: PROBLEM(S) FOUND:"))
        assertTrue(problemText.contains("  - EMPTY MODEL turn at [2] saved model reply #2 (no text, no channels, no tool call)"))
    }

    @Test
    fun emptyAdapterLogsCallbackSequenceWithNoChunksAndFinishStopWithNoOutput() {
        val history = listOf(TranscriptMessage(TranscriptRole.TOOL, "trigger (role tool, environment payload)", "You are awake."))
        val incoming = TranscriptMessage(TranscriptRole.TOOL, "environment update (role tool payload)", "RESULT\nYou rest a while.")
        val base = GenerationDiagnostics(
            startedAtEpochMs = 1000,
            config = EngineAppliedConfig(
                conversationId = 2,
                path = "same persistent conversation reused for this environment update",
                reusedConversation = true,
                automaticToolCalling = false,
                toolsOffered = listOf("rest"),
                systemInstructionChars = 28,
                initialMessagesCount = 0,
                sampler = SamplerValues(0.8, 0.95, 40),
                thinking = ThinkingValues(true, 512),
                maxOutputTokens = 1024,
                perCallExtraContext = mapOf("enable_thinking" to "true"),
                perCallThinking = ThinkingValues(true, 512),
                perCallMaxOutputTokens = null,
                engineBackend = "GPU",
                engineContextTokens = 8192,
            ),
            systemText = system.text,
            historyBeforeSend = history,
            incomingMessage = incoming,
            engineTokenCountBefore = 900,
            shadowTokenEstimateBefore = 860,
            roleSequence = GenerationDiagnosticsText.roleSequence(listOf(system) + history + incoming),
            roleProblems = emptyList(),
            lastTokensOfContext = GenerationDiagnosticsText.lastTokensOfContext(listOf(system) + history + incoming),
            callbacks = listOf(
                RawCallbackEvent(0, 1000, "call", "Conversation.sendMessageStream(message role=tool, extraContext={enable_thinking=true}, thinkingConfig=(enableThinking=true, thinkingTokenBudget=512))"),
                RawCallbackEvent(4, 1004, "returned", "sendMessageStream returned (async); waiting for callbacks"),
                RawCallbackEvent(104, 1104, "onDone", "callback completed"),
            ),
            chunksReceived = 0,
            accumulatedText = "",
            accumulatedThought = null,
            toolCallsSeen = emptyList(),
            finishReason = null,
            engineTokenCountAfter = 900,
            error = null,
            keptInCleanTranscript = false,
        )
        val text = GenerationDiagnosticsText.format(base)
        assertTrue(text.contains("Raw LiteRT-LM callback sequence (3 callbacks, 0 onMessage chunks):"))
        assertTrue(text.contains("(adapter received NO onMessage chunks; generation produced no token or text chunk)"))
        assertTrue(text.contains("+104 ms (1104) onDone: callback completed"))
        assertTrue(text.contains("Callback summary: onMessage chunks 0 | assembled text chars 0 | assembled thought chars 0 | raw tool calls seen 0 | finish reason (none) | error (none)"))

        val stopOnly = base.copy(
            callbacks = base.callbacks.dropLast(1) + RawCallbackEvent(
                102,
                1102,
                "onMessage #1",
                "role=assistant | raw contents=<<<>>> | raw channels=<<<{}>>> | raw toolCalls=<<<[]>>> | raw finishReason=<<<stop>>> | raw executorStats=<<<{}>>>",
            ) + RawCallbackEvent(104, 1104, "onDone", "callback completed"),
            chunksReceived = 1,
            finishReason = "stop",
        )
        val stopText = GenerationDiagnosticsText.format(stopOnly)
        assertTrue(stopText.contains("Raw LiteRT-LM callback sequence (4 callbacks, 1 onMessage chunks):"))
        assertTrue(stopText.contains("+102 ms (1102) onMessage #1: role=assistant | raw contents=<<<>>>"))
        assertTrue(stopText.contains("raw finishReason=<<<stop>>>"))
        assertTrue(stopText.contains("Callback summary: onMessage chunks 1 | assembled text chars 0 | assembled thought chars 0 | raw tool calls seen 0 | finish reason stop | error (none)"))
    }

    @Test
    fun turnLoopKeepsAdapterDiagnosticsWholeInAttemptLogAndWarnings() {
        val base = WorldGenerator.create("test_village", WorldKind.TEST, 7L)
        val session = PersistentTestSession()
        session.enqueue(ActionCall("rest", emptyMap()), thought = "seed")
        val settings = ModelRunSettings(thinkingBudgetTokens = 512, actionMaxOutputTokens = 1024, journalMaxOutputTokens = 1280)
        val first = TurnLoop().run(base, spec(base), emptyList(), emptyList(), session, settings)
        assertFalse(first.failed)

        val history = listOf(
            TranscriptMessage(TranscriptRole.TOOL, "trigger (role tool, environment payload)", "You are awake."),
            TranscriptMessage(
                TranscriptRole.MODEL,
                "saved model reply #1",
                text = "",
                channels = mapOf("thought" to "I rest."),
                toolCalls = listOf(ActionCall("rest", emptyMap())),
            ),
        )
        val incoming = TranscriptMessage(TranscriptRole.TOOL, "environment update (role tool payload)", "RESULT\nYou rest a while.")
        val config = EngineAppliedConfig(
            conversationId = 3,
            path = "REBUILT conversation from clean saved transcript (failed conversation discarded, never reused)",
            reusedConversation = false,
            automaticToolCalling = false,
            toolsOffered = listOf("look_around", "rest"),
            systemInstructionChars = 28,
            initialMessagesCount = 2,
            sampler = SamplerValues(0.8, 0.95, 40),
            thinking = ThinkingValues(true, 256),
            maxOutputTokens = 1024,
            perCallExtraContext = mapOf("enable_thinking" to "true"),
            perCallThinking = ThinkingValues(true, 256),
            perCallMaxOutputTokens = null,
            engineBackend = "GPU",
            engineContextTokens = 8192,
        )
        val cleanCallbacks = listOf(
            RawCallbackEvent(0, 1000, "call", "Conversation.sendMessageStream(message role=tool, extraContext={enable_thinking=true}, thinkingConfig=(enableThinking=true, thinkingTokenBudget=256))"),
            RawCallbackEvent(4, 1004, "returned", "sendMessageStream returned (async); waiting for callbacks"),
            RawCallbackEvent(104, 1104, "onDone", "callback completed"),
        )
        val messages = listOf(system) + history + incoming
        val failedDiagnostic = GenerationDiagnostics(
            startedAtEpochMs = 1000,
            config = config,
            systemText = system.text,
            historyBeforeSend = history,
            incomingMessage = incoming,
            engineTokenCountBefore = 512,
            shadowTokenEstimateBefore = 480,
            roleSequence = GenerationDiagnosticsText.roleSequence(messages),
            roleProblems = listOf("EMPTY MODEL turn at [2] saved model reply #2 (no text, no channels, no tool call)"),
            lastTokensOfContext = GenerationDiagnosticsText.lastTokensOfContext(messages),
            callbacks = cleanCallbacks,
            chunksReceived = 0,
            accumulatedText = "",
            accumulatedThought = null,
            toolCallsSeen = emptyList(),
            finishReason = null,
            engineTokenCountAfter = 512,
            error = null,
            keptInCleanTranscript = false,
        )
        session.enqueue(
            ModelTurnReply(text = "", finishReason = "stop", rawText = null, generationDiagnostics = failedDiagnostic),
        )
        val successDiagnostic = failedDiagnostic.copy(
            roleProblems = emptyList(),
            chunksReceived = 1,
            finishReason = "stop",
            accumulatedText = "",
            keptInCleanTranscript = true,
        )
        session.enqueue(
            ModelTurnReply(
                calls = listOf(ActionCall("do_nothing", emptyMap())),
                text = "",
                thought = "I stay still.",
                finishReason = "stop",
                rawText = "",
                generationDiagnostics = successDiagnostic,
            ),
        )
        val outcome = TurnLoop().run(first.state, spec(first.state), emptyList(), emptyList(), session, settings)
        assertFalse(outcome.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals(2, outcome.attempts.size)

        val failedAttempt = outcome.attempts[0]
        assertTrue(failedAttempt.diagnostics.contains("Raw LiteRT-LM callback sequence (3 callbacks, 0 onMessage chunks):"))
        assertTrue(failedAttempt.diagnostics.contains("(adapter received NO onMessage chunks; generation produced no token or text chunk)"))
        assertTrue(failedAttempt.diagnostics.contains("Role sequence check: PROBLEM(S) FOUND:"))
        assertTrue(failedAttempt.diagnostics.contains("Conversation role sequence before this generation (system included):"))
        assertTrue(failedAttempt.diagnostics.contains("SamplerConfig sent to engine (exact values passed to ConversationConfig.samplerConfig, not UI settings): temperature 0.80 | top_p 0.95 | top_k 40"))
        assertTrue(outcome.warnings.any { it == "conversation role problem: EMPTY MODEL turn at [2] saved model reply #2 (no text, no channels, no tool call)" })

        val failedBlock = AttemptLogText.block(failedAttempt)
        assertTrue(failedBlock.contains("Generation diagnostics:"))
        assertTrue(failedBlock.contains("Raw LiteRT-LM callback sequence"))
        assertTrue(failedBlock.contains("+104 ms (1104) onDone: callback completed"))
        assertEquals(
            "Whole diagnostics block survives encode/decode",
            listOf(failedBlock),
            AttemptLogText.decode(AttemptLogText.encode(listOf(failedBlock))),
        )
        val successBlock = AttemptLogText.block(outcome.attempts[1])
        assertTrue(successBlock.contains("Generation diagnostics:"))
        assertTrue(successBlock.contains("Kept in clean saved transcript: yes"))
    }

    @Test
    fun fuzzyModeDiagnosticsLogUserRoleOutgoingPlainTextAndRenderedTemplateLimit() {
        val trigger = TranscriptMessage(TranscriptRole.USER, "trigger (role user, plain text)", "You are awake.")
        val savedModel = TranscriptMessage(TranscriptRole.MODEL, "saved model reply #1", "I look around.")
        val incoming = TranscriptMessage(TranscriptRole.USER, "environment update (role user, plain text)", updateText)
        val fuzzyHistory = listOf(trigger, savedModel, incoming)
        assertTrue(
            "Fuzzy history alternates system, user, model cleanly",
            GenerationDiagnosticsText.roleProblems(listOf(system) + fuzzyHistory).isEmpty(),
        )
        val sequence = GenerationDiagnosticsText.roleSequence(listOf(system) + fuzzyHistory)
        assertTrue(sequence.startsWith("SYSTEM["))
        assertTrue(" -> USER[trigger (role user, plain text)]" in sequence)
        assertTrue(sequence.endsWith("-> USER[environment update (role user, plain text)]"))

        val twoUsers = listOf(system, trigger, incoming)
        assertTrue(
            "Two user turns in a row are flagged",
            GenerationDiagnosticsText.roleProblems(twoUsers).any { "TWO USER TURNS IN A ROW" in it },
        )
        val emptyUser = listOf(system, TranscriptMessage(TranscriptRole.USER, "empty update", ""))
        assertTrue(
            "Blank user message is flagged",
            GenerationDiagnosticsText.roleProblems(emptyUser).any { "EMPTY USER message" in it },
        )
        val namedTriggers = listOf(
            system,
            TranscriptMessage(TranscriptRole.TOOL, "trigger", "Calla, you are awake."),
            TranscriptMessage(TranscriptRole.TOOL, "trigger again", "Calla, you are awake."),
        )
        assertTrue(
            "Name-addressed triggers are still detected as duplicates",
            GenerationDiagnosticsText.roleProblems(namedTriggers).any { "DUPLICATED TRIGGER" in it },
        )
        val firstPersonTriggers = listOf(
            system,
            TranscriptMessage(TranscriptRole.USER, "trigger", "I am awake."),
            TranscriptMessage(TranscriptRole.MODEL, "reply", "I look around."),
            TranscriptMessage(TranscriptRole.USER, "trigger again", "I am awake."),
        )
        assertTrue(
            "First-person triggers are still detected as duplicates",
            GenerationDiagnosticsText.roleProblems(firstPersonTriggers).any { "DUPLICATED TRIGGER" in it },
        )

        val config = EngineAppliedConfig(
            conversationId = 1,
            path = "same persistent conversation reused for this environment update",
            reusedConversation = true,
            automaticToolCalling = false,
            toolsOffered = emptyList(),
            systemInstructionChars = system.text.length,
            initialMessagesCount = 2,
            sampler = SamplerValues(0.8, 0.95, 40),
            thinking = ThinkingValues(true, 512),
            maxOutputTokens = 1024,
            perCallExtraContext = mapOf("enable_thinking" to "true"),
            perCallThinking = ThinkingValues(true, 512),
            perCallMaxOutputTokens = null,
            engineBackend = "GPU",
            engineContextTokens = 8192,
            actionFormat = "FUZZY_TEXT",
            outgoingMessageDescription = "role USER plain text (not a tool response)",
        )
        val diagnostics = GenerationDiagnostics(
            startedAtEpochMs = 1000,
            config = config,
            systemText = system.text,
            historyBeforeSend = fuzzyHistory.dropLast(1),
            incomingMessage = incoming,
            engineTokenCountBefore = 900,
            shadowTokenEstimateBefore = 860,
            roleSequence = sequence,
            roleProblems = GenerationDiagnosticsText.roleProblems(listOf(system) + fuzzyHistory),
            lastTokensOfContext = GenerationDiagnosticsText.lastTokensOfContext(listOf(system) + fuzzyHistory),
            callbacks = listOf(RawCallbackEvent(0, 1000, "call", "Conversation.sendMessageStream(message role=user, ...)")),
            chunksReceived = 0,
            accumulatedText = "",
            accumulatedThought = null,
            toolCallsSeen = emptyList(),
            finishReason = null,
            engineTokenCountAfter = 950,
            error = null,
            keptInCleanTranscript = true,
        )
        val text = GenerationDiagnosticsText.format(diagnostics)
        assertTrue(text.contains("tools offered (0): (none)"))
        assertTrue(text.contains("Action format: FUZZY_TEXT | outgoing message for this generation: role USER plain text (not a tool response)"))
        assertTrue(text.contains("Rendered chat template text actually sent to the model: NOT EXPOSED by LiteRT-LM 0.21.0"))
        assertTrue(text.contains("Logged instead: the exact system instruction, replayed initial messages, outgoing message, role sequence, and engine token counts."))
        assertTrue(text.contains("USER[trigger (role user, plain text)]"))
        assertTrue(text.contains("Message sent for this generation:"))
        assertTrue(text.contains("USER \"environment update (role user, plain text)\""))

        val nativeText = GenerationDiagnosticsText.format(
            diagnostics.copy(
                config = config.copy(
                    actionFormat = "NATIVE_TOOL_CALLS",
                    outgoingMessageDescription = "role TOOL tool_response name=environment",
                ),
            ),
        )
        assertTrue(nativeText.contains("Action format: NATIVE_TOOL_CALLS | outgoing message for this generation: role TOOL tool_response name=environment"))
        assertTrue(nativeText.contains("Rendered chat template text actually sent to the model: NOT EXPOSED by LiteRT-LM 0.21.0"))
    }

    private fun spec(state: WorldState, kind: TurnKind = TurnKind.ACTION): TurnSpec = TurnSpec(
        turnId = "t_test_s${state.slot}_${kind.name.lowercase()}_${state.resident.replyCount}",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )
}
