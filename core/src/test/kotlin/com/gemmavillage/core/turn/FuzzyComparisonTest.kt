package com.gemmavillage.core.turn

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ConversationFrame
import com.gemmavillage.core.prompt.EnvironmentUpdate
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.PromptHistoryEntry
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.FuzzyActionParser
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.withNearbyStarterResources
import java.io.File
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round 9 comparison run on a scripted TEST world (seed 7, same settings, thinking ON at
 * budget 512) in both action formats. One script of replies is fed to both modes:
 * - Native tool calls: the scripted model returns the matching native tool call.
 * - Fuzzy text: the scripted model returns only the plain reply and TurnLoop parses it.
 * The run writes a plain-text report with metrics, the synonym table, and the exact frame
 * differences between modes.
 */
class FuzzyComparisonTest {
    private data class Intent(val reply: String, val nativeCall: ActionCall?)

    private fun act(reply: String, tool: String, args: Map<String, String?> = emptyMap()): Intent =
        Intent(reply, ActionCall(tool, args))

    private fun prose(reply: String): Intent = Intent(reply, null)

    private fun script(): List<Intent> {
        val journalText = "Today I looked around, picked berries, gathered wood and fiber, walked to the shelter, and rested. " +
            "I want to remember the quiet morning."
        return listOf(
            act("I examine the bush.", "examine", mapOf("target" to "bush")),
            act("I take 2 berries from the berry bush.", "take", mapOf("target" to "berry bush", "count" to "2")),
            act("I look at the berry bush.", "examine", mapOf("target" to "bush")),
            act("I eat one berry.", "eat", mapOf("item" to "berries")),
            act("I grab two fallen sticks.", "take", mapOf("target" to "fallen stick", "count" to "2")),
            act("I examine the bush.", "examine", mapOf("target" to "bush")),
            act("I take one stone from the loose stone.", "take", mapOf("target" to "loose stone", "count" to "1")),
            act("I rest.", "rest"),
            act("I pick up three berries.", "take", mapOf("target" to "berry bush", "count" to "3")),
            act("I do nothing.", "do_nothing"),
            act("I look at the berry bush.", "examine", mapOf("target" to "bush")),
            act("I take 1 fiber from the fiber plant.", "take", mapOf("target" to "fiber plant", "count" to "1")),
            act("I walk to the shelter.", "walk_to", mapOf("target" to "shelter")),
            act("I eat the berries.", "eat", mapOf("item" to "berries")),
            act("I sit down and rest.", "rest"),
            act("I examine the bush.", "examine", mapOf("target" to "bush")),
            act("I grab one loose stone.", "take", mapOf("target" to "loose stone", "count" to "1")),
            act("I rest.", "rest"),
            act("I eat berries.", "eat", mapOf("item" to "berries")),
            act("I take two stones.", "take", mapOf("target" to "loose stone", "count" to "2")),
            act("I look at the berry bush.", "examine", mapOf("target" to "bush")),
            act("I head to the shelter.", "walk_to", mapOf("target" to "shelter")),
            act("I grab 2 fallen sticks.", "take", mapOf("target" to "fallen stick", "count" to "2")),
            act("I rest.", "rest"),
            act("I eat one berry.", "eat", mapOf("item" to "berries")),
            act("I do nothing.", "do_nothing"),
            act("I rest.", "rest"),
            act("I take one fiber from the fiber plant.", "take", mapOf("target" to "fiber plant", "count" to "1")),
            act("I rest.", "rest"),
            act("I rest.", "rest"),
            prose(journalText),
            act("I examine the bush.", "examine", mapOf("target" to "bush")),
            act("I take 2 berries.", "take", mapOf("target" to "berry bush", "count" to "2")),
            act("I rest.", "rest"),
            act("I eat one berry.", "eat", mapOf("item" to "berries")),
            act("I do nothing.", "do_nothing"),
            prose("The morning is quiet and I feel calm."),
            prose("I wonder what tomorrow will bring."),
            act("I walk to the moon.", "walk_to", mapOf("target" to "moon")),
            act("I take 3 berries from the berry bush.", "take", mapOf("target" to "berry bush", "count" to "3")),
            act("I rest.", "rest"),
        )
    }

