package com.gemmavillage.core.turn

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.PromptSection
import com.gemmavillage.core.config.PromptSectionSettings
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.Activity
import com.gemmavillage.core.world.CarryRules
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.RefusalOfferKind
import com.gemmavillage.core.world.RefusalOffers
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.TalkRules
import com.gemmavillage.core.world.TurnKind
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

class ResidentFollowGiveJournalTest {
    private class MemPort : TurnPort {
        val turns = ArrayList<TurnSpec>()
        val calls = ArrayList<AppliedCall>()
        val finished = ArrayList<WorldState>()

        override fun turnExists(turnId: String): Boolean = turns.any { it.turnId == turnId }
        override fun startTurn(turn: TurnSpec, nowMs: Long): Boolean {
            turns += turn
            return true
        }
        override fun callExists(callId: String): Boolean = calls.any { it.callId == callId }
        override fun saveCall(call: AppliedCall, turnId: String, nowMs: Long): Boolean {
            calls += call
            return true
        }
        override fun saveJournal(entry: JournalEntry, turnId: String, nowMs: Long) {}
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

    private fun world(prompts: PromptConfig = PromptConfig()): WorldState =
        WorldGenerator.create("test_village", WorldKind.TEST, 7L, WorldConfig.DEFAULT.withPrompts(prompts))

    private fun settings() = ModelRunSettings(
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
    )

    private fun act(state: WorldState, tool: String, vararg args: Pair<String, String?>): com.gemmavillage.core.world.CallResult =
        WorldRules.apply(state, TurnKind.ACTION, ActionCall(tool, mapOf(*args)))

    private fun distance(a: com.gemmavillage.core.world.ResidentState, b: com.gemmavillage.core.world.ResidentState): Int =
        maxOf(kotlin.math.abs(a.x - b.x), kotlin.math.abs(a.y - b.y))

    @Test
    fun followResolvesPerceptionNameAndKnownNameAndTracksMovingResidentUntilOtherAction() {
        val base = world().updateResident("resident_2") {
            it.copy(x = 50, y = 30, homeX = -1, homeY = -1)
        }
        val unknownFollower = base.perspective("resident_1")
        assertFalse("resident_1 has not met resident_2", "resident_2" in unknownFollower.resident.knownResidents)
        val perception = WorldRules.ambientPerceptionLines(unknownFollower).joinToString("\n")
        assertTrue("Perception shows the plain other-resident line: $perception", perception.contains("Another resident stands"))

        val byPerception = act(unknownFollower, "follow", "target" to "another resident")
        assertTrue(byPerception.resultText, byPerception.applied)
        val follower = byPerception.state.resident
        val target = byPerception.state.residentById("resident_2")!!
        assertEquals("Follow walks near the target", target.pos, follower.pos)
        val activity = follower.activity as? Activity.Following
        assertNotNull("Follow sets a persistent activity", activity)
        assertEquals("resident_2", activity!!.residentId)

        // Known name also resolves.
        val knownBase = base.updateResident("resident_1") { it.copy(knownResidents = listOf("resident_2")) }
        val targetName = knownBase.residentById("resident_2")!!.name
        val byName = act(knownBase.perspective("resident_1"), "follow", "target" to targetName)
        assertTrue("Known name resolves: ${byName.resultText}", byName.applied)
        assertTrue(byName.state.resident.activity is Activity.Following)

        // Round 1: follower follows and target walks away after the follower's turn. The round
        // ends with the follower near the target's new tile.
        val runner = MultiResidentRoundRunner(port = MemPort())
        val aSession = PersistentTestSession("resident_1")
        val bSession = PersistentTestSession("resident_2")
        val sessions: (String) -> ResidentModelSession = { id ->
            if (id == "resident_1") aSession else bSession
        }
        aSession.enqueue(ActionCall("follow", mapOf("target" to "another resident")))
        bSession.enqueue(ActionCall("walk_to", mapOf("target" to "the small hole in the rocks, dry")))
        val round1 = runner.runRound(
            state = base,
            slot = base.slot,
            sessionFor = sessions,
            ownJournal = { emptyList() },
            history = { emptyList() },
            settings = settings(),
        )
        assertFalse(round1.failed)
        val movedTarget = round1.state.residentById("resident_2")!!
        val movedFollower = round1.state.residentById("resident_1")!!
        assertTrue("Target moved away", movedTarget.pos != target.pos)
        assertEquals("Follow tracks the moving resident each round", movedTarget.pos, movedFollower.pos)
        assertTrue(movedFollower.activity is Activity.Following)

        // Round 2: any other action stops the follow.
        aSession.enqueue(ActionCall("do_nothing", emptyMap()))
        bSession.enqueue(ActionCall("do_nothing", emptyMap()))
        val round2 = runner.runRound(
            state = round1.state,
            slot = round1.state.slot,
            sessionFor = sessions,
            ownJournal = { emptyList() },
            history = { emptyList() },
            settings = settings(),
        )
        assertFalse(round2.failed)
        assertNull("Other action stops following", round2.state.residentById("resident_1")!!.activity)
    }

