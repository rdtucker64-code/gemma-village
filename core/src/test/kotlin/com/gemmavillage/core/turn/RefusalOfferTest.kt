package com.gemmavillage.core.turn

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.CarryRules
import com.gemmavillage.core.world.NodeKind
import com.gemmavillage.core.world.PlacedKind
import com.gemmavillage.core.world.RefusalOfferKind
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

class RefusalOfferTest {
    private fun world(
        config: WorldConfig = WorldConfig.DEFAULT,
        body: BodyRuleConfig = BodyRuleConfig(),
    ): WorldState = WorldGenerator.create("test_village", WorldKind.TEST, 7L, config, body)

    private fun spec(state: WorldState, kind: TurnKind = TurnKind.ACTION): TurnSpec = TurnSpec(
        turnId = "t_offer_s${state.slot}_${kind.name.lowercase()}_${state.resident.replyCount}",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    private fun settings() = ModelRunSettings(
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
    )

    private fun run(
        state: WorldState,
        session: PersistentTestSession,
        format: ResidentActionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
        kind: TurnKind = TurnKind.ACTION,
    ): TurnOutcome = TurnLoop().run(
        state,
        spec(state, kind),
        emptyList(),
        emptyList(),
        session,
        settings(),
        actionFormat = format,
    )

    private fun textReply(text: String) = ModelTurnReply(
        calls = emptyList(),
        text = text,
        finishReason = "STOP",
        rawText = text,
    )

    private fun assertOfferExpiresAfterFailedTurn(state: WorldState) {
        val session = PersistentTestSession()
        repeat(3) { session.enqueue(textReply("thinking only")) }
        val failed = run(state, session)
        assertTrue("Next turn failed after bounded retries", failed.failed)
        assertNull("A failed next turn expires the offer", failed.state.resident.pendingOffer)
        assertEquals("Failed next turn changes nothing else", state.resident.x, failed.state.resident.x)
        assertEquals(state.resident.y, failed.state.resident.y)
        assertEquals(CarryRules.carriedCount(state, "berries"), CarryRules.carriedCount(failed.state, "berries"))
    }

    @Test
    fun restAndSleepOffersAcceptDeclineAndExpire() {
        for (tool in listOf("rest", "sleep")) {
            val base = world().copy(resident = world().resident.copy(energy = 100))
            val direct = WorldRules.apply(base, TurnKind.ACTION, ActionCall(tool, emptyMap()))
            assertFalse(direct.applied)
            assertEquals(
                "You have too much energy to rest.",
                direct.resultText,
            )
            assertEquals(RefusalOfferKind.DO_NOTHING, direct.offer?.kind)
        }

        val base = world().copy(resident = world().resident.copy(energy = 100))
        val offerSession = PersistentTestSession()
        offerSession.enqueue(ActionCall("rest", emptyMap()))
        val offered = run(base, offerSession)
        assertEquals(TurnPolicy.END_CALL_REFUSED, offered.endReason)
        assertEquals("You have too much energy to rest.", offered.state.resident.pendingResult)
        assertEquals(RefusalOfferKind.DO_NOTHING, offered.state.resident.pendingOffer?.kind)
        assertEquals(offered.state.resident.replyCount + 1, offered.state.resident.pendingOffer?.expiresAfterReplyCount)

        // Plain yes accepts and runs do_nothing.
        offerSession.enqueue(textReply("yes"))
        val accepted = run(offered.state, offerSession)
        assertFalse(accepted.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, accepted.endReason)
        assertEquals("do_nothing", accepted.action?.tool)
        assertTrue(accepted.state.resident.pendingResult.startsWith("You do nothing instead."))
        assertTrue(accepted.state.resident.pendingResult.contains("You stay still. Nothing happens."))
        assertEquals(100, accepted.state.resident.energy)
        assertEquals(offered.state.slot + 1, accepted.state.slot)
        assertNull(accepted.state.resident.pendingOffer)

        // Plain no declines and confirms that no alternative ran.
        val noSession = PersistentTestSession()
        noSession.enqueue(ActionCall("sleep", emptyMap()))
        val sleepOffer = run(base, noSession)
        assertEquals(RefusalOfferKind.DO_NOTHING, sleepOffer.state.resident.pendingOffer?.kind)
        noSession.enqueue(textReply("no"))
        val declined = run(sleepOffer.state, noSession)
        assertEquals("Nothing happens.", declined.state.resident.pendingResult)
        assertFalse(declined.state.resident.pendingResult.contains("do nothing instead"))
        assertNull(declined.state.resident.pendingOffer)

        // Another tool declines the offer and runs her own choice.
        val otherSession = PersistentTestSession()
        otherSession.enqueue(ActionCall("rest", emptyMap()))
        val otherOffer = run(base, otherSession)
        otherSession.enqueue(ActionCall("examine", mapOf("target" to "sky")))
        val other = run(otherOffer.state, otherSession)
        assertEquals(TurnPolicy.END_INFO_CALL, other.endReason)
        assertEquals(
            "Her examine ran after declining the offer",
            com.gemmavillage.core.world.ThingResolver.examineLine(otherOffer.state, "sky"),
            other.state.resident.pendingResult,
        )
        assertNull(other.state.resident.pendingOffer)

        // Offer expires on the next turn when that turn does not resolve it.
        assertOfferExpiresAfterFailedTurn(otherOffer.state)
    }

    @Test
    fun eatInReachOfferAcceptsThenNextEatSucceedsAndDeclineOrExpireDoesNotTake() {
        val base = world().withNearbyBush()
        val direct = WorldRules.apply(base, TurnKind.ACTION, ActionCall("eat", mapOf("item" to "berries")))
        assertFalse(direct.applied)
        assertEquals("Would you like to take some berries to eat?", direct.resultText)
        assertEquals(RefusalOfferKind.TAKE_TO_EAT, direct.offer?.kind)
        assertEquals(0, CarryRules.carriedCount(base, "berries"))

        val session = PersistentTestSession()
        session.enqueue(ActionCall("eat", mapOf("item" to "berries")))
        val offered = run(base, session)
        assertEquals("Would you like to take some berries to eat?", offered.state.resident.pendingResult)
        assertEquals(RefusalOfferKind.TAKE_TO_EAT, offered.state.resident.pendingOffer?.kind)
        assertEquals(0, CarryRules.carriedCount(offered.state, "berries"))
        assertEquals(0, offered.state.resident.replyCount.let { offered.state.resident.pendingOffer!!.expiresAfterReplyCount - it - 1 })

        // Yes takes the berries and confirms what is now in the pack.
        session.enqueue(textReply("yes"))
        val accepted = run(offered.state, session)
        assertFalse(accepted.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, accepted.endReason)
        assertEquals("take", accepted.action?.tool)
        assertEquals(6, CarryRules.carriedCount(accepted.state, "berries"))
        assertEquals("Berries added to your pack. You can eat them now.", accepted.state.resident.pendingResult)
        assertNull(accepted.state.resident.pendingOffer)
        assertEquals("Accepting only took the berries, it did not eat them", 30, accepted.state.resident.hunger)

        // The next eat succeeds from the pack.
        session.enqueue(ActionCall("eat", mapOf("item" to "berries")))
        val ate = run(accepted.state, session)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, ate.endReason)
        assertTrue(ate.state.resident.pendingResult.startsWith("You ate the berries."))
        assertEquals(5, CarryRules.carriedCount(ate.state, "berries"))
        assertTrue(ate.state.resident.hunger < accepted.state.resident.hunger)

        // Decline with another tool leaves the pack unchanged and runs her choice.
        val declineSession = PersistentTestSession()
        declineSession.enqueue(ActionCall("eat", mapOf("item" to "berries")))
        val declineOffer = run(base, declineSession)
        declineSession.enqueue(ActionCall("examine", mapOf("target" to "sky")))
        val declined = run(declineOffer.state, declineSession)
        assertEquals(TurnPolicy.END_INFO_CALL, declined.endReason)
        assertEquals(
            "Her examine ran after declining the offer",
            com.gemmavillage.core.world.ThingResolver.examineLine(declineOffer.state, "sky"),
            declined.state.resident.pendingResult,
        )
        assertEquals(0, CarryRules.carriedCount(declined.state, "berries"))
        assertNull(declined.state.resident.pendingOffer)

        // Plain no declines without taking anything.
        val noSession = PersistentTestSession()
        noSession.enqueue(ActionCall("eat", mapOf("item" to "berries")))
        val noOffer = run(base, noSession)
        noSession.enqueue(textReply("no"))
        val no = run(noOffer.state, noSession)
        assertEquals("Nothing happens.", no.state.resident.pendingResult)
        assertEquals(0, CarryRules.carriedCount(no.state, "berries"))
        assertNull(no.state.resident.pendingOffer)

        // Expiry leaves nothing taken either.
        assertOfferExpiresAfterFailedTurn(noOffer.state)
    }

