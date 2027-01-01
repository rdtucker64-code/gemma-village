package com.gemmavillage.core.turn

import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.PromptPresets
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.DialogEntry
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.PlacedKind
import com.gemmavillage.core.world.PlacedThing
import com.gemmavillage.core.world.TalkRules
import com.gemmavillage.core.world.Terrain
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiResidentTest {
    private class MemPort : TurnPort {
        val turns = ArrayList<TurnSpec>()
        val calls = ArrayList<AppliedCall>()
        val journals = ArrayList<JournalEntry>()
        val finished = ArrayList<WorldState>()

        override fun turnExists(turnId: String): Boolean = turns.any { it.turnId == turnId }
        override fun startTurn(turn: TurnSpec, nowMs: Long): Boolean {
            turns += turn
            return true
        }
        override fun callExists(callId: String): Boolean = calls.any { it.callId == callId }
        override fun saveCall(call: AppliedCall, turnId: String, nowMs: Long): Boolean {
            calls += call
            call.result.journalEntry?.let { journals += it }
            return true
        }
        override fun saveJournal(entry: JournalEntry, turnId: String, nowMs: Long) {
            journals += entry
        }
        override fun finishTurn(
            turn: TurnSpec,
            outcome: TurnOutcome,
            state: WorldState,
            nowMs: Long,
            bodyStats: String,
            perceptionSummary: String,
            warnings: List<String>,
            durationMs: Long,
            consumingSlot: Boolean,
        ) {
            finished += state
        }
    }

    private fun world(seed: Long = 7L): WorldState = WorldGenerator.create("two_residents", WorldKind.TEST, seed)

    private fun settings() = ModelRunSettings(
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
    )

    private fun act(state: WorldState, tool: String, vararg args: Pair<String, String?>): com.gemmavillage.core.world.CallResult =
        WorldRules.apply(state, TurnKind.ACTION, ActionCall(tool, mapOf(*args)))

    @Test
    fun twoResidentsStartAtSeparateDryHolesWithOwnConfigs() {
        val state = world()
        val all = state.allResidents()
        assertEquals(2, all.size)
        assertEquals(listOf("resident_1", "resident_2"), all.map { it.id })
        val map = WorldRules.mapOf(state)
        assertEquals(Terrain.ROCK_HOLE, map.terrainAt(all[0].x, all[0].y))
        assertEquals(Terrain.ROCK_HOLE, map.terrainAt(all[1].x, all[1].y))
        assertNotEquals(all[0].x to all[0].y, all[1].x to all[1].y)
        assertEquals(all[0].x to all[0].y, state.homeTileFor(all[0]).let { it.x to it.y })
        assertEquals(all[1].x to all[1].y, state.homeTileFor(all[1]).let { it.x to it.y })
        assertNotEquals("Residents get distinct names", all[0].name, all[1].name)

        // Own prompts, presets, and body config; changing one resident leaves the other unchanged.
        val preset = PromptPresets.AUTONOMOUS
        val updated = TalkRules.applyPromptPreset(state, "resident_2", preset)
        val a = updated.residentById("resident_1")!!
        val b = updated.residentById("resident_2")!!
        assertEquals(preset.id, b.promptPresetId)
        assertTrue(b.prompts.sections.autonomy.included)
        assertEquals("default", a.promptPresetId)
        assertFalse(a.prompts.sections.autonomy.included)
        val withBody = updated.updateResident("resident_2") { it.copy(body = it.body.copy(sightRadius = 4)) }
        assertEquals(15, withBody.residentById("resident_1")!!.body.sightRadius)
        assertEquals(4, withBody.residentById("resident_2")!!.body.sightRadius)

        val bSeed = ResidentPrompts.buildSeedFrame(withBody.perspective("resident_2"), emptyList()).text
        val aSeed = ResidentPrompts.buildSeedFrame(withBody.perspective("resident_1"), emptyList()).text
        assertTrue("B own prompt sections apply", bSeed.contains("You are autonomous"))
        assertFalse("A keeps default prompts", aSeed.contains("You are autonomous"))
    }

    @Test
    fun creationAcceptsIndependentResidentPromptsPresetAndBody() {
        val secondPrompts = PromptConfig().withPreset(PromptPresets.AUTONOMOUS)
        val secondBody = BodyRuleConfig(sightRadius = 4)
        val state = WorldGenerator.create(
            "two_residents",
            WorldKind.TEST,
            7L,
            WorldConfig.DEFAULT,
            BodyRuleConfig(),
            secondPrompts = secondPrompts,
            secondBody = secondBody,
            promptPresetId = "default",
            secondPromptPresetId = PromptPresets.AUTONOMOUS.id,
        )
        val first = state.residentById("resident_1")!!
        val second = state.residentById("resident_2")!!
        assertEquals("default", first.promptPresetId)
        assertFalse(first.prompts.sections.autonomy.included)
        assertEquals(15, first.body.sightRadius)
        assertEquals(PromptPresets.AUTONOMOUS.id, second.promptPresetId)
        assertTrue(second.prompts.sections.autonomy.included)
        assertEquals(4, second.body.sightRadius)
        assertEquals(first.prompts, state.config.prompts)
        assertEquals(first.body, state.body)
        assertTrue(
            ResidentPrompts.buildSeedFrame(state.perspective("resident_2"), emptyList()).text
                .contains("You are autonomous"),
        )
        assertFalse(
            ResidentPrompts.buildSeedFrame(state.perspective("resident_1"), emptyList()).text
                .contains("You are autonomous"),
        )
    }

    @Test
    fun thoughtStripHoldsForBothResidentsAndObserverRecordsKeepThought() {
        for ((residentId, thought) in listOf("resident_1" to "Secret thought one.", "resident_2" to "Secret thought two.")) {
            val base = world()
            val state = base.perspective(residentId)
            val session = PersistentTestSession(residentId)
            session.enqueue(ActionCall("do_nothing", emptyMap()), thought = thought)
            val outcome = TurnLoop().run(
                state,
                TurnSpec(
                    turnId = "t_${residentId}_s0",
                    worldId = state.worldId,
                    residentId = residentId,
                    slot = state.slot,
                    day = 1,
                    hour = 6,
                    kind = TurnKind.ACTION,
                ),
                emptyList(),
                emptyList(),
                session,
                settings(),
            )
            assertEquals("Observer outcome keeps full thought for $residentId", thought, outcome.thought)
            assertEquals("Attempt record keeps full thought for $residentId", thought, outcome.attempts.first().thought)

            val transcript = ConversationTranscript()
            transcript.openWindow("Your name is Test.")
            transcript.prepareTrigger("You are awake.")
            transcript.commit(replyText = "", thought = thought, calls = listOf(ActionCall("do_nothing", emptyMap())))
            val saved = transcript.savedMessages().last()
            assertEquals(TranscriptRole.MODEL, saved.role)
            assertTrue("Saved model message has no thought channel for $residentId", saved.channels.isEmpty())
        }
    }

    @Test
    fun residentAActionDoesNotLeakIntoBJournalHistoryOrPrompt() {
        val base = world()
        val port = MemPort()
        val runner = MultiResidentRoundRunner(port = port)
        val aSession = PersistentTestSession("resident_1")
        val bSession = PersistentTestSession("resident_2")
        aSession.enqueue(
            ActionCall("write_journal", mapOf("entry" to "A_PRIVATE_ENTRY")),
            thought = "A_PRIVATE_THOUGHT",
        )
        bSession.enqueue(
            ActionCall("do_nothing", emptyMap()),
            thought = "B_PRIVATE_THOUGHT",
        )
        val result = runner.runRound(
            state = base,
            slot = base.slot,
            sessionFor = { id -> if (id == "resident_1") aSession else bSession },
            ownJournal = { emptyList() },
            history = { emptyList() },
            settings = settings(),
        )
        assertFalse(result.failed)
        assertEquals(2, result.turns.size)
        assertEquals(listOf("resident_1", "resident_2"), result.turns.map { it.turnId }.map { id ->
            if ("resident_1" in id) "resident_1" else "resident_2"
        })
        val aJournals = port.journals.filter { it.residentId == "resident_1" }
        val bJournals = port.journals.filter { it.residentId == "resident_2" }
        assertTrue("A journal saved for A", aJournals.any { it.text == "A_PRIVATE_ENTRY" })
        assertTrue("B has no A journal entry", bJournals.isEmpty())
        // B's conversation never contains A's private action, journal, or thought.
        val bText = bSession.transcriptText()
        assertFalse(bText.contains("A_PRIVATE_ENTRY"))
        assertFalse(bText.contains("A_PRIVATE_THOUGHT"))
        assertTrue(bText.contains("B_PRIVATE_THOUGHT"))
        // B's own pending result is its own action result, not A's.
        assertEquals("You stay still. Nothing happens.", result.state.residentById("resident_2")!!.pendingResult)
        // Per-resident prompts: A's journal is excluded from B's seed frame.
        val aEntry = aJournals.single()
        val bSeed = ResidentPrompts.buildSeedFrame(base.perspective("resident_2"), listOf(aEntry)).text
        assertFalse("B seed never includes A journal", bSeed.contains("A_PRIVATE_ENTRY"))
        val aSeed = ResidentPrompts.buildSeedFrame(base.perspective("resident_1"), listOf(aEntry)).text
        assertTrue("A seed includes own journal", aSeed.contains("A_PRIVATE_ENTRY"))
    }

    @Test
    fun talkAttemptIsFreeAndAcceptAndDeclinePathsWork() {
        val base = world()
        val aState = base.perspective("resident_1")
        val energyBefore = aState.resident.energy
        val talk = act(aState, "talk_to", "target" to "resident_2", "text" to "Hello there.")
        assertTrue(talk.applied)
        assertTrue("Talk attempt costs no time", talk.noTimeCost)
        assertEquals("Talk attempt advances no slot", base.slot, talk.state.slot)
        assertEquals("Talk attempt costs no energy", energyBefore, talk.state.residentById("resident_1")!!.energy)
        val request = talk.state.residentById("resident_2")!!.pendingTalks.single()
        assertEquals("resident_1", request.fromId)
        assertEquals("Hello there.", request.text)
        val requestEntry = talk.state.dialogue.last()
        assertEquals(DialogEntry::class.java, requestEntry::class.java)
        assertEquals(TalkRules.channelId("resident_1", "resident_2"), requestEntry.channel)
        assertEquals("dialog:resident_1+resident_2", requestEntry.channel)
        assertEquals("request", requestEntry.kind)

        // Receiver sees the pending talk in its own prompt and accepts in its own turn.
        val bState = talk.state.perspective("resident_2")
        assertTrue(ResidentPrompts.buildEnvironmentUpdate(bState).text.contains("Hello there."))
        val accept = act(bState, "accept", "from" to "resident_1")
        assertTrue(accept.applied)
        assertTrue("Short exchange costs no turn time", accept.noTimeCost)
        assertFalse(accept.forceTurn)
        assertEquals(base.slot, accept.state.slot)
        assertEquals("decline".let { "accept" }, accept.state.dialogue.last().kind)
        assertTrue(accept.state.residentById("resident_2")!!.pendingTalks.isEmpty())
        assertTrue("Accepted talk introduces names", "resident_1" in accept.state.residentById("resident_2")!!.knownResidents)
        assertTrue("Accepted talk introduces names both ways", "resident_2" in accept.state.residentById("resident_1")!!.knownResidents)
        assertTrue(accept.state.residentById("resident_1")!!.pendingAlerts.any { it.contains("agreed to talk") })
        assertEquals(1, accept.state.talkMinutes)

        // Decline path: no name learned.
        val deniedTalk = act(aState, "talk_to", "target" to "other resident", "text" to "Wait.")
        assertTrue(deniedTalk.applied)
        val denyState = deniedTalk.state.perspective("resident_2")
        val decline = act(denyState, "decline", "from" to "resident_1")
        assertTrue(decline.applied)
        assertTrue("Decline costs no turn time", decline.noTimeCost)
        assertEquals(base.slot, decline.state.slot)
        assertEquals("decline", decline.state.dialogue.last().kind)
        assertFalse("Declined talk keeps names unknown", "resident_1" in decline.state.residentById("resident_2")!!.knownResidents)
        assertFalse("Declined talk keeps names unknown both ways", "resident_2" in decline.state.residentById("resident_1")!!.knownResidents)
        assertTrue(decline.state.residentById("resident_1")!!.pendingAlerts.any { it.contains("declined to talk") })

        // After three free exchanges for the same pair, the next exchange costs a turn.
        val channel = TalkRules.channelId("resident_1", "resident_2")
        val atLimit = aState.copy(dialogExchanges = mapOf(channel to TalkRules.FREE_EXCHANGES_PER_PAIR))
        val thresholdTalk = act(atLimit, "talk_to", "target" to "resident_2", "text" to "Long chat.")
        val thresholdAccept = act(thresholdTalk.state.perspective("resident_2"), "accept")
        assertTrue(thresholdAccept.applied)
        assertTrue("Fourth exchange for the pair consumes a turn", thresholdAccept.forceTurn)
        assertFalse(thresholdAccept.noTimeCost)
        assertEquals(4, thresholdAccept.state.dialogExchanges[channel])

        // Group channel id supports 3+ participants.
        assertEquals("dialog:a+b+c", TalkRules.channelId("c", "a", "b"))
        assertEquals(setOf("a", "b", "c"), TalkRules.channelParticipants("dialog:a+b+c").toSet())
    }

    @Test
    fun oneRoundRunsBothResidentsAndTicksWorldOnce() {
        val base = world().copy(
            placed = listOf(
                PlacedThing("fire_probe", 30, 30, PlacedKind.FIRE, burnRounds = 10),
            ),
        )
        val port = MemPort()
        val runner = MultiResidentRoundRunner(port = port)
        val aSession = PersistentTestSession("resident_1")
        val bSession = PersistentTestSession("resident_2")
        aSession.enqueue(ActionCall("do_nothing", emptyMap()))
        bSession.enqueue(ActionCall("do_nothing", emptyMap()))
        val result = runner.runRound(
            state = base,
            slot = base.slot,
            sessionFor = { id -> if (id == "resident_1") aSession else bSession },
            ownJournal = { emptyList() },
            history = { emptyList() },
            settings = settings(),
        )
        assertFalse(result.failed)
        assertTrue(result.worldTicked)
        assertEquals("One round advances one 15-minute step", base.slot + 1, result.state.slot)
        assertEquals(15, result.timeAdvancedMinutes)
        assertEquals("Both residents acted in the round", 2, result.turns.size)
        assertEquals("Fire burned exactly one world tick", 9, result.state.placed.single().burnRounds)
        assertEquals("Both residents were updated once", base.resident.energy, result.state.residentById("resident_1")!!.energy)
        assertEquals(TurnSpec::class.java, port.turns.first()::class.java)
    }

    @Test
    fun pausedResidentIsSkippedWhileOtherKeepsActing() {
        val base = world().updateResident("resident_2") { it.copy(paused = true) }
        val port = MemPort()
        val runner = MultiResidentRoundRunner(port = port)
        val aSession = PersistentTestSession("resident_1")
        aSession.enqueue(ActionCall("do_nothing", emptyMap()))
        val result = runner.runRound(
            state = base,
            slot = base.slot,
            sessionFor = { aSession },
            ownJournal = { emptyList() },
            history = { emptyList() },
            settings = settings(),
        )
        assertEquals(1, result.turns.size)
        assertTrue(result.turns.single().turnId.contains("resident_1"))
        assertTrue(result.state.residentById("resident_2")!!.paused)
    }
}
