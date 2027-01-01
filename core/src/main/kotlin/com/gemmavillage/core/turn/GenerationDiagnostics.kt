package com.gemmavillage.core.turn

import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.ResidentVoice
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.util.Locale

/**
 * Replay trim: strips repeated identity and system-frame echoes from saved thoughts before a
 * conversation is rebuilt. Observer logs keep the full original thought.
 */
object ReplayTrim {
    private val SECTION_HEADERS = listOf(
        "how things work", "how you act", "perception", "right now", "alerts", "result",
        "sensation", "earlier you wrote", "since you last remembered", "choose a tool to use",
        "you are awake", "write something",
        "write what happened, what you noticed, and what you want to do next",
    )
    private val RULE_PREFIXES = listOf(
        "your name is", "you are called", "you are named", "you're called", "you're named",
        "time passes because you", "checking your body", "checking your pack", "effort uses energy",
        "rest restores a little", "hunger grows while", "energy does not change here",
        "hunger stays fixed here", "calling the same verb", "writing the same verb",
        "other residents cannot read your journal", "you write in your journal when asked",
        "write what happened, what you noticed", "you are autonomous",
    )
    private val IDENTITY_LINE = Regex("""^you(?:'re| are)\s+[A-Z][\w'-]+\b""")
    private val IDENTITY_ANY = Regex("""\b(?:You are|You're|Your name is)\s+[A-Z][\w'-]+\b\.?""")

    /** Returns the thought without identity/system echo lines; blank when nothing remains. */
    fun trimThought(thought: String): String {
        if (thought.isBlank()) return ""
        val kept = ArrayList<String>()
        for (rawLine in thought.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val cleaned = line.replace(Regex("^[-*•#>]+\\s*"), "").trim()
            val lower = cleaned.lowercase(java.util.Locale.US)
            val isHeader = SECTION_HEADERS.any { header ->
                lower == header || lower == "$header:" || lower == "$header."
            }
            val isRule = RULE_PREFIXES.any { lower.startsWith(it) }
            if (isHeader || isRule || IDENTITY_LINE.containsMatchIn(cleaned)) continue
            val withoutIdentity = IDENTITY_ANY.replace(cleaned, "").replace(Regex("\\s{2,}"), " ").trim()
            if (withoutIdentity.isNotBlank()) kept += withoutIdentity
        }
        return kept.joinToString("\n").trim()
    }
}

/** Role of one message in a conversation, independent of the engine library. */
enum class TranscriptRole(val label: String) {
    SYSTEM("SYSTEM"),
    TOOL("TOOL"),
    USER("USER"),
    MODEL("MODEL"),
}

/** Platform-neutral copy of one conversation message for clean rebuilds and diagnostics. */
data class TranscriptMessage(
    val role: TranscriptRole,
    val label: String,
    val text: String = "",
    val channels: Map<String, String> = emptyMap(),
    val toolCalls: List<ActionCall> = emptyList(),
)

/** Plain text for one tool call: verb plus JSON arguments. */
fun ActionCall.toLogText(): String = "$tool ${argumentsJson(this)}"

internal fun argumentsJson(call: ActionCall): String =
    buildJsonObject {
        for ((key, value) in call.arguments) {
            put(key, if (value == null) JsonNull else JsonPrimitive(value))
        }
    }.toString()

/**
 * Clean conversation ledger after the system frame. Only successful exchanges are saved.
 * A failed attempt never enters the saved list. A retry restores the saved list from before
 * the failed update, so a rebuilt conversation never carries the failed tool turn or the
 * empty/partial model turn the engine recorded for it.
 */
class ConversationTranscript {
    var systemFrame: String = ""
        private set
    private val saved = ArrayList<TranscriptMessage>()
    private val beforeLast = ArrayList<TranscriptMessage>()
    private var pendingUpdate: String? = null
    private var pendingLabel: String = ""
    private var savedReplies: Int = 0

    /** Opens a new seed or compression window with an empty clean transcript. */
    fun openWindow(frameText: String) {
        systemFrame = frameText
        saved.clear()
        beforeLast.clear()
        pendingUpdate = null
        pendingLabel = ""
        savedReplies = 0
    }

