package com.gemmavillage.core.turn

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.BodyRuleConfig

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ConversationFrame
import com.gemmavillage.core.prompt.EnvironmentUpdate
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentActionFormat.FUZZY_TEXT
import com.gemmavillage.core.world.ResidentActionFormat.NATIVE_TOOL_CALLS
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.ResidentUpdateVoice.FIRST_PERSON
import com.gemmavillage.core.world.ResidentUpdateVoice.NAME_ADDRESSED
import com.gemmavillage.core.world.ResidentUpdateVoice.SECOND_PERSON
import com.gemmavillage.core.world.ResidentVoice
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.withNearbyBush
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Turn-loop integration for the round 10 update voice in both native and fuzzy modes. */
class ResidentVoiceTurnLoopTest {
    private data class StartRecord(val kind: FrameKind, val text: String, val triggerText: String)

    private class VoiceSession : ResidentModelSession {
        var reply: ModelTurnReply = ModelTurnReply(text = "", finishReason = "STOP", rawText = "")
        val starts = ArrayList<StartRecord>()
        val updates = ArrayList<EnvironmentUpdate>()

        override fun start(frame: ConversationFrame, options: RoundOptions): ModelTurnReply {
            starts += StartRecord(frame.kind, frame.text, frame.triggerText)
            return reply
        }

        override fun send(update: EnvironmentUpdate, options: RoundOptions): ModelTurnReply {
            updates += update
            return reply
        }

        override fun retry(options: RoundOptions): ModelTurnReply = reply
    }

    private fun state() = WorldGenerator.create("test_village", WorldKind.TEST, 7L, body = BodyRuleConfig(restRefusalAboveEnergy = 100))

    private fun settings() = ModelRunSettings(
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
    )

