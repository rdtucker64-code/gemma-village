package com.gemmavillage.core.turn

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ConversationFrame
import com.gemmavillage.core.prompt.EnvironmentUpdate
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.withNearbyBush
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Scripted failed turns on a TEST world. The test session mirrors the live adapter:
 * - only successful replies enter the clean saved transcript (tool message + model reply with
 *   its exact tool calls);
 * - a failed attempt (empty reply, no tool call) is never saved;
 * - retry discards the failed conversation, rebuilds a new conversation from the clean saved
 *   transcript before the failed update, and sends that same update once;
 * - later updates reuse the rebuilt conversation.
 */
class RebuildAfterFailureTest {
    private class RebuildingSession : ResidentModelSession {
        data class Sent(
            val conversationId: Int,
            val path: String,
            val reusedConversation: Boolean,
            val initialMessages: List<TranscriptMessage>,
            val messages: List<TranscriptMessage>,
        )

        private val transcript = ConversationTranscript()
        private var system: TranscriptMessage? = null
        private var conversationId = 0
        private var open = false
        private val queue = ArrayDeque<ModelTurnReply>()
        val sent = ArrayList<Sent>()
        var committedReplies = 0
            private set

        fun enqueue(reply: ModelTurnReply) {
            queue += reply
        }

        fun enqueueSuccess(call: ActionCall, thought: String? = null) {
            queue += ModelTurnReply(
                calls = listOf(call),
                text = "",
                thought = thought,
                finishReason = "STOP",
                rawText = null,
            )
        }

        fun enqueueEmptyFailure() {
            queue += ModelTurnReply(
                calls = emptyList(),
                text = "",
                thought = null,
                finishReason = "STOP",
                rawText = null,
            )
        }

        override fun start(frame: ConversationFrame, options: RoundOptions): ModelTurnReply {
            transcript.openWindow(frame.text)
            val sys = TranscriptMessage(
                TranscriptRole.SYSTEM,
                "system frame (seed/compression; passed as ConversationConfig.systemInstruction)",
                frame.text,
            )
            system = sys
            conversationId += 1
            open = true
            val trigger = ResidentPrompts.ENVIRONMENT_TRIGGER_TEXT
            transcript.prepareTrigger(trigger)
            val incoming = TranscriptMessage(TranscriptRole.TOOL, transcript.updateLabel(), trigger)
            sent += Sent(
                conversationId = conversationId,
                path = "fresh conversation created for this seed system frame",
                reusedConversation = false,
                initialMessages = emptyList(),
                messages = listOf(sys, incoming),
            )
            return consume()
        }

        override fun send(update: EnvironmentUpdate, options: RoundOptions): ModelTurnReply {
            val sys = system
            if (!open || sys == null) return ModelTurnReply(error = "Conversation is not seeded.")
            transcript.prepareUpdate(update.text)
            val history = transcript.savedMessages()
            val incoming = TranscriptMessage(TranscriptRole.TOOL, transcript.updateLabel(), update.text)
            sent += Sent(
                conversationId = conversationId,
                path = "same persistent conversation reused for this environment update",
                reusedConversation = true,
                initialMessages = history,
                messages = listOf(sys) + history + incoming,
            )
            return consume()
        }

        override fun retry(options: RoundOptions): ModelTurnReply {
            val sys = system
            if (!open || sys == null) return ModelTurnReply(error = "Conversation is not seeded.")
            val update = transcript.updatePending() ?: return start(
                ConversationFrame(FrameKind.SEED, sys.text, emptyMap(), 0),
                options,
            )
            transcript.prepareRetry()
            val cleanHistory = transcript.savedMessages()
            conversationId += 1
            open = true
            val incoming = TranscriptMessage(
                TranscriptRole.TOOL,
                transcript.updateLabel() + " (resent once after retry on a rebuilt conversation)",
                update,
            )
            sent += Sent(
                conversationId = conversationId,
                path = "REBUILT conversation from clean saved transcript (failed conversation discarded, never reused)",
                reusedConversation = false,
                initialMessages = cleanHistory,
                messages = listOf(sys) + cleanHistory + incoming,
            )
            return consume()
        }

