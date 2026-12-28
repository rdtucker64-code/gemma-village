package com.gemmavillage.core.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallTextParserTest {
    @Test
    fun parsesTheObservedJournalToolSyntax() {
        val text = "<|tool_call>call:write_journal{entry:\"Today I walked to the berry bush and ate two berries.\"}<|tool_call|>"
        val calls = ToolCallTextParser.parseAll(text)
        assertEquals(1, calls.size)
        assertEquals("write_journal", calls[0].tool)
        assertEquals(
            "Today I walked to the berry bush and ate two berries.",
            calls[0].arguments["entry"],
        )
    }

    @Test
    fun parsesQuotesBracesNewlinesAndEscapesInsideTheEntry() {
        val text = "<|tool_call>call:write_journal{entry:\"I said \\\"hello\\\" and {braces} stayed.\\nA new line.\"}<|tool_call|>"
        val calls = ToolCallTextParser.parseAll(text)
        assertEquals(1, calls.size)
        assertEquals("I said \"hello\" and {braces} stayed.\nA new line.", calls[0].arguments["entry"])
    }

    @Test
    fun parsesActionCallsByTargetNameAndOtherArguments() {
        val walk = ToolCallTextParser.parseAll("<|tool_call>call:walk_to{target:\"berry_bush_1\"}<|tool_call|>")
        assertEquals(1, walk.size)
        assertEquals("walk_to", walk[0].tool)
        assertEquals("berry_bush_1", walk[0].arguments["target"])

        val take = ToolCallTextParser.parseAll("<|tool_call>call:take{target:fallen_stick_1, count:2}<|tool_call|>")
        assertEquals("take", take[0].tool)
        assertEquals("fallen_stick_1", take[0].arguments["target"])
        assertEquals("2", take[0].arguments["count"])

        val sleep = ToolCallTextParser.parseAll("<|tool_call>call:sleep{}<|tool_call|>")
        assertEquals("sleep", sleep[0].tool)
        assertTrue(sleep[0].arguments.isEmpty())
    }

    @Test
    fun parsesKeyEqualsValueAndJsonShapedArgumentsWithoutClosingMarker() {
        val eq = ToolCallTextParser.parseAll("<|tool_call>call:walk_to{target=home}")
        assertEquals("walk_to", eq[0].tool)
        assertEquals("home", eq[0].arguments["target"])

        val json = ToolCallTextParser.parseAll("""<|tool_call>call:eat{"item":"berries"}<|tool_call|>""")
        assertEquals("eat", json[0].tool)
        assertEquals("berries", json[0].arguments["item"])

        val bare = ToolCallTextParser.parseAll("call:rest{}")
        assertEquals("rest", bare[0].tool)
    }

    @Test
    fun parsesSeveralCallsInOneReplyInOrder() {
        val text = "Thinking...\n<|tool_call>call:take{target:berry_bush_1, count:2}<|tool_call|>\n<|tool_call>call:eat{item:berries}<|tool_call|>"
        val calls = ToolCallTextParser.parseAll(text)
        assertEquals(listOf("take", "eat"), calls.map { it.tool })
    }

    @Test
    fun plainProseAndMalformedBodiesReturnNoCalls() {
        assertTrue(ToolCallTextParser.parseAll("").isEmpty())
        assertTrue(ToolCallTextParser.parseAll("I think I will rest for a while.").isEmpty())
        assertTrue(ToolCallTextParser.parseAll("<|tool_call>call:write_journal{entry:\"unterminated}<|tool_call|>").isEmpty())
        assertEquals("no_such_tool", ToolCallTextParser.parseAll("call:no_such_tool{}")[0].tool)
    }
}
