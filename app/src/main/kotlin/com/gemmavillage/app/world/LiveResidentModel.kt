package com.gemmavillage.app.world

import com.gemmavillage.core.bench.ActionFormat
import com.gemmavillage.core.bench.TextActionParser
import com.gemmavillage.core.bench.TextParseOutcome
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
import com.gemmavillage.core.turn.ModelTurnReply
import com.gemmavillage.core.turn.ResidentModelSession
import com.gemmavillage.core.turn.RoundOptions
import com.gemmavillage.core.turn.TurnPolicy
import com.gemmavillage.core.world.ActionCall
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExecutorStats
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import java.io.File
import java.util.Locale

/** Exposes one offered v1 tool to LiteRT-LM in OpenAPI form. Execution stays in the app. */
private class LiveOpenApiTool(private val tool: V1Tool) : OpenApiTool {
    override fun getToolDescriptionJsonString(): String = V1Tools.schemaJson(tool)

    override fun execute(paramsJsonString: String): String = "{}"
}

/**
 * LiteRT-LM live adapter. One engine instance serves all residents. Each resident id owns one
 * persistent conversation:
 * - start(frame): opens a fresh conversation with the seed/compression world frame as the
 *   system instruction (Role.SYSTEM) and native tool declarations. No Role.USER message is used.
 * - send(update): appends only a Role.TOOL environment message (result + new threshold alerts)
 *   to that same conversation and generates the next reply.
 * - retry(): discards the last invalid exchange and reopens from the clean transcript, resending
 *   only the same environment update.
 *
 * The first generation after a system-only seed uses one Role.TOOL environment message carrying
 * real awake text (Content.ToolResponse("environment", {"value": "You are awake."})) because
 * LiteRT-LM rejects empty message content and a blank snapshot showed her empty plumbing. Gemma
 * 4's canonical template renders a tool message as a tool_response and continues generation
 * without a user turn.
 *
 * Text-form tool call syntax (for example <|tool_call>call:write_journal{...}) is parsed as a
 * fallback when the native tool-call list is empty.
 */
