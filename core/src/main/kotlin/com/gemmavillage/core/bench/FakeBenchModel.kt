package com.gemmavillage.core.bench

/**
 * Deterministic fake used by desktop tests and by the debug demo bench. It never touches a model
 * file. Modes let tests check each failure counter without a phone.
 */
class FakeBenchModel(
    override val descriptor: BenchModelDescriptor,
    private val mode: Mode = Mode.PERFECT,
    private val delayMs: Long = 0,
) : BenchModel {
    enum class Mode {
        /** Answers every case correctly in both formats. */
        PERFECT,

        /** Never calls a tool or writes an action line. */
        NARRATE_ONLY,

        /** Calls the right tool with a wrong argument (or an extra one). */
        WRONG_ARGS,

        /** Calls a tool that is not in the list. */
        UNKNOWN_TOOL,
    }

    override val loadTimeMs: Long? = 0L

    override fun runCase(case: BenchCase, format: ActionFormat, systemPrompt: String, userPrompt: String): RawModelTurn {
        if (delayMs > 0) Thread.sleep(delayMs)

        if (mode == Mode.NARRATE_ONLY) {
            return RawModelTurn(
                actions = emptyList(),
                text = "I would walk to the berry bushes and gather berries.",
            )
        }

        if (mode == Mode.UNKNOWN_TOOL) {
            val args = mapOf("x" to "1")
            return when (format) {
                ActionFormat.NATIVE_TOOL_CALLS -> RawModelTurn(
                    actions = listOf(RawAction("fly_to", args, ActionOrigin.NATIVE)),
                )
                ActionFormat.TEXT_LINES -> RawModelTurn(text = "fly_to x=1")
            }
        }

        val expectedTool = case.expectedTool
        if (expectedTool == null) {
            return RawModelTurn(text = "No listed action fits this situation.")
        }

        val args: Map<String, String?> = if (mode == Mode.WRONG_ARGS) {
            // An extra argument fails the strict validator for every action case, including
            // wildcard journal text, without depending on which argument is checked first.
            case.expectedArgs + ("extra" to "1")
        } else {
            case.expectedArgs.mapValues { (_, value) ->
                if (value == BenchCases.ANY_TEXT) "A calm morning. I gathered berries and rested." else value
            }
        }

        return when (format) {
            ActionFormat.NATIVE_TOOL_CALLS -> RawModelTurn(
                actions = listOf(RawAction(expectedTool, args, ActionOrigin.NATIVE)),
            )
            ActionFormat.TEXT_LINES -> RawModelTurn(text = formatLine(expectedTool, args))
        }
    }

    private fun formatLine(tool: String, args: Map<String, String?>): String {
        if (args.isEmpty()) return tool
        return tool + " " + args.entries.joinToString(" ") { (key, value) ->
            "$key=${quoteIfNeeded(value.orEmpty())}"
        }
    }

    private fun quoteIfNeeded(value: String): String {
        val needsQuotes = value.isEmpty() || value.any { it.isWhitespace() || it == '"' || it == '\'' || it == '=' || it == '\\' }
        if (!needsQuotes) return value
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
        return "\"$escaped\""
    }
}