    /** Remembers the first tool-role trigger for a fresh window (not saved until the reply succeeds). */
    fun prepareTrigger(triggerText: String, label: String? = null) {
        beforeLast.clear()
        beforeLast.addAll(saved)
        pendingUpdate = triggerText
        pendingLabel = label ?: "trigger (role tool, environment payload)"
    }

    /** Snapshots the clean history before an environment update and remembers the update to send. */
    fun prepareUpdate(updateText: String, label: String? = null) {
        beforeLast.clear()
        beforeLast.addAll(saved)
        pendingUpdate = updateText
        pendingLabel = label ?: "environment update (role tool payload)"
    }

    /** Restores the clean history from before the last failed update and appends any retry prompt once. */
    fun prepareRetry(promptSuffix: String = "") {
        saved.clear()
        saved.addAll(beforeLast)
        val pending = pendingUpdate ?: return
        pendingUpdate = com.gemmavillage.core.prompt.ResidentPrompts.retryUpdateText(pending, promptSuffix)
    }

    /**
     * Saves the tool message and model reply after a successful reply. Saved model messages
     * carry NO thought channel, so previous-turn thoughts are never replayed in multi-turn
     * history (Gemma 4 guide). Observer logs and attempt records keep the full thought.
     */
    fun commit(replyText: String, thought: String?, calls: List<ActionCall>) {
        val update = pendingUpdate ?: return
        saved += TranscriptMessage(
            role = TranscriptRole.TOOL,
            label = pendingLabel.ifBlank { "environment update (role tool payload)" },
            text = update,
        )
        savedReplies += 1
        saved += TranscriptMessage(
            role = TranscriptRole.MODEL,
            label = "saved model reply #$savedReplies",
            text = replyText,
            channels = emptyMap(),
            toolCalls = calls.toList(),
        )
        beforeLast.clear()
        beforeLast.addAll(saved)
    }

    fun savedMessages(): List<TranscriptMessage> = saved.toList()

    fun updatePending(): String? = pendingUpdate

    fun updateLabel(): String = pendingLabel

    fun replyCount(): Int = savedReplies

    fun clear() {
        systemFrame = ""
        saved.clear()
        beforeLast.clear()
        pendingUpdate = null
        pendingLabel = ""
        savedReplies = 0
    }
}

/** Compact view of one message in a diagnostic log. The full text stays in the messages file. */
data class ContextMessageSummary(
    val role: String,
    val label: String,
    val chars: Int,
    val preview: String,
    val channelChars: Map<String, Int>,
    val toolCalls: List<String>,
    val flags: List<String>,
)

fun TranscriptMessage.toSummary(): ContextMessageSummary {
    val nonEmptyChannels = channels.filterValues { it.isNotBlank() }
    val flags = ArrayList<String>()
    if (role == TranscriptRole.MODEL) {
        if (text.isEmpty() && nonEmptyChannels.isEmpty() && toolCalls.isEmpty()) {
            flags += "EMPTY_MODEL_TURN"
        } else if (text.isEmpty() && toolCalls.isEmpty()) {
            flags += "NO_TEXT_NO_TOOL_CALL"
        } else if (text.isEmpty()) {
            flags += "TEXT_EMPTY_TOOL_CALL"
        }
    }
    if (role == TranscriptRole.TOOL && text.isBlank()) flags += "EMPTY_TOOL_MESSAGE"
    return ContextMessageSummary(
        role = role.label,
        label = label,
        chars = text.length,
        preview = previewText(text),
        channelChars = nonEmptyChannels.mapValues { it.value.length },
        toolCalls = toolCalls.map { it.toLogText() },
        flags = flags,
    )
}

private fun previewText(text: String, limit: Int = 160): String {
    if (text.isEmpty()) return "(empty)"
    val flat = text.replace("\r", "\\r").replace("\n", "\\n").replace('·', '|')
    return if (flat.length <= limit) flat else flat.substring(0, limit) + "...(cut preview only)"
}

data class SamplerValues(
    val temperature: Double,
    val topP: Double,
    val topK: Int,
    val seed: Int? = null,
)

data class ThinkingValues(
    val enabled: Boolean,
    val budgetTokens: Int,
)