    @Test
    fun giveTransfersExactItemFromPackAndHandWithoutDuplicationAndReceiverNotices() {
        val base = world().updateResident("resident_2") { it.copy(x = 51, y = 32, homeX = -1, homeY = -1) }
        val sender = CarryRules.addToPack(base.perspective("resident_1"), "berries", 3)

        val givePack = act(sender, "give", "item" to "berries", "to" to "other resident", "count" to "2")
        assertTrue(givePack.resultText, givePack.applied)
        val senderAfterPack = givePack.state.perspective("resident_1")
        val receiverAfterPack = givePack.state.perspective("resident_2")
        assertEquals("Sender keeps the exact remainder", 1, CarryRules.carriedCount(senderAfterPack, "berries"))
        assertEquals("Receiver gets the exact count", 2, CarryRules.carriedCount(receiverAfterPack, "berries"))
        assertEquals("No duplication", 3, CarryRules.carriedCount(senderAfterPack, "berries") + CarryRules.carriedCount(receiverAfterPack, "berries"))
        assertTrue(
            "Receiver perception notes the handed item",
            receiverAfterPack.resident.pendingAlerts.any { it.contains("handed you") && it.contains("berries") },
        )
        val receiverUpdate = ResidentPrompts.buildEnvironmentUpdate(receiverAfterPack, ResidentUpdateVoice.SECOND_PERSON).text
        assertTrue("Receiver update carries the item note: $receiverUpdate", receiverUpdate.contains("handed you") && receiverUpdate.contains("berries"))

        // Medium item from the hand transfers to the receiver's hand.
        val withHand = CarryRules.addToHand(givePack.state, "rock")
        assertEquals("rock", withHand.resident.hand?.itemId)
        val receiverName = withHand.residentById("resident_2")!!.name
        val giveHand = act(withHand, "give", "item" to "rock", "to" to receiverName)
        assertTrue(giveHand.resultText, giveHand.applied)
        val senderAfterHand = giveHand.state.perspective("resident_1")
        val receiverAfterHand = giveHand.state.perspective("resident_2")
        assertNull("Sender hand is empty after handover", senderAfterHand.resident.hand)
        assertEquals("Receiver holds the exact medium item", "rock", receiverAfterHand.resident.hand?.itemId)
        assertEquals("Receiver holds one rock", 1, receiverAfterHand.resident.hand?.count)
        assertEquals("Rock is not duplicated", 1, CarryRules.carriedCount(senderAfterHand, "rock") + CarryRules.carriedCount(receiverAfterHand, "rock"))
        assertEquals("Berries stay unchanged", 1, CarryRules.carriedCount(senderAfterHand, "berries"))
        assertEquals("Receiver berries stay unchanged", 2, CarryRules.carriedCount(receiverAfterHand, "berries"))
    }

