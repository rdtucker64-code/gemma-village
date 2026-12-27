package com.gemmavillage.core.turn

import com.gemmavillage.core.world.ActionCall
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** What the loop does after a round failed its own bounded retries. */
enum class FailureAction { RETRY_AFTER_PACING, PAUSE }

/**
 * Counts consecutive failed rounds. A failed round is retried after one pacing interval while
 * the count stays below [cap]; only the round that reaches the cap pauses the world.
 */
class ConsecutiveFailureTracker(
    val cap: Int = TurnPolicy.MAX_CONSECUTIVE_FAILED_ROUNDS,
) {
    init {
        require(cap >= 1) { "Failure cap must be at least 1." }
    }

    var consecutiveFailures: Int = 0
        private set

    fun onSuccess() {
        consecutiveFailures = 0
    }

    fun onFailure(): FailureAction {
        consecutiveFailures += 1
        return if (consecutiveFailures >= cap) FailureAction.PAUSE else FailureAction.RETRY_AFTER_PACING
    }

    fun reset() {
        consecutiveFailures = 0
    }
}

/**
 * Full saved attempt text for a stored round. Nothing is cut: raw output, thinking, plain text,
 * tool call with arguments, finish reason, token counts, and errors stay whole. Stored as a JSON
 * array of strings so blank lines and newlines survive SQLite round trips.
 */
object AttemptLogText {
    private val json = Json { ignoreUnknownKeys = true }
    private val listSerializer = ListSerializer(String.serializer())

    fun block(attempt: AttemptRecord): String = buildString {
        appendLine(
            "Attempt ${attempt.attempt}: ${attempt.endReason} | thinking budget " +
                "${attempt.options.thinkingBudgetTokens ?: -1} | max output ${attempt.options.maxOutputTokens ?: -1} | " +
                "finish ${attempt.finishReason ?: "(none)"} | thinking tokens ${attempt.thinkingTokens} | " +
                "output tokens ${attempt.outputTokens} | valid ${attempt.validCall} | duration ${attempt.durationMs} ms",
        )
        appendLine("Raw output:")
        appendLine(rawOutputLine(attempt))
        appendLine("Chain of thought:")
        appendLine(attempt.thought?.takeIf { it.isNotBlank() } ?: "(none recorded)")
        appendLine("Model text:")
        appendLine(attempt.modelText.takeIf { it.isNotBlank() } ?: "(none)")
        appendLine("Tool call:")
        appendLine(attempt.call?.let { "${it.tool} ${callArgumentsJson(it)}" } ?: "(none)")
        if (attempt.fuzzyParse.isNotBlank()) appendLine("Fuzzy parse: ${attempt.fuzzyParse}")
        if (!attempt.noActionReason.isNullOrBlank()) appendLine("No action: ${attempt.noActionReason}")
        if (!attempt.error.isNullOrBlank()) appendLine("Error: ${attempt.error}")
        if (attempt.diagnostics.isNotBlank()) {
            appendLine("Generation diagnostics:")
            appendLine(attempt.diagnostics)
        }
    }.trimEnd()

    /** Raw output text, or an explicit statement that the adapter returned nothing. */
    fun rawOutputLine(attempt: AttemptRecord): String =
        if (attempt.rawOutput.isNotBlank()) {
            attempt.rawOutput
        } else {
            "(adapter returned no raw output; finish reason ${attempt.finishReason ?: "(none)"}; " +
                "thinking ${if (attempt.thought.isNullOrBlank()) "none" else "present"}; " +
                "plain text ${if (attempt.modelText.isBlank()) "none" else "present"}; " +
                "tool call ${attempt.call?.tool ?: "none"}; error ${attempt.error ?: "(none)"})"
        }

    fun encode(blocks: List<String>): String = json.encodeToString(listSerializer, blocks)

    fun decode(text: String): List<String> {
        if (text.isBlank()) return emptyList()
        val trimmed = text.trim()
        if (trimmed.startsWith("[")) {
            return runCatching { json.decodeFromString(listSerializer, trimmed) }.getOrDefault(emptyList())
        }
        // Legacy plain-line attempts from earlier builds.
        return trimmed.lines().filter { it.isNotBlank() }
    }

    private fun callArgumentsJson(call: ActionCall): String =
        buildJsonObject {
            for ((key, value) in call.arguments) {
                put(key, if (value == null) JsonNull else JsonPrimitive(value))
            }
        }.toString()
}
