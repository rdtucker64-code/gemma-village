package com.gemmavillage.core.tools

import com.gemmavillage.core.world.ActionCall

/**
 * Fallback parser for text-form tool call syntax that models sometimes emit instead of native
 * tool calls. Handles the Gemma-style form seen in test-world logs:
 *
 *   <|tool_call>call:write_journal{entry:"Today I walked to the berry bush."}<|tool_call|>
 *
 * Works for every v1 tool. Also accepts key=value pairs, JSON-shaped argument objects, several
 * calls in one reply, and a missing closing tag. Blank text or plain prose returns an empty list.
 */
object ToolCallTextParser {
    private val callRegex = Regex("""call:([A-Za-z_][A-Za-z0-9_]*)\s*\{""")
    private val keyValueRegex = Regex("""([A-Za-z_][A-Za-z0-9_]*)\s*[:=]\s*""")

    fun parseAll(text: String): List<ActionCall> {
        if (text.isBlank()) return emptyList()
        val results = ArrayList<ActionCall>()
        val marker = "<|tool_call>"
        val starts = ArrayList<Int>()
        var index = text.indexOf(marker)
        while (index >= 0) {
            starts += index + marker.length
            index = text.indexOf(marker, index + marker.length)
        }
        if (starts.isEmpty()) {
            // Some models drop the opening marker and emit only the call syntax.
            val first = text.indexOf("call:")
            if (first >= 0 && text.substring(0, first).isBlank()) starts += first
        }
        for (start in starts) {
            parseAt(text, start, results)
        }
        if (results.isEmpty()) {
            // Plain leading call syntax without any marker at all.
            val trimmed = text.trim()
            if (trimmed.startsWith("call:")) parseAt(text, text.indexOf("call:"), results)
        }
        return results
    }

    private fun parseAt(text: String, from: Int, results: MutableList<ActionCall>) {
        val match = callRegex.find(text, from) ?: return
        if (match.range.first - from > 4) return
        val name = match.groupValues[1]
        val open = match.range.last
        val close = findClosingBrace(text, open) ?: return
        val body = text.substring(open + 1, close).trim()
        val args = parseArguments(body) ?: return
        results += ActionCall(name, args)
    }

    private fun findClosingBrace(text: String, open: Int): Int? {
        var depth = 0
        var inQuote: Char? = null
        var escaped = false
        var i = open
        while (i < text.length) {
            val c = text[i]
            if (inQuote != null) {
                if (escaped) {
                    escaped = false
                } else if (c == '\\') {
                    escaped = true
                } else if (c == inQuote) {
                    inQuote = null
                }
            } else {
                when (c) {
                    '"', '\'' -> inQuote = c
                    '{' -> depth += 1
                    '}' -> {
                        depth -= 1
                        if (depth == 0) return i
                    }
                }
            }
            i += 1
        }
        // A model may drop the closing marker or the closing brace at the very end of its reply.
        // Treat the rest of the text as the argument body; malformed quotes still fail below.
        return if (depth > 0) text.length else null
    }

    private fun parseArguments(body: String): Map<String, String?>? {
        if (body.isEmpty()) return emptyMap()
        if (body.startsWith("\"")) {
            // JSON-shaped arguments without their outer braces, as in call:eat{"item":"berries"}.
            parseJsonObject("{$body}")?.let { return it }
        }
        val args = LinkedHashMap<String, String?>()
        var index = 0
        while (index < body.length) {
            while (index < body.length && (body[index].isWhitespace() || body[index] == ',')) index++
            if (index >= body.length) break
            val keyMatch = keyValueRegex.matchAt(body, index) ?: return null
            val key = keyMatch.groupValues[1]
            index = keyMatch.range.last + 1
            while (index < body.length && body[index].isWhitespace()) index++
            if (index >= body.length) {
                args[key] = ""
                break
            }
            val c = body[index]
            if (c == '"' || c == '\'') {
                val (value, next) = readQuoted(body, index, c) ?: return null
                args[key] = value
                index = next
            } else {
                var end = index
                var depth = 0
                while (end < body.length) {
                    val ch = body[end]
                    if (ch == '{' || ch == '[') depth += 1
                    if (ch == '}' || ch == ']') depth -= 1
                    if (ch == ',' && depth <= 0) break
                    end += 1
                }
                val raw = body.substring(index, end).trim()
                args[key] = if (raw == "null") null else raw
                index = end
            }
        }
        return args
    }

    private fun readQuoted(text: String, start: Int, quote: Char): Pair<String, Int>? {
        val out = StringBuilder()
        var i = start + 1
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                i += 1
                when (val next = text[i]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    '"' -> out.append('"')
                    '\'' -> out.append('\'')
                    '\\' -> out.append('\\')
                    else -> {
                        out.append('\\')
                        out.append(next)
                    }
                }
            } else if (c == quote) {
                return out.toString() to (i + 1)
            } else {
                out.append(c)
            }
            i += 1
        }
        return null
    }

    private fun parseJsonObject(body: String): Map<String, String?>? {
        val element = runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(body)
        }.getOrNull() ?: return null
        val obj = element as? kotlinx.serialization.json.JsonObject ?: return null
        val out = LinkedHashMap<String, String?>()
        for ((key, value) in obj) {
            out[key] = when (value) {
                is kotlinx.serialization.json.JsonNull -> null
                is kotlinx.serialization.json.JsonPrimitive -> value.content
                else -> value.toString()
            }
        }
        return out
    }
}