    private fun spec(state: WorldState, kind: TurnKind, n: Int): TurnSpec = TurnSpec(
        turnId = "t_voice_${kind.name.lowercase()}_${state.slot}_$n",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    private fun callReply(call: ActionCall, text: String = "calling ${call.tool}") = ModelTurnReply(
        calls = listOf(call),
        text = text,
        finishReason = "STOP",
        rawText = text,
    )

    private fun run(
        state: WorldState,
        kind: TurnKind,
        session: VoiceSession,
        format: ResidentActionFormat,
        voice: ResidentUpdateVoice,
        n: Int,
    ): TurnOutcome = TurnLoop().run(
        state,
        spec(state, kind, n),
        emptyList(),
        emptyList(),
        session,
        settings(),
        actionFormat = format,
        updateVoice = voice,
    )

    private fun expectedTrigger(voice: ResidentUpdateVoice): String = when (voice) {
        SECOND_PERSON -> "You are awake."
        NAME_ADDRESSED -> "Calla, you are awake."
        FIRST_PERSON -> "I am awake."
    }

    @Test
    fun triggerAndSeedFrameFollowVoiceInNativeAndFuzzyModes() {
        for (format in listOf(NATIVE_TOOL_CALLS, FUZZY_TEXT)) {
            val seedTexts = HashMap<ResidentUpdateVoice, String>()
            val firstUpdateTexts = HashMap<ResidentUpdateVoice, String>()
            for (voice in ResidentUpdateVoice.entries) {
                val session = VoiceSession()
                session.reply = callReply(ActionCall("examine", mapOf("target" to "bush")), "I examine the berry bush.")
                val firstReply = run(state().withNearbyBush(), TurnKind.ACTION, session, format, voice, 1)
                assertFalse(firstReply.failed)
                val trigger = expectedTrigger(voice)
                assertEquals("Outcome trigger ($format $voice)", trigger, firstReply.triggerText)
                val seed = session.starts.single()
                assertEquals("Frame trigger ($format $voice)", trigger, seed.triggerText)
                assertEquals(FrameKind.SEED, seed.kind)
                seedTexts[voice] = seed.text
                assertTrue("Awake seed carries ambient perception", seed.text.contains("\n\nPerception\n"))
                val bushLine = if (voice == FIRST_PERSON) "- I see a bush at my feet." else "- A bush at your feet."
                assertTrue(seed.text.contains(bushLine))
                when (voice) {
                    SECOND_PERSON -> {
                        assertTrue(seed.text.startsWith("Your name is Calla."))
                        assertTrue(seed.text.contains("- You are not in the middle of anything."))
                        assertTrue(seed.text.contains("- You are in the small hole in the rocks, dry."))
                    }
                    NAME_ADDRESSED -> {
                        assertTrue(seed.text.startsWith("Your name is Calla."))
                        assertEquals("Name-addressed seed equals second-person seed", seedTexts[SECOND_PERSON], seed.text)
                    }
                    FIRST_PERSON -> {
                        assertTrue(seed.text.startsWith("My name is Calla."))
                        assertTrue(seed.text.contains("- I am not in the middle of anything."))
                        assertTrue(seed.text.contains("- I am in the small hole in the rocks, dry."))
                        assertTrue(seed.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE))
                    }
                }

                // The first reply is an information round (examine): the next update carries
                // only the result, with no perception re-appended.
                assertEquals(true, firstReply.state.resident.conversationSeeded)
                session.reply = callReply(ActionCall("do_nothing", emptyMap()), "I stay still.")
                val second = run(firstReply.state, TurnKind.ACTION, session, format, voice, 2)
                assertFalse(second.failed)
                val update = session.updates.single().text
                firstUpdateTexts[voice] = update
                when (voice) {
                    SECOND_PERSON -> {
                        assertTrue(update.startsWith("Result\nThe bush has red berries on it."))
                        assertFalse("Information round sends result only", update.contains("Perception"))
                        assertFalse("Phase 2B perception hides internal ids", update.contains("berry_bush_1"))
                    }
                    NAME_ADDRESSED -> {
                        assertTrue("Update is name-prefixed: $update", update.startsWith("Result\nCalla — the bush has red berries on it."))
                        assertFalse("Information round sends result only", update.contains("Perception"))
                        assertFalse("Phase 2B perception hides internal ids", update.contains("berry_bush_1"))
                    }
                    FIRST_PERSON -> {
                        assertTrue("First-person update: $update", update.startsWith("Result\nThe bush has red berries on it."))
                        assertFalse("Information round sends result only", update.contains("Perception"))
                        assertTrue(ResidentVoice.leftoverSecondPerson(update).isEmpty())
                    }
                }
            }
            val secondUpdate = firstUpdateTexts[SECOND_PERSON]!!
            val expectedNameAddressed = "Result\nCalla — " + secondUpdate.removePrefix("Result\n").replaceFirstChar { it.lowercaseChar() }
            assertEquals("Name-addressed first update prefixes the result", expectedNameAddressed, firstUpdateTexts[NAME_ADDRESSED])
        }
    }

