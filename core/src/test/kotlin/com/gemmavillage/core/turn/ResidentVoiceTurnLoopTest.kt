package com.gemmavillage.core.turn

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
                session.reply = callReply(ActionCall("look_around", emptyMap()), "I look around.")
                val look = run(state().withNearbyBush(), TurnKind.ACTION, session, format, voice, 1)
                assertFalse(look.failed)
                val trigger = expectedTrigger(voice)
                assertEquals("Outcome trigger ($format $voice)", trigger, look.triggerText)
                val seed = session.starts.single()
                assertEquals("Frame trigger ($format $voice)", trigger, seed.triggerText)
                assertEquals(FrameKind.SEED, seed.kind)
                seedTexts[voice] = seed.text
                when (voice) {
                    SECOND_PERSON -> {
                        assertTrue(seed.text.startsWith("Your name is Calla."))
                        assertTrue(seed.text.contains("- You are not in the middle of anything."))
                    }
                    NAME_ADDRESSED -> {
                        assertTrue(seed.text.startsWith("Your name is Calla."))
                        assertEquals("Name-addressed seed equals second-person seed", seedTexts[SECOND_PERSON], seed.text)
                    }
                    FIRST_PERSON -> {
                        assertTrue(seed.text.startsWith("My name is Calla."))
                        assertTrue(seed.text.contains("- I am not in the middle of anything."))
                        assertTrue(seed.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE))
                    }
                }

                // The next round is an environment update carrying the look result in the voice.
                assertEquals(true, look.state.resident.conversationSeeded)
                session.reply = callReply(ActionCall("do_nothing", emptyMap()), "I stay still.")
                val second = run(look.state, TurnKind.ACTION, session, format, voice, 2)
                assertFalse(second.failed)
                val update = session.updates.single().text
                firstUpdateTexts[voice] = update
                when (voice) {
                    SECOND_PERSON -> {
                        assertTrue(update.startsWith("Result\nWhere you are\nYou are in a dry shelter in a meadow."))
                        assertTrue(update.contains("What you see"))
                        assertTrue(update.contains("- A bush at your feet."))
                        assertFalse("Phase 2B look hides internal ids", update.contains("berry_bush_1"))
                    }
                    NAME_ADDRESSED -> {
                        assertTrue("Look update is name-prefixed: $update", update.startsWith("Result\nCalla — Where you are\nYou are in a dry shelter in a meadow."))
                        assertTrue(update.contains("- A bush at your feet."))
                        assertFalse("Phase 2B look hides internal ids", update.contains("berry_bush_1"))
                    }
                    FIRST_PERSON -> {
                        assertTrue("First-person look update: $update", update.startsWith("Result\nWhere I am\nI am in a dry shelter in a meadow."))
                        assertTrue(update.contains("What I see"))
                        assertTrue(update.contains("- I see a bush at my feet."))
                        assertTrue(ResidentVoice.leftoverSecondPerson(update).isEmpty())
                    }
                }
            }
            assertEquals("Name-addressed first update keeps second-person wording", firstUpdateTexts[SECOND_PERSON]?.replaceFirst("Result\n", "Result\nCalla — "), firstUpdateTexts[NAME_ADDRESSED])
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
                val expectedAlert = when (voice) {
                    SECOND_PERSON -> "Result\nYou stay still. Nothing happens.\n\nAlerts\n- Your stomach feels hollow."
                    NAME_ADDRESSED -> "Result\nCalla — you stay still. Nothing happens.\n\nAlerts\n- Calla — your stomach feels hollow."
                    FIRST_PERSON -> "Result\nI stay still. Nothing happens.\n\nAlerts\n- My stomach feels hollow."
                }
                assertEquals("Alert update ($format $voice)", expectedAlert, alertText)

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
                assertEquals("Refusal update ($format $voice)", expectedRefusal, refusalUpdate)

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
                compSession.reply = if (format == NATIVE_TOOL_CALLS) {
                    callReply(ActionCall("write_journal", mapOf("entry" to "Today I was calm.")), "Today I was calm.")
                } else {
                    ModelTurnReply(text = "Today I was calm.", finishReason = "STOP", rawText = "Today I was calm.")
                }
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
                when (voice) {
                    SECOND_PERSON, NAME_ADDRESSED -> {
                        assertTrue(comp.text.contains("What happened, and what do you want to remember?"))
                        assertFalse(comp.text.contains("What happened, and what do I want to remember?"))
                    }
                    FIRST_PERSON -> {
                        assertTrue(comp.text.contains("What happened, and what do I want to remember?"))
                        assertFalse(comp.text.contains("What happened, and what do you want to remember?"))
                        assertTrue(comp.text.startsWith("How things work\nTime passes because I act."))
                        assertFalse(comp.text.contains("Other residents cannot read my journal"))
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
        assertTrue(frame.text.contains("\nWhat happened, and what do I want to remember?\nChoose a tool to use."))
        assertTrue(frame.text.contains("- You told me about your shelter."))
        assertEquals("I am awake.", frame.triggerText)
    }
}