        override fun close() {
            open = false
            transcript.clear()
        }

        private fun consume(): ModelTurnReply {
            val reply = queue.removeFirstOrNull() ?: ModelTurnReply(text = "", finishReason = "STOP")
            if (reply.error == null && reply.calls.isNotEmpty()) {
                transcript.commit(reply.text, reply.thought, reply.calls)
                committedReplies += 1
            }
            return reply
        }
    }

    private fun spec(state: WorldState, kind: TurnKind = TurnKind.ACTION): TurnSpec = TurnSpec(
        turnId = "t_rebuild_s${state.slot}_${kind.name.lowercase()}_${state.resident.replyCount}",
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

    private fun savedToolCalls(messages: List<TranscriptMessage>): List<ActionCall> =
        messages.filter { it.role == TranscriptRole.MODEL }.flatMap { it.toolCalls }

    @Test
    fun scriptedRunWithForcedMidWindowFailuresRebuildsWithPriorToolCallsAndContinues() {
        var state = WorldGenerator.create("test_village", WorldKind.TEST, 7L, body = BodyRuleConfig(restRefusalAboveEnergy = 100)).withNearbyBush()
        val session = RebuildingSession()
        val loop = TurnLoop()
        val calls = listOf(
            ActionCall("examine", mapOf("target" to "bush")),
            ActionCall("take", mapOf("target" to "berry bush", "count" to "2")),
            ActionCall("rest", emptyMap()),
            ActionCall("do_nothing", emptyMap()),
            ActionCall("examine", mapOf("target" to "bush")),
            ActionCall("eat", mapOf("item" to "berries")),
        )

        // Turn 1 (seed): examine. Saved reply has empty plain text and one tool call.
        session.enqueueSuccess(calls[0], thought = "I examine the bush.")
        val first = loop.run(state, spec(state), emptyList(), emptyList(), session, settings())
        assertFalse(first.failed)
        assertEquals("seed", first.conversationMode)
        assertEquals(TurnPolicy.END_INFO_CALL, first.endReason)
        state = first.state
        val seedConversationId = session.sent.single().conversationId

        // Turn 2 (mid-window): the first attempt returns an empty STOP with no tool call. The
        // failed update must not be saved; the retry rebuilds from the clean transcript, which
        // still holds the saved examine tool call, then the take succeeds.
        session.enqueueEmptyFailure()
        session.enqueueSuccess(calls[1], thought = "I take berries.")
        val second = loop.run(state, spec(state), emptyList(), emptyList(), session, settings())
        assertFalse(second.failed)
        assertEquals(2, second.attempts.size)
        assertEquals(TurnPolicy.END_NO_TOOL_CALL, second.attempts[0].endReason)
        assertNull("Failed attempt produced no tool call", second.attempts[0].call)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, second.attempts[1].endReason)
        assertEquals("Only successful replies are saved", 2, session.committedReplies)

        val rebuild = session.sent.last()
        assertEquals(
            "REBUILT conversation from clean saved transcript (failed conversation discarded, never reused)",
            rebuild.path,
        )
        assertFalse("Retry never reuses the failed conversation", rebuild.reusedConversation)
        assertNotEquals("Rebuild creates a new conversation object", seedConversationId, rebuild.conversationId)
        assertEquals(2, rebuild.initialMessages.size)
        assertEquals(listOf(TranscriptRole.TOOL, TranscriptRole.MODEL), rebuild.initialMessages.map { it.role })
        val replayedModel = rebuild.initialMessages[1]
        assertEquals("Saved tool-only reply keeps empty plain text", "", replayedModel.text)
        assertEquals("Saved prior tool call is replayed exactly", listOf(calls[0]), replayedModel.toolCalls)
        assertEquals(
            listOf(TranscriptRole.SYSTEM, TranscriptRole.TOOL, TranscriptRole.MODEL, TranscriptRole.TOOL),
            rebuild.messages.map { it.role },
        )
        assertTrue(
            "Rebuilt conversation has a clean role sequence",
            GenerationDiagnosticsText.roleProblems(rebuild.messages).isEmpty(),
        )
        assertEquals(
            "The failed attempt added no empty model turn",
            1,
            rebuild.messages.count { it.role == TranscriptRole.MODEL },
        )
        assertEquals(
            "The same environment update is sent once after the saved history",
            second.promptSentText,
            rebuild.messages.last().text,
        )
        assertTrue(rebuild.messages.last().label.contains("resent once"))
        state = second.state

        // Turn 3: the next update reuses the rebuilt conversation and sees both prior tool calls.
        session.enqueueSuccess(calls[2], thought = "I rest.")
        val third = loop.run(state, spec(state), emptyList(), emptyList(), session, settings())
        assertFalse(third.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, third.endReason)
        val continued = session.sent.last()
        assertEquals("Conversation stays on the rebuilt object", rebuild.conversationId, continued.conversationId)
        assertTrue(continued.reusedConversation)
        assertEquals(listOf(calls[0], calls[1]), savedToolCalls(continued.initialMessages))
        assertTrue(GenerationDiagnosticsText.roleProblems(continued.messages).isEmpty())
        state = third.state

        // Turn 4: a second forced mid-window failure rebuilds again with all prior tool calls.
        session.enqueueEmptyFailure()
        session.enqueueSuccess(calls[3], thought = "I stay still.")
        val fourth = loop.run(state, spec(state), emptyList(), emptyList(), session, settings())
        assertFalse(fourth.failed)
        assertEquals(2, fourth.attempts.size)
        val rebuildAgain = session.sent.last()
        assertTrue(rebuildAgain.path.startsWith("REBUILT conversation"))
        assertFalse(rebuildAgain.reusedConversation)
        assertNotEquals(rebuild.conversationId, rebuildAgain.conversationId)
        assertEquals(listOf(calls[0], calls[1], calls[2]), savedToolCalls(rebuildAgain.initialMessages))
        assertTrue(GenerationDiagnosticsText.roleProblems(rebuildAgain.messages).isEmpty())
        assertEquals(
            "The failed turn is absent from the second rebuild",
            3,
            rebuildAgain.messages.count { it.role == TranscriptRole.MODEL },
        )
        state = fourth.state

        // Turns 5 and 6: the run continues normally on the second rebuilt conversation.
        session.enqueueSuccess(calls[4], thought = "I examine the bush.")
        val fifth = loop.run(state, spec(state), emptyList(), emptyList(), session, settings())
        assertFalse(fifth.failed)
        assertEquals(TurnPolicy.END_INFO_CALL, fifth.endReason)
        state = fifth.state

        session.enqueueSuccess(calls[5], thought = "I eat berries.")
        val sixth = loop.run(state, spec(state), emptyList(), emptyList(), session, settings())
        assertFalse(sixth.failed)
        assertEquals(TurnPolicy.END_ACTION_APPLIED, sixth.endReason)
        state = sixth.state

        val finalSend = session.sent.last()
        assertEquals(rebuildAgain.conversationId, finalSend.conversationId)
        assertTrue(finalSend.reusedConversation)
        assertEquals(
            listOf(calls[0], calls[1], calls[2], calls[3], calls[4]),
            savedToolCalls(finalSend.initialMessages),
        )
        assertTrue(GenerationDiagnosticsText.roleProblems(finalSend.messages).isEmpty())
        assertEquals("Two forced failures, two rebuilds", 2, session.sent.count { it.path.startsWith("REBUILT") })
        assertEquals("All six successful replies were saved", 6, session.committedReplies)
        assertTrue("World time moved forward after recovery", state.slot > first.state.slot)
        assertTrue("Nothing from the failed attempts is an empty model turn", session.sent.all { sent ->
            sent.messages.none { message ->
                message.role == TranscriptRole.MODEL &&
                    message.text.isEmpty() &&
                    message.toolCalls.isEmpty() &&
                    message.channels.values.all { it.isBlank() }
            }
        })
    }
}