    @Test
    fun alertRefusalWakeAndCompressionFollowVoiceInNativeAndFuzzyModes() {
        for (format in listOf(NATIVE_TOOL_CALLS, FUZZY_TEXT)) {
            for (voice in ResidentUpdateVoice.entries) {
                // Alert layer in a real environment update.
                val alertBase = state().let {
                    it.copy(
                        resident = it.resident.copy(
                            conversationSeeded = true,
                            pendingResult = "You stay still. Nothing happens.",
                            pendingAlerts = listOf("Your stomach feels hollow."),
                        ),
                    )
                }
                val alertSession = VoiceSession()
                alertSession.reply = callReply(ActionCall("do_nothing", emptyMap()), "I stay still.")
                val alertRun = run(alertBase, TurnKind.ACTION, alertSession, format, voice, 1)
                assertFalse(alertRun.failed)
                val alertText = alertSession.updates.single().text
                val expectedResult = when (voice) {
                    SECOND_PERSON -> "Result\nYou stay still. Nothing happens."
                    NAME_ADDRESSED -> "Result\nCalla — you stay still. Nothing happens."
                    FIRST_PERSON -> "Result\nI stay still. Nothing happens."
                }
                val expectedAlert = when (voice) {
                    SECOND_PERSON -> "Alerts\n- Your stomach feels hollow."
                    NAME_ADDRESSED -> "Alerts\n- Calla — your stomach feels hollow."
                    FIRST_PERSON -> "Alerts\n- My stomach feels hollow."
                }
                assertTrue("Alert update starts with result ($format $voice): $alertText", alertText.startsWith("$expectedResult\n\nPerception\n"))
                assertTrue("Alert update keeps alerts after perception ($format $voice): $alertText", alertText.contains("\n\n$expectedAlert"))

                // Refusal result stored canonically, delivered voiced on the next update.
                // Native walks to an unknown place; fuzzy takes from an unperceived bush.
                val refusalSession = VoiceSession()
                val refusalCall = if (format == NATIVE_TOOL_CALLS) {
                    ActionCall("walk_to", mapOf("target" to "moon"))
                } else {
                    ActionCall("take", mapOf("target" to "berry_bush_1", "count" to "3"))
                }
                val refusalReply = "I walk to the moon."
                refusalSession.reply = callReply(refusalCall, refusalReply)
                val refusal = run(state().copy(resident = state().resident.copy(conversationSeeded = true)), TurnKind.ACTION, refusalSession, format, voice, 2)
                assertFalse(refusal.failed)
                assertEquals(TurnPolicy.END_CALL_REFUSED, refusal.endReason)
                val canonicalRefusal = if (format == NATIVE_TOOL_CALLS) {
                    "You do not know that place."
                } else {
                    "Nothing happens."
                }
                assertEquals(canonicalRefusal, refusal.state.resident.pendingResult)
                refusalSession.reply = callReply(ActionCall("do_nothing", emptyMap()), "I stay still.")
                run(refusal.state, TurnKind.ACTION, refusalSession, format, voice, 3)
                val refusalUpdate = refusalSession.updates.last().text
                val expectedRefusal = if (format == NATIVE_TOOL_CALLS) {
                    when (voice) {
                        SECOND_PERSON -> "Result\nYou do not know that place."
                        NAME_ADDRESSED -> "Result\nCalla — you do not know that place."
                        FIRST_PERSON -> "Result\nI do not know that place."
                    }
                } else {
                    when (voice) {
                        SECOND_PERSON -> "Result\nNothing happens."
                        NAME_ADDRESSED -> "Result\nCalla — nothing happens."
                        FIRST_PERSON -> "Result\nNothing happens."
                    }
                }
                assertTrue("Refusal update ($format $voice): $refusalUpdate", refusalUpdate.startsWith(expectedRefusal))
                assertFalse("Refusal round sends result only, no perception", refusalUpdate.contains("Perception"))
                assertFalse(refusalUpdate.contains("Alerts"))

                // Wake result stored canonically, delivered voiced on the next update.
                val wakeSession = VoiceSession()
                wakeSession.reply = callReply(ActionCall("sleep", emptyMap()), "I sleep.")
                val slept = run(state().copy(resident = state().resident.copy(energy = 20, conversationSeeded = true)), TurnKind.ACTION, wakeSession, format, voice, 4)
                assertFalse(slept.failed)
                assertTrue("Sleep wakes in one reply: ${slept.state.resident.pendingResult}", slept.state.resident.pendingResult.startsWith("You wake from your sleep."))
                wakeSession.reply = callReply(ActionCall("do_nothing", emptyMap()), "I stay still.")
                run(slept.state, TurnKind.ACTION, wakeSession, format, voice, 5)
                val wakeUpdate = wakeSession.updates.last().text
                val expectedWakePrefix = when (voice) {
                    SECOND_PERSON -> "Result\nYou wake from your sleep."
                    NAME_ADDRESSED -> "Result\nCalla — you wake from your sleep."
                    FIRST_PERSON -> "Result\nI wake from my sleep."
                }
                assertTrue("Wake update ($format $voice): $wakeUpdate", wakeUpdate.startsWith(expectedWakePrefix))
                if (voice == FIRST_PERSON) assertTrue(ResidentVoice.leftoverSecondPerson(wakeUpdate).isEmpty())

                // Compression frame: question, honesty line, journal text, and trigger.
                val journal = JournalEntry(
                    id = "journal_voice_1",
                    worldId = "test_village",
                    residentId = "resident_1",
                    day = 1,
                    slot = 0L,
                    text = "I remember you at the water.",
                )
                val compressionBase = state().copy(resident = state().resident.copy(pendingCompression = true, conversationSeeded = false))
                val compSession = VoiceSession()
                compSession.reply = ModelTurnReply(text = "Today I was calm.", finishReason = "STOP", rawText = "Today I was calm.")
                val compOutcome = TurnLoop().run(
                    compressionBase,
                    spec(compressionBase, TurnKind.JOURNAL, 6),
                    listOf(journal),
                    emptyList(),
                    compSession,
                    settings(),
                    actionFormat = format,
                    updateVoice = voice,
                )
                assertFalse(compOutcome.failed)
                val comp = compSession.starts.single()
                assertEquals(FrameKind.COMPRESSION, comp.kind)
                assertEquals(expectedTrigger(voice), comp.triggerText)
                assertEquals(expectedTrigger(voice), compOutcome.triggerText)
                assertTrue(comp.text.contains("- I remember you at the water."))
                assertTrue(comp.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE))
                val expectedShape = if (voice == FIRST_PERSON) {
                    "Write what happened, what I noticed, and what I want to do next."
                } else {
                    "Write what happened, what you noticed, and what you want to do next."
                }
                assertTrue(
                    "Plain text journal turn ends with the journal honesty line and shape",
                    comp.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n$expectedShape"),
                )
                assertFalse(comp.text.contains("What happened, and what do you"))
                assertFalse(comp.text.contains("What happened, and what do I"))
                assertFalse("Compression has no ambient perception", comp.text.contains("\n\nPerception\n"))
                assertEquals("Today I was calm.", compOutcome.journalEntry?.text)
                when (voice) {
                    SECOND_PERSON, NAME_ADDRESSED -> {
                        assertTrue(comp.text.startsWith("Your name is Calla."))
                    }
                    FIRST_PERSON -> {
                        assertTrue(comp.text.startsWith("My name is Calla."))
                        assertTrue(comp.text.contains("How things work\nTime passes because I act."))
                    }
                }
            }
        }
    }

    @Test
    fun compressionFrameQuestionIsFirstPersonAndJournalEntryTextIsUntouched() {
        val base = state().copy(resident = state().resident.copy(pendingCompression = true, conversationSeeded = false))
        val journal = JournalEntry("j1", "test_village", "resident_1", 1, 0L, "You told me about your shelter.")
        val frame = com.gemmavillage.core.prompt.ResidentPrompts.buildCompressionFrame(
            base,
            listOf(journal),
            emptyList(),
            NATIVE_TOOL_CALLS,
            FIRST_PERSON,
        )
        assertTrue(frame.text.startsWith("My name is Calla."))
        assertTrue(frame.text.contains("How things work\nTime passes because I act."))
        assertTrue(frame.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\nWrite what happened, what I noticed, and what I want to do next."))
        assertFalse(frame.text.contains("What happened, and what do I want to remember?"))
        assertTrue(frame.text.contains("- You told me about your shelter."))
        assertFalse("Compression has no perception", frame.text.contains("Perception"))
        assertEquals("I am awake.", frame.triggerText)
    }
}
