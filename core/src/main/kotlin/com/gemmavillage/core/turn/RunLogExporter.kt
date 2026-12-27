package com.gemmavillage.core.turn

import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldSpeed
import java.time.Instant
import java.util.Locale

/** Run metadata for the single-file plain-text run log. */
data class RunLogMeta(
    val worldId: String,
    val worldKind: String,
    val seed: Long,
    val modelId: String,
    val backend: String,
    val actionFormat: String,
    val thinkingEnabled: Boolean,
    val thinkingBudgetTokens: Int,
    val actionMaxOutputTokens: Int,
    val journalMaxOutputTokens: Int,
    val temperature: Double = 0.8,
    val topP: Double = 0.95,
    val topK: Int = 40,
    val contextTokens: Int = 8192,
    val clockSpeed: String,
    val replyDelayMs: Long = WorldClock.DEFAULT_REPLY_DELAY_MS,
    val tickMs: Long,
    val worldCreatedAtMs: Long,
    val runStartedAtMs: Long?,
    val runEndedAtMs: Long?,
    val modelSha256: String = "",
    val promptVersion: String = "",
    val bodyConfig: String = "",
    val weatherConfig: String = "",
    val nextSlotRule: String = "",
    val clockConfig: String = "",
    val residentName: String = "",
    val updateVoice: String = ResidentUpdateVoice.SECOND_PERSON.name,
    val generationConfig: String = "",
    val promptConfig: String = "",
    val phenomenaConfig: String = "",
    val minutesPerActionReply: Int = WorldClock.MINUTES_PER_TURN,
)

data class RunLogCall(
    val tool: String,
    val argsJson: String,
    val applied: Boolean,
    val resultText: String,
)

data class RunLogRound(
    val order: Int,
    val turnId: String,
    val createdAtMs: Long,
    val completedAtMs: Long?,
    val slot: Long,
    val day: Int,
    val hour: Int,
    val kind: String,
    val status: String,
    val endReason: String?,
    val bodyStats: String,
    val perceptionSummary: String,
    val thought: String?,
    val modelText: String,
    val calls: List<RunLogCall>,
    val noActionReason: String?,
    val warnings: List<String>,
    val journalEntries: List<String>,
    val durationMs: Long,
    val promptLayerTokens: Map<String, Int> = emptyMap(),
    val promptTotalTokens: Int = 0,
    val attempts: List<String> = emptyList(),
    val rawOutput: String = "",
    val finishReason: String? = null,
    val thinkingTokens: Int = 0,
    val outputTokens: Int = 0,
    val conversationMode: String = "",
    val contextSeedTokens: Int = 0,
    val contextUpdateTokens: Int = 0,
    val contextReplyTokens: Int = 0,
    val contextTotalTokens: Int = 0,
    val windowReplies: Int = 0,
    val timeAdvancedMinutes: Int = 0,
    val wakeReason: String? = null,
    /** Exact seed/compression frame or environment update text sent to her that round. */
    val promptText: String = "",
    /** First tool-role environment payload after a seed/compression frame (empty on updates). */
    val triggerText: String = "",
)

data class RunLogJournal(
    val residentId: String,
    val day: Int,
    val slot: Long,
    val text: String,
)

data class RunLogIntervention(
    val atMs: Long,
    val kind: String,
    val slot: Long,
    val text: String,
)

/**
 * Builds the plain-text test run log. One file, chronological rounds, metadata first, then every
 * round with timestamp, body stats, perception summary, prompt token counts by layer, raw model
 * output, finish reason, thinking/output token counts, attempts, chain of thought, tool call,
 * world result, journal entries, and warnings/loop flags. Journals and interventions follow.
 * The file starts with a UTF-8 byte order mark and uses ASCII "|" separators.
 */
object RunLogExporter {
    const val BOM = "\uFEFF"