    @Test
    fun giveRefusesWhenNotCarryingAndTooFarOffersWalk() {
        val base = world()
        val emptySender = base.perspective("resident_1")
        val missing = act(emptySender, "give", "item" to "berries", "to" to "other resident")
        assertFalse(missing.applied)
        assertFalse(missing.invalid)
        assertNull("Not carrying does not offer a walk", missing.offer)
        assertTrue("Not carrying explains the refusal: ${missing.resultText}", missing.resultText.contains("do not carry"))

        val carrying = CarryRules.addToPack(emptySender, "berries", 2)
        val tooFar = act(carrying, "give", "item" to "berries", "to" to "other resident", "count" to "1")
        assertFalse(tooFar.applied)
        val offer = tooFar.offer
        assertNotNull("Too far give offers a walk", offer)
        assertEquals(RefusalOfferKind.WALK_TO_GIVE, offer!!.kind)
        assertTrue("Offer explains distance and walk: ${tooFar.resultText}", tooFar.resultText.contains("too far") && tooFar.resultText.contains("walk"))

        val walked = RefusalOffers.executeFallback(carrying, offer)
        assertTrue("Accepting the offer walks closer: ${walked.resultText}", walked.applied)
        assertTrue(walked.resultText, walked.resultText.contains("close enough to give it"))
        val walkedState = walked.state
        val giver = walkedState.residentById("resident_1")!!
        val receiver = walkedState.residentById("resident_2")!!
        assertTrue("Walked into hand reach", distance(giver, receiver) <= maxOf(1, walkedState.body.takeReachTiles))

        val retried = act(walkedState.perspective("resident_1"), "give", "item" to "berries", "to" to "other resident", "count" to "1")
        assertTrue("Next give succeeds after walking: ${retried.resultText}", retried.applied)
        val giverFinal = retried.state.perspective("resident_1")
        val receiverFinal = retried.state.perspective("resident_2")
        assertEquals(1, CarryRules.carriedCount(giverFinal, "berries"))
        assertEquals(1, CarryRules.carriedCount(receiverFinal, "berries"))
    }

    @Test
    fun acceptResolvesOtherResidentKnownNameAndEmptyToWaitingTalker() {
        val base = world()
        val talk = act(base.perspective("resident_1"), "talk_to", "target" to "other resident", "text" to "Hello there.")
        assertTrue(talk.applied)
        val requesterName = talk.state.residentById("resident_1")!!.name
        val variants: List<Pair<String, Map<String, String?>>> = listOf(
            "other resident" to mapOf("from" to "other resident"),
            "known name" to mapOf("from" to requesterName),
            "empty omitted" to emptyMap(),
            "empty string" to mapOf("from" to ""),
        )
        for ((label, args) in variants) {
            var state = talk.state
            if (label == "known name") {
                state = state.updateResident("resident_2") { it.copy(knownResidents = listOf("resident_1")) }
            }
            val responder = state.perspective("resident_2")
            val result = WorldRules.apply(responder, TurnKind.ACTION, ActionCall("accept", args))
            assertTrue("accept from $label resolves: ${result.resultText}", result.applied)
            assertFalse(result.invalid)
            assertTrue("Talker pending talk cleared for $label", result.state.residentById("resident_2")!!.pendingTalks.isEmpty())
            assertEquals("accept", result.state.dialogue.last().kind)
            assertEquals("resident_2", result.state.dialogue.last().fromId)
            assertEquals("resident_1", result.state.dialogue.last().toId)
        }
    }

