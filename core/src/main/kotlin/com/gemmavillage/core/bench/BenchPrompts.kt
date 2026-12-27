package com.gemmavillage.core.bench

/** Prompts for the fixed bench set. These are separate from resident prompts. */
object BenchPrompts {
    fun system(format: ActionFormat): String = when (format) {
        ActionFormat.NATIVE_TOOL_CALLS -> buildString {
            appendLine("You are taking a fixed action-format test for an on-device game agent.")
            appendLine("You get one situation. Choose exactly one tool call that fits it, using only the listed tools.")
            appendLine("If no listed tool fits the situation, do not call a tool.")
            appendLine("Do not explain. Do not use more than one tool call.")
        }.trim()

        ActionFormat.TEXT_LINES -> buildString {
            appendLine("You are taking a fixed action-format test for an on-device game agent.")
            appendLine("You get one situation. Reply with exactly one line in this form:")
            appendLine("verb key=value key2=value2")
            appendLine("Rules:")
            appendLine("- Use one verb from the list below.")
            appendLine("- Keys and values follow the verb, separated by single spaces.")
            appendLine("- Numbers and plain words need no quotes. Put a text value with spaces in double quotes.")
            appendLine("- Do not add an explanation, a list, or a second line.")
            appendLine("- If no verb fits, reply with one short sentence and do not write an action line.")
            appendLine()
            appendLine("Available verbs:")
            for (tool in BenchTools.ALL) {
                val usage = if (tool.params.isEmpty()) {
                    tool.name
                } else {
                    tool.name + " " + tool.params.joinToString(" ") { "${it.name}=<${it.type}>" }
                }
                appendLine("$usage - ${tool.description}")
            }
        }.trim()
    }

    fun user(case: BenchCase, format: ActionFormat): String = buildString {
        appendLine("Situation:")
        appendLine(case.situation)
        appendLine()
        when (format) {
            ActionFormat.NATIVE_TOOL_CALLS -> append("Call one listed tool now, or call no tool if none fits.")
            ActionFormat.TEXT_LINES -> append("Write the one action line now, or the short sentence if no verb fits.")
        }
    }.trim()
}
