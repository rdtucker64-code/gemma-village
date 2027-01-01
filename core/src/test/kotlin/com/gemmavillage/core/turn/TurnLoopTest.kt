package com.gemmavillage.core.turn

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.Activity
import com.gemmavillage.core.world.SleepKind
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.WorldWeather
import com.gemmavillage.core.world.withNearbyBush
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnLoopTest {
    // Legacy loop-mechanics tests use rest as a generic action; keep the rest gate out of
    // their way. The gate itself is covered in WorldRulesTest and Phase2ARoundTest.
    private fun world(): WorldState = WorldGenerator.create("test_world", WorldKind.TEST, 7L, body = BodyRuleConfig(restRefusalAboveEnergy = 100))

    private fun spec(state: WorldState, kind: TurnKind = TurnKind.ACTION): TurnSpec = TurnSpec(
        turnId = "t_test_s${state.slot}_${kind.name.lowercase()}_${state.resident.replyCount}",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    private fun settings() = ModelRunSettings(thinkingBudgetTokens = 512, actionMaxOutputTokens = 1024, journalMaxOutputTokens = 1280)

    private fun run(
        state: WorldState,
        session: ResidentModelSession,
        kind: TurnKind = TurnKind.ACTION,
        history: List<com.gemmavillage.core.prompt.PromptHistoryEntry> = emptyList(),
        journal: List<com.gemmavillage.core.world.JournalEntry> = emptyList(),
        loop: TurnLoop = TurnLoop(),
    ): TurnOutcome = loop.run(state, spec(state, kind), journal, history, session, settings())

    private fun noCall(text: String = "thinking only", thought: String? = null, error: String? = null): ModelTurnReply =
        ModelTurnReply(calls = emptyList(), text = text, thought = thought, finishReason = "STOP", rawText = text, error = error)

    private fun quietSlot(seed: Long, turns: Int, predicate: (Phenomenon) -> Boolean): Long {
        for (start in 1L until WorldClock.TURNS_PER_DAY * 60L) {
            if ((start until start + turns).all { predicate(WorldWeather.weatherFor(seed, it)) && WorldWeather.weatherFor(seed, it - 1) == WorldWeather.weatherFor(seed, it) }) {
                return start
            }
        }
        throw AssertionError("No quiet window found")
    }

    @Test
    fun seedIsSentOnceThenEachReplyAddsOnlyResultAndAlertsWhileThoughtStaysInContext() {
        val base = world()
        val session = PersistentTestSession()
        session.enqueue(ActionCall("rest", emptyMap()), thought = "FIRST_THOUGHT_I_WILL_REST")
        val first = run(base, session)
        assertFalse(first.failed)
        assertEquals("seed", first.conversationMode)
        assertEquals(1, session.startCount)
        assertEquals(0, session.sendCount)
        assertEquals(1, session.frames.size)
        assertEquals(FrameKind.SEED, session.frames[0].kind)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, first.endReason)
        assertEquals(15, first.timeAdvancedMinutes)
        assertEquals(base.slot + 1, first.state.slot)
        assertTrue(first.state.resident.conversationSeeded)
        assertEquals("You rest a while.", first.state.resident.pendingResult)
        assertTrue(first.contextSeedTokens > 0)
        assertEquals(first.contextSeedTokens, first.promptTotalTokens)
        assertTrue(first.contextTotalTokens == first.contextSeedTokens + first.contextReplyTokens)
        assertEquals(1, first.windowReplies)

        session.enqueue(ActionCall("do_nothing", emptyMap()), thought = "SECOND_THOUGHT_I_STAY_STILL")
        val second = run(first.state, session)
        assertFalse(second.failed)
        assertEquals("update", second.conversationMode)
        assertEquals("Rules and seed are not resent", 1, session.startCount)
        assertEquals(1, session.sendCount)
        assertEquals(1, session.frames.size)
        assertTrue(session.updates.single().text.startsWith("Result\nYou rest a while."))
        assertFalse("Full place line is not repeated in a delta update", session.updates.single().text.contains("You are in a dry shelter in a meadow."))
        for (forbidden in listOf("How things work", "You wrote down", "Right now", "You are not in the middle", "You feel strong")) {
            assertFalse("Per-turn update must not repeat seed content: $forbidden", session.updates.single().text.contains(forbidden))
        }
        assertEquals(first.state.slot + 1, second.state.slot)
        assertEquals(15, second.timeAdvancedMinutes)
        assertEquals(2, second.windowReplies)
        assertEquals(first.contextSeedTokens, second.contextSeedTokens)
        assertEquals(session.updates.single().text.length.let { (it + 3) / 4 }, second.contextUpdateTokens)
        assertTrue("Earlier chain of thought stays in the live conversation", session.transcriptText().contains("FIRST_THOUGHT_I_WILL_REST"))
        assertEquals("One system seed only", 1, Regex("SYSTEM\\[SEED\\]").findAll(session.transcriptText()).count())
        // The environment update carries no user role and no new rules.
        assertFalse(session.transcriptText().contains("USER"))
    }

    @Test
    fun lookFreeReplyAdvancesZeroAndNextActionSeesLookResultAsToolUpdate() {
        val base = world().withNearbyBush()
        val session = PersistentTestSession()
        session.enqueue(ActionCall("examine", mapOf("target" to "bush")), thought = "I examine the berry bush.")
        val info = run(base, session)
        assertFalse(info.failed)
        assertEquals(TurnPolicy.END_INFO_CALL, info.endReason)
        assertEquals(0, info.timeAdvancedMinutes)
        assertEquals(base.slot, info.state.slot)
        assertEquals(1, info.state.resident.consecutiveInfoReplies)
        assertFalse("look_around is gone", info.lookedAround)
        assertEquals("seed", info.conversationMode)
        assertEquals("The bush has red berries on it.", info.state.resident.pendingResult)

        session.enqueue(ActionCall("take", mapOf("target" to "berry bush", "count" to "2")), thought = "I will take berries.")
        val take = run(info.state, session)
        assertFalse(take.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, take.endReason)
        assertEquals(1, session.startCount)
        assertEquals(1, session.sendCount)
        assertTrue(session.updates.single().text.startsWith("Result\nThe bush has red berries on it."))
        assertFalse("Info round sends result only, no perception", session.updates.single().text.contains("Perception"))
        assertEquals(15, take.timeAdvancedMinutes)
        assertEquals(base.slot + 1, take.state.slot)
        assertEquals("Phase 2B take-all berries puts 6 berries in the pack", 6, com.gemmavillage.core.world.CarryRules.carriedCount(take.state, "berries"))
        assertEquals(0, take.state.resident.consecutiveInfoReplies)
        assertTrue(take.state.resident.pendingResult.contains("You add 6 berries to your pack."))
        assertFalse("Phase 2B still writes no legacy inventory", take.state.resident.inventory.containsKey("berries"))
        assertTrue(take.promptLayerTokens.containsKey("result"))
        assertFalse(take.promptLayerTokens.containsKey("rules"))
    }

    @Test
    fun onlyOneFreeInfoReplyInARowAndSecondAdvancesFifteenMinutes() {
        var state = world().withNearbyBush()
        val session = PersistentTestSession()
        val examineBush = ActionCall("examine", mapOf("target" to "bush"))
        session.enqueue(examineBush)
        val p1 = run(state, session)
        assertEquals(0, p1.timeAdvancedMinutes)
        assertEquals(0L, p1.state.slot)
        assertEquals(1, p1.state.resident.consecutiveInfoReplies)
        state = p1.state

        session.enqueue(examineBush)
        val p2 = run(state, session)
        assertEquals("Second consecutive info reply advances 15 minutes", 15, p2.timeAdvancedMinutes)
        assertEquals(1L, p2.state.slot)
        assertEquals(2, p2.state.resident.consecutiveInfoReplies)
        state = p2.state

        session.enqueue(examineBush)
        val p3 = run(state, session)
        assertEquals("Still in the same info-only row: charged again", 15, p3.timeAdvancedMinutes)
        assertEquals(2L, p3.state.slot)
        state = p3.state

        session.enqueue(ActionCall("rest", emptyMap()))
        val action = run(state, session)
        assertEquals(15, action.timeAdvancedMinutes)
        assertEquals(0, action.state.resident.consecutiveInfoReplies)
        state = action.state

        session.enqueue(examineBush)
        val p4 = run(state, session)
        assertEquals("Action resets the free info reply", 0, p4.timeAdvancedMinutes)
        assertEquals(3L, p4.state.slot)
        assertEquals("Conversation stays live: one seed only, no restarts between normal replies", 1, session.startCount)
        assertEquals(4, session.sendCount)
    }

    @Test
    fun doNothingAdvancesFifteenWithNoEffortCostAndEndsOngoingActivity() {
        val base = world().copy(
            resident = world().resident.copy(energy = 50, activity = Activity.Walking(28, 32, "the shelter")),
        )
        val session = PersistentTestSession()
        session.enqueue(ActionCall("do_nothing", emptyMap()))
        val outcome = run(base, session)
        assertFalse(outcome.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals(15, outcome.timeAdvancedMinutes)
        assertEquals(1L, outcome.state.slot)
        assertEquals("No effort cost; slot 1 has no baseline drain", 50, outcome.state.resident.energy)
        assertNull("do_nothing switches the verb and ends walking", outcome.state.resident.activity)
        assertEquals("You stay still. Nothing happens.", outcome.resultOrPendingResult())
    }

    private fun TurnOutcome.resultOrPendingResult(): String = state.resident.pendingResult.ifBlank { callResult?.resultText.orEmpty() }

    @Test
    fun napIsGoneFromOfferedSetWhileRestAndSleepStayOffered() {
        val base = world()
        val state = base.copy(
            resident = base.resident.copy(
                energy = 40,
                hunger = 20,
                pendingCompression = false,
                pendingSleep = null,
                awakeTurnsSinceCompression = 0,
            ),
        )
        val session = PersistentTestSession()
        session.enqueue(ActionCall("nap", emptyMap()), thought = "I choose a short nap.")
        val outcome = run(state, session)
        assertTrue("Unknown nap call fails cleanly instead of applying", outcome.failed)
        val offered = session.frames.first().options.offeredTools
        assertFalse("nap is not offered in the stable action set", "nap" in offered)
        assertTrue("rest stays offered in the stable action set", "rest" in offered)
        assertTrue("sleep stays offered in the stable action set", "sleep" in offered)
        assertFalse("Unknown nap call does not start sleep", outcome.state.resident.asleep)
        assertEquals("Nap call changes nothing", state.slot, outcome.state.slot)
    }

    @Test
    fun sleepReplyAdvancesToWakeInOneGenerationWithSensationNotClock() {
        val base = world()
        val quiet = quietSlot(7L, base.body.longRestTurns) { it != Phenomenon.STORM }
        val state = base.copy(
            slot = quiet - 1,
            resident = base.resident.copy(
                energy = 20,
                hunger = 30,
                pendingCompression = false,
                pendingSleep = null,
                awakeTurnsSinceCompression = 0,
            ),
        )
        val session = PersistentTestSession()
        session.enqueue(ActionCall("sleep", emptyMap()), thought = "I will sleep.")
        val outcome = run(state, session)
        assertFalse(outcome.failed)
        assertEquals(1, session.startCount)
        assertEquals(1, session.replies.size)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertFalse(outcome.state.resident.asleep)
        assertEquals(state.slot + base.body.longRestTurns, outcome.state.slot)
        assertEquals(base.body.longRestTurns * 15, outcome.timeAdvancedMinutes)
        assertEquals("long rest complete", outcome.wakeReason)
        assertTrue(outcome.state.resident.pendingResult.contains("You wake from your sleep."))
        assertFalse(outcome.state.resident.pendingResult.any { it.isDigit() })
        assertTrue(outcome.state.events.any { "woke from a long rest" in it.text })
        assertFalse(outcome.state.resident.pendingResult.contains("nap", ignoreCase = true))
        assertEquals(1, outcome.windowReplies)
    }

    @Test
    fun sleepInterruptionWakesWithWeatherSensationAndLogsReason() {
        val base = world()
        val rainTransition = (2L until WorldClock.TURNS_PER_DAY * 60L).first { s ->
            WorldWeather.weatherFor(7L, s) == Phenomenon.RAIN && WorldWeather.weatherFor(7L, s - 1) != Phenomenon.RAIN
        }
        val state = base.copy(
            slot = rainTransition - 1,
            resident = base.resident.copy(
                x = base.homeX + 1,
                y = base.homeY,
                energy = 40,
                pendingCompression = false,
                pendingSleep = null,
                awakeTurnsSinceCompression = 0,
            ),
        )
        val session = PersistentTestSession()
        session.enqueue(ActionCall("sleep", emptyMap()))
        val outcome = run(state, session)
        assertFalse(outcome.failed)
        assertFalse(outcome.state.resident.asleep)
        assertEquals(15, outcome.timeAdvancedMinutes)
        assertEquals("rain touches your skin", outcome.wakeReason)
        assertEquals(rainTransition, outcome.state.slot)
        assertTrue(outcome.state.resident.pendingResult.contains("You wake as rain touches your skin."))
        assertTrue(outcome.state.events.any { it.slot == rainTransition && "woke from sleep: rain touches your skin" in it.text })
        assertEquals("One generation for the interrupted sleep", 1, session.replies.size)
    }

    @Test
    fun compressionResetsConversationAndPostCompressionSeedHasNoUnkeptDetail() {
        val base = world()
        val history = listOf(
            com.gemmavillage.core.prompt.PromptHistoryEntry(
                day = 1, hour = 6, slot = 0L, kind = TurnKind.ACTION, action = "take",
                result = "You take 2 berries from the berry bush.", energy = 88, hunger = 35, health = 90,
            ),
        )
        val state = base.copy(
            resident = base.resident.copy(
                pendingCompression = true,
                awakeTurnsSinceCompression = 24,
                conversationSeeded = true,
                pendingResult = "DETAIL_NOT_IN_NEW_SEED",
                lastCompressionSlot = -1L,
            ),
        )
        val session = PersistentTestSession()
        session.enqueue(
            ModelTurnReply(
                calls = emptyList(),
                text = "I remember picking berries at the shelter.",
                thought = "I choose what to carry.",
                finishReason = "STOP",
                rawText = "I remember picking berries at the shelter.",
            ),
        )
        val compressed = run(state, session, kind = TurnKind.JOURNAL, history = history)
        assertFalse(compressed.failed)
        assertEquals("compression", compressed.conversationMode)
        assertEquals(1, session.startCount)
        assertEquals(FrameKind.COMPRESSION, session.frames[0].kind)
        val compressionText = session.frames[0].text
        assertTrue(compressionText.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
        assertFalse(compressionText.contains("What happened, and what do you want to remember?"))
        assertFalse(compressionText.contains("\n\nPerception\n"))
        assertTrue(compressionText.contains("Since you last remembered"))
        assertTrue(compressionText.contains("You take 2 berries from the berry bush."))
        assertFalse(compressionText.contains("DETAIL_NOT_IN_NEW_SEED"))
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, compressed.endReason)
        assertNotNull(compressed.journalEntry)
        assertEquals("I remember picking berries at the shelter.", compressed.journalEntry!!.text)
        assertEquals(0, compressed.state.resident.awakeTurnsSinceCompression)
        assertFalse(compressed.state.resident.pendingCompression)
        assertFalse("Compression resets the conversation", compressed.state.resident.conversationSeeded)
        assertEquals(15, compressed.timeAdvancedMinutes)
        assertEquals(0, compressed.windowReplies)

        // Post-compression action opens a fresh seed frame: rules + her entries + current state only.
        session.enqueue(ActionCall("rest", emptyMap()))
        val afterJournal = compressed.state.copy(resident = compressed.state.resident.copy(pendingResult = "DETAIL_NOT_IN_NEW_SEED"))
        val next = run(
            afterJournal, session,
            journal = listOf(
                compressed.journalEntry!!,
            ),
        )
        assertFalse(next.failed)
        assertEquals("seed", next.conversationMode)
        assertEquals(2, session.startCount)
        assertEquals(2, session.frames.size)
        assertEquals(FrameKind.SEED, session.frames[1].kind)
        val seedText = session.frames[1].text
        assertTrue(seedText.contains("How things work"))
        assertTrue(seedText.contains("I remember picking berries at the shelter."))
        assertTrue(seedText.contains("Right now"))
        assertFalse("No pre-compression detail except through her entry", seedText.contains("You take 2 berries from the berry bush."))
        assertFalse(seedText.contains("DETAIL_NOT_IN_NEW_SEED"))
        assertFalse(seedText.contains("Since you last remembered"))
        assertEquals(1, next.windowReplies)
        assertEquals(next.contextSeedTokens, next.contextTotalTokens - next.contextReplyTokens)
    }

    @Test
    fun blankCompressionRetriesOnceThenSavesEmptyEntryAndProceeds() {
        val base = world()
        val history = listOf(
            com.gemmavillage.core.prompt.PromptHistoryEntry(
                day = 1, hour = 6, slot = 0L, kind = TurnKind.ACTION, action = "rest",
                result = "You rested a while. DETAIL_KEPT_ACROSS_FAILURE", energy = 80, hunger = 40, health = 90,
            ),
        )
        val state = base.copy(
            resident = base.resident.copy(
                pendingCompression = true,
                awakeTurnsSinceCompression = 24,
                conversationSeeded = true,
                lastCompressionSlot = -1L,
            ),
        )
        val session = PersistentTestSession()
        repeat(3) { session.enqueue(noCall(text = "", thought = "SECRET_CHAIN_$it")) }
        val outcome = run(state, session, kind = TurnKind.JOURNAL, history = history)
        assertFalse(outcome.failed)
        assertTrue(outcome.consumedSlot)
        assertEquals(TurnPolicy.END_JOURNAL_WRITTEN, outcome.endReason)
        assertEquals(2, outcome.attempts.size)
        assertEquals(listOf(512, 256), outcome.attempts.map { it.options.thinkingBudgetTokens })
        assertEquals("One retry reuses the compression frame", 1, session.startCount)
        assertEquals(1, session.retryCount)
        assertEquals(listOf(ResidentPrompts.JOURNAL_RETRY_LINE), session.retryPrompts)
        assertEquals(1, session.frames.size)
        val frame = session.frames.single()
        assertEquals(FrameKind.COMPRESSION, frame.kind)
        assertTrue("Detailed events retained in every attempt", frame.text.contains("DETAIL_KEPT_ACROSS_FAILURE"))
        assertTrue(frame.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
        assertFalse(frame.text.contains("\n\nPerception\n"))
        assertFalse(frame.text.contains("SECRET_CHAIN_0"))
        assertFalse("Compression proceeds", outcome.state.resident.pendingCompression)
        assertEquals(0, outcome.state.resident.awakeTurnsSinceCompression)
        assertEquals(1, outcome.state.resident.journalCount)
        assertNotNull(outcome.journalEntry)
        assertEquals("", outcome.journalEntry!!.text)
        assertTrue(outcome.warnings.any { "empty journal entry" in it })
    }

    @Test
    fun invalidCallRetriesWithLowerThinkingAndKeepsSeparateReplyHeadroom() {
        val state = world()
        val session = PersistentTestSession()
        session.enqueue(ActionCall("walk_to", emptyMap()), thought = "I will try walking.")
        session.enqueue(ActionCall("rest", emptyMap()), thought = "I will rest.")
        val outcome = run(state, session)
        assertFalse(outcome.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals(listOf(TurnPolicy.END_INVALID_CALL, TurnPolicy.END_ACTION_APPLIED), outcome.attempts.map { it.endReason })
        assertEquals(listOf(512, 256), outcome.attempts.map { it.options.thinkingBudgetTokens })
        assertTrue(outcome.attempts.all { it.options.maxOutputTokens!! > it.options.thinkingBudgetTokens!! })
        assertEquals(1024 - 512, TurnPolicy.replyRoomTokens(false))
        assertEquals(1280 - 512, TurnPolicy.replyRoomTokens(true))
        for (frame in session.frames) {
            assertFalse("Invalid call text is not chain of thought", frame.text.contains("I will try walking."))
        }
    }

    @Test
    fun retryOnLiveWindowReusesSameEnvironmentUpdateWithoutResendingIt() {
        val base = world()
        val session = PersistentTestSession()
        session.enqueue(ActionCall("rest", emptyMap()), thought = "seed")
        val first = run(base, session)
        assertEquals(1, session.startCount)
        assertEquals("seed", first.conversationMode)
        // Update-mode first attempt is malformed (extra argument), second attempt is valid.
        session.enqueue(
            ModelTurnReply(
                calls = listOf(ActionCall("rest", mapOf("bogus" to "x"))),
                text = "bad",
                finishReason = "STOP",
            ),
        )
        session.enqueue(ActionCall("do_nothing", emptyMap()), thought = "good")
        val outcome = run(first.state, session)
        assertFalse(outcome.failed)
        assertEquals("update", outcome.conversationMode)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals("The same environment update is sent once", 1, session.sendCount)
        assertEquals("Retry path used instead of a duplicate environment message", 1, session.retryCount)
        assertEquals(1, session.updates.size)
        assertEquals(1, session.startCount)
        assertTrue(outcome.state.resident.conversationSeeded)
    }

    @Test
    fun exactlyOneActionCallIsAppliedAndExtraCallsAreIgnored() {
        val state = world()
        val session = PersistentTestSession()
        session.enqueue(
            ModelTurnReply(
                calls = listOf(ActionCall("rest", emptyMap()), ActionCall("examine", mapOf("target" to "bush"))),
                text = "two calls",
                finishReason = "STOP",
            ),
        )
        val outcome = run(state, session)
        assertFalse(outcome.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, outcome.endReason)
        assertEquals(1, outcome.callsApplied)
        assertEquals(Activity.Resting, outcome.state.resident.activity)
        assertNull("Extra info call is ignored", outcome.state.resident.perception)
        assertTrue(outcome.warnings.any { "extra tool calls ignored" in it })
        assertEquals(15, outcome.timeAdvancedMinutes)
        assertEquals(1, outcome.attempts.size)
    }

    @Test
    fun firstPhysicsRefusalIsFreeSecondConsecutiveRefusalAdvancesFifteenWithNoEffortCost() {
        val base = world().withNearbyBush().copy(resident = world().resident.copy(energy = 50))
        val moved = base.copy(resident = base.resident.copy(x = WorldGenerator.HOME_X + 3, y = WorldGenerator.HOME_Y, infoCallsThisTurn = emptyList()))
        val session = PersistentTestSession()

        // First refusal in a row: physics fact only, 0 in-world minutes, no effort energy cost.
        // Unknown walk targets have no refusal offer, so consecutive refusals stay consecutive.
        session.enqueue(ActionCall("walk_to", mapOf("target" to "nowhere_special")))
        val first = run(moved, session)
        assertFalse(first.failed)
        assertTrue(first.consumedSlot)
        assertEquals(TurnPolicy.END_CALL_REFUSED, first.endReason)
        val afterFirst = first.state
        assertEquals("Position unchanged", moved.resident.pos, afterFirst.resident.pos)
        assertEquals("Inventory unchanged", moved.resident.inventory, afterFirst.resident.inventory)
        assertEquals("Nodes unchanged", moved.nodes, afterFirst.nodes)
        assertEquals("Perception memory unchanged", moved.resident.perception, afterFirst.resident.perception)
        assertEquals("First refusal is free: no time advances", moved.slot, afterFirst.slot)
        assertEquals(0, first.timeAdvancedMinutes)
        assertEquals("First refusal costs no effort energy", 50, afterFirst.resident.energy)
        assertEquals(1, afterFirst.resident.consecutiveRefusals)
        assertEquals("Free refusal does not count as an awake action turn", moved.resident.awakeTurnsSinceCompression, afterFirst.resident.awakeTurnsSinceCompression)
        assertTrue(afterFirst.resident.pendingResult.contains("do not know"))

        // Second consecutive refusal: advances 15 minutes, still no effort energy cost.
        session.enqueue(ActionCall("walk_to", mapOf("target" to "nowhere_special")))
        val second = run(afterFirst, session)
        assertFalse(second.failed)
        assertEquals(TurnPolicy.END_CALL_REFUSED, second.endReason)
        val afterSecond = second.state
        assertEquals("Second consecutive refusal advances 15 minutes", 15, second.timeAdvancedMinutes)
        assertEquals(moved.slot + 1, afterSecond.slot)
        assertEquals("Second refusal costs no effort energy on slot 0 -> 1", 50, afterSecond.resident.energy)
        assertEquals(2, afterSecond.resident.consecutiveRefusals)
        assertEquals(1, afterSecond.resident.awakeTurnsSinceCompression)

        // An information-only reply breaks the refusal streak and is itself free.
        session.enqueue(ActionCall("examine", mapOf("target" to "bush")))
        val info = run(afterSecond, session)
        assertFalse(info.failed)
        assertEquals(TurnPolicy.END_INFO_CALL, info.endReason)
        assertEquals(0, info.timeAdvancedMinutes)
        assertEquals(afterSecond.slot, info.state.slot)
        assertEquals(0, info.state.resident.consecutiveRefusals)

        // Next refusal starts a new streak: free again.
        session.enqueue(ActionCall("walk_to", mapOf("target" to "nowhere_special")))
        val third = run(info.state, session)
        assertEquals(TurnPolicy.END_CALL_REFUSED, third.endReason)
        assertEquals("Refusal after an info reply is free again", 0, third.timeAdvancedMinutes)
        assertEquals(info.state.slot, third.state.slot)
        assertEquals(1, third.state.resident.consecutiveRefusals)

        // An applied action also resets the refusal streak.
        session.enqueue(ActionCall("rest", emptyMap()))
        val action = run(third.state, session)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, action.endReason)
        assertEquals(15, action.timeAdvancedMinutes)
        assertEquals(0, action.state.resident.consecutiveRefusals)
        session.enqueue(ActionCall("walk_to", mapOf("target" to "nowhere_special")))
        val fourth = run(action.state, session)
        assertEquals(TurnPolicy.END_CALL_REFUSED, fourth.endReason)
        assertEquals("Refusal after an applied action is free again", 0, fourth.timeAdvancedMinutes)
        assertEquals(action.state.slot, fourth.state.slot)
        assertEquals(1, fourth.state.resident.consecutiveRefusals)
    }

    @Test
    fun stopBeforeGenerationCallsModelZeroTimesAndStopDuringDiscardsReply() {
        val base = world()
        val never = PersistentTestSession()
        never.enqueue(ActionCall("rest", emptyMap()))
        val stoppedBefore = run(base, never, loop = TurnLoop(shouldStopTurn = { true }))
        assertEquals(TurnPolicy.END_STOP_TURN, stoppedBefore.endReason)
        assertFalse(stoppedBefore.failed)
        assertFalse("Observer stop consumes no slot", stoppedBefore.consumedSlot)
        assertEquals(0, never.startCount)
        assertEquals(0, never.sendCount)
        assertEquals(base, stoppedBefore.state)

        var stop = false
        val session = object : ResidentModelSession {
            var calls = 0
            override fun start(frame: com.gemmavillage.core.prompt.ConversationFrame, options: RoundOptions): ModelTurnReply {
                calls += 1
                stop = true
                return ModelTurnReply(
                    calls = listOf(ActionCall("rest", emptyMap())),
                    text = "I will rest.",
                    thought = "stopped thought",
                    finishReason = "STOP",
                    rawText = "I will rest.",
                )
            }
            override fun send(update: com.gemmavillage.core.prompt.EnvironmentUpdate, options: RoundOptions): ModelTurnReply =
                ModelTurnReply(error = "should not send")
        }
        val stoppedDuring = run(base, session, loop = TurnLoop(shouldStopTurn = { stop }))
        assertEquals(TurnPolicy.END_STOP_TURN, stoppedDuring.endReason)
        assertFalse(stoppedDuring.failed)
        assertFalse("Observer stop consumes no slot", stoppedDuring.consumedSlot)
        assertEquals(1, session.calls)
        assertEquals(base, stoppedDuring.state)
        assertEquals("", stoppedDuring.modelText)
        assertNull(stoppedDuring.thought)
        assertNull(stoppedDuring.callResult)
    }

    @Test
    fun modelErrorFailsAfterBoundedAttemptsWithoutConsumingOrMutatingState() {
        val state = world()
        val session = PersistentTestSession()
        repeat(3) { session.enqueue(noCall(error = "model down")) }
        val failed = run(state, session)
        assertTrue(failed.failed)
        assertFalse(failed.consumedSlot)
        assertEquals(3, failed.attempts.size)
        assertEquals(state, failed.state)
        assertTrue(failed.noActionReason.orEmpty().contains("model down"))
    }

    @Test
    fun softenedOrderLineKeepsToolsOfferedAndWholeReplyIsSavedVerbatim() {
        val base = world()
        val session = PersistentTestSession()
        val longThought = "THOUGHT-".repeat(800)
        val longPlain = "PLAIN-".repeat(1000)
        val longRaw = "RAW-".repeat(2500)
        session.enqueue(
            ModelTurnReply(
                calls = listOf(ActionCall("rest", emptyMap())),
                text = longPlain,
                thought = longThought,
                finishReason = "STOP",
                rawText = longRaw,
                thinkingTokens = 900,
                outputTokens = 700,
            ),
        )
        val outcome = run(base, session)
        assertFalse(outcome.failed)
        val frame = session.frames.single()
        assertTrue(frame.text.endsWith("Choose a tool to use."))
        assertFalse(frame.text.contains("Call exactly one tool now."))
        assertEquals(
            "Tool list stays complete so calling stays reliable",
            com.gemmavillage.core.tools.V1Tools.PHASE_5_ACTION_VERBS,
            frame.options.offeredTools,
        )
        assertEquals(frame.text, outcome.promptSentText)
        assertEquals("You are awake.", outcome.triggerText)
        assertEquals("Full thinking is kept", longThought, outcome.thought)
        assertEquals("Full plain text is kept", longPlain, outcome.modelText)
        assertEquals("Full raw output is kept", longRaw, outcome.rawOutput)
        val attempt = outcome.attempts.single()
        assertEquals(longThought, attempt.thought)
        assertEquals(longPlain, attempt.modelText)
        assertEquals(longRaw, attempt.rawOutput)
        val block = AttemptLogText.block(attempt)
        assertTrue(block.contains(longThought))
        assertTrue(block.contains(longPlain))
        assertTrue(block.contains(longRaw))
        assertTrue(block.contains("rest {}"))
        assertEquals(listOf(block), AttemptLogText.decode(AttemptLogText.encode(listOf(block))))
    }

    @Test
    fun updateRoundLogsExactEnvironmentTextAndNoFirstTrigger() {
        val base = world()
        val session = PersistentTestSession()
        session.enqueue(ActionCall("rest", emptyMap()))
        val first = run(base, session)
        session.enqueue(ActionCall("do_nothing", emptyMap()))
        val second = run(first.state, session)
        assertFalse(second.failed)
        assertEquals("update", second.conversationMode)
        assertEquals(session.updates.single().text, second.promptSentText)
        assertEquals("", second.triggerText)
        assertTrue(second.promptSentText.startsWith("Result\n"))
    }

    @Test
    fun failedNoToolCallRoundKeepsWholeRepliesAndRetryCanRecover() {
        val state = world()
        val session = PersistentTestSession()
        val longRaw = "RAW-FAIL-".repeat(800)
        repeat(3) { i ->
            session.enqueue(
                ModelTurnReply(
                    calls = emptyList(),
                    text = "plain reply $i",
                    thought = "thought $i",
                    finishReason = "STOP",
                    rawText = "$longRaw$i",
                    thinkingTokens = 300,
                    outputTokens = 12,
                ),
            )
        }
        val failed = run(state, session)
        assertTrue(failed.failed)
        assertFalse(failed.consumedSlot)
        assertEquals(3, failed.attempts.size)
        assertEquals(state, failed.state)
        assertEquals(listOf("thought 0", "thought 1", "thought 2"), failed.attempts.map { it.thought })
        assertTrue(failed.attempts.all { it.rawOutput.startsWith(longRaw) })
        assertTrue("Final attempt raw output is kept whole", failed.rawOutput.startsWith(longRaw))
        val blocks = failed.attempts.map { AttemptLogText.block(it) }
        assertTrue(blocks[0].contains(longRaw + "0"))
        assertTrue(blocks[0].contains("plain reply 0"))
        assertTrue(blocks[0].contains("Tool call:\n(none)"))
        assertEquals(failed.promptSentText, session.frames.first().text)
        session.enqueue(ActionCall("rest", emptyMap()), thought = "try again")
        val retried = run(failed.state, session)
        assertFalse(retried.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, retried.endReason)
        assertTrue(retried.consumedSlot)
    }

    @Test
    fun consecutiveFailuresRetryAfterPacingUntilCapThenPauseAndResetOnSuccess() {
        val tracker = ConsecutiveFailureTracker()
        assertEquals(TurnPolicy.MAX_CONSECUTIVE_FAILED_ROUNDS, tracker.cap)
        assertEquals(3, tracker.cap)
        assertEquals(FailureAction.RETRY_AFTER_PACING, tracker.onFailure())
        assertEquals(FailureAction.RETRY_AFTER_PACING, tracker.onFailure())
        assertEquals(FailureAction.PAUSE, tracker.onFailure())
        assertEquals(3, tracker.consecutiveFailures)
        tracker.onSuccess()
        assertEquals(0, tracker.consecutiveFailures)
        assertEquals(FailureAction.RETRY_AFTER_PACING, tracker.onFailure())
        tracker.reset()
        assertEquals(0, tracker.consecutiveFailures)
    }

    @Test
    fun spentRestResolvesAsLongRestInOneGenerationAndInterruptsLikeSleep() {
        val base = world()
        val quiet = quietSlot(7L, base.body.longRestTurns) { it != Phenomenon.STORM }
        val state = base.copy(
            slot = quiet - 1,
            resident = base.resident.copy(
                energy = base.body.spentEnergyThreshold - 1,
                hunger = 20,
                pendingCompression = false,
                pendingSleep = null,
                awakeTurnsSinceCompression = 0,
            ),
        )
        val session = PersistentTestSession()
        session.enqueue(ActionCall("rest", emptyMap()), thought = "I will rest.")
        val outcome = run(state, session)
        assertFalse(outcome.failed)
        assertEquals("long rest complete", outcome.wakeReason)
        assertFalse(outcome.state.resident.asleep)
        assertEquals(state.slot + base.body.longRestTurns, outcome.state.slot)
        assertEquals(base.body.longRestTurns * 15, outcome.timeAdvancedMinutes)
        assertTrue(outcome.state.resident.pendingResult.contains("You wake from your sleep."))
        assertTrue(outcome.state.resident.pendingResult.contains("The light has changed."))
        assertFalse(outcome.state.resident.pendingResult.contains("nap"))

        val rainTransition = (2L until WorldClock.TURNS_PER_DAY * 60L).first { s ->
            WorldWeather.weatherFor(7L, s) == Phenomenon.RAIN && WorldWeather.weatherFor(7L, s - 1) != Phenomenon.RAIN
        }
        val outside = base.copy(
            slot = rainTransition - 1,
            resident = base.resident.copy(
                x = base.homeX + 1,
                y = base.homeY,
                energy = base.body.spentEnergyThreshold - 1,
                pendingCompression = false,
                pendingSleep = null,
                awakeTurnsSinceCompression = 0,
            ),
        )
        val rainSession = PersistentTestSession()
        rainSession.enqueue(ActionCall("rest", emptyMap()))
        val interrupted = run(outside, rainSession)
        assertFalse(interrupted.failed)
        assertEquals("rain touches your skin", interrupted.wakeReason)
        assertEquals(15, interrupted.timeAdvancedMinutes)
        assertTrue(interrupted.state.resident.pendingResult.contains("You wake as rain touches your skin."))
    }

    @Test
    fun noLookIsLoggedAsBehaviorAndTwentyFourActionRepliesNoLongerTriggerFixedCompression() {
        var state = world()
        val session = PersistentTestSession()
        val outcomes = ArrayList<TurnOutcome>()
        for (i in 1..24) {
            session.enqueue(ActionCall("rest", emptyMap()), thought = "reply $i")
            val outcome = run(state, session)
            assertFalse(outcome.failed)
            outcomes += outcome
            state = outcome.state
            assertEquals("No fixed periodic compression at reply $i", TurnKind.ACTION, WorldRules.turnKindDue(state))
        }
        assertEquals(24, state.resident.awakeTurnsSinceCompression)
        assertEquals("Twenty-four awake turns alone no longer trigger a journal", TurnKind.ACTION, WorldRules.turnKindDue(state))
        val nearGuard = state.copy(
            resident = state.resident.copy(
                contextSeedTokens = WorldRules.contextGuardLimit(8192, 1024),
                contextUpdateTokens = 0,
                contextReplyTokens = 0,
            ),
        )
        assertEquals("Token guard starts a journal at 70% of context", TurnKind.JOURNAL, WorldRules.turnKindDue(nearGuard))
        assertEquals(24L, state.slot)
        assertFalse(outcomes.first().lookedAround)
        assertTrue(outcomes.last().contextTotalTokens > outcomes.first().contextTotalTokens)
        assertEquals("One persistent conversation, twenty-four updates", 1, session.startCount)
        assertEquals(23, session.sendCount)
        assertEquals(24, outcomes.last().windowReplies)
    }
}