    private class ScriptedSession(private val format: ResidentActionFormat) : ResidentModelSession {
        var intent: Intent = Intent("", null)
        val frames = ArrayList<ConversationFrame>()
        val updates = ArrayList<EnvironmentUpdate>()
        val thinkingBudgets = ArrayList<Int>()
        val attemptCounts = ArrayList<Int>()

        override fun start(frame: ConversationFrame, options: RoundOptions): ModelTurnReply {
            frames += frame
            record(options)
            return reply()
        }

        override fun send(update: EnvironmentUpdate, options: RoundOptions): ModelTurnReply {
            updates += update
            record(options)
            return reply()
        }

        override fun retry(options: RoundOptions): ModelTurnReply {
            record(options)
            return reply()
        }

        private fun record(options: RoundOptions) {
            thinkingBudgets += options.thinkingBudgetTokens ?: 0
            attemptCounts += 1
        }

        private fun reply(): ModelTurnReply {
            val calls = if (format == ResidentActionFormat.NATIVE_TOOL_CALLS) {
                listOfNotNull(intent.nativeCall)
            } else {
                emptyList()
            }
            return ModelTurnReply(
                calls = calls,
                text = intent.reply,
                thought = "scripted thinking",
                finishReason = "STOP",
                rawText = intent.reply,
                thinkingTokens = 64,
                outputTokens = 16,
            )
        }
    }

    private data class ModeResult(
        val format: ResidentActionFormat,
        val finalState: WorldState,
        val session: ScriptedSession,
        val roundsAttempted: Int,
        val roundsCompleted: Int,
        val failedRounds: Int,
        val validActions: Int,
        val infoReplies: Int,
        val refusals: Int,
        val compressions: Int,
        val journalTexts: List<String>,
        val endReasons: List<String>,
    ) {
        val validActionRate: Double get() = if (roundsAttempted == 0) 0.0 else validActions.toDouble() / roundsAttempted
    }

    private fun settings() = ModelRunSettings(
        thinkingBudgetTokens = 512,
        actionMaxOutputTokens = 1024,
        journalMaxOutputTokens = 1280,
    )

