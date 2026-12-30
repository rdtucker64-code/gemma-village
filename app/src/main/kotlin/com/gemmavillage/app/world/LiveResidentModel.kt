package com.gemmavillage.app.world

import com.gemmavillage.core.model.BackendKind
import com.gemmavillage.core.model.ModelEntry
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ConversationFrame
import com.gemmavillage.core.prompt.EnvironmentUpdate
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.ToolCallTextParser
import com.gemmavillage.core.tools.V1Tool
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.turn.ConversationTranscript
import com.gemmavillage.core.turn.EngineAppliedConfig
import com.gemmavillage.core.turn.GenerationDiagnostics
import com.gemmavillage.core.turn.GenerationDiagnosticsText
import com.gemmavillage.core.turn.ModelTurnReply
import com.gemmavillage.core.turn.RawCallbackEvent
import com.gemmavillage.core.turn.ResidentModelSession
import com.gemmavillage.core.turn.RoundOptions
import com.gemmavillage.core.turn.SamplerValues
import com.gemmavillage.core.turn.ThinkingValues
import com.gemmavillage.core.turn.TranscriptMessage
import com.gemmavillage.core.turn.TranscriptRole
import com.gemmavillage.core.turn.toLogText
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.ResidentActionFormat
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExecutorStats
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.tool
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** Exposes one offered v1 tool to LiteRT-LM in OpenAPI form. Execution stays in the app. */
private class LiveOpenApiTool(private val tool: V1Tool) : OpenApiTool {
    override fun getToolDescriptionJsonString(): String = V1Tools.schemaJson(tool)

    override fun execute(paramsJsonString: String): String = "{}"
}

/**
 * Maps the clean saved transcript to LiteRT-LM messages for a rebuilt conversation.
 *
 * Native mode: rebuilt model messages keep their saved native tool calls (name + arguments) and
 * omit empty text, because LiteRT-LM 'Message.toJson' emits `tool_calls` for a model message,
 * 'Engine.createConversation' serializes every 'initialMessages' entry into the native preface,
 * and the Gemma 4 chat template renders `tool_calls` and the following tool response.
 *
 * Fuzzy mode: no tool calls or tool responses exist. Environment updates are plain text in a user
 * turn and saved model replies are plain text assistant turns, so no tool-response pairing can
 * break. LiteRT-LM 0.21.0 has no plain-text non-user non-tool envelope; the user role is the
 * reported choice for environment text.
 */
internal object LiveConversationMessages {
    fun contentsFor(text: String): Contents =
        if (text.isEmpty()) Contents.of(emptyList<Content>()) else Contents.of(text)

    fun environmentMessage(text: String, format: ResidentActionFormat): Message =
        if (format == ResidentActionFormat.FUZZY_TEXT) {
            Message.user(text)
        } else {
            Message.tool(Contents.of(Content.ToolResponse("environment", mapOf("value" to text))))
        }

    fun toLiteRtMessage(entry: TranscriptMessage): Message = when (entry.role) {
        TranscriptRole.SYSTEM -> Message.system(entry.text)
        TranscriptRole.TOOL -> environmentMessage(entry.text, ResidentActionFormat.NATIVE_TOOL_CALLS)
        TranscriptRole.USER -> Message.user(entry.text)
        TranscriptRole.MODEL -> Message.model(
            contentsFor(entry.text),
            entry.toolCalls.map { call ->
                ToolCall(call.tool, call.arguments.mapValues { (_, value) -> value as Any? })
            },
            entry.channels,
        )
    }

    fun rebuildInitialMessages(history: List<TranscriptMessage>): List<Message> =
        history.map { toLiteRtMessage(it) }
}