    @Test
    fun takeFarOfferWalksOnAcceptAndDeclineOrExpireDoesNotMove() {
        val base = world()
        val farNode = ResourceNode(
            "berry_bush_far",
            NodeKind.BERRY_BUSH,
            40,
            32,
            8,
        )
        val farState = base.copy(nodes = listOf(farNode))

        val session = PersistentTestSession()
        session.enqueue(ActionCall("take", mapOf("target" to "bush")))
        val offered = run(farState, session)
        assertEquals(TurnPolicy.END_CALL_REFUSED, offered.endReason)
        assertEquals("The bush is out of reach. Would you like to walk to it?", offered.state.resident.pendingResult)
        assertEquals(RefusalOfferKind.WALK_TO_TAKE, offered.state.resident.pendingOffer?.kind)
        assertEquals(0, CarryRules.carriedCount(offered.state, "berries"))

        session.enqueue(textReply("yes"))
        val accepted = run(offered.state, session)
        assertFalse(accepted.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, accepted.endReason)
        assertEquals("walk_to", accepted.action?.tool)
        val distance = maxOf(
            kotlin.math.abs(accepted.state.resident.x - farNode.x),
            kotlin.math.abs(accepted.state.resident.y - farNode.y),
        )
        assertTrue("Walked into take reach: $distance", distance <= accepted.state.body.takeReachTiles)
        assertTrue(accepted.state.resident.pendingResult, accepted.state.resident.pendingResult.contains("close enough to take from it"))
        if (distance == 0) assertTrue(accepted.state.resident.pendingResult.contains("You have arrived."))
        assertNull(accepted.state.resident.pendingOffer)

        // The next take succeeds after the walk.
        session.enqueue(ActionCall("take", mapOf("target" to "bush")))
        val took = run(accepted.state, session)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, took.endReason)
        assertEquals(6, CarryRules.carriedCount(took.state, "berries"))