class LiveResidentModel(
    private val entry: ModelEntry,
    private val modelPath: String,
    private val backend: BackendKind,
    val format: ActionFormat,
    private val cacheDir: File,
    settings: ModelRunSettings = ModelRunSettings(),
) : AutoCloseable {
    private val run: ModelRunSettings = settings.effective(entry)
    private var engine: Engine? = null
    private val sessions = HashMap<String, ResidentSession>()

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

    private inner class ResidentSession(
        private val active: Engine,
    ) : ResidentModelSession {
        private val native = format == ActionFormat.NATIVE_TOOL_CALLS
        private var conversation: Conversation? = null
        private var systemText: String = ""
        private var offeredNames: Set<String> = emptySet()
        private var currentOptions: RoundOptions? = null
        // Clean successful transcript after the system instruction, used to rebuild on retry.
        private val transcript = ArrayList<Message>()
        private var transcriptBeforeLast: List<Message> = emptyList()
        private var lastEnvironment: EnvironmentUpdate? = null

        private fun offeredFor(options: RoundOptions): Set<String> =
            if (options.offeredTools.isEmpty()) V1Tools.PHASE_5_ACTION_VERBS else options.offeredTools

        private fun openFresh(options: RoundOptions, frameText: String) {
            closeConversation()
            systemText = if (native) frameText else {
                val names = offeredFor(options)
                val verbs = V1Tools.ALL.filter { it.name in names }.map { it.name }
                frameText + "\n\n" + ResidentPrompts.textFormatSystemInstruction(verbs)
            }
            offeredNames = offeredFor(options)
            val offered = V1Tools.ALL.filter { it.name in offeredNames }
            val (thinkingEnabled, thinkingBudget) = effectiveThinking(options)
            val config = ConversationConfig(
                systemInstruction = Contents.of(systemText),
                initialMessages = emptyList(),
                tools = if (native) offered.map { liveTool -> tool(LiveOpenApiTool(liveTool)) } else emptyList(),
                samplerConfig = SamplerConfig(
                    topK = run.topK,
                    topP = run.topP,
                    temperature = run.temperature,
                ),
                automaticToolCalling = false,
                maxOutputToken = options.maxOutputTokens ?: run.maxOutputTokens(false),
                thinkingConfig = ThinkingConfig(
                    enableThinking = thinkingEnabled,
                    thinkingTokenBudget = thinkingBudget,
                ),
            )
            conversation = active.createConversation(config)
            currentOptions = options
        }

        private fun openForRetry(options: RoundOptions) {
            closeConversation()
            val offered = V1Tools.ALL.filter { it.name in offeredNames }
            val (thinkingEnabled, thinkingBudget) = effectiveThinking(options)
            val config = ConversationConfig(
                systemInstruction = Contents.of(systemText),
                initialMessages = transcript.toList(),
                tools = if (native) offered.map { liveTool -> tool(LiveOpenApiTool(liveTool)) } else emptyList(),
                samplerConfig = SamplerConfig(
                    topK = run.topK,
                    topP = run.topP,
                    temperature = run.temperature,
                ),
                automaticToolCalling = false,
                maxOutputToken = options.maxOutputTokens ?: run.maxOutputTokens(false),
                thinkingConfig = ThinkingConfig(
                    enableThinking = thinkingEnabled,
                    thinkingTokenBudget = thinkingBudget,
                ),
            )
            conversation = active.createConversation(config)
            currentOptions = options
        }

        private fun environmentMessage(text: String): Message =
            Message.tool(Contents.of(Content.ToolResponse("environment", mapOf("value" to text))))

        override fun start(frame: ConversationFrame, options: RoundOptions): ModelTurnReply {
            transcript.clear()
            transcriptBeforeLast = emptyList()
            lastEnvironment = null
            openFresh(options, frame.text)
            val trigger = environmentMessage(ResidentPrompts.ENVIRONMENT_TRIGGER_TEXT)
            val reply = runMessage(conversation!!, trigger, options)
            if (reply.calls.isNotEmpty() && reply.error == null) {
                transcript += trigger
                transcript += modelMessage(reply)
            }
            transcriptBeforeLast = transcript.toList()
            return reply
        }

        override fun send(update: EnvironmentUpdate, options: RoundOptions): ModelTurnReply {
            if (conversation == null) return ModelTurnReply(error = "Conversation is not seeded.")
            transcriptBeforeLast = transcript.toList()
            lastEnvironment = update
            val envMessage = environmentMessage(update.text)
            val reply = runMessage(conversation!!, envMessage, options)
            if (reply.calls.isNotEmpty() && reply.error == null) {
                transcript += envMessage
                transcript += modelMessage(reply)
            }
            return reply
        }

        override fun retry(options: RoundOptions): ModelTurnReply {
            if (conversation == null && systemText.isEmpty()) return ModelTurnReply(error = "Conversation is not seeded.")
            transcript.clear()
            transcript.addAll(transcriptBeforeLast)
            openForRetry(options)
            val update = lastEnvironment ?: return start(
                ConversationFrame(FrameKind.SEED, systemText, emptyMap(), 0),
                options,
            )
            val envMessage = environmentMessage(update.text)
            val reply = runMessage(conversation!!, envMessage, options)
            if (reply.calls.isNotEmpty() && reply.error == null) {
                transcript += envMessage
                transcript += modelMessage(reply)
            }
            return reply
        }

        private fun modelMessage(reply: ModelTurnReply): Message =
            Message.model(
                Contents.of(reply.text),
                emptyList(),
                reply.thought?.let { mapOf("thought" to it) } ?: emptyMap(),
            )

        override fun close() {
            closeConversation()
            transcript.clear()
        }

        private fun closeConversation() {
            val old = conversation
            conversation = null
            currentOptions = null
            if (old != null) runCatching { old.close() }
        }

        private fun runMessage(activeConversation: Conversation, message: Message, options: RoundOptions): ModelTurnReply {
            val (thinkingEnabled, _) = effectiveThinking(options)
            return try {
                val response = activeConversation.sendMessage(
                    message,
                    extraContext = mapOf("enable_thinking" to thinkingEnabled),
                )
                val text = response.contents.toString()
                val nativeCalls = response.toolCalls.map { call ->
                    ActionCall(call.name, call.arguments.mapValues { (_, value) -> value?.toString() })
                }
                var calls = nativeCalls
                if (calls.isEmpty()) calls = ToolCallTextParser.parseAll(text)
                if (calls.isEmpty() && format == ActionFormat.TEXT_LINES) {
                    when (val parsed = TextActionParser.parse(text, V1Tools.NAMES)) {
                        is TextParseOutcome.Action -> calls = listOf(ActionCall(parsed.action.tool, parsed.action.arguments))
                        else -> Unit
                    }
                }
                val thought = thoughtFrom(response.channels)
                val stats = statsFrom(response)
                val outTokens = metricTokens(stats, "output_token", "decode_token", "generated_token")
                    ?: ((text.length + 3) / 4)
                val thinkTokens = metricTokens(stats, "thinking_token", "thought_token")
                    ?: (((thought?.length ?: 0) + 3) / 4)
                ModelTurnReply(
                    calls = calls,
                    text = text,
                    thought = thought,
                    finishReason = response.finishReason,
                    rawText = text,
                    thinkingTokens = thinkTokens,
                    outputTokens = outTokens,
                    stats = stats,
                )
            } catch (t: Throwable) {
                ModelTurnReply(error = t.message ?: t.javaClass.simpleName)
            }
        }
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

    private fun statsFrom(message: Message): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fun collect(prefix: String, stats: ExecutorStats?) {
            if (stats == null) return
            val module = listOf(prefix, stats.moduleName).filter { it.isNotBlank() }.joinToString(".")
            for ((key, value) in stats.metrics) out["${module.ifBlank { "engine" }}.$key"] = value.toString()
            for (sub in stats.substats) collect(module, sub)
        }
        runCatching { collect("", message.executorStats) }
        return out.entries.take(12).associate { it.key to it.value }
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
}