/**
 * LiteRT-LM live adapter. One engine instance serves all residents. Each resident id owns one
 * persistent conversation:
 * - start(frame): opens a fresh conversation with the seed/compression world frame as the
 *   system instruction (Role.SYSTEM) and native tool declarations. No Role.USER message is used.
 * - send(update): appends only a Role.TOOL environment message (result + new threshold alerts)
 *   to that same conversation and generates the next reply.
 * - retry(): discards the failed conversation and builds a NEW conversation from the clean saved
 *   transcript (only successful exchanges, with the saved tool calls) before the failed update,
 *   then sends that same environment update once.
 *
 * Generation uses LiteRT-LM's streaming API so every callback and every raw chunk (text,
 * channels, tool calls, finish reason, stats) can be logged verbatim before parsing, together
 * with the conversation role sequence, engine token count, last ~50 tokens of context, and the
 * sampler/thinking/max-output values actually passed to the engine.
 *
 * The first generation after a system-only seed uses one Role.TOOL environment message carrying
 * real awake text (Content.ToolResponse("environment", {"value": "You are awake."})) because
 * LiteRT-LM rejects empty message content and a blank snapshot showed her empty plumbing. Gemma
 * 4's canonical template renders a tool message as a tool_response and continues generation
 * without a user turn.
 *
 * Native mode parses text-form tool call syntax (for example <|tool_call>call:write_journal{...})
 * as a fallback when the native tool-call list is empty. Fuzzy mode returns the reply text only;
 * TurnLoop parses it with FuzzyActionParser for the first recognized verb.
 */