    @Test
    fun dialogPressureCostsTurnAfterThreeExchangesSamePairAndWorldActionResets() {
        val base = world()
        val runner = MultiResidentRoundRunner(port = MemPort())
        val aSession = PersistentTestSession("resident_1")
        val bSession = PersistentTestSession("resident_2")
        val sessions: (String) -> ResidentModelSession = { id ->
            if (id == "resident_1") aSession else bSession
        }
        var state = base
        val channel = TalkRules.channelId("resident_1", "resident_2")

        for (exchange in 1..3) {
            val slotBefore = state.slot
            aSession.enqueue(ActionCall("talk_to", mapOf("target" to "other resident", "text" to "Hello $exchange.")))
            bSession.enqueue(ActionCall("accept", mapOf("from" to "other resident")))
            val run = runner.runRound(
                state = state,
                slot = state.slot,
                sessionFor = sessions,
                ownJournal = { emptyList() },
                history = { emptyList() },
                settings = settings(),
            )
            assertFalse("Exchange $exchange failed", run.failed)
            assertEquals("Exchange $exchange is free", slotBefore, run.state.slot)
            assertEquals("Exchange $exchange advances no turn", 0, run.timeAdvancedMinutes)
            assertEquals(exchange, run.state.dialogExchanges[channel])
            state = run.state
        }

        aSession.enqueue(ActionCall("talk_to", mapOf("target" to "other resident", "text" to "Hello 4.")))
        bSession.enqueue(ActionCall("accept", emptyMap()))
        val fourth = runner.runRound(
            state = state,
            slot = state.slot,
            sessionFor = sessions,
            ownJournal = { emptyList() },
            history = { emptyList() },
            settings = settings(),
        )
        assertFalse(fourth.failed)
        assertEquals("Fourth exchange for the pair costs a turn", state.slot + 1, fourth.state.slot)
        assertEquals(15, fourth.timeAdvancedMinutes)
        assertEquals(4, fourth.state.dialogExchanges[channel])
        state = fourth.state

        // A world action by either resident resets the pressure.
        aSession.enqueue(ActionCall("do_nothing", emptyMap()))
        bSession.enqueue(ActionCall("do_nothing", emptyMap()))
        val reset = runner.runRound(
            state = state,
            slot = state.slot,
            sessionFor = sessions,
            ownJournal = { emptyList() },
            history = { emptyList() },
            settings = settings(),
        )
        assertFalse(reset.failed)
        assertTrue("World action clears dialog pressure", reset.state.dialogExchanges.isEmpty())
        state = reset.state

        val slotBeforeFree = state.slot
        aSession.enqueue(ActionCall("talk_to", mapOf("target" to "other resident", "text" to "Hello again.")))
        bSession.enqueue(ActionCall("accept", mapOf("from" to "other resident")))
        val afterReset = runner.runRound(
            state = state,
            slot = state.slot,
            sessionFor = sessions,
            ownJournal = { emptyList() },
            history = { emptyList() },
            settings = settings(),
        )
        assertFalse(afterReset.failed)
        assertEquals("Talk is free again after a world action", slotBeforeFree, afterReset.state.slot)
        assertEquals(1, afterReset.state.dialogExchanges[channel])
    }

    @Test
    fun compressionPromptHasEditableMemoryShapeAndVoluntaryJournalToolMatches() {
        val state = world()
        val compression = ResidentPrompts.buildCompressionFrame(state, emptyList()).text
        val lower = compression.lowercase()
        for (part in listOf("what happened", "what you noticed", "what you want to do next")) {
            assertTrue("Compression prompt contains shape '$part': $compression", lower.contains(part))
        }
        assertFalse(lower.contains("write something"))
        for (banned in listOf("goal", "goals", "plan", "plans", "objective", "objectives", "task", "tasks")) {
            assertFalse(
                "Compression memory shape does not seed '$banned': $compression",
                Regex("\\b$banned\\b").containsMatchIn(lower),
            )
        }
        val tool = V1Tools.BY_NAME.getValue("write_journal")
        val toolText = (tool.description + " " + tool.param("entry")!!.description).lowercase()
        for (part in listOf("what happened", "what you noticed", "what you want to do next")) {
            assertTrue("Voluntary write_journal description contains shape '$part': $toolText", toolText.contains(part))
        }
        assertTrue("Default seed ends with the tool choice", ResidentPrompts.buildSeedFrame(state, emptyList()).text.endsWith("Choose a tool to use."))

        val custom = world(
            PromptConfig(
                sections = PromptSectionSettings(
                    journalPrompt = PromptSection("Custom compression shape."),
                ),
            ),
        )
        val customCompression = ResidentPrompts.buildCompressionFrame(custom, emptyList()).text
        assertTrue("Editable section controls the compression prompt", customCompression.endsWith("\n\nCustom compression shape."))

        val postCompression = state.copy(
            resident = state.resident.copy(conversationSeeded = false, pendingCompression = false),
        )
        val seedAfter = ResidentPrompts.buildSeedFrame(postCompression, emptyList()).text
        assertTrue("Seed after compression ends with the tool choice", seedAfter.endsWith("Choose a tool to use."))
    }
}
