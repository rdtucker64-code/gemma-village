package com.gemmavillage.core.bench

enum class ActionOrigin {
    NATIVE,
    TEXT,
}

data class RawAction(
    val tool: String,
    val arguments: Map<String, String?>,
    val origin: ActionOrigin,
)

data class RawModelTurn(
    val actions: List<RawAction> = emptyList(),
    val text: String = "",
    val decodeTokensPerSecond: Double? = null,
    val error: String? = null,
)

sealed interface TextParseOutcome {
    data class Action(val action: RawAction) : TextParseOutcome
    data object NoAction : TextParseOutcome
    data class Failure(val reason: String) : TextParseOutcome
}

/**
 * Parses the text action format: one line of `verb key=value key2="value with spaces"`.
 * Blank text or a plain sentence means no action. A known verb with broken arguments is a
 * parse failure, not a silent no-op.
 */
object TextActionParser {
    private val verbRegex = Regex("^([A-Za-z_][A-Za-z0-9_]*)")
    private val tokenRegex = Regex("""([A-Za-z_][A-Za-z0-9_]*)=("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|\S+)""")

    fun parse(text: String, knownVerbs: Set<String> = BenchTools.NAMES): TextParseOutcome {
        val firstLine = text.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("```") }
            ?: return TextParseOutcome.NoAction

        var line = firstLine.trim().trim('`').trim()
        line = line.trimStart('-', '*', '>', ' ').trim()
        if (line.isEmpty()) return TextParseOutcome.NoAction
        if (line.endsWith(".")) line = line.dropLast(1).trim()

        val verbMatch = verbRegex.find(line) ?: return TextParseOutcome.NoAction
        val verb = verbMatch.groupValues[1].lowercase()
        if (verb !in knownVerbs) {
            return if (line.contains('=')) {
                TextParseOutcome.Failure("unknown verb '$verb'")
            } else {
                TextParseOutcome.NoAction
            }
        }

        val rest = line.substring(verbMatch.range.last + 1).trim()
        if (rest.isEmpty()) {
            return TextParseOutcome.Action(RawAction(verb, emptyMap(), ActionOrigin.TEXT))
        }

        val args = linkedMapOf<String, String?>()
        var index = 0
        while (index < rest.length) {
            while (index < rest.length && rest[index].isWhitespace()) index++
            if (index >= rest.length) break
            val match = tokenRegex.matchAt(rest, index)
                ?: return TextParseOutcome.Failure("cannot parse arguments near '${rest.substring(index).take(24)}'")
            val key = match.groupValues[1]
            if (args.containsKey(key)) return TextParseOutcome.Failure("duplicate argument '$key'")
            args[key] = unquote(match.groupValues[2])
            index = match.range.last + 1
        }
        return TextParseOutcome.Action(RawAction(verb, args, ActionOrigin.TEXT))
    }

    private fun unquote(raw: String): String {
        if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            return unescape(raw.substring(1, raw.length - 1))
        }
        if (raw.length >= 2 && raw.startsWith("'") && raw.endsWith("'")) {
            return unescape(raw.substring(1, raw.length - 1))
        }
        return raw
    }

    private fun unescape(text: String): String = buildString {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                i += 1
                when (val next = text[i]) {
                    'n' -> append('\n')
                    't' -> append('\t')
                    '"' -> append('"')
                    '\'' -> append('\'')
                    '\\' -> append('\\')
                    else -> {
                        append('\\')
                        append(next)
                    }
                }
            } else {
                append(c)
            }
            i += 1
        }
    }
}