class LiveResidentModel(
    private val entry: ModelEntry,
    private val modelPath: String,
    private val backend: BackendKind,
    val format: ResidentActionFormat,
    private val cacheDir: File,
    settings: ModelRunSettings = ModelRunSettings(),
) : AutoCloseable {
    private val run: ModelRunSettings = settings.effective(entry)
    private var engine: Engine? = null
    private val sessions = HashMap<String, ResidentSession>()
    private val nextConversationId = AtomicInteger(0)

    var loadTimeMs: Long? = null
        private set

    fun load() {
        if (engine != null) return
        cacheDir.mkdirs()
        val started = System.nanoTime()
        val config = EngineConfig(
            modelPath = modelPath,
            backend = toLiteRtBackend(backend),
            maxNumTokens = run.contextTokens,
            cacheDir = cacheDir.absolutePath,
        )
        val created = Engine(config)
        try {
            created.initialize()
        } catch (t: Throwable) {
            runCatching { created.close() }
            throw t
        }
        engine = created
        loadTimeMs = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0L)
    }

    /** Returns the persistent session for one resident id. One engine, separate conversations. */
    fun sessionFor(residentId: String): ResidentModelSession {
        val active = engine ?: error("Model is not loaded.")
        return sessions.getOrPut(residentId) { ResidentSession(active) }
    }

    /** Number of live per-resident conversations kept on the one engine (for memory reports). */
    fun liveSessionCount(): Int = sessions.size

    override fun close() {
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
        val active = engine
        engine = null
        if (active != null) runCatching { active.close() }
    }

    private fun toLiteRtBackend(kind: BackendKind): Backend = when (kind) {
        BackendKind.GOOGLE_TENSOR -> Backend.GOOGLE_TENSOR()
        BackendKind.GPU -> Backend.GPU()
        BackendKind.CPU -> Backend.CPU()
    }

    private fun effectiveThinking(options: RoundOptions): Pair<Boolean, Int> {
        if (!entry.liveThinking) return false to 0
        val baseEnabled = run.thinkingEnabled(entry)
        val enabled = options.thinkingEnabled ?: baseEnabled
        if (!enabled) return false to 0
        val budget = (options.thinkingBudgetTokens ?: run.thinkingBudgetTokens).coerceAtLeast(0)
        return (budget > 0) to budget
    }

    private data class ConversationBuild(
        val conversation: Conversation,
        val conversationId: Int,
        val systemChars: Int,
        val initialMessages: Int,
        val toolsOffered: List<String>,
        val sampler: SamplerValues,
        val thinking: ThinkingValues,
        val maxOutputTokens: Int?,
        val automaticToolCalling: Boolean,
    )

    private data class CallbackSnapshot(
        val text: String,
        val channels: Map<String, String>,
        val endOfTurn: Message?,
        val chunks: Int,
        val callbacks: List<RawCallbackEvent>,
        val toolCalls: List<ToolCall>,
    )

    private inner class ResidentSession(
        private val active: Engine,
    ) : ResidentModelSession {
        private val native = format == ResidentActionFormat.NATIVE_TOOL_CALLS
        private val fuzzy = format == ResidentActionFormat.FUZZY_TEXT
        private var conversation: Conversation? = null
        private var systemText: String = ""
        private var offeredNames: Set<String> = emptySet()
        private var currentOptions: RoundOptions? = null
        private val transcript = ConversationTranscript()
        private var lastBuild: ConversationBuild? = null

        private fun offeredFor(options: RoundOptions): Set<String> =
            if (options.offeredTools.isEmpty()) V1Tools.PHASE_5_ACTION_VERBS else options.offeredTools

        private fun environmentRole(): TranscriptRole = if (fuzzy) TranscriptRole.USER else TranscriptRole.TOOL

        private fun environmentMessage(text: String): Message =
            LiveConversationMessages.environmentMessage(text, format)

        private fun createConversation(options: RoundOptions, initialMessages: List<TranscriptMessage>): ConversationBuild {
            val offered = V1Tools.ALL.filter { it.name in offeredNames }
            val (thinkingEnabled, thinkingBudget) = effectiveThinking(options)
            val maxOut = options.maxOutputTokens ?: run.maxOutputTokens(false)
            val config = ConversationConfig(
                systemInstruction = Contents.of(systemText),
                initialMessages = LiveConversationMessages.rebuildInitialMessages(initialMessages),
                tools = if (native) offered.map { liveTool -> tool(LiveOpenApiTool(liveTool)) } else emptyList(),
                samplerConfig = SamplerConfig(
                    topK = run.topK,
                    topP = run.topP,
                    temperature = run.temperature,
                ),
                automaticToolCalling = false,
                maxOutputToken = maxOut,
                thinkingConfig = ThinkingConfig(
                    enableThinking = thinkingEnabled,
                    thinkingTokenBudget = thinkingBudget,
                ),
            )
            val id = nextConversationId.incrementAndGet()
            val created = active.createConversation(config)
            conversation = created
            currentOptions = options
            val build = ConversationBuild(
                conversation = created,
                conversationId = id,
                systemChars = systemText.length,
                initialMessages = initialMessages.size,
                toolsOffered = if (native) offered.map { it.name } else emptyList(),
                sampler = SamplerValues(
                    temperature = run.temperature,
                    topP = run.topP,
                    topK = run.topK,
                    seed = null,
                ),
                thinking = ThinkingValues(enabled = thinkingEnabled, budgetTokens = thinkingBudget),
                maxOutputTokens = maxOut,
                automaticToolCalling = false,
            )
            lastBuild = build
            return build
        }

        override fun start(frame: ConversationFrame, options: RoundOptions): ModelTurnReply {
            transcript.openWindow(frame.text)
            closeConversation()
            offeredNames = offeredFor(options)
            systemText = frame.text
            val build = createConversation(options, emptyList())
            val triggerText = frame.triggerText.ifBlank { ResidentPrompts.ENVIRONMENT_TRIGGER_TEXT }
            transcript.prepareTrigger(
                triggerText,
                if (fuzzy) "trigger (role user, plain text)" else null,
            )
            val incoming = TranscriptMessage(environmentRole(), transcript.updateLabel(), triggerText)
            val reply = runAttempt(
                build = build,
                path = if (frame.kind == FrameKind.COMPRESSION) {
                    "fresh conversation created for this compression system frame"
                } else {
                    "fresh conversation created for this seed system frame"
                },
                reusedConversation = false,
                incoming = incoming,
                history = emptyList(),
                message = environmentMessage(triggerText),
                options = options,
            )
            if (reply.error == null && (fuzzy || reply.calls.isNotEmpty())) {
                transcript.commit(reply.text, reply.thought, reply.calls)
            }
            return reply
        }

        override fun send(update: EnvironmentUpdate, options: RoundOptions): ModelTurnReply {
            val build = lastBuild
            if (conversation == null || build == null) return ModelTurnReply(error = "Conversation is not seeded.")
            transcript.prepareUpdate(
                update.text,
                if (fuzzy) "environment update (role user, plain text)" else null,
            )
            val incoming = TranscriptMessage(environmentRole(), transcript.updateLabel(), update.text)
            val history = transcript.savedMessages()
            val reply = runAttempt(
                build = build,
                path = "same persistent conversation reused for this environment update",
                reusedConversation = true,
                incoming = incoming,
                history = history,
                message = environmentMessage(update.text),
                options = options,
            )
            if (reply.error == null && (fuzzy || reply.calls.isNotEmpty())) {
                transcript.commit(reply.text, reply.thought, reply.calls)
            }
            return reply
        }

        override fun retry(options: RoundOptions): ModelTurnReply = retryInternal(options, "")

        override fun retryWithPrompt(options: RoundOptions, promptSuffix: String): ModelTurnReply =
            retryInternal(options, promptSuffix)

        private fun retryInternal(options: RoundOptions, promptSuffix: String): ModelTurnReply {
            if (conversation == null && systemText.isEmpty()) return ModelTurnReply(error = "Conversation is not seeded.")
            val baseUpdate = transcript.updatePending() ?: return start(
                ConversationFrame(FrameKind.SEED, systemText, emptyMap(), 0),
                options,
            )
            val suffix = if (native) promptSuffix else ""
            transcript.prepareRetry(suffix)
            val update = transcript.updatePending() ?: baseUpdate
            val cleanHistory = transcript.savedMessages()
            closeConversation()
            val build = createConversation(options, cleanHistory)
            val incoming = TranscriptMessage(
                environmentRole(),
                transcript.updateLabel() + " (resent once after retry on a rebuilt conversation)",
                update,
            )
            val reply = runAttempt(
                build = build,
                path = "REBUILT conversation from clean saved transcript (failed conversation discarded, never reused)",
                reusedConversation = false,
                incoming = incoming,
                history = cleanHistory,
                message = environmentMessage(update),
                options = options,
            )
            if (reply.error == null && (fuzzy || reply.calls.isNotEmpty())) {
                transcript.commit(reply.text, reply.thought, reply.calls)
            }
            return reply
        }

        override fun commitFallback(text: String, thought: String?, action: ActionCall) {
            if (transcript.updatePending() != null) transcript.commit(text, thought, listOf(action))
        }

        override fun close() {
            closeConversation()
            transcript.clear()
        }

        private fun closeConversation() {
            val old = conversation
            conversation = null
            currentOptions = null
            lastBuild = null
            if (old != null) runCatching { old.close() }
        }

        private fun runAttempt(
            build: ConversationBuild,
            path: String,
            reusedConversation: Boolean,
            incoming: TranscriptMessage,
            history: List<TranscriptMessage>,
            message: Message,
            options: RoundOptions,
        ): ModelTurnReply {
            val (thinkingEnabled, thinkingBudget) = effectiveThinking(options)
            val perCallExtra = mapOf("enable_thinking" to thinkingEnabled)
            val startedNanos = System.nanoTime()
            val startedAtEpochMs = System.currentTimeMillis()
            val events = ArrayList<RawCallbackEvent>()
            val lock = Any()
            fun elapsedMs(): Long = (System.nanoTime() - startedNanos) / 1_000_000L
            fun addEvent(kind: String, detail: String) {
                synchronized(lock) {
                    events += RawCallbackEvent(elapsedMs(), System.currentTimeMillis(), kind, detail)
                }
            }

            val engineTokenBefore = runCatching { build.conversation.getTokenCount() }.getOrNull()
            val latch = CountDownLatch(1)
            val textBuilder = StringBuilder()
            val channelBuilders = LinkedHashMap<String, StringBuilder>()
            val seenToolCalls = ArrayList<ToolCall>()
            var endOfTurn: Message? = null
            var callbackError: Throwable? = null
            var chunkCount = 0

            val callback = object : MessageCallback {
                override fun onMessage(chunk: Message) {
                    val rawContent = chunk.contents.toString()
                    val rawChannels = chunk.channels
                    val rawToolCalls = chunk.toolCalls
                    val rawStats = chunk.executorStats
                    val detail = buildString {
                        append("role=").append(chunk.role.value)
                        append(" | raw contents=<<<").append(rawContent).append(">>>")
                        append(" | raw channels=<<<").append(rawChannels).append(">>>")
                        append(" | raw toolCalls=<<<").append(rawToolCalls).append(">>>")
                        append(" | raw finishReason=<<<").append(chunk.finishReason ?: "(none)").append(">>>")
                        append(" | raw executorStats=<<<").append(rawStats ?: "(none)").append(">>>")
                    }
                    synchronized(lock) {
                        chunkCount += 1
                        events += RawCallbackEvent(elapsedMs(), System.currentTimeMillis(), "onMessage #$chunkCount", detail)
                        if (rawContent.isNotEmpty()) textBuilder.append(rawContent)
                        for ((name, value) in rawChannels) {
                            if (value.isNotEmpty()) channelBuilders.getOrPut(name) { StringBuilder() }.append(value)
                        }
                        if (rawToolCalls.isNotEmpty()) seenToolCalls += rawToolCalls
                        if (chunk.finishReason != null) endOfTurn = chunk
                    }
                }

                override fun onDone() {
                    addEvent("onDone", "callback completed")
                    latch.countDown()
                }

                override fun onError(throwable: Throwable) {
                    synchronized(lock) {
                        callbackError = throwable
                        events += RawCallbackEvent(
                            elapsedMs(),
                            System.currentTimeMillis(),
                            "onError",
                            "${throwable.javaClass.name}: ${throwable.message}",
                        )
                    }
                    latch.countDown()
                }
            }

            addEvent(
                "call",
                "Conversation.sendMessageStream(message role=${message.role.value}, extraContext=$perCallExtra, " +
                    "thinkingConfig=(enableThinking=$thinkingEnabled, thinkingTokenBudget=$thinkingBudget))",
            )
            var thrown: Throwable? = null
            try {
                build.conversation.sendMessageStream(
                    message,
                    callback,
                    extraContext = perCallExtra,
                    thinkingConfig = ThinkingConfig(enableThinking = thinkingEnabled, thinkingTokenBudget = thinkingBudget),
                )
                addEvent("returned", "sendMessageStream returned (async); waiting for callbacks")
                val completed = latch.await(CALLBACK_TIMEOUT_MINUTES, TimeUnit.MINUTES)
                if (!completed) {
                    thrown = TimeoutException(
                        "Timed out after $CALLBACK_TIMEOUT_MINUTES minutes waiting for LiteRT-LM callbacks",
                    )
                    addEvent(
                        "await_timeout",
                        "no onDone/onError within $CALLBACK_TIMEOUT_MINUTES minutes after $chunkCount onMessage chunks",
                    )
                }
            } catch (t: Throwable) {
                thrown = t
                addEvent("exception", "${t.javaClass.name}: ${t.message}")
            }
            val engineTokenAfter = runCatching { build.conversation.getTokenCount() }.getOrNull()

            val snapshot = synchronized(lock) {
                CallbackSnapshot(
                    text = textBuilder.toString(),
                    channels = channelBuilders.mapValues { it.value.toString() },
                    endOfTurn = endOfTurn,
                    chunks = chunkCount,
                    callbacks = events.toList(),
                    toolCalls = seenToolCalls.toList(),
                )
            }
            val text = snapshot.text
            val channels = snapshot.channels
            val endChunk = snapshot.endOfTurn
            val chunksFinal = snapshot.chunks
            val callbacksSnapshot = snapshot.callbacks
            val toolCallsSnapshot = snapshot.toolCalls
            val finishReason = endChunk?.finishReason
            val stats = statsFrom(endChunk)
            val thought = thoughtFrom(channels)
            val thinkingTokens = metricTokens(stats, "thinking_token", "thought_token")
                ?: (((thought?.length ?: 0) + 3) / 4)
            val outputTokens = metricTokens(stats, "output_token", "decode_token", "generated_token")
                ?: ((text.length + 3) / 4)

            var parseError: Throwable? = null
            var calls: List<ActionCall> = emptyList()
            if (thrown == null && callbackError == null) {
                try {
                    if (native) {
                        val nativeCalls = toolCallsSnapshot.map { call ->
                            ActionCall(call.name, call.arguments.mapValues { (_, value) -> value?.toString() })
                        }
                        calls = nativeCalls
                        if (calls.isEmpty()) calls = ToolCallTextParser.parseAll(text)
                    }
                    // Fuzzy mode: the reply is plain text. TurnLoop parses it with FuzzyActionParser.
                } catch (t: Throwable) {
                    parseError = t
                }
            }
            val finalError = thrown ?: callbackError ?: parseError
            val kept = finalError == null && (fuzzy || calls.isNotEmpty())

            val systemMessage = TranscriptMessage(
                TranscriptRole.SYSTEM,
                "system frame (seed/compression; passed as ConversationConfig.systemInstruction)",
                systemText,
            )
            val fullMessages = buildList {
                add(systemMessage)
                addAll(history)
                add(incoming)
            }
            val diagnostics = GenerationDiagnostics(
                startedAtEpochMs = startedAtEpochMs,
                config = EngineAppliedConfig(
                    conversationId = build.conversationId,
                    path = path,
                    reusedConversation = reusedConversation,
                    automaticToolCalling = build.automaticToolCalling,
                    toolsOffered = build.toolsOffered,
                    systemInstructionChars = build.systemChars,
                    initialMessagesCount = build.initialMessages,
                    sampler = build.sampler,
                    thinking = build.thinking,
                    maxOutputTokens = build.maxOutputTokens,
                    perCallExtraContext = mapOf("enable_thinking" to thinkingEnabled.toString()),
                    perCallThinking = ThinkingValues(enabled = thinkingEnabled, budgetTokens = thinkingBudget),
                    perCallMaxOutputTokens = null,
                    engineBackend = backend.name,
                    engineContextTokens = run.contextTokens,
                    actionFormat = format.name,
                    outgoingMessageDescription = if (fuzzy) {
                        "role USER plain text (not a tool response)"
                    } else {
                        "role TOOL tool_response name=environment"
                    },
                ),
                systemText = systemText,
                historyBeforeSend = history.toList(),
                incomingMessage = incoming,
                engineTokenCountBefore = engineTokenBefore,
                shadowTokenEstimateBefore = estimateHistoryTokens(systemText, history) +
                    estimateTokens(incoming.text + "\n" + incoming.channels.values.joinToString("\n")),
                roleSequence = GenerationDiagnosticsText.roleSequence(fullMessages),
                roleProblems = GenerationDiagnosticsText.roleProblems(fullMessages),
                lastTokensOfContext = GenerationDiagnosticsText.lastTokensOfContext(fullMessages),
                callbacks = callbacksSnapshot,
                chunksReceived = chunksFinal,
                accumulatedText = text,
                accumulatedThought = thought,
                toolCallsSeen = toolCallsSnapshot.map { "${it.name} ${it.arguments}" },
                finishReason = finishReason,
                engineTokenCountAfter = engineTokenAfter,
                error = finalError?.let { "${it.javaClass.name}: ${it.message}" },
                keptInCleanTranscript = kept,
            )
            if (finalError != null) {
                return ModelTurnReply(
                    calls = emptyList(),
                    text = text,
                    thought = thought,
                    finishReason = finishReason,
                    error = finalError.message ?: finalError.javaClass.simpleName,
                    rawText = text.takeIf { it.isNotEmpty() },
                    thinkingTokens = thinkingTokens,
                    outputTokens = outputTokens,
                    stats = stats,
                    generationDiagnostics = diagnostics,
                )
            }
            return ModelTurnReply(
                calls = calls,
                text = text,
                thought = thought,
                finishReason = finishReason,
                rawText = text,
                thinkingTokens = thinkingTokens,
                outputTokens = outputTokens,
                stats = stats,
                generationDiagnostics = diagnostics,
            )
        }
    }

    private fun statsFrom(message: Message?): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fun collect(prefix: String, stats: ExecutorStats?) {
            if (stats == null) return
            val module = listOf(prefix, stats.moduleName).filter { it.isNotBlank() }.joinToString(".")
            for ((key, value) in stats.metrics) out["${module.ifBlank { "engine" }}.$key"] = value.toString()
            for (sub in stats.substats) collect(module, sub)
        }
        runCatching { collect("", message?.executorStats) }
        return out.entries.take(12).associate { it.key to it.value }
    }

    private fun thoughtFrom(channels: Map<String, String>): String? {
        if (channels.isEmpty()) return null
        val parts = channels.entries
            .filter { (key, value) ->
                val k = key.lowercase(Locale.US)
                value.isNotBlank() && ("think" in k || "thought" in k || "reason" in k) && k != "content" && k != "text"
            }
            .map { it.value }
        if (parts.isEmpty()) return null
        return parts.joinToString("\n")
    }

    private fun metricTokens(stats: Map<String, String>, vararg names: String): Int? {
        for ((key, value) in stats) {
            val lower = key.lowercase(Locale.US)
            if (names.any { it in lower }) {
                value.toDoubleOrNull()?.let { return it.toInt() }
            }
        }
        return null
    }

    private fun estimateTokens(text: String): Int = if (text.isEmpty()) 0 else (text.length + 3) / 4

    private fun estimateHistoryTokens(systemText: String, history: List<TranscriptMessage>): Int {
        var total = estimateTokens(systemText)
        for (message in history) {
            total += estimateTokens(message.text)
            for (value in message.channels.values) total += estimateTokens(value)
            for (call in message.toolCalls) total += estimateTokens(call.toLogText())
        }
        return total
    }

    companion object {
        private const val CALLBACK_TIMEOUT_MINUTES = 5L
    }
}