    fun build(
        meta: RunLogMeta,
        rounds: List<RunLogRound>,
        journals: List<RunLogJournal>,
        interventions: List<RunLogIntervention>,
    ): String = buildString {
        append(BOM)
        appendLine("GEMMA VILLAGE RUN LOG")
        appendLine("==== 1. WORLD PARAMETERS (LOCKED AT WORLD CREATION) ====")
        appendLine("World: ${meta.worldId} (${meta.worldKind})")
        if (meta.residentName.isNotBlank()) appendLine("Resident: ${meta.residentName}")
        appendLine("Seed: ${meta.seed}")
        appendLine("Model: ${meta.modelId} | backend ${meta.backend} | format ${meta.actionFormat} | sha256 ${meta.modelSha256.ifBlank { "(none)" }}")
        val actionFormat = ResidentActionFormat.fromStored(meta.actionFormat)
        appendLine("Action format: ${meta.actionFormat} (${actionFormat.label}) | ${actionFormat.description}")
        val storedVoice = meta.updateVoice.ifBlank { ResidentUpdateVoice.SECOND_PERSON.name }
        val updateVoice = ResidentUpdateVoice.fromStored(storedVoice)
        appendLine("Update voice: $storedVoice (${updateVoice.label}) | ${updateVoice.description}")
        appendLine(
            "Rendered chat template text: not exposed by LiteRT-LM 0.21.0 | each Attempt logs the system instruction, " +
                "replayed initial messages, exact outgoing message role and type, conversation roles, and token counts",
        )
        appendLine("Prompt version: ${meta.promptVersion.ifBlank { "(none)" }}")
        appendLine(
            "Thinking: " + (if (meta.thinkingEnabled) "enabled" else "disabled") +
                " | budget ${meta.thinkingBudgetTokens} tokens per round | retries reduce then disable thinking",
        )
        appendLine("Max output: ${meta.actionMaxOutputTokens} tokens (action rounds), ${meta.journalMaxOutputTokens} tokens (journal round)")
        appendLine(
            "Sampling: temperature ${twoDecimals(meta.temperature)} | top_p ${twoDecimals(meta.topP)} | top_k ${meta.topK}",
        )
        appendLine("Context: ${meta.contextTokens} tokens")
        val actionMinutes = meta.minutesPerActionReply
        appendLine(
            "Flat time: $actionMinutes in-world minutes per action reply | information-only reply +0 | " +
                "second consecutive information-only reply +$actionMinutes | physics refusal +0 first, +$actionMinutes second in a row, " +
                "no effort energy cost | sleep resolves to wake in one reply",
        )
        appendLine(
            "Conversation: one persistent conversation per resident | seed/system frame once per window | " +
                "later replies add only result + new threshold alerts | compression resets the window",
        )
        appendLine(
            "Adapter diagnostics: logged under each Attempt | raw LiteRT-LM stream chunks and callback timestamps, " +
                "role sequence and engine token count before each generation, last ~50 tokens of context, and " +
                "sampler/thinking/max-output values passed to the engine",
        )
        appendLine(
            "Reply pacing: ${WorldClock.replyDelayLabel(meta.replyDelayMs)} after each reply ends before the next prompt | " +
                "range ${WorldClock.MIN_REPLY_DELAY_MS / 1000L}-${WorldClock.MAX_REPLY_DELAY_MS / 1000L} s, " +
                "step ${WorldClock.REPLY_DELAY_STEP_MS / 1000L} s | real time only; advances no in-world time",
        )
        if (meta.clockConfig.isNotBlank()) appendLine("Clock config: ${meta.clockConfig}")
        if (meta.phenomenaConfig.isNotBlank()) appendLine("Phenomenon names: ${meta.phenomenaConfig}")
        if (meta.generationConfig.isNotBlank()) appendLine("World generation params: ${meta.generationConfig}")
        if (meta.promptConfig.isNotBlank()) appendLine("Prompt params: ${meta.promptConfig}")
        if (meta.bodyConfig.isNotBlank()) appendLine("Body config: ${meta.bodyConfig}")
        if (meta.weatherConfig.isNotBlank()) appendLine("Weather config: ${meta.weatherConfig}")
        val speed = runCatching { WorldSpeed.valueOf(meta.clockSpeed) }.getOrNull()
        val policy = if (meta.nextSlotRule.isNotBlank()) {
            meta.nextSlotRule
        } else if (speed == WorldSpeed.FAST) {
            "next prompt starts after the configured reply delay; no reply is skipped"
        } else {
            "next prompt starts after the configured reply delay; real time only, no in-world time added"
        }
        appendLine(
            "Clock: ${meta.clockSpeed} | ${WorldClock.replyDelayLabel(meta.replyDelayMs)} reply delay after each reply ends | " +
                "observer poll ${meta.tickMs} ms (${meta.tickMs / 1000L} Hz) | $policy",
        )
        appendLine("World created: ${time(meta.worldCreatedAtMs)}")
        appendLine("Run start: ${meta.runStartedAtMs?.let { time(it) } ?: "(no rounds yet)"}")
        appendLine("Run end: ${meta.runEndedAtMs?.let { time(it) } ?: "(running or no rounds yet)"}")
        appendLine("Rounds: ${rounds.size}")
        appendLine()

        appendLine("==== 2. ALL INTERRUPTIONS AND THEIR REASONS ====")
        val interruptionLines = ArrayList<String>()
        for (item in interventions.sortedBy { it.atMs }) {
            interruptionLines += "${time(item.atMs)} | ${item.kind} | slot ${item.slot} | reason: ${oneLine(item.text)}"
        }
        for (round in rounds.sortedBy { it.order }) {
            val wake = round.wakeReason?.takeIf { it.isNotBlank() }
            if (wake != null) {
                interruptionLines += "${time(round.completedAtMs ?: round.createdAtMs)} | WAKE | slot ${round.slot} | round ${round.order} | " +
                    "reason: ${oneLine(wake)}"
            }
            if (!round.endReason.isNullOrBlank()) {
                interruptionLines += "${time(round.completedAtMs ?: round.createdAtMs)} | TURN END | slot ${round.slot} | round ${round.order} | " +
                    "status ${round.status} | reason: ${oneLine(round.endReason)}"
            }
        }
        if (interruptionLines.isEmpty()) {
            appendLine("(none)")
        } else {
            for (line in interruptionLines) appendLine(line)
        }
        appendLine()

        appendLine("==== 3. TURN-BY-TURN WORLD LOG ====")
        if (rounds.isEmpty()) {
            appendLine("(no rounds)")
        } else {
            for (round in rounds.sortedBy { it.order }) appendLine(turnByTurnLine(round))
        }
        appendLine()

        appendLine("==== 4. VERBOSE TURN LOG (EXACT PROMPT, CHAIN OF THOUGHT, OUTPUT, WORLD CHANGE, DURATION) ====")
        if (rounds.isEmpty()) {
            appendLine("(no rounds)")
        } else {
            for (round in rounds.sortedBy { it.order }) {
                appendLine("==== ROUND ${round.order} ====")
                appendLine("Turn ID: ${round.turnId}")
                appendLine("Timestamp: ${time(round.createdAtMs)}" + (round.completedAtMs?.let { " | finished ${time(it)}" } ?: ""))
                appendLine(
                    "Clock: ${WorldClock.clockLabel(round.slot)} (slot ${round.slot})" +
                        " | ${round.kind.lowercase()} | ${round.status}" +
                        (round.endReason?.let { " | $it" } ?: ""),
                )
                appendLine("Looked around: ${if (round.calls.any { it.tool == "look_around" && it.applied }) "yes" else "no"}")
                appendLine("Duration: ${round.durationMs} ms")
                appendLine("Body: ${round.bodyStats.ifBlank { "(none)" }}")
                appendLine("Perception: ${round.perceptionSummary.ifBlank { "(none)" }}")
                appendLine(
                    "Conversation: ${round.conversationMode.ifBlank { "(unknown)" }} | context seed ${round.contextSeedTokens} | " +
                        "updates ${round.contextUpdateTokens} | replies ${round.contextReplyTokens} | " +
                        "context total ${round.contextTotalTokens} | window replies ${round.windowReplies}",
                )
                appendLine("Time advanced: ${round.timeAdvancedMinutes} in-world minutes")
                if (!round.wakeReason.isNullOrBlank()) appendLine("Wake reason: ${oneLine(round.wakeReason)}")
                if (round.promptLayerTokens.isNotEmpty() || round.promptTotalTokens > 0) {
                    val known = listOf("rules", "journal", "events", "state", "result", "alerts", "action")
                    val keys = known.filter { it in round.promptLayerTokens } +
                        round.promptLayerTokens.keys.filter { it !in known }
                    val layerText = keys.joinToString(" | ") { key -> "$key ${round.promptLayerTokens[key] ?: 0}" }
                    appendLine("Message tokens: $layerText | total ${round.promptTotalTokens}")
                }
                appendLine("Finish reason: ${round.finishReason ?: "(none)"}")
                appendLine("Tokens: thinking ${round.thinkingTokens} | output ${round.outputTokens}")
                val promptLabel = when (round.conversationMode) {
                    "seed" -> "Prompt sent (seed system frame):"
                    "compression" -> "Prompt sent (compression system frame):"
                    "update" -> "Prompt sent (environment update):"
                    else -> "Prompt sent:"
                }
                if (round.promptText.isNotBlank()) {
                    appendLine(promptLabel)
                    appendLine(round.promptText)
                }
                if (round.triggerText.isNotBlank()) {
                    if (actionFormat == ResidentActionFormat.FUZZY_TEXT) {
                        appendLine("First message (role user, plain text): ${oneLine(round.triggerText)}")
                    } else {
                        appendLine("First tool message (role tool): ${triggerPayload(round.triggerText)}")
                    }
                }
                val rawLine = when {
                    round.rawOutput.isNotBlank() -> verbatim(round.rawOutput)
                    round.attempts.isNotEmpty() ->
                        "(adapter returned no raw output; see Attempts for finish reason, tokens, and errors)"
                    else -> "(no model reply generated)"
                }
                appendLine("Raw model output: $rawLine")
                val actual = round.modelText.takeIf { it.isNotBlank() } ?: round.rawOutput.ifBlank { "(none)" }
                appendLine("Actual output: ${verbatim(actual)}")
                if (round.attempts.isNotEmpty()) {
                    appendLine("Attempts:")
                    for (attempt in round.attempts) {
                        for (line in attempt.lines()) appendLine("  $line")
                    }
                }
                appendLine("Chain of thought: ${round.thought?.takeIf { it.isNotBlank() }?.let { verbatim(it) } ?: "(none recorded)"}")
                if (round.modelText.isNotBlank()) appendLine("Model text: ${verbatim(round.modelText)}")
                appendLine("World-state change / action taken:")
                if (round.calls.isEmpty()) {
                    appendLine(RoundCardText.noActionLine(round.endReason, round.noActionReason))
                } else {
                    for (call in round.calls) {
                        appendLine(RoundCardText.actionHeading(call.tool, call.argsJson))
                        appendLine(RoundCardText.resultLine(call.resultText))
                        if (!call.applied) appendLine(RoundCardText.refusedLine())
                    }
                }
                if (round.journalEntries.isEmpty()) {
                    appendLine("Journal entries: (none this round)")
                } else {
                    appendLine("Journal entries:")
                    for (entry in round.journalEntries) appendLine("  - ${oneLine(entry)}")
                }
                if (round.warnings.isEmpty()) {
                    appendLine("Warnings: (none)")
                } else {
                    appendLine("Warnings / loop flags:")
                    for (warning in round.warnings) appendLine("  - ${oneLine(warning)}")
                }
                appendLine()
            }
        }

        appendLine("==== JOURNALS (observer only; written when prompted; private from other residents) ====")
        if (journals.isEmpty()) {
            appendLine("(none)")
        } else {
            for (entry in journals.sortedWith(compareBy({ it.day }, { it.slot }, { it.residentId }))) {
                appendLine("[Day ${entry.day} | slot ${entry.slot}] ${entry.residentId}: ${oneLine(entry.text)}")
            }
        }
        appendLine()

        appendLine("==== SUMMARY ====")
        val thoughts = rounds.mapNotNull { it.thought?.takeIf { text -> text.isNotBlank() } }
        val userMentions = thoughts.sumOf { Regex("(?i)the user").findAll(it).count() }
        val seedFrames = rounds.count { it.conversationMode == "seed" }
        val updateFrames = rounds.count { it.conversationMode == "update" }
        val compressionFrames = rounds.count { it.conversationMode == "compression" }
        val maxContext = rounds.maxOfOrNull { it.contextTotalTokens } ?: 0
        val compressionEntries = rounds.filter { it.conversationMode == "compression" }.flatMap { it.journalEntries }.size
        val wakeCounts = rounds.mapNotNull { it.wakeReason?.takeIf { reason -> reason.isNotBlank() } }
            .groupingBy { it }.eachCount()
        appendLine("Thought mentions of \"the user\": $userMentions across ${thoughts.size} chain-of-thought lines")
        appendLine(
            "Context tokens: max context total $maxContext | seed frames $seedFrames | updates $updateFrames | " +
                "compression prompts $compressionFrames",
        )
        appendLine(
            "Wake reasons: " + if (wakeCounts.isEmpty()) "(none)" else wakeCounts.entries.joinToString(" | ") { "${it.key} x${it.value}" },
        )
        appendLine("Compression entries: $compressionEntries written (listed in JOURNALS)")
    }

