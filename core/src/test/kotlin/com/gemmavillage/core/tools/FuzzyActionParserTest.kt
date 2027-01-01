package com.gemmavillage.core.tools

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.turn.ModelTurnReply
import com.gemmavillage.core.turn.PersistentTestSession
import com.gemmavillage.core.turn.TurnLoop
import com.gemmavillage.core.turn.TurnOutcome
import com.gemmavillage.core.turn.TurnPolicy
import com.gemmavillage.core.turn.TurnSpec
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzyActionParserTest {
    private fun world(seed: Long = 7L): WorldState = WorldGenerator.create("test_village", WorldKind.TEST, seed, body = BodyRuleConfig(restRefusalAboveEnergy = 100))

    private fun looked(state: WorldState = world()): WorldState = state

    private fun settings() = ModelRunSettings(thinkingBudgetTokens = 512, actionMaxOutputTokens = 1024, journalMaxOutputTokens = 1280)

    private fun spec(state: WorldState, kind: TurnKind = TurnKind.ACTION): TurnSpec = TurnSpec(
        turnId = "t_fuzzy_s${state.slot}_${kind.name.lowercase()}_${state.resident.replyCount}",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    private fun runFuzzy(
        state: WorldState,
        session: PersistentTestSession,
        kind: TurnKind = TurnKind.ACTION,
        journal: List<com.gemmavillage.core.world.JournalEntry> = emptyList(),
        history: List<com.gemmavillage.core.prompt.PromptHistoryEntry> = emptyList(),
    ): TurnOutcome = TurnLoop().run(
        state,
        spec(state, kind),
        journal,
        history,
        session,
        settings(),
        actionFormat = ResidentActionFormat.FUZZY_TEXT,
    )

    private fun textReply(text: String, thought: String? = null): ModelTurnReply = ModelTurnReply(
        calls = emptyList(),
        text = text,
        thought = thought,
        finishReason = "STOP",
        rawText = text,
        thinkingTokens = if (thought == null) 0 else 20,
        outputTokens = 8,
    )

    private fun parse(text: String, state: WorldState = looked(), kind: TurnKind = TurnKind.ACTION): FuzzyParseResult =
        FuzzyActionParser.parse(text, state, kind)

    @Test
    fun synonymTableCoversEveryVerbWithCommonAlternatives() {
        val table = FuzzyActionParser.SYNONYMS
        assertTrue("Synonym table is reported and non-empty", table.size > 20)
        assertTrue("Every synonym maps to a real v1 verb", table.all { (_, verb) -> verb in V1Tools.NAMES })
        val mapping = table.toList()
        for ((phrase, verb) in listOf(
            "grab" to "take",
            "pick up" to "take",
            "walk to" to "walk_to",
            "head to" to "walk_to",
            "eat" to "eat",
            "take a bite" to "eat",
            "rest" to "rest",
            "go to sleep" to "sleep",
            "do nothing" to "do_nothing",
            "write journal" to "write_journal",
        )) {
            assertTrue("Synonym table must contain '$phrase' -> $verb", mapping.contains(phrase to verb))
        }
        assertTrue("No synonym maps to the removed nap verb", mapping.none { (_, verb) -> verb == "nap" })
        assertFalse("Nap phrases are not mapped to sleep", mapping.any { (phrase, _) -> phrase.contains("nap") })
        val removedBody = "check_" + "body"
        val removedPack = "check_" + "pack"
        assertTrue("No synonym maps to a removed check verb", mapping.none { (_, verb) -> verb == removedBody || verb == removedPack })

        val state = looked()
        val checkWord = "check"
        for (reply in listOf("I $checkWord body.", "I $checkWord my body.", "I $checkWord my pack.", "I look in my pack.", "I $checkWord pack.")) {
            val removed = parse(reply, state)
            assertNull("Removed check wording must not parse: $reply (${removed.reason})", removed.action)
        }
        val cases = listOf(
            "I walk to the shelter." to "walk_to",
            "I head to the shelter." to "walk_to",
            "I grab 2 berries from the berry bush." to "take",
            "I pick up the loose stone." to "take",
            "I eat a berry." to "eat",
            "I take a bite of berries." to "eat",
            "I rest." to "rest",
            "I take a rest." to "rest",
            "I go to sleep." to "sleep",
            "I do nothing." to "do_nothing",
            "I stay still." to "do_nothing",
        )
        for ((reply, verb) in cases) {
            val result = parse(reply, state)
            assertNotNull("Expected '$verb' from \"$reply\": ${result.reason}", result.action)
            assertEquals(reply, verb, result.action!!.tool)
            assertEquals("High confidence for \"$reply\"", 1.0, result.confidence, 0.0001)
            assertFalse(result.lowConfidence)
        }
    }

    @Test
    fun targetsResolveToKnownThingsShelterAndCarriedItems() {
        val state = looked()
        assertEquals("shelter", parse("I walk to the shelter.", state).action!!.arguments["target"])
        assertEquals("bush", parse("I walk to the berry bush.", state).action!!.arguments["target"])
        assertEquals("bush", parse("I walk to berry_bush_2.", state).action!!.arguments["target"])
        assertEquals("loose stone", parse("I take from the loose stone.", state).action!!.arguments["target"])
        assertEquals("fiber plant", parse("I take 2 fiber from the fiber plant.", state).action!!.arguments["target"])
        assertEquals("fallen stick", parse("I grab two pieces of wood.", state).action!!.arguments["target"])
        assertEquals("bush", parse("I take 2 berries from berry bush 2.", state).action!!.arguments["target"])
        assertEquals("berries", parse("I eat the berries.", state).action!!.arguments["item"])
        assertEquals("fallen_stick", parse("I eat the wood.", state).action!!.arguments["item"])

        // Unknown place or missing target is low confidence, never an invented target.
        val moon = parse("I walk to the moon.", state)
        assertNull(moon.action)
        assertEquals(0.35, moon.confidence, 0.0001)
        assertTrue(moon.reason.contains("no known place"))
        val takeNothing = parse("I take.", state)
        assertNull(takeNothing.action)
        assertEquals(0.35, takeNothing.confidence, 0.0001)
        val eatNothing = parse("I eat.", state)
        assertNull(eatNothing.action)
        assertEquals(0.35, eatNothing.confidence, 0.0001)
    }

    @Test
    fun countsComeFromDigitsAndNumberWordsAndIgnoreNodeIndexes() {
        val state = looked()
        assertEquals("3", parse("I take 3 berries from the berry bush.", state).action!!.arguments["count"])
        assertEquals("2", parse("I grab two pieces of wood.", state).action!!.arguments["count"])
        val indexed = parse("I take 2 berries from berry bush 2.", state)
        assertEquals("2", indexed.action!!.arguments["count"])
        assertEquals("bush", indexed.action!!.arguments["target"])
        assertEquals("1", parse("I take one stone.", state).action!!.arguments["count"])
        val noCount = parse("I take a berry.", state)
        assertNull("No stated count leaves the default", noCount.action!!.arguments["count"])
        assertEquals("0", parse("I take 0 berries.", state).action!!.arguments["count"])
        val indexedOnly = parse("I take berries from berry bush 2.", state)
        assertNull("A node index is not a count", indexedOnly.action!!.arguments["count"])
        assertEquals("bush", indexedOnly.action!!.arguments["target"])
    }

    @Test
    fun multiActionRepliesUseTheFirstRecognizedVerbAndKeepTheWholeReply() {
        val state = looked()
        val restFirst = parse("I rest and then I take 2 berries from the berry bush.", state)
        assertEquals("rest", restFirst.action!!.tool)
        assertEquals(emptyMap<String, String?>(), restFirst.action!!.arguments)
        assertTrue(restFirst.reason.contains("rest"))

        val examineFirst = parse("I look at the berry bush, then grab 2 berries.", state)
        assertEquals("examine", examineFirst.action!!.tool)
        val removedThenTake = parse("I check " + "my pack, then grab 2 berries.", state)
        assertEquals("Removed check wording is skipped in favor of the next recognized verb", "take", removedThenTake.action!!.tool)

        val session = PersistentTestSession()
        val whole = "I rest and then I take 2 berries from the berry bush. The light is soft today."
        session.enqueue(textReply(whole, thought = "I choose rest first."))
        val outcome = runFuzzy(state, session)
        assertFalse(outcome.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals("Only the first verb acts", "rest", outcome.action!!.tool)
        assertEquals("Whole reply stays verbatim", whole, outcome.rawOutput)
        assertEquals(whole, outcome.modelText)
        assertEquals(whole, session.replies.single().text)
        assertTrue(outcome.attempts.single().fuzzyParse.contains("parsedAction=rest"))
        assertTrue(outcome.attempts.single().fuzzyParse.contains("confidence=1.00"))
    }

    @Test
    fun noVerbOrLowConfidenceGivesNothingHappensAndCountsLikeARefusalForTime() {
        var state = world()
        val session = PersistentTestSession()
        val prose = "The morning is quiet and I feel calm."

        // First low-confidence/no-verb reply: descriptive "Nothing happens.", free, no energy cost.
        session.enqueue(textReply(prose))
        val first = runFuzzy(state, session)
        assertFalse(first.failed)
        assertTrue("Counts as a completed reply", first.consumedSlot)
        assertEquals(TurnPolicy.END_CALL_REFUSED, first.endReason)
        assertEquals(0, first.timeAdvancedMinutes)
        assertEquals(state.slot, first.state.slot)
        assertEquals("Nothing happens.", first.state.resident.pendingResult)
        assertEquals(1, first.state.resident.consecutiveRefusals)
        assertEquals(state.resident.energy, first.state.resident.energy)
        assertEquals("Nothing happens.", first.callResult!!.resultText)
        assertNull(first.action)
        assertEquals(1, first.attempts.size)
        assertTrue("Whole reply is saved", first.attempts.single().rawOutput.contains(prose))
        assertTrue(first.attempts.single().fuzzyParse.contains("confidence=0.00"))
        assertTrue(first.attempts.single().fuzzyParse.contains("no recognized verb"))
        assertFalse("Never a clarification question", first.state.resident.pendingResult.contains("?"))
        state = first.state

        // Second consecutive low-confidence reply: advances 15 minutes, still no effort energy cost.
        session.enqueue(textReply("I wear a hat."))
        val second = runFuzzy(state, session)
        assertFalse(second.failed)
        assertEquals(TurnPolicy.END_CALL_REFUSED, second.endReason)
        assertEquals(15, second.timeAdvancedMinutes)
        assertEquals(state.slot + 1, second.state.slot)
        assertEquals("Nothing happens.", second.state.resident.pendingResult)
        assertEquals(2, second.state.resident.consecutiveRefusals)
        assertEquals("No effort energy cost on slot 0 -> 1", state.resident.energy, second.state.resident.energy)
        state = second.state

        // A recognized verb with no known target is low confidence and charged too.
        session.enqueue(textReply("I walk to the moon."))
        val third = runFuzzy(state, session)
        assertEquals(TurnPolicy.END_CALL_REFUSED, third.endReason)
        assertEquals(15, third.timeAdvancedMinutes)
        assertEquals("Nothing happens.", third.state.resident.pendingResult)
        assertTrue(third.attempts.single().fuzzyParse.contains("confidence=0.35"))
        assertTrue(third.attempts.single().fuzzyParse.contains("no known place"))
        state = third.state

        // A valid fuzzy reply applies, resets the refusal streak, and is parsed.
        session.enqueue(textReply("I rest.", thought = "Time to sit."))
        val rest = runFuzzy(state, session)
        assertFalse(rest.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, rest.endReason)
        assertEquals("rest", rest.action!!.tool)
        assertEquals(15, rest.timeAdvancedMinutes)
        assertEquals(0, rest.state.resident.consecutiveRefusals)
        assertTrue(rest.state.resident.pendingResult.startsWith("You rest a while."))

        // Phase 2B: writing in the journal is a normal action on action turns too.
        session.enqueue(textReply("I write in my journal."))
        val afterRest = runFuzzy(rest.state, session)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, afterRest.endReason)
        assertEquals("write_journal", afterRest.action!!.tool)
        assertEquals("The journal entry is written.", afterRest.state.resident.pendingResult)
        assertEquals(15, afterRest.timeAdvancedMinutes)
        assertEquals(0, afterRest.state.resident.consecutiveRefusals)
        assertEquals(1, afterRest.attempts.size)
    }

    @Test
    fun journalTurnUsesTheWholeReplyTextAsTheJournalEntry() {
        val base = world()
        val state = base.copy(
            resident = base.resident.copy(
                pendingCompression = true,
                awakeTurnsSinceCompression = 24,
                conversationSeeded = true,
            ),
        )
        val entry = "Today I gathered berries and rested. The rain was cold on my skin."
        val session = PersistentTestSession()
        session.enqueue(textReply(entry, thought = "I choose what to remember."))
        val outcome = runFuzzy(state, session, kind = TurnKind.JOURNAL)
        assertFalse(outcome.failed)
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, outcome.endReason)
        assertEquals("compression", outcome.conversationMode)
        assertNotNull(outcome.journalEntry)
        assertEquals("Whole reply is the journal entry", entry, outcome.journalEntry!!.text)
        assertEquals(entry, outcome.rawOutput)
        assertFalse(outcome.state.resident.pendingCompression)
        assertFalse("Journal resets the conversation window", outcome.state.resident.conversationSeeded)
        assertEquals(15, outcome.timeAdvancedMinutes)
        val frame = session.frames.single()
        assertEquals(FrameKind.COMPRESSION, frame.kind)
        assertTrue(frame.text.endsWith("Write what happened, what you noticed, and what you want to do next."))
        assertFalse("No tool language in fuzzy journal frame", frame.text.lowercase().contains("tool"))
        assertTrue(outcome.attempts.single().fuzzyParse.isBlank())

        // Blank plain-text replies retry once, then save an empty entry and proceed.
        val blankSession = PersistentTestSession()
        repeat(3) { blankSession.enqueue(textReply("   ")) }
        val blank = runFuzzy(state, blankSession, kind = TurnKind.JOURNAL)
        assertFalse(blank.failed)
        assertTrue(blank.consumedSlot)
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, blank.endReason)
        assertNotNull(blank.journalEntry)
        assertEquals("", blank.journalEntry!!.text)
        assertEquals(2, blank.attempts.size)
        assertEquals(1, blankSession.retryCount)
        assertEquals(15, blank.timeAdvancedMinutes)
        assertFalse(blank.state.resident.pendingCompression)
        assertEquals(0, blank.state.resident.awakeTurnsSinceCompression)
    }

    @Test
    fun fuzzySeedFrameUsesPlainWordsNoSchemasNoToolLanguageAndNoToolCalls() {
        val state = world()
        val session = PersistentTestSession()
        session.enqueue(textReply("I rest, then look at the berry bush."))
        val outcome = runFuzzy(state, session)
        assertFalse(outcome.failed)
        val frame = session.frames.single()
        assertEquals(FrameKind.SEED, frame.kind)
        val lower = frame.text.lowercase()
        for (forbidden in listOf("tool", "function", "json", "schema", "choose a tool")) {
            assertFalse("Fuzzy frame must not contain \"$forbidden\": ${frame.text}", lower.contains(forbidden))
        }
        assertTrue(frame.text.contains("How you act"))
        assertTrue(frame.text.contains("examine, walk, take, eat, combine, place, put in ground, rest, sleep, do nothing, write journal"))
        assertFalse("Nap is absent from the fuzzy verb list", frame.text.contains("nap"))
        assertFalse("Removed check verbs are absent from the fuzzy verb list", frame.text.contains("check " + "body") || frame.text.contains("check " + "pack"))
        assertTrue(frame.text.contains("On a journal turn, your whole reply is your journal entry, in plain words."))
        assertEquals(frame.text, outcome.promptSentText)
        // Native frame is still the tool-call frame.
        val nativeFrame = ResidentPromptsAccess.seed(state)
        assertTrue(nativeFrame.endsWith("Choose a tool to use."))
        assertFalse(nativeFrame.contains("HOW YOU ACT"))
    }

    private object ResidentPromptsAccess {
        fun seed(state: WorldState): String =
            com.gemmavillage.core.prompt.ResidentPrompts.buildSeedFrame(state, emptyList()).text
    }
}
