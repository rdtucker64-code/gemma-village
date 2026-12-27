package com.gemmavillage.core.turn

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Plain observer-card wording for one round. The observer turn card shows the chain of thought
 * and the action taken together, or says plainly that no action was taken and why.
 */
object RoundCardText {
    const val THOUGHT_HEADING = "Chain of thought (observer only)"
    const val MODEL_TEXT_HEADING = "Model text"

    fun actionHeading(tool: String, argsJson: String): String {
        val args = formatArgs(argsJson)
        return if (args.isBlank()) "Action taken: $tool" else "Action taken: $tool $args"
    }

    fun resultLine(text: String): String = "World result: $text"

    fun refusedLine(): String = "No world change (refused)."

    fun noActionLine(endReason: String?, storedReason: String?): String {
        val reason = storedReason?.takeIf { it.isNotBlank() } ?: when (endReason) {
            TurnPolicy.END_BUDGET_EXHAUSTED -> "output budget exhausted before a tool call"
            TurnPolicy.END_INVALID_CALL -> "invalid tool call"
            TurnPolicy.END_NO_TOOL_CALL -> "model replied without a tool call"
            TurnPolicy.END_DUPLICATE_CALL -> "duplicate call ignored"
            TurnPolicy.END_MODEL_ERROR -> "model error"
            TurnPolicy.END_STOP_TURN -> "stopped by observer before an action"
            TurnPolicy.END_WALL_CAP -> "wall-clock cap reached before an action"
            else -> endReason ?: "no action"
        }
        return "No action: $reason"
    }

    fun warningLine(warning: String): String = "Warning: $warning"

    data class CallView(
        val tool: String,
        val argsJson: String,
        val applied: Boolean,
        val resultText: String,
    )

    /**
     * All lines of one observer turn card: chain of thought, then the action taken and world
     * result, or a plain no-action line with the reason, then any warnings.
     */
    fun cardLines(
        thought: String?,
        modelText: String,
        calls: List<CallView>,
        endReason: String?,
        noActionReason: String?,
        warnings: List<String>,
    ): List<String> {
        val lines = ArrayList<String>()
        if (!thought.isNullOrBlank()) {
            lines += THOUGHT_HEADING
            lines += thought
        }
        if (modelText.isNotBlank()) {
            lines += MODEL_TEXT_HEADING
            lines += modelText
        }
        if (calls.isEmpty()) {
            lines += noActionLine(endReason, noActionReason)
        } else {
            for (call in calls) {
                lines += actionHeading(call.tool, call.argsJson)
                lines += resultLine(call.resultText)
                if (!call.applied) lines += refusedLine()
            }
        }
        for (warning in warnings) lines += warningLine(warning)
        return lines
    }

    /** Readable argument list from the stored JSON object, such as "x=29 y=32". */
    fun formatArgs(argsJson: String): String {
        val trimmed = argsJson.trim()
        if (trimmed.isEmpty() || trimmed == "{}") return ""
        val parsed = runCatching { Json.parseToJsonElement(trimmed).jsonObject }.getOrNull() ?: return trimmed
        return parsed.entries.joinToString(" ") { (key, value) ->
            val text = runCatching { value.jsonPrimitive.content }.getOrElse { value.toString() }
            "$key=$text"
        }
    }
}
