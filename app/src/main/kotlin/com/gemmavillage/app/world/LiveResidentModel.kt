package com.gemmavillage.app.world

import com.gemmavillage.core.bench.ActionFormat
import com.gemmavillage.core.bench.TextActionParser
import com.gemmavillage.core.bench.TextParseOutcome
import com.gemmavillage.core.model.BackendKind
import com.gemmavillage.core.model.ModelEntry
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.ToolCallTextParser
import com.gemmavillage.core.tools.V1Tool
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.turn.ModelTurnReply
import com.gemmavillage.core.turn.ResidentModelSession
import com.gemmavillage.core.turn.RoundOptions
import com.gemmavillage.core.turn.TurnPolicy
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.TurnKind
import com.google.ai.edge.litertlm.Backend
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
 * LiteRT-LM live adapter. One engine serves the resident's turns. Every round opens a fresh
 * conversation (action: 5 tools, journal: write_journal alone) so no chain of thought or old
 * reply is ever fed back; the layered prompt carries all memory the resident gets. Retry options
 * reduce or disable thinking and recreate the conversation with the smaller thinking budget.
 *
 * Text-form tool call syntax (for example <|tool_call>call:write_journal{...}) is parsed as a
 * fallback for every v1 tool when the native tool-call list is empty.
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
    private val sessions = HashMap<Boolean, ResidentSession>()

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

    /** Returns the session for this turn kind. [ResidentSession.restart] opens a fresh conversation. */
    fun sessionFor(journalTurn: Boolean): ResidentModelSession {
        val active = engine ?: error("Model is not loaded.")
        return sessions.getOrPut(journalTurn) { ResidentSession(active, journalTurn) }
    }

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
        private val journalTurn: Boolean,
    ) : ResidentModelSession {
        private val native = format == ActionFormat.NATIVE_TOOL_CALLS
        private var conversation: Conversation? = null
        private var currentOptions: RoundOptions? = null

        private fun open(options: RoundOptions) {
            closeConversation()
            val offeredNames = if (options.offeredTools.isEmpty()) {
                if (journalTurn) setOf("write_journal") else V1Tools.PHASE_1_ALWAYS_OFFERED_ACTION_VERBS
            } else {
                options.offeredTools
            }
            val offered = V1Tools.ALL.filter { it.name in offeredNames }
            val (thinkingEnabled, thinkingBudget) = effectiveThinking(options)
            val config = ConversationConfig(
                systemInstruction = Contents.of(
                    if (native) "" else ResidentPrompts.textFormatSystemInstruction(offered.map { it.name }),
                ),
                tools = if (native) offered.map { liveTool -> tool(LiveOpenApiTool(liveTool)) } else emptyList(),
                samplerConfig = SamplerConfig(
                    topK = run.topK,
                    topP = run.topP,
                    temperature = run.temperature,
                ),
                automaticToolCalling = false,
                maxOutputToken = options.maxOutputTokens ?: run.maxOutputTokens(journalTurn),
                thinkingConfig = ThinkingConfig(
                    enableThinking = thinkingEnabled,
                    thinkingTokenBudget = thinkingBudget,
                ),
            )
            conversation = active.createConversation(config)
            currentOptions = options
        }

        override fun restart(options: RoundOptions) {
            open(options)
        }

        override fun send(prompt: String, options: RoundOptions): ModelTurnReply {
            if (conversation == null || currentOptions != options) open(options)
            val (thinkingEnabled, _) = effectiveThinking(options)
            return runCall(prompt, thinkingEnabled)
        }

        override fun close() {
            closeConversation()
        }

        private fun closeConversation() {
            val old = conversation
            conversation = null
            currentOptions = null
            if (old != null) runCatching { old.close() }
        }

        private fun runCall(prompt: String, thinkingEnabled: Boolean): ModelTurnReply = try {
            val message = conversation!!.sendMessage(
                prompt,
                extraContext = mapOf("enable_thinking" to thinkingEnabled),
            )
            val text = message.contents.toString()
            val nativeCalls = message.toolCalls.map { call ->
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
            val thought = thoughtFrom(message.channels)
            val stats = statsFrom(message)
            val outTokens = metricTokens(stats, "output_token", "decode_token", "generated_token")
                ?: ((text.length + 3) / 4)
            val thinkTokens = metricTokens(stats, "thinking_token", "thought_token")
                ?: (((thought?.length ?: 0) + 3) / 4)
            ModelTurnReply(
                calls = calls,
                text = text,
                thought = thought,
                finishReason = message.finishReason,
                rawText = text,
                thinkingTokens = thinkTokens,
                outputTokens = outTokens,
                stats = stats,
            )
        } catch (t: Throwable) {
            ModelTurnReply(error = t.message ?: t.javaClass.simpleName)
        }
    }

    private fun thoughtFrom(channels: Map<String, String>): String? {
        if (channels.isEmpty()) return null
        val parts = channels.entries
            .filter { (key, value) ->
                val k = key.lowercase(Locale.US)
                value.isNotBlank() && ("think" in k || "thought" in k || "reason" in k) && k != "content" && k != "text"
            }
            .map { it.value.trim() }
        if (parts.isEmpty()) return null
        return parts.joinToString("\n").take(TurnPolicy.THOUGHT_MAX_CHARS)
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
