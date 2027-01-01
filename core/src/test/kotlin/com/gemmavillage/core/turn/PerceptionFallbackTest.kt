package com.gemmavillage.core.turn

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.FuzzyActionParser
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.NodeKind
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResourceNode
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.withNearbyBush
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Perception id regression, native plain-text fallback, retry prompt, and post-compression seed. */
class PerceptionFallbackTest {
    private fun world(seed: Long = 7L): WorldState =
        WorldGenerator.create("test_village", WorldKind.TEST, seed, body = BodyRuleConfig(restRefusalAboveEnergy = 100))

    private fun settings() = ModelRunSettings(
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
    )

    private fun spec(state: WorldState, kind: TurnKind = TurnKind.ACTION, index: Int = 0): TurnSpec = TurnSpec(
        turnId = "t_fb_s${state.slot}_${kind.name.lowercase()}_${state.resident.replyCount}_$index",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    private fun textReply(text: String): ModelTurnReply = ModelTurnReply(
        calls = emptyList(),
        text = text,
        finishReason = "STOP",
        rawText = text,
        thinkingTokens = 0,
        outputTokens = 8,
    )

    @Test
    fun perceptionOutputNeverShowsInternalIds() {
        val base = world().withNearbyBush()
        val stone = ResourceNode(
            "loose_stone_4",
            NodeKind.LOOSE_STONE,
            base.resident.x + 5,
            base.resident.y,
            5,
        )
        val state = base.copy(nodes = base.nodes + stone)
        val ambient = WorldRules.ambientPerceptionLines(state).joinToString("\n")
        val look = WorldRules.describeLookAround(state)
        val seed = ResidentPrompts.buildSeedFrame(state, emptyList()).text
        val summary = ResidentPrompts.perceptionSummary(state)
        val updateState = state.copy(resident = state.resident.copy(pendingResult = "", pendingAlerts = emptyList()))
        val update = ResidentPrompts.buildEnvironmentUpdate(updateState).text
        val idPattern = Regex("(?<![a-z0-9_])[a-z][a-z0-9]*_[a-z0-9_]+(?![a-z0-9_])")

        for ((label, text) in listOf(
            "ambient" to ambient,
            "look" to look,
            "seed" to seed,
            "summary" to summary,
            "update" to update,
        )) {
            assertFalse("$label shows loose_stone_4: $text", text.contains("loose_stone_4"))
            val hit = idPattern.find(text)?.value
            assertNull("$label must not show internal ids, found '$hit': $text", hit)
        }
        val expected = "loose stone east, a short distance away"
        assertTrue("Ambient uses plain name and distance band: $ambient", ambient.contains("A $expected."))
        assertTrue("Look uses plain name and distance band: $look", look.contains("A $expected."))
        assertTrue("Seed perception uses plain name and distance band: $seed", seed.contains("A $expected."))
        assertTrue("Observer summary uses plain name and distance band: $summary", summary.contains(expected))
        assertTrue("Update perception uses plain name and distance band: $update", update.contains("A $expected."))
    }

    @Test
    fun nativeNoToolCallParsesPlainActionTextWithStrictTargets() {
        val state = world().withNearbyBush()
        val session = PersistentTestSession()
        session.enqueue(textReply("I take 2 berries from the berry bush."))
        val outcome = TurnLoop().run(
            state,
            spec(state),
            emptyList(),
            emptyList(),
            session,
            settings(),
            actionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
        )
        assertFalse("Plain action text succeeds without a native tool call", outcome.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertNotNull("Fuzzy fallback produced the action", outcome.action)
        assertEquals("take", outcome.action!!.tool)
        assertEquals("2", outcome.action!!.arguments["count"])
        assertEquals(1, outcome.attempts.size)
        assertTrue(outcome.attempts.single().fuzzyParse.contains("parsedAction=take"))
        assertTrue(outcome.state.resident.pendingResult.startsWith("You take from the"))

        // Strict targets reject narrative that only mentions a thing later and unknown/absent things.
        val narrative = FuzzyActionParser.parse(
            "I take a deep breath and look at the berry bush.",
            state,
            TurnKind.ACTION,
            strictTargets = true,
        )
        assertNull("Narrative mention is not a target", narrative.action)
        assertEquals(0.35, narrative.confidence, 0.0001)
        assertTrue(narrative.reason.contains("does not directly follow"))
        assertNull(
            "Action buried in narrative does not parse strictly",
            FuzzyActionParser.parse("I think I should rest.", state, TurnKind.ACTION, strictTargets = true).action,
        )
        val empty = state.copy(nodes = emptyList())
        val absent = FuzzyActionParser.parse(
            "I take 2 berries from the berry bush.",
            empty,
            TurnKind.ACTION,
            strictTargets = true,
        )
        assertNull("Absent target is rejected", absent.action)
        assertTrue(absent.reason.contains("strict target rejected"))
    }

    @Test
    fun nativeRetryPromptEndsWithChooseToolLine() {
        val base = world()
        val session = PersistentTestSession()
        session.enqueue(ActionCall("do_nothing", emptyMap()))
        val seeded = TurnLoop().run(base, spec(base), emptyList(), emptyList(), session, settings())
        assertFalse(seeded.failed)
        val prior = seeded.state
        session.enqueue(textReply("I hesitate."))
        session.enqueue(ActionCall("do_nothing", emptyMap()))
        val retried = TurnLoop().run(prior, spec(prior, index = 1), emptyList(), emptyList(), session, settings())
        assertFalse("Second attempt recovers with a native tool call", retried.failed)
        assertEquals(2, retried.attempts.size)
        assertEquals(TurnPolicy.END_NO_TOOL_CALL, retried.attempts[0].endReason)
        assertEquals("Choose a tool to use.", session.retryPrompts.single())
        val initialUpdate = session.updates.single().text
        assertFalse("Initial update does not repeat the order line", initialUpdate.contains("Choose a tool to use."))
        val retryText = ResidentPrompts.retryUpdateText(initialUpdate, ResidentPrompts.CALL_TOOL_LINE)
        assertTrue("Retry prompt ends with the tool-choice line", retryText.endsWith("Choose a tool to use."))
        assertTrue("Retry keeps the update text", retryText.startsWith(initialUpdate))

        val transcript = ConversationTranscript()
        transcript.prepareUpdate("Result\nYou stay still.")
        transcript.prepareRetry(ResidentPrompts.CALL_TOOL_LINE)
        val once = transcript.updatePending().orEmpty()
        assertTrue(once.endsWith("Choose a tool to use."))
        transcript.prepareRetry(ResidentPrompts.CALL_TOOL_LINE)
        val twice = transcript.updatePending().orEmpty()
        assertEquals("Retry line is appended once", once, twice)
        assertEquals(1, Regex("Choose a tool to use\\.").findAll(twice).count())
    }

    @Test
    fun identicalNarrativeRepeatDoesNotFailThreeRoundsOrPause() {
        val session = PersistentTestSession()
        var state = world()
        val loop = TurnLoop()
        repeat(3) { round ->
            session.enqueue(textReply("I do nothing."))
            val outcome = loop.run(
                state,
                spec(state, index = round),
                emptyList(),
                emptyList(),
                session,
                settings(),
                actionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
            )
            assertFalse("Repeated narrative round ${round + 1} must not fail", outcome.failed)
            assertEquals("do_nothing", outcome.action?.tool)
            assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
            state = outcome.state
        }
        assertEquals("No native retry loop was needed", 0, session.retryCount)
        assertTrue(state.resident.conversationSeeded)
    }

    @Test
    fun postCompressionSeedEndsWithToolChoiceLineNotJournalFrame() {
        val base = world().withNearbyBush()
        val state = base.copy(
            resident = base.resident.copy(
                pendingCompression = true,
                awakeTurnsSinceCompression = 24,
                conversationSeeded = true,
            ),
        )
        val session = PersistentTestSession()
        val entryText = "Today I gathered berries and rested."
        session.enqueue(textReply(entryText))
        val journal = TurnLoop().run(
            state,
            spec(state, TurnKind.JOURNAL),
            emptyList(),
            emptyList(),
            session,
            settings(),
        )
        assertFalse(journal.failed)
        assertTrue(journal.endReason == TurnPolicy.END_JOURNAL_WRITTEN)
        assertNotNull(journal.journalEntry)
        assertFalse(journal.state.resident.conversationSeeded)
        session.enqueue(ActionCall("do_nothing", emptyMap()))
        val next = TurnLoop().run(
            journal.state,
            spec(journal.state, TurnKind.ACTION, index = 1),
            listOf(journal.journalEntry!!),
            emptyList(),
            session,
            settings(),
        )
        assertFalse(next.failed)
        assertEquals("seed", next.conversationMode)
        val postSeed = session.frames.last { it.kind == FrameKind.SEED }
        val text = postSeed.text
        assertTrue("Post-compression seed carries the new entry", text.contains(entryText))
        assertTrue("Post-compression seed ends with the tool-choice line:\n$text", text.endsWith("Choose a tool to use."))
        assertFalse("Post-compression seed does not end as a journal frame:\n$text", text.endsWith("Write what happened, what you noticed, and what you want to do next."))
        assertFalse(text.contains("What happened, and what do you want to remember?"))
        assertFalse(text.contains("Since you last remembered"))
    }
}