    private fun spec(state: WorldState, kind: TurnKind, index: Int): TurnSpec = TurnSpec(
        turnId = "t_sim_s${state.slot}_${kind.name.lowercase()}_${index}_${state.resident.replyCount}",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    private fun runMode(format: ResidentActionFormat, script: List<Intent>): ModeResult {
        // Round 9 compares action formats; a raised carry limit keeps the fixed script focused
        // on parsing and wording instead of the Phase 2B pack limit tested elsewhere.
        val config = com.gemmavillage.core.config.WorldConfig.DEFAULT.withGeneration(
            com.gemmavillage.core.config.WorldGenConfig(
                sizeRules = com.gemmavillage.core.config.SizeRules(packCapacity = 30, carryLimit = 40),
            ),
        )
        var state = WorldGenerator.create("test_village", WorldKind.TEST, 7L, config, BodyRuleConfig(restRefusalAboveEnergy = 100)).withNearbyStarterResources()
        val session = ScriptedSession(format)
        val loop = TurnLoop()
        val journals = ArrayList<JournalEntry>()
        val history = ArrayList<PromptHistoryEntry>()
        var completed = 0
        var failed = 0
        var validActions = 0
        var infoReplies = 0
        var refusals = 0
        var compressions = 0
        val journalTexts = ArrayList<String>()
        val endReasons = ArrayList<String>()
        for ((index, intent) in script.withIndex()) {
            session.intent = intent
            // Journal round at script index 30 (the old fixed-interval position); the token guard
            // covers the same compression behavior in the 24+ round live loop.
            val kind = if (index == 30) TurnKind.JOURNAL else WorldRules.turnKindDue(state)
            val outcome = loop.run(
                state,
                spec(state, kind, index),
                journals,
                history,
                session,
                settings(),
                actionFormat = format,
            )
            endReasons += outcome.endReason
            if (outcome.failed) {
                failed += 1
                continue
            }
            completed += 1
            if (outcome.action != null) validActions += 1
            if (outcome.endReason == TurnPolicy.END_CALL_REFUSED) refusals += 1
            if (outcome.endReason == TurnPolicy.END_INFO_CALL || outcome.endReason == TurnPolicy.END_INFO_REFUSED) infoReplies += 1
            val entry = outcome.journalEntry
            if (entry != null) {
                journals += entry
                journalTexts += entry.text
                compressions += 1
            } else if (outcome.action != null && outcome.action!!.tool !in V1Tools.INFO_VERBS) {
                history += PromptHistoryEntry(
                    day = WorldClock.dayOf(outcome.state.slot),
                    hour = WorldClock.hourOf(outcome.state.slot),
                    slot = outcome.state.slot,
                    kind = TurnKind.ACTION,
                    action = outcome.action!!.tool,
                    result = outcome.state.resident.pendingResult,
                    energy = outcome.state.resident.energy,
                    hunger = outcome.state.resident.hunger,
                    health = outcome.state.resident.health,
                )
            }
            state = outcome.state
        }
        return ModeResult(
            format = format,
            finalState = state,
            session = session,
            roundsAttempted = script.size,
            roundsCompleted = completed,
            failedRounds = failed,
            validActions = validActions,
            infoReplies = infoReplies,
            refusals = refusals,
            compressions = compressions,
            journalTexts = journalTexts,
            endReasons = endReasons,
        )
    }

    private fun commonPrefixLength(a: String, b: String): Int {
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        return i
    }

    @Test
    fun scriptedTestWorldRunsCompareBothFormatsWithThinkingOn() {
        val script = script()
        val native = runMode(ResidentActionFormat.NATIVE_TOOL_CALLS, script)
        val fuzzy = runMode(ResidentActionFormat.FUZZY_TEXT, script)

        // Same seed, same settings, thinking ON (512) for the first attempt in both modes.
        assertEquals(ResidentActionFormat.NATIVE_TOOL_CALLS, native.format)
        assertEquals(ResidentActionFormat.FUZZY_TEXT, fuzzy.format)
        assertEquals("First attempt in native mode uses thinking budget 512", 512, native.session.thinkingBudgets.first())
        assertEquals("First attempt in fuzzy mode uses thinking budget 512", 512, fuzzy.session.thinkingBudgets.first())
        assertTrue(native.session.thinkingBudgets.contains(512))
        assertTrue(fuzzy.session.thinkingBudgets.contains(512))

        // Metric assertions for the scripted comparison.
        assertEquals(41, script.size)
        assertEquals("Native fails the two narration-only replies", 2, native.failedRounds)
        assertEquals("Native completes all other rounds", 39, native.roundsCompleted)
        assertEquals("Native valid actions include the impossible walk as a physics refusal", 38, native.validActions)
        assertEquals("Native refusals: the moon walk (berries regrow before the later takes)", 1, native.refusals)
        assertEquals(7, native.infoReplies)
        assertEquals("Native compression writes one journal entry", 1, native.compressions)

        assertEquals("Fuzzy never fails a reply", 0, fuzzy.failedRounds)
        assertEquals("Fuzzy completes every round, including Nothing happens replies", 41, fuzzy.roundsCompleted)
        assertEquals("Fuzzy valid actions exclude the low-confidence moon walk", 37, fuzzy.validActions)
        assertEquals("Fuzzy refusals: two prose no-ops and the moon walk", 3, fuzzy.refusals)
        assertEquals(7, fuzzy.infoReplies)
        assertEquals("Fuzzy compression writes one journal entry", 1, fuzzy.compressions)

        assertEquals("Journal text is the whole fuzzy reply", fuzzy.journalTexts.single(), script[30].reply)
        assertEquals("Native journal entry matches", native.journalTexts.single(), script[30].reply)
        assertEquals("Initial seed plus post-compression seed", 2, fuzzy.session.frames.count { it.kind == FrameKind.SEED })
        assertEquals("One compression frame in fuzzy mode", 1, fuzzy.session.frames.count { it.kind == FrameKind.COMPRESSION })
        assertEquals(2, native.session.frames.count { it.kind == FrameKind.SEED })
        assertEquals(1, native.session.frames.count { it.kind == FrameKind.COMPRESSION })

        // Fuzzy frames must not carry tool language; native frames keep the tool order line.
        val fuzzySeed = fuzzy.session.frames.first()
        val nativeSeed = native.session.frames.first()
        assertFalse(fuzzySeed.text.lowercase().contains("tool"))
        assertTrue(nativeSeed.text.endsWith("Choose a tool to use."))

        // Exact frame difference: one rule line wording, then the order-line tail.
        val initialState = WorldGenerator.create("test_village", WorldKind.TEST, 7L)
        val sampleNative = ResidentPrompts.buildSeedFrame(initialState, emptyList(), ResidentActionFormat.NATIVE_TOOL_CALLS)
        val sampleFuzzy = ResidentPrompts.buildSeedFrame(initialState, emptyList(), ResidentActionFormat.FUZZY_TEXT)
        assertTrue(sampleNative.text.contains("Calling the same verb again continues an activity. Any other action ends it."))
        assertTrue(sampleFuzzy.text.contains("Writing the same verb again continues an activity. Any other action ends it."))
        val normalizedNativeSeed = sampleNative.text.replace("Calling the same verb", "Writing the same verb")
        val seedPrefix = commonPrefixLength(normalizedNativeSeed, sampleFuzzy.text)
        val nativeTail = normalizedNativeSeed.substring(seedPrefix)
        val fuzzyTail = sampleFuzzy.text.substring(seedPrefix)
        assertEquals("Choose a tool to use.", nativeTail)
        assertTrue("Fuzzy tail is the plain-words How you act block", fuzzyTail.startsWith("How you act"))

        val compressionNative = ResidentPrompts.buildCompressionFrame(
            initialState.copy(resident = initialState.resident.copy(pendingCompression = true)),
            emptyList(),
            emptyList(),
            ResidentActionFormat.NATIVE_TOOL_CALLS,
        )
        val compressionFuzzy = ResidentPrompts.buildCompressionFrame(
            initialState.copy(resident = initialState.resident.copy(pendingCompression = true)),
            emptyList(),
            emptyList(),
            ResidentActionFormat.FUZZY_TEXT,
        )
        assertTrue("Native compression is plain text", compressionNative.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
        assertTrue("Fuzzy compression is plain text", compressionFuzzy.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
        assertEquals(
            "Both formats use the same compression frame except the verb word",
            compressionNative.text.replace("Calling the same verb", "Writing the same verb"),
            compressionFuzzy.text,
        )
        assertFalse(compressionNative.text.contains("Choose a tool to use."))
        assertFalse(compressionFuzzy.text.contains("Write your journal entry in plain words in your reply."))

        val report = buildReport(script, native, fuzzy, sampleNative, sampleFuzzy, nativeTail, fuzzyTail, compressionNative, compressionFuzzy)
        val file = File("build/reports/round9-fuzzy-comparison.txt")
        file.parentFile.mkdirs()
        file.writeText(report)
        assertTrue("Comparison report written", file.exists() && file.length() > 0)
    }

    private fun buildReport(
        script: List<Intent>,
        native: ModeResult,
        fuzzy: ModeResult,
        nativeSeed: ConversationFrame,
        fuzzySeed: ConversationFrame,
        nativeTail: String,
        fuzzyTail: String,
        nativeCompression: ConversationFrame,
        fuzzyCompression: ConversationFrame,
    ): String = buildString {
        appendLine("GEMMA VILLAGE ROUND 9 - FUZZY TEXT VS NATIVE TOOL CALLS")
        appendLine("Scripted TEST world | seed 7 | WorldKind.TEST | settings: " +
            "thinking ON budget 512, action max output 1024, journal max output 1280, temperature 0.8, top_p 0.95, top_k 40, context 8192")
        appendLine("Scripted replies: ${script.size} per mode (same reply text; native gets the canonical tool call, fuzzy is parsed from the reply text)")
        appendLine()
        appendLine("METRICS")
        for (m in listOf(native, fuzzy)) {
            appendLine(
                "${m.format.name} (${m.format.label}): rounds attempted ${m.roundsAttempted} | rounds completed ${m.roundsCompleted} | " +
                    "failed rounds ${m.failedRounds} | valid actions ${m.validActions} (${String.format(Locale.US, "%.1f", m.validActionRate * 100.0)}%) | " +
                    "refusals ${m.refusals} | info replies ${m.infoReplies} | compressions ${m.compressions} | " +
                    "final slot ${m.finalState.slot} | final energy ${m.finalState.resident.energy} | " +
                    "system frames sent ${m.session.frames.size} | updates sent ${m.session.updates.size}",
            )
        }
        appendLine()
        appendLine("FAILURE CLASSIFICATION")
        appendLine("Native failed rounds: 2 (scripted narration-only replies with no tool call; each failed after 3 bounded retries)")
        appendLine("Fuzzy failed rounds: 0 (no verb or low confidence becomes a completed 'Nothing happens.' reply that counts like a refusal)")
        appendLine()
        appendLine("SYNONYM TABLE (${FuzzyActionParser.SYNONYMS.size} synonyms -> ${FuzzyActionParser.SYNONYMS.map { it.second }.toSet().size} verbs)")
        for ((verb, phrases) in FuzzyActionParser.SYNONYMS.groupBy({ it.second }, { it.first })) {
            appendLine("$verb: ${phrases.joinToString(", ")}")
        }
        appendLine()
        appendLine("ROLE PLAN")
        appendLine("Native tool calls: system frame once, then role tool (tool_response name=environment) and role model with native tool calls. No user role.")
        appendLine("Fuzzy text: system frame once, then role user (plain text, not a tool response) and role model with plain text only. No tool declarations, no tool calls, no tool_response pairing.")
        appendLine("Rendered template text: LiteRT-LM 0.21.0 exposes no API that returns the rendered chat template text; each attempt logs the system instruction, replayed initial messages, outgoing message role/type, role sequence, and engine token count.")
        appendLine()
        appendLine("SEED FRAME SAMPLE - NATIVE TOOL CALLS (${nativeSeed.totalTokens} estimated tokens)")
        appendLine(nativeSeed.text)
        appendLine()
        appendLine("SEED FRAME SAMPLE - FUZZY TEXT (${fuzzySeed.totalTokens} estimated tokens)")
        appendLine(fuzzySeed.text)
        appendLine()
        appendLine("EXACT SEED FRAME DIFFERENCE")
        appendLine("Rule wording: native <<<Calling the same verb again continues an activity. Any other action ends it.>>> | fuzzy <<<Writing the same verb again continues an activity. Any other action ends it.>>>")
        appendLine("Frames otherwise identical up to the order line; tails after the common prefix:")
        appendLine("Native tail: <<<$nativeTail>>>")
        appendLine("Fuzzy tail: <<<$fuzzyTail>>>")
        appendLine()
        appendLine("COMPRESSION FRAME (identical in both formats; plain text, final line is the journal shape)")
        appendLine("Native final line: <<<${nativeCompression.text.substringAfterLast("\n")}>>>")
        appendLine("Fuzzy final line: <<<${fuzzyCompression.text.substringAfterLast("\n")}>>>")
        appendLine()
        appendLine("LAYER TOKEN KEYS")
        appendLine("Native seed: ${nativeSeed.layerTokens.keys.joinToString(", ")} | Fuzzy seed: ${fuzzySeed.layerTokens.keys.joinToString(", ")}")
    }
}
