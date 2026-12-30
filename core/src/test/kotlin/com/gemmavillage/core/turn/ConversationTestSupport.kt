package com.gemmavillage.core.turn

import com.gemmavillage.core.prompt.ConversationFrame
import com.gemmavillage.core.prompt.EnvironmentUpdate
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.ResidentPrompts

/**
 * Test double for a persistent per-resident conversation. It records system seed/compression
 * frames separately from environment/tool updates so tests can prove that rules/scenery are not
 * re-sent and that only result + alerts arrive after the seed.
 */
class PersistentTestSession(val residentId: String = "resident_1") : ResidentModelSession {
    data class FrameRecord(val kind: FrameKind, val text: String, val options: RoundOptions)
    data class UpdateRecord(val text: String, val result: String, val alerts: List<String>, val options: RoundOptions)

    val frames = ArrayList<FrameRecord>()
    val updates = ArrayList<UpdateRecord>()
    val replies = ArrayList<ModelTurnReply>()
    val transcript = ArrayList<String>()
    val retryPrompts = ArrayList<String>()
    private val queue = ArrayDeque<ModelTurnReply>()
    private var lastUpdate: EnvironmentUpdate? = null

    var startCount = 0
        private set
    var sendCount = 0
        private set
    var retryCount = 0
        private set

    fun enqueue(reply: ModelTurnReply) {
        queue += reply
    }

    fun enqueue(call: com.gemmavillage.core.world.ActionCall, thought: String? = null, text: String = "calling ${call.tool}"): ModelTurnReply {
        val reply = ModelTurnReply(
            calls = listOf(call),
            text = text,
            thought = thought,
            finishReason = "STOP",
            rawText = text,
            thinkingTokens = if (thought != null) 24 else 0,
            outputTokens = 8,
        )
        enqueue(reply)
        return reply
    }

    override fun start(frame: ConversationFrame, options: RoundOptions): ModelTurnReply {
        startCount += 1
        frames += FrameRecord(frame.kind, frame.text, options)
        transcript.clear()
        transcript += "SYSTEM[${frame.kind}]: ${frame.text}"
        lastUpdate = null
        return consume()
    }

    override fun send(update: EnvironmentUpdate, options: RoundOptions): ModelTurnReply {
        sendCount += 1
        updates += UpdateRecord(update.text, update.result, update.alerts, options)
        transcript += "TOOL[environment]: ${update.text}"
        lastUpdate = update
        return consume()
    }

    override fun retry(options: RoundOptions): ModelTurnReply {
        retryCount += 1
        transcript += "RETRY: same environment update, not sent twice"
        return consume()
    }

    override fun retryWithPrompt(options: RoundOptions, promptSuffix: String): ModelTurnReply {
        retryCount += 1
        retryPrompts += promptSuffix
        val text = ResidentPrompts.retryUpdateText(lastUpdate?.text.orEmpty(), promptSuffix)
        transcript += "RETRY: $text"
        return consume()
    }

    fun lastUpdateText(): String = lastUpdate?.text.orEmpty()

    private fun consume(): ModelTurnReply {
        val reply = queue.removeFirstOrNull() ?: ModelTurnReply(text = "", finishReason = "STOP")
        replies += reply
        if (reply.calls.isNotEmpty() || reply.error != null) {
            transcript += "MODEL[$residentId]: thought=${reply.thought.orEmpty()} text=${reply.text}"
        }
        return reply
    }

    fun transcriptText(): String = transcript.joinToString("\n")
}