/** Exact values passed to the engine for one attempt. Not the UI or stored world settings. */
data class EngineAppliedConfig(
    val conversationId: Int,
    val path: String,
    val reusedConversation: Boolean,
    val automaticToolCalling: Boolean,
    val toolsOffered: List<String>,
    val systemInstructionChars: Int,
    val initialMessagesCount: Int,
    val sampler: SamplerValues,
    val thinking: ThinkingValues,
    val maxOutputTokens: Int?,
    val perCallExtraContext: Map<String, String>,
    val perCallThinking: ThinkingValues?,
    val perCallMaxOutputTokens: Int?,
    val engineBackend: String,
    val engineContextTokens: Int,
    /** World action format: NATIVE_TOOL_CALLS or FUZZY_TEXT. */
    val actionFormat: String = "NATIVE_TOOL_CALLS",
    /** Exact role and shape of the message sent for this generation. */
    val outgoingMessageDescription: String = "role TOOL tool_response name=environment",
)

/** One raw LiteRT-LM callback or call boundary. Detail is captured as returned, before parsing. */
data class RawCallbackEvent(
    val offsetMs: Long,
    val atEpochMs: Long,
    val kind: String,
    val detail: String,
)

/**
 * Adapter-level diagnostic for one generation attempt: conversation role sequence and token
 * count before sending, last ~50 tokens of context, exact sampler/thinking values sent to the
 * engine, every raw stream callback/chunk, and whether the attempt was kept or discarded.
 */
data class GenerationDiagnostics(
    val startedAtEpochMs: Long,
    val config: EngineAppliedConfig,
    val systemText: String,
    val historyBeforeSend: List<TranscriptMessage>,
    val incomingMessage: TranscriptMessage,
    val engineTokenCountBefore: Int?,
    val shadowTokenEstimateBefore: Int,
    val roleSequence: String,
    val roleProblems: List<String>,
    val lastTokensOfContext: String,
    val callbacks: List<RawCallbackEvent>,
    val chunksReceived: Int,
    val accumulatedText: String,
    val accumulatedThought: String?,
    val toolCallsSeen: List<String>,
    val finishReason: String?,
    val engineTokenCountAfter: Int?,
    val error: String?,
    val keptInCleanTranscript: Boolean,
)

object GenerationDiagnosticsText {
    const val TAIL_TOKENS = 50
    const val CHARS_PER_TOKEN = 4

    /** Full role sequence in order, including the system message and the message about to be sent. */
    fun roleSequence(messages: List<TranscriptMessage>): String =
        messages.joinToString(" -> ") { "${it.role.label}[${it.label}]" }

    /** Role-sequence checks: tool/model order, empty model turns, duplicate trigger. */
    fun roleProblems(messages: List<TranscriptMessage>): List<String> {
        val problems = ArrayList<String>()
        if (messages.isEmpty()) return problems
        if (messages.first().role != TranscriptRole.SYSTEM) {
            problems += "first message is ${messages.first().role.label}, expected SYSTEM"
        }
        for (i in messages.indices) {
            val message = messages[i]
            if (i > 0 && message.role == TranscriptRole.SYSTEM) {
                problems += "SYSTEM message after position 0 at [$i]"
            }
            if (message.role == TranscriptRole.TOOL && message.text.isBlank()) {
                problems += "EMPTY TOOL message at [$i] ${message.label}"
            }
            if (message.role == TranscriptRole.TOOL && i + 1 < messages.size && messages[i + 1].role == TranscriptRole.TOOL) {
                problems += "TWO TOOL TURNS IN A ROW at [$i] and [${i + 1}] (missing MODEL turn or duplicate trigger)"
            }
            if (message.role == TranscriptRole.USER && message.text.isBlank()) {
                problems += "EMPTY USER message at [$i] ${message.label}"
            }
            if (message.role == TranscriptRole.USER && i + 1 < messages.size && messages[i + 1].role == TranscriptRole.USER) {
                problems += "TWO USER TURNS IN A ROW at [$i] and [${i + 1}] (missing MODEL turn or duplicate update)"
            }
            if (message.role == TranscriptRole.MODEL &&
                message.text.isEmpty() &&
                message.channels.values.all { it.isBlank() } &&
                message.toolCalls.isEmpty()
            ) {
                problems += "EMPTY MODEL turn at [$i] ${message.label} (no text, no channels, no tool call)"
            }
        }
        val triggerCount = messages.count {
            (it.role == TranscriptRole.TOOL || it.role == TranscriptRole.USER) && ResidentVoice.isTrigger(it.text)
        }
        if (triggerCount > 1) {
            problems += "DUPLICATED TRIGGER: an awake trigger appears $triggerCount times"
        }
        return problems
    }

