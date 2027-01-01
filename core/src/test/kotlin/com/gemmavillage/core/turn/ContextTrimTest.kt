package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.EnvironmentUpdate
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.SleepKind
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
import org.junit.Assert.assertTrue
import org.junit.Test

/** Context trim batch: perception delta, replay trim, and the 70% token guard. TEST worlds only. */
class ContextTrimTest {
    private fun base(): WorldState =
        WorldGenerator.create("test_world", WorldKind.TEST, 7L).withNearbyBush()

    private fun settings() = ModelRunSettings(
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
    )

    private fun spec(state: WorldState, kind: TurnKind, index: Int): TurnSpec = TurnSpec(
        turnId = "t_context_trim_${kind.name.lowercase()}_${state.slot}_$index",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    @Test
    fun perceptionDeltaSendsFullAfterSeedAndWalkThenChangesOnlyAndResultOnlyAfterInfoOrRefusal() {
        val state = base()
        val seed = ResidentPrompts.buildSeedFrame(state, emptyList())
        assertTrue("Seed sends full perception", seed.text.contains("\n\nPerception\n- You are in the small hole in the rocks, dry."))
        assertTrue(seed.layerTokens.containsKey("perception"))

        val known = WorldRules.ambientPerceptionLines(state)
        val quiet = state.copy(
            resident = state.resident.copy(
                conversationSeeded = true,
                pendingResult = "You rest a while.",
                lastPerception = known,
            ),
        )
        val quietUpdate = ResidentPrompts.buildEnvironmentUpdate(quiet)
        assertEquals("Unchanged scene appends no perception", "Result\nYou rest a while.", quietUpdate.text)
        assertFalse(quietUpdate.layerTokens.containsKey("perception"))
        assertTrue(quietUpdate.perceptionLines.isEmpty())
        assertFalse(quietUpdate.perceptionFull)

        // A changed scene sends only the changed line(s), not the repeated place line.
        val changedSlot = (1L until WorldClock.TURNS_PER_DAY * 10).first { s ->
            WorldRules.ambientPerceptionLines(state.copy(slot = s)).any { it !in known }
        }
        val changed = quiet.copy(slot = changedSlot)
        val changedLines = WorldRules.ambientPerceptionLines(changed).filter { it !in known }
        assertTrue(changedLines.isNotEmpty())
        val changedUpdate = ResidentPrompts.buildEnvironmentUpdate(changed)
        assertTrue(changedUpdate.layerTokens.containsKey("perception"))
        assertTrue(changedUpdate.perceptionLines == changedLines)
        assertFalse(changedUpdate.perceptionFull)
        assertFalse("Unchanged place line is not repeated", changedUpdate.text.contains("You are in the small hole in the rocks, dry"))
        for (line in changedLines) {
            assertTrue("Changed line is sent: $line", changedUpdate.text.contains(line))
        }

        // After a walk or place change the next update is the full scene again.
        val dirty = quiet.copy(resident = quiet.resident.copy(perceptionDirty = true))
        val dirtyUpdate = ResidentPrompts.buildEnvironmentUpdate(dirty)
        assertTrue(dirtyUpdate.perceptionFull)
        assertEquals(known, dirtyUpdate.perceptionLines)
        assertTrue(dirtyUpdate.text.contains("Perception\n- You are in the small hole in the rocks, dry."))

        // A refusal or information round sends the result only, even if the scene changed.
        val resultOnly = changed.copy(resident = changed.resident.copy(resultOnlyNextUpdate = true))
        val resultOnlyUpdate = ResidentPrompts.buildEnvironmentUpdate(resultOnly)
        assertFalse(resultOnlyUpdate.layerTokens.containsKey("perception"))
        assertTrue(resultOnlyUpdate.perceptionLines.isEmpty())
        assertFalse(resultOnlyUpdate.text.contains("Perception"))
    }

    @Test
    fun turnLoopMarksWalkDirtyAndInfoOrRefusalResultOnly() {
        val walkStart = base().copy(
            resident = base().resident.copy(x = base().homeX + 2, y = base().homeY, energy = 100),
        )
        val walkSession = PersistentTestSession()
        walkSession.enqueue(ActionCall("walk_to", mapOf("target" to "the shelter")), thought = "I walk to the shelter.")
        val walked = TurnLoop().run(
            walkStart,
            spec(walkStart, TurnKind.ACTION, 1),
            emptyList(),
            emptyList(),
            walkSession,
            settings(),
        )
        assertFalse(walked.failed)
        assertTrue("Walk was applied", walked.action?.tool == "walk_to" && walked.callResult?.applied == true)
        assertTrue("Walk marks perception dirty for the next update", walked.state.resident.perceptionDirty)
        assertFalse(walked.state.resident.resultOnlyNextUpdate)

        val fullUpdateSession = PersistentTestSession()
        fullUpdateSession.enqueue(ActionCall("do_nothing", emptyMap()), thought = "I stay still.")
        val afterWalk = TurnLoop().run(
            walked.state,
            spec(walked.state, TurnKind.ACTION, 2),
            emptyList(),
            emptyList(),
            fullUpdateSession,
            settings(),
        )
        assertFalse(afterWalk.failed)
        val updateText = fullUpdateSession.lastUpdateText()
        assertTrue("Update after walk sends full perception", updateText.contains("\n\nPerception\n- You are in the small hole in the rocks, dry."))
        assertFalse("Dirty flag clears after full perception is sent", afterWalk.state.resident.perceptionDirty)

        val infoState = base().copy(resident = base().resident.copy(conversationSeeded = true))
        val infoSession = PersistentTestSession()
        infoSession.enqueue(ActionCall("examine", mapOf("target" to "bush")), thought = "I examine the berry bush.")
        val info = TurnLoop().run(
            infoState,
            spec(infoState, TurnKind.ACTION, 3),
            emptyList(),
            emptyList(),
            infoSession,
            settings(),
        )
        assertFalse(info.failed)
        assertTrue("Info round sets result-only next update", info.state.resident.resultOnlyNextUpdate)
        val afterInfo = PersistentTestSession()
        afterInfo.enqueue(ActionCall("do_nothing", emptyMap()), thought = "I stay still.")
        TurnLoop().run(
            info.state,
            spec(info.state, TurnKind.ACTION, 4),
            emptyList(),
            emptyList(),
            afterInfo,
            settings(),
        )
        assertFalse("Info round sends result only, no perception", afterInfo.lastUpdateText().contains("Perception"))

        val refusalState = base().copy(resident = base().resident.copy(conversationSeeded = true))
        val refusalSession = PersistentTestSession()
        refusalSession.enqueue(ActionCall("walk_to", mapOf("target" to "moon")), thought = "I walk to the moon.")
        val refusal = TurnLoop().run(
            refusalState,
            spec(refusalState, TurnKind.ACTION, 5),
            emptyList(),
            emptyList(),
            refusalSession,
            settings(),
        )
        assertFalse(refusal.failed)
        assertEquals(TurnPolicy.END_CALL_REFUSED, refusal.endReason)
        assertTrue("Refusal sets result-only next update", refusal.state.resident.resultOnlyNextUpdate)
        val afterRefusal = PersistentTestSession()
        afterRefusal.enqueue(ActionCall("do_nothing", emptyMap()), thought = "I stay still.")
        TurnLoop().run(
            refusal.state,
            spec(refusal.state, TurnKind.ACTION, 6),
            emptyList(),
            emptyList(),
            afterRefusal,
            settings(),
        )
        assertFalse("Refusal round sends result only, no perception", afterRefusal.lastUpdateText().contains("Perception"))
    }

    @Test
    fun replayTrimStripsIdentityAndSystemEchoesFromSavedThoughts() {
        val transcript = ConversationTranscript()
        transcript.openWindow("Your name is Tessa.")
        transcript.prepareTrigger("You are awake.")
        transcript.commit(
            replyText = "",
            thought = "You are Tessa.\nYour name is Tessa.\nI want to take the berries.\nPerception\nHow things work\nTime passes because you act.",
            calls = listOf(ActionCall("take", mapOf("target" to "berry bush", "count" to "2"))),
        )
        val saved = transcript.savedMessages().last()
        assertTrue("Saved model messages carry no thought channel", saved.channels.isEmpty())
        assertEquals("Saved model tool call stays", listOf(ActionCall("take", mapOf("target" to "berry bush", "count" to "2"))), saved.toolCalls)

        transcript.prepareUpdate("Result\nYou stay still.")
        transcript.commit(replyText = "", thought = "You are Tessa.\nYou're Tessa.\nYour name is Tessa.", calls = listOf(ActionCall("do_nothing", emptyMap())))
        val echoOnly = transcript.savedMessages().last()
        assertTrue("Saved model messages never carry thought, echo or not", echoOnly.channels.isEmpty())

        assertEquals(
            "Inline identity echo is removed, real thought stays",
            "I check the bush first. Then I rest.",
            ReplayTrim.trimThought("I check the bush first. You are Tessa. Then I rest."),
        )
        assertEquals(
            "Normal reasoning is untouched",
            "I want to check the berry bush.",
            ReplayTrim.trimThought("I want to check the berry bush."),
        )

        // Observer log and attempt records keep the full thought unchanged while replay is stripped.
        val loopSession = PersistentTestSession()
        loopSession.enqueue(ActionCall("do_nothing", emptyMap()), thought = "I want to check the berry bush.")
        val outcome = TurnLoop().run(base(), spec(base(), TurnKind.ACTION, 9), emptyList(), emptyList(), loopSession, settings())
        assertEquals("Observer outcome keeps full thought", "I want to check the berry bush.", outcome.thought)
        assertEquals("Attempt record keeps full thought", "I want to check the berry bush.", outcome.attempts.first().thought)
    }

    @Test
    fun tokenGuardReplacesFixed24ReplyCompressionAndKeepsBeforeSleepJournalOnly() {
        val state = base().copy(
            resident = base().resident.copy(
                conversationSeeded = true,
                awakeTurnsSinceCompression = 24,
                contextSeedTokens = 100,
                contextUpdateTokens = 100,
                contextReplyTokens = 100,
            ),
        )
        assertEquals("24 awake turns alone no longer trigger compression", TurnKind.ACTION, WorldRules.turnKindDue(state))
        val beforeSleep = state.copy(resident = state.resident.copy(pendingSleep = SleepKind.LONG_REST))
        assertEquals("Before-sleep journal is kept", TurnKind.JOURNAL, WorldRules.turnKindDue(beforeSleep))

        val contextTokens = 8192
        val maxOut = 1024
        val limit = WorldRules.contextGuardLimit(contextTokens, maxOut)
        assertEquals("70% guard of 8192 is 5734", 5734, limit)
        assertEquals("Guard also fits the output reserve at minimum context", 1024, WorldRules.contextGuardLimit(2048, 1024))

        val under = state.copy(resident = state.resident.copy(contextSeedTokens = 5000, contextUpdateTokens = 0, contextReplyTokens = 0))
        assertEquals(TurnKind.ACTION, WorldRules.turnKindDue(under, contextTokens, maxOut, nextUpdateTokens = 700))
        val over = state.copy(resident = state.resident.copy(contextSeedTokens = 5600, contextUpdateTokens = 0, contextReplyTokens = 0))
        assertEquals(TurnKind.JOURNAL, WorldRules.turnKindDue(over, contextTokens, maxOut, nextUpdateTokens = 200))
    }

    @Test
    fun refusalLoopThirtyRoundsTriggersGuardBeforeLimitAndNeverOverflows() {
        val session = PersistentTestSession()
        val settings = settings()
        val maxOut = settings.maxOutputTokens(false)
        val guardLimit = WorldRules.contextGuardLimit(settings.contextTokens, maxOut)
        var state = base()
        var journals: List<JournalEntry> = emptyList()
        var guardRounds = 0
        val journalRounds = ArrayList<Int>()
        val seedRounds = ArrayList<Int>()
        var journalEntries = 0
        var resetAfterJournal = false
        var sawJournal = false
        var sawSeedAfterJournal = false

        repeat(30) { round ->
            val nextUpdateTokens = if (state.resident.conversationSeeded && !state.resident.asleep) {
                ResidentPrompts.buildEnvironmentUpdate(state, ResidentUpdateVoice.SECOND_PERSON).totalTokens
            } else {
                0
            }
            val kind = WorldRules.turnKindDue(
                state = state,
                contextTokens = settings.contextTokens,
                maxOutputTokens = maxOut,
                nextUpdateTokens = nextUpdateTokens,
            )
            if (kind == TurnKind.JOURNAL) {
                guardRounds += 1
                journalRounds += round + 1
                assertTrue(
                    "Guard starts at the 70% threshold, not after overflow",
                    WorldRules.contextUsedTokens(state) + nextUpdateTokens >= guardLimit,
                )
                assertTrue(
                    "Guard starts before the context budget is exceeded",
                    WorldRules.contextUsedTokens(state) + maxOut <= settings.contextTokens,
                )
                session.enqueue(
                    ModelTurnReply(
                        calls = emptyList(),
                        text = "I kept trying to walk to the moon, and the place was not known to me.",
                        thought = "I write down what I tried and what I remember.",
                        finishReason = "STOP",
                        rawText = "I kept trying to walk to the moon, and the place was not known to me.",
                        thinkingTokens = 80,
                        outputTokens = 30,
                    ),
                )
            } else {
                session.enqueue(
                    ModelTurnReply(
                        calls = listOf(ActionCall("walk_to", mapOf("target" to "moon"))),
                        text = "I walk to the moon.",
                        thought = "I choose to walk to the moon again. I keep the same plan in mind and try the same path once more. ".repeat(3),
                        finishReason = "STOP",
                        rawText = "I walk to the moon.",
                        thinkingTokens = 220,
                        outputTokens = 30,
                    ),
                )
            }
            val outcome = TurnLoop().run(
                state,
                spec(state, kind, round),
                journals,
                emptyList(),
                session,
                settings,
                actionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
                updateVoice = ResidentUpdateVoice.SECOND_PERSON,
            )
            assertFalse(
                "round ${round + 1} ($kind) must not fail: ${outcome.noActionReason} ${outcome.warnings}",
                outcome.failed,
            )
            assertFalse(
                "Round is never refused for exceeding the context budget",
                outcome.endReason == TurnPolicy.END_CONTEXT_BUDGET,
            )
            if (kind == TurnKind.JOURNAL) {
                assertNotNull("Guard journal entry is saved", outcome.journalEntry)
                journals = journals + outcome.journalEntry!!
                journalEntries += 1
                assertFalse("Journal resets the conversation", outcome.state.resident.conversationSeeded)
                assertEquals(0, outcome.contextTotalTokens)
                resetAfterJournal = true
                sawJournal = true
            } else {
                if (outcome.conversationMode == "seed") seedRounds += round + 1
                if (outcome.conversationMode == "seed" && sawJournal) sawSeedAfterJournal = true
            }
            state = outcome.state
            assertTrue(
                "Estimated conversation never exceeds the context budget at round ${round + 1}",
                outcome.contextTotalTokens + maxOut <= settings.contextTokens,
            )
        }

        assertTrue("Token guard triggered inside 30 refusal rounds", guardRounds >= 1)
        assertTrue("Recent actions were saved in a journal before reset", journalEntries >= 1)
        assertTrue("Conversation reset after the guard journal", resetAfterJournal)
        assertTrue(
            "A fresh seed opened after the journal (journal rounds=$journalRounds seed rounds=$seedRounds)",
            sawSeedAfterJournal,
        )
        assertTrue("Thirty refusal rounds completed without overflow", session.replies.size >= 30)
    }

    @Test
    fun promptOverBudgetIsNeverSentAndDoesNotAdvanceState() {
        val state = base().copy(
            resident = base().resident.copy(
                conversationSeeded = true,
                contextSeedTokens = 8000,
                pendingResult = "You stay still.",
                lastPerception = WorldRules.ambientPerceptionLines(base()),
            ),
        )
        val session = PersistentTestSession()
        val outcome = TurnLoop().run(
            state,
            spec(state, TurnKind.ACTION, 0),
            emptyList(),
            emptyList(),
            session,
            settings(),
        )
        assertTrue("Over-budget prompt fails without sending", outcome.failed)
        assertEquals(TurnPolicy.END_CONTEXT_BUDGET, outcome.endReason)
        assertEquals("No model call is made", 0, session.sendCount)
        assertEquals("No model call is made", 0, session.startCount)
        assertEquals("State is unchanged", state, outcome.state)
        assertEquals("No in-world time advances", 0, outcome.timeAdvancedMinutes)
        assertFalse(outcome.consumedSlot)
        assertTrue(outcome.warnings.any { it.contains("exceeds context") })
    }
}