    /** One compact line per turn: what Gemma actually did and what changed in the world. */
    private fun turnByTurnLine(round: RunLogRound): String {
        val action = if (round.calls.isEmpty()) {
            val line = RoundCardText.noActionLine(round.endReason, round.noActionReason)
            "no action | ${oneLine(line)}"
        } else {
            round.calls.joinToString("; ") { call ->
                val outcome = if (call.applied) "applied" else "refused/not applied"
                val result = oneLine(call.resultText).take(240)
                "${call.tool} ${oneLine(call.argsJson)} -> $outcome: $result"
            }
        }
        return "ROUND ${round.order} | ${round.turnId} | ${time(round.createdAtMs)} | ${WorldClock.clockLabel(round.slot)} (slot ${round.slot}) | " +
            "${round.kind.lowercase()} | ${round.status}" +
            (round.endReason?.let { " ($it)" } ?: "") +
            " | ${round.durationMs} ms | time advanced ${round.timeAdvancedMinutes} min | action: $action"
    }

    @Suppress("unused")
    private fun unusedHourFormat(): String = String.format(Locale.US, "%02d:00", 0)

    private fun twoDecimals(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun time(ms: Long): String = Instant.ofEpochMilli(ms).toString()

    private fun oneLine(text: String): String =
        text.replace('\n', ' ').replace('\r', ' ').replace('·', '|')

    /** Whole text, no truncation; keeps line breaks and ASCII-only separators. */
    private fun verbatim(text: String): String = text.replace('·', '|')

    /** Exact tool-role environment payload sent as the first message after a system frame. */
    private fun triggerPayload(text: String): String {
        val escaped = text.replace("\\", "\\\\").replace("\"", "\\\"")
        return "environment {\"value\":\"$escaped\"}"
    }
}