    /** Last ~50 tokens of context: last 200 chars (about 50 tokens at 4 chars/token). */
    fun lastTokensOfContext(messages: List<TranscriptMessage>, tokens: Int = TAIL_TOKENS): String {
        val flat = buildString {
            for (message in messages) {
                append(message.role.label).append("[").append(message.label).append("]: ").append(message.text)
                for ((name, value) in message.channels) {
                    append("\n[").append(name).append("]: ").append(value)
                }
                for (call in message.toolCalls) {
                    append("\nTOOL_CALL ").append(call.toLogText())
                }
                append("\n")
            }
        }.trimEnd()
        val maxChars = tokens * CHARS_PER_TOKEN
        return if (flat.length <= maxChars) flat else flat.takeLast(maxChars)
    }

    fun format(diagnostics: GenerationDiagnostics): String = buildString {
        val c = diagnostics.config
        appendLine(
            "Conversation: #${c.conversationId} | ${c.path} | reused previous conversation: " +
                (if (c.reusedConversation) "yes (same persistent conversation)" else "no (new conversation object)"),
        )
        appendLine("Engine: backend ${c.engineBackend} | context window ${c.engineContextTokens} tokens | automaticToolCalling=${c.automaticToolCalling}")
        appendLine("Action format: ${c.actionFormat} | outgoing message for this generation: ${c.outgoingMessageDescription}")
        appendLine(
            "Rendered chat template text actually sent to the model: NOT EXPOSED by LiteRT-LM 0.21.0 " +
                "(no API returns the rendered template text or token ids). Logged instead: the exact system instruction, " +
                "replayed initial messages, outgoing message, role sequence, and engine token counts.",
        )
        appendLine(
            "System instruction chars: ${c.systemInstructionChars} | initialMessages sent: ${c.initialMessagesCount} | " +
                "tools offered (${c.toolsOffered.size}): " + if (c.toolsOffered.isEmpty()) "(none)" else c.toolsOffered.joinToString(", "),
        )
        appendLine(
            "SamplerConfig sent to engine (exact values passed to ConversationConfig.samplerConfig, not UI settings): " +
                "temperature ${twoDecimals(c.sampler.temperature)} | top_p ${twoDecimals(c.sampler.topP)} | top_k ${c.sampler.topK} | " +
                "seed ${c.sampler.seed?.toString() ?: "(null: model default)"}",
        )
        appendLine(
            "ThinkingConfig sent to engine: conversation enableThinking=${c.thinking.enabled} thinkingTokenBudget=${c.thinking.budgetTokens} | " +
                "per-call override " + (c.perCallThinking?.let { "enableThinking=${it.enabled} thinkingTokenBudget=${it.budgetTokens}" } ?: "(none: inherits conversation config)"),
        )
        appendLine(
            "MaxOutputToken sent to engine: conversation ${c.maxOutputTokens?.toString() ?: "(null)"} | per-call override " +
                (c.perCallMaxOutputTokens?.toString() ?: "(none)"),
        )
        appendLine(
            "Per-call extraContext: {" + c.perCallExtraContext.entries.joinToString(", ") { "${it.key}=${it.value}" } + "}",
        )
        appendLine(
            "Engine token count before send: ${diagnostics.engineTokenCountBefore?.toString() ?: "(unavailable)"} | " +
                "shadow estimate from message text: ${diagnostics.shadowTokenEstimateBefore} tokens (4 chars/token)",
        )
        val savedModelTurns = diagnostics.historyBeforeSend.count { it.role == TranscriptRole.MODEL }
        val savedToolCalls = diagnostics.historyBeforeSend
            .filter { it.role == TranscriptRole.MODEL }
            .flatMap { it.toolCalls }
        appendLine(
            "Initial history replayed in this conversation: $savedModelTurns saved model replies, " +
                "${savedToolCalls.size} saved tool calls: " +
                if (savedToolCalls.isEmpty()) "(none)" else savedToolCalls.joinToString(" | ") { it.toLogText() },
        )
        val systemMessage = TranscriptMessage(
            TranscriptRole.SYSTEM,
            "system frame (seed/compression; passed as ConversationConfig.systemInstruction)",
            diagnostics.systemText,
        )
        val historyWithSystem = listOf(systemMessage) + diagnostics.historyBeforeSend
        appendLine("Conversation role sequence before this generation (system included):")
        if (historyWithSystem.size == 1) {
            appendLine("  [0] " + summaryLine(systemMessage.toSummary()))
            appendLine("  (no saved tool/model turns yet)")
        } else {
            for ((index, message) in historyWithSystem.withIndex()) {
                appendLine("  [$index] " + summaryLine(message.toSummary()))
            }
        }
        appendLine("Message sent for this generation:")
        appendLine("  [${historyWithSystem.size}] " + summaryLine(diagnostics.incomingMessage.toSummary()))
        appendLine("Full role sequence including the message to send: ${diagnostics.roleSequence}")
        appendLine(
            "Role sequence source: shadow ledger of the system frame, messages sent to the engine, and replies saved only " +
                "after success (LiteRT-LM has no history getter); token counts come from the engine's getTokenCount().",
        )
        if (diagnostics.roleProblems.isEmpty()) {
            appendLine("Role sequence check: OK (no two tool turns in a row, no empty model turn, no duplicated trigger)")
        } else {
            appendLine("Role sequence check: PROBLEM(S) FOUND:")
            for (problem in diagnostics.roleProblems) appendLine("  - $problem")
        }
        appendLine(
            "Last ~50 tokens of context (last ${TAIL_TOKENS * CHARS_PER_TOKEN} chars, about $TAIL_TOKENS tokens at 4 chars/token; " +
                "the engine exposes no token ids):",
        )
        appendLine(diagnostics.lastTokensOfContext)
        appendLine(
            "Raw LiteRT-LM callback sequence (${diagnostics.callbacks.size} callbacks, ${diagnostics.chunksReceived} onMessage chunks):",
        )
        if (diagnostics.chunksReceived == 0) {
            appendLine("  (adapter received NO onMessage chunks; generation produced no token or text chunk)")
        }
        for (event in diagnostics.callbacks) {
            appendLine("  +${event.offsetMs} ms (${event.atEpochMs}) ${event.kind}: ${event.detail}")
        }
        appendLine(
            "Callback summary: onMessage chunks ${diagnostics.chunksReceived} | assembled text chars ${diagnostics.accumulatedText.length} | " +
                "assembled thought chars ${diagnostics.accumulatedThought?.length ?: 0} | raw tool calls seen " +
                "${diagnostics.toolCallsSeen.size}" +
                (if (diagnostics.toolCallsSeen.isEmpty()) "" else " [" + diagnostics.toolCallsSeen.joinToString(" | ") + "]") +
                " | finish reason ${diagnostics.finishReason ?: "(none)"} | error ${diagnostics.error ?: "(none)"}",
        )
        appendLine("Engine token count after send: ${diagnostics.engineTokenCountAfter?.toString() ?: "(unavailable)"}")
        appendLine("Kept in clean saved transcript: ${if (diagnostics.keptInCleanTranscript) "yes" else "no"}")
        if (diagnostics.keptInCleanTranscript) {
            appendLine("Next update: same persistent conversation is reused; the saved transcript now holds this tool message and model reply.")
        } else {
            appendLine(
                "Retry path: this failed attempt is NOT reused. The failed tool message and any partial/empty model turn the engine " +
                    "recorded for it stay only in this conversation, which is closed before the next attempt. The next attempt builds " +
                    "a new conversation (new object) from the clean saved transcript before this update and sends the same update once.",
            )
        }
    }.trimEnd()

    private fun summaryLine(summary: ContextMessageSummary): String = buildString {
        append(summary.role).append(" \"").append(summary.label).append("\" chars=").append(summary.chars)
        append(" preview=\"").append(summary.preview).append("\"")
        if (summary.channelChars.isNotEmpty()) {
            append(" channels={")
            append(summary.channelChars.entries.joinToString(", ") { "${it.key}:${it.value} chars" })
            append("}")
        }
        if (summary.toolCalls.isNotEmpty()) append(" toolCalls=[${summary.toolCalls.joinToString(" | ")}]")
        if (summary.flags.isNotEmpty()) append(" flags=[${summary.flags.joinToString(", ")}]")
    }

    private fun twoDecimals(value: Double): String = String.format(Locale.US, "%.2f", value)
}
