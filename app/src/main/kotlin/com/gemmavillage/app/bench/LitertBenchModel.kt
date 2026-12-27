package com.gemmavillage.app.bench

import com.gemmavillage.core.bench.ActionFormat
import com.gemmavillage.core.bench.ActionOrigin
import com.gemmavillage.core.bench.BenchCase
import com.gemmavillage.core.bench.BenchModel
import com.gemmavillage.core.bench.BenchModelDescriptor
import com.gemmavillage.core.bench.BenchTool
import com.gemmavillage.core.bench.BenchTools
import com.gemmavillage.core.bench.RawAction
import com.gemmavillage.core.bench.RawModelTurn
import com.gemmavillage.core.model.BackendKind
import com.gemmavillage.core.model.ModelEntry
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExecutorStats
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.tool
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File

/** Exposes one bench tool to LiteRT-LM in OpenAPI form. Execution stays in the app. */
private class BenchOpenApiTool(private val tool: BenchTool) : OpenApiTool {
    override fun getToolDescriptionJsonString(): String = buildJsonObject {
        put("name", tool.name)
        put("description", tool.description)
        if (tool.params.isNotEmpty()) {
            putJsonObject("parameters") {
                put("type", "object")
                putJsonObject("properties") {
                    for (param in tool.params) {
                        putJsonObject(param.name) {
                            put("type", param.type)
                            put("description", param.description)
                        }
                    }
                }
                putJsonArray("required") {
                    for (param in tool.params) if (param.required) add(JsonPrimitive(param.name))
                }
            }
        }
    }.toString()

    override fun execute(paramsJsonString: String): String = "{}"
}

/**
 * One LiteRT-LM adapter for every model family on the shelf. It loads the file with the chosen
 * backend, builds a fresh conversation for every bench case, and returns tool calls to the app
 * for manual execution (automaticToolCalling = false). Thinking is disabled and discarded.
 */
class LitertBenchModel(
    private val entry: ModelEntry,
    private val modelPath: String,
    private val backend: BackendKind,
    private val cacheDir: File,
) : BenchModel {
    override val descriptor: BenchModelDescriptor = BenchModelDescriptor(
        modelId = entry.id,
        family = entry.family.name,
        variant = entry.variant.name,
        backend = backend.name,
    )

    private var engine: Engine? = null

    override var loadTimeMs: Long? = null
        private set

    fun load() {
        if (engine != null) return
        cacheDir.mkdirs()
        val started = System.nanoTime()
        val config = EngineConfig(
            modelPath = modelPath,
            backend = toLiteRtBackend(backend),
            maxNumTokens = BENCH_MAX_TOKENS,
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

    override fun runCase(
        case: BenchCase,
        format: ActionFormat,
        systemPrompt: String,
        userPrompt: String,
    ): RawModelTurn {
        val active = engine ?: return RawModelTurn(error = "Model is not loaded.")
        return try {
            val config = ConversationConfig(
                systemInstruction = Contents.of(systemPrompt),
                tools = if (format == ActionFormat.NATIVE_TOOL_CALLS) {
                    BenchTools.ALL.map { benchTool -> tool(BenchOpenApiTool(benchTool)) }
                } else {
                    emptyList()
                },
                samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                automaticToolCalling = false,
                maxOutputToken = BENCH_MAX_OUTPUT_TOKENS,
                thinkingConfig = ThinkingConfig(enableThinking = false),
            )
            active.createConversation(config).use { conversation ->
                val message = conversation.sendMessage(
                    userPrompt,
                    extraContext = mapOf("enable_thinking" to false),
                )
                RawModelTurn(
                    actions = message.toolCalls.map { call ->
                        RawAction(
                            tool = call.name,
                            arguments = call.arguments.mapValues { (_, value) -> value?.toString() },
                            origin = ActionOrigin.NATIVE,
                        )
                    },
                    text = message.contents.toString(),
                    decodeTokensPerSecond = decodeTokensPerSecond(message.executorStats),
                )
            }
        } catch (t: Throwable) {
            RawModelTurn(error = t.message ?: t.javaClass.simpleName)
        }
    }

    override fun close() {
        val active = engine
        engine = null
        if (active != null) runCatching { active.close() }
    }

    private fun toLiteRtBackend(kind: BackendKind): Backend = when (kind) {
        BackendKind.GOOGLE_TENSOR -> Backend.GOOGLE_TENSOR()
        BackendKind.GPU -> Backend.GPU()
        BackendKind.CPU -> Backend.CPU()
    }

    private fun decodeTokensPerSecond(stats: ExecutorStats?): Double? {
        if (stats == null) return null
        for ((name, value) in stats.metrics) {
            val lower = name.lowercase()
            if ("decode" in lower && "token" in lower && ("sec" in lower || "tps" in lower) && value > 0.0) {
                return value
            }
        }
        for (sub in stats.substats) {
            decodeTokensPerSecond(sub)?.let { return it }
        }
        return null
    }

    companion object {
        /** Small KV cache for bench prompts; keeps memory use stable across models. */
        private const val BENCH_MAX_TOKENS = 2048
        private const val BENCH_MAX_OUTPUT_TOKENS = 192
    }
}