        // A walk_to tool call accepts the same offer.
        val toolSession = PersistentTestSession()
        toolSession.enqueue(ActionCall("take", mapOf("target" to "bush")))
        val toolOffer = run(farState, toolSession)
        toolSession.enqueue(ActionCall("walk_to", mapOf("target" to "bush")))
        val walked = run(toolOffer.state, toolSession)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, walked.endReason)
        val toolDistance = maxOf(
            kotlin.math.abs(walked.state.resident.x - farNode.x),
            kotlin.math.abs(walked.state.resident.y - farNode.y),
        )
        assertTrue(toolDistance <= walked.state.body.takeReachTiles)
        assertTrue(walked.state.resident.pendingResult.contains("close enough to take from it"))

        // Other tool declines and runs her choice without moving.
        val declineSession = PersistentTestSession()
        declineSession.enqueue(ActionCall("take", mapOf("target" to "bush")))
        val declineOffer = run(farState, declineSession)
        declineSession.enqueue(ActionCall("examine", mapOf("target" to "sky")))
        val declined = run(declineOffer.state, declineSession)
        assertEquals(TurnPolicy.END_INFO_CALL, declined.endReason)
        assertEquals(farState.resident.x, declined.state.resident.x)
        assertEquals(farState.resident.y, declined.state.resident.y)
        assertEquals(
            "Her examine ran after declining the offer",
            com.gemmavillage.core.world.ThingResolver.examineLine(declineOffer.state, "sky"),
            declined.state.resident.pendingResult,
        )
        assertNull(declined.state.resident.pendingOffer)

        // Expiry leaves the resident in place.
        assertOfferExpiresAfterFailedTurn(declineOffer.state)
    }

    @Test
    fun examineFarOfferWalksCloserOnAcceptAndDeclineOrExpireDoesNotMove() {
        val base = world(WorldConfig.DEFAULT, BodyRuleConfig(sightRadius = 16))
        val farNode = com.gemmavillage.core.world.PlacedThing(
            "fallen_stick_far",
            40,
            32,
            PlacedKind.GROUND_ITEM,
            "fallen_stick",
            8,
        )
        val farState = base.copy(nodes = emptyList(), placed = listOf(farNode))

        val session = PersistentTestSession()
        session.enqueue(ActionCall("examine", mapOf("target" to "fallen stick")))
        val offered = run(farState, session)
        assertEquals(TurnPolicy.END_INFO_REFUSED, offered.endReason)
        assertEquals("The fallen stick is too far away. Would you like to walk to it?", offered.state.resident.pendingResult)
        assertEquals(RefusalOfferKind.WALK_CLOSER_EXAMINE, offered.state.resident.pendingOffer?.kind)

        session.enqueue(textReply("sure"))
        val accepted = run(offered.state, session)
        assertFalse(accepted.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, accepted.endReason)
        assertEquals("walk_to", accepted.action?.tool)
        val distance = maxOf(
            kotlin.math.abs(accepted.state.resident.x - farNode.x),
            kotlin.math.abs(accepted.state.resident.y - farNode.y),
        )
        assertTrue("Walked into examine range: $distance", distance <= com.gemmavillage.core.world.ThingResolver.EXAMINE_RANGE)
        assertTrue(accepted.state.resident.pendingResult.contains("close enough to examine it"))
        assertNull(accepted.state.resident.pendingOffer)

        // The next examine succeeds after getting closer.
        session.enqueue(ActionCall("examine", mapOf("target" to "fallen stick")))
        val examined = run(accepted.state, session)
        assertEquals(TurnPolicy.END_INFO_CALL, examined.endReason)
        assertEquals("The fallen stick is brown and dry, snapped at one end.", examined.state.resident.pendingResult)

        // Other tool declines and runs her choice without moving closer.
        val declineSession = PersistentTestSession()
        declineSession.enqueue(ActionCall("examine", mapOf("target" to "fallen stick")))
        val declineOffer = run(farState, declineSession)
        declineSession.enqueue(ActionCall("examine", mapOf("target" to "sky")))
        val declined = run(declineOffer.state, declineSession)
        assertEquals(TurnPolicy.END_INFO_CALL, declined.endReason)
        assertEquals(farState.resident.x, declined.state.resident.x)
        assertEquals(farState.resident.y, declined.state.resident.y)
        assertEquals(
            "Her examine ran after declining the offer",
            com.gemmavillage.core.world.ThingResolver.examineLine(declineOffer.state, "sky"),
            declined.state.resident.pendingResult,
        )
        assertNull(declined.state.resident.pendingOffer)

        // Expiry leaves the resident in place.
        assertOfferExpiresAfterFailedTurn(declineOffer.state)
    }

    @Test
    fun fallbackParsingAcceptsYesWordsToolCallsAndPlainAgreement() {
        val restBase = world().copy(resident = world().resident.copy(energy = 100))

        // yes / yeah / ok / sure all accept a plain yes.
        for (word in listOf("yes", "yeah", "ok", "sure")) {
            val session = PersistentTestSession()
            session.enqueue(ActionCall("rest", emptyMap()))
            val offered = run(restBase, session)
            assertEquals(RefusalOfferKind.DO_NOTHING, offered.state.resident.pendingOffer?.kind)
            session.enqueue(textReply(word))
            val accepted = run(offered.state, session)
            assertEquals("plain \"$word\" accepts", TurnPolicy.END_ACTION_APPLIED, accepted.endReason)
            assertEquals("do_nothing", accepted.action?.tool)
            assertTrue(accepted.state.resident.pendingResult.startsWith("You do nothing instead."))
            assertNull(accepted.state.resident.pendingOffer)
        }

        // Plain text agreement without a tool call accepts each offer kind.
        val restSession = PersistentTestSession()
        restSession.enqueue(ActionCall("rest", emptyMap()))
        val restOffer = run(restBase, restSession)
        restSession.enqueue(textReply("do nothing"))
        val restAccepted = run(restOffer.state, restSession)
        assertEquals("do_nothing", restAccepted.action?.tool)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, restAccepted.endReason)

        val eatSession = PersistentTestSession()
        eatSession.enqueue(ActionCall("eat", mapOf("item" to "berries")))
        val eatOffer = run(world().withNearbyBush(), eatSession)
        eatSession.enqueue(textReply("take some berries"))
        val eatAccepted = run(eatOffer.state, eatSession)
        assertEquals("take", eatAccepted.action?.tool)
        assertEquals(6, CarryRules.carriedCount(eatAccepted.state, "berries"))
        assertEquals("Berries added to your pack. You can eat them now.", eatAccepted.state.resident.pendingResult)

        val base = world()
        val farNode = ResourceNode(
            "berry_bush_far",
            NodeKind.BERRY_BUSH,
            40,
            32,
            8,
        )
        val farState = base.copy(nodes = listOf(farNode))
        val walkSession = PersistentTestSession()
        walkSession.enqueue(ActionCall("take", mapOf("target" to "bush")))
        val walkOffer = run(farState, walkSession)
        walkSession.enqueue(textReply("walk to it"))
        val walkAccepted = run(walkOffer.state, walkSession)
        assertEquals("walk_to", walkAccepted.action?.tool)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, walkAccepted.endReason)
        assertTrue(walkAccepted.state.resident.pendingResult.contains("close enough to take from it"))

        // Fuzzy text mode: plain yes accepts and plain no declines.
        val fuzzySession = PersistentTestSession()
        fuzzySession.enqueue(ActionCall("rest", emptyMap()))
        val fuzzyOffer = run(restBase, fuzzySession, ResidentActionFormat.FUZZY_TEXT)
        assertEquals(RefusalOfferKind.DO_NOTHING, fuzzyOffer.state.resident.pendingOffer?.kind)
        fuzzySession.enqueue(textReply("yes"))
        val fuzzyYes = run(fuzzyOffer.state, fuzzySession, ResidentActionFormat.FUZZY_TEXT)
        assertEquals("do_nothing", fuzzyYes.action?.tool)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, fuzzyYes.endReason)
        assertTrue(fuzzyYes.state.resident.pendingResult.startsWith("You do nothing instead."))

        val fuzzyNoSession = PersistentTestSession()
        fuzzyNoSession.enqueue(ActionCall("rest", emptyMap()))
        val fuzzyNoOffer = run(restBase, fuzzyNoSession, ResidentActionFormat.FUZZY_TEXT)
        fuzzyNoSession.enqueue(textReply("no"))
        val fuzzyNo = run(fuzzyNoOffer.state, fuzzyNoSession, ResidentActionFormat.FUZZY_TEXT)
        assertEquals("Nothing happens.", fuzzyNo.state.resident.pendingResult)
        assertNull(fuzzyNo.state.resident.pendingOffer)
    }

    @Test
    fun placeAndPutInGroundSayTheItemIsNoLongerInThePack() {
        var state = CarryRules.addToPack(world(), "twisted_fiber", 1)
        state = CarryRules.addToPack(state, "seeds", 1)

        val placed = WorldRules.apply(state, TurnKind.ACTION, ActionCall("place", mapOf("item" to "twisted fiber")))
        assertTrue(placed.applied)
        assertTrue(placed.resultText, placed.resultText.contains("The twisted fiber is no longer in your pack."))
        assertEquals(0, CarryRules.carriedCount(placed.state, "twisted_fiber"))
        assertEquals("twisted_fiber", placed.state.placed.last { it.itemId == "twisted_fiber" }.itemId)
        assertEquals(PlacedKind.GROUND_ITEM, placed.state.placed.last { it.itemId == "twisted_fiber" }.kind)

        val planted = WorldRules.apply(placed.state, TurnKind.ACTION, ActionCall("put_in_ground", mapOf("item" to "seeds")))
        assertTrue(planted.applied)
        assertTrue(planted.resultText, planted.resultText.contains("The seeds are no longer in your pack."))
        assertEquals(0, CarryRules.carriedCount(planted.state, "seeds"))
        assertEquals(PlacedKind.PLANTED_SEEDS, planted.state.placed.single { it.kind == PlacedKind.PLANTED_SEEDS }.kind)

        val burning = CarryRules.addToHand(world(), "burning_stick")
        val setDown = WorldRules.apply(burning, TurnKind.ACTION, ActionCall("place", mapOf("item" to "burning stick")))
        assertTrue(setDown.applied)
        assertTrue(setDown.resultText, setDown.resultText.contains("The burning stick is no longer in your pack."))

        // A refused place never claims the item left the pack.
        val missing = WorldRules.apply(world(), TurnKind.ACTION, ActionCall("place", mapOf("item" to "berries")))
        assertFalse(missing.applied)
        assertFalse(missing.resultText.contains("no longer in your pack"))
    }
}
