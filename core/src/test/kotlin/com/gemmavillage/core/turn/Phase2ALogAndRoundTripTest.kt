package com.gemmavillage.core.turn

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.FoodConfig
import com.gemmavillage.core.config.ItemSize
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.SizeRules
import com.gemmavillage.core.config.ThingNames
import com.gemmavillage.core.config.WeatherFrequencies
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.config.WorldGenConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ConversationFrame
import com.gemmavillage.core.prompt.PromptBudget
import com.gemmavillage.core.prompt.EnvironmentUpdate
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.BodySensations
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldSnapshot
import com.gemmavillage.core.world.WorldState
import com.gemmavillage.core.world.WorldWeather
import com.gemmavillage.core.world.withNearbyBush
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 2A: scripted TEST-world run with non-default creation values, a new-format sample log,
 * and a save/reopen check proving the values are intact and locked after turns.
 */
class Phase2ALogAndRoundTripTest {
    private data class Intent(val reply: String, val call: ActionCall)

    private fun act(reply: String, tool: String, args: Map<String, String?> = emptyMap()): Intent =
        Intent(reply, ActionCall(tool, args))

    private class ScriptedSession : ResidentModelSession {
        var reply: ModelTurnReply = ModelTurnReply(text = "", finishReason = "STOP", rawText = "")
        val starts = ArrayList<ConversationFrame>()
        val updates = ArrayList<EnvironmentUpdate>()

        override fun start(frame: ConversationFrame, options: RoundOptions): ModelTurnReply {
            starts += frame
            return reply
        }

        override fun send(update: EnvironmentUpdate, options: RoundOptions): ModelTurnReply {
            updates += update
            return reply
        }

        override fun retry(options: RoundOptions): ModelTurnReply = reply
    }

    private fun customConfig(): WorldConfig = WorldConfig.DEFAULT
        .withPhenomenonLabel(Phenomenon.RAIN, "drizzle")
        .withGeneration(
            WorldGenConfig(
                names = ThingNames()
                    .withLabel("item.berries", "nightberries")
                    .withLabel("terrain.meadow", "grassland"),
                food = FoodConfig(hungerDelta = mapOf("berries" to 10), healthDelta = mapOf("berries" to 2)),
                weatherFrequencies = WeatherFrequencies().withDay(Phenomenon.RAIN, 25),
                resourceScarcity = 0.25,
                regrowthRate = 1.0,
                yieldPerTake = 2.0,
                depletionEnabled = false,
                coldEnergyMultiplier = 1.5,
                wetEnergyMultiplier = 2.0,
                minutesPerActionReply = 30,
                itemSizes = mapOf(
                    "berries" to ItemSize.SMALL.name,
                    "wood" to ItemSize.LARGE.name,
                    "fiber" to ItemSize.SMALL.name,
                    "stone" to ItemSize.MEDIUM.name,
                ),
                sizeRules = SizeRules(packCapacity = 24, carryLimit = 12, notTakeable = ItemSize.MEDIUM),
            ),
        )
        .withPrompts(
            PromptConfig(
                sections = com.gemmavillage.core.config.PromptSectionSettings(
                    worldRules = com.gemmavillage.core.config.PromptSection("Only outside readers can see this journal."),
                    journalPrompt = com.gemmavillage.core.config.PromptSection("What do you keep from today?"),
                ),
                hiddenVerbs = listOf("sleep"),
            ),
        )

    private fun customBody(): BodyRuleConfig = BodyRuleConfig()
        .withStatName("energy", "Vigor")
        .withStatName("hunger", "Appetite")
        .withSensationText(BodySensations.KEY_HUNGER_EMPTY, "Your belly rumbles.")
        .copy(
            startEnergy = 80,
            startHunger = 40,
            startHealth = 90,
            restEnergyPerTurn = 2,
            restMaxEnergyPerAwakePeriod = 4,
            restRefusalAboveEnergy = 100,
            longRestTurns = 24,
            longRestEnergyPerTurn = 5,
            spentEnergyThreshold = 22,
            collapseWakeEnergy = 35,
        )

    @Test
    fun scriptedTestWorldWithNonDefaultValuesWritesTheNewFormatSampleLogAndReopensLocked() {
        val config = customConfig()
        val body = customBody()
        val seed = 11L
        var state = WorldGenerator.create("test_village", WorldKind.TEST, seed, config, body, residentName = "Nova").withNearbyBush()
        // Confirm creation values and prompt effects before the run.
        assertEquals("Nova", state.resident.name)
        assertEquals(80, state.resident.energy)
        assertEquals(40, state.resident.hunger)
        assertEquals(30, state.config.generation.minutesPerActionReply)
        assertFalse("Hidden verb is not offered", V1Tools.offeredIn(state, TurnKind.ACTION).contains("sleep"))
        assertTrue(V1Tools.offeredIn(state, TurnKind.ACTION).contains("rest"))
        val seedFrame = ResidentPrompts.buildSeedFrame(state, emptyList(), ResidentActionFormat.NATIVE_TOOL_CALLS, ResidentUpdateVoice.NAME_ADDRESSED)
        assertEquals("Nova, you are awake.", seedFrame.triggerText)
        assertTrue(seedFrame.text.endsWith(PromptConfig.DEFAULT_ORDER_LINE))
        assertTrue(seedFrame.text.contains("Only outside readers can see this journal."))
        assertTrue(ResidentPrompts.buildCompressionFrame(state, emptyList()).text.endsWith("\n\nWhat do you keep from today?"))

        val script = listOf(
            act("I examine the bush.", "examine", mapOf("target" to "bush")),
            act("I take 2 berries.", "take", mapOf("target" to "berry bush", "count" to "2")),
            act("I walk to the moon.", "walk_to", mapOf("target" to "moon")),
            act("I rest.", "rest"),
        )
        val session = ScriptedSession()
        val loop = TurnLoop()
        val journals = ArrayList<JournalEntry>()
        val rounds = ArrayList<RunLogRound>()
        val settings = ModelRunSettings(thinkingBudgetTokens = 512, actionMaxOutputTokens = 1024, journalMaxOutputTokens = 1280)
        val startedAt = 1_800_000_000_000L
        val initialConfigJson = state.config.toJson()
        val initialBodyJson = state.body.toString()
        for ((index, intent) in script.withIndex()) {
            val kind = WorldRules.turnKindDue(state)
            session.reply = ModelTurnReply(
                calls = listOf(intent.call),
                text = intent.reply,
                thought = if (index == 0) "I see a nightberry bush at my feet." else "scripted thinking for ${intent.call.tool}",
                finishReason = "STOP",
                rawText = intent.reply,
                thinkingTokens = 64,
                outputTokens = 16,
            )
            val spec = TurnSpec(
                turnId = "t_phase2a_${state.slot}_${kind.name.lowercase()}_$index",
                worldId = state.worldId,
                residentId = state.resident.id,
                slot = state.slot,
                day = WorldClock.dayOf(state.slot),
                hour = WorldClock.hourOf(state.slot),
                kind = kind,
            )
            val beforeMs = System.nanoTime()
            val outcome = loop.run(
                state,
                spec,
                journals,
                emptyList(),
                session,
                settings,
                actionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS,
                updateVoice = ResidentUpdateVoice.NAME_ADDRESSED,
            )
            val measuredMs = ((System.nanoTime() - beforeMs) / 1_000_000L).coerceAtLeast(1L)
            assertFalse("round ${index + 1} failed", outcome.failed)
            val argsJson = intent.call.arguments.entries.joinToString(", ", "{", "}") { (k, v) -> "\"$k\":\"$v\"" }
            rounds += RunLogRound(
                order = index + 1,
                turnId = spec.turnId,
                createdAtMs = startedAt + index * 1000L,
                completedAtMs = startedAt + index * 1000L + measuredMs,
                slot = state.slot,
                day = WorldClock.dayOf(state.slot),
                hour = WorldClock.hourOf(state.slot),
                kind = kind.name,
                status = "COMPLETE",
                endReason = outcome.endReason,
                bodyStats = ResidentPrompts.bodyStatsLine(state),
                perceptionSummary = ResidentPrompts.perceptionSummary(state),
                thought = outcome.thought,
                modelText = outcome.modelText,
                calls = listOf(
                    RunLogCall(
                        tool = intent.call.tool,
                        argsJson = argsJson,
                        applied = outcome.callResult?.applied == true,
                        resultText = outcome.callResult?.resultText.orEmpty(),
                    ),
                ),
                noActionReason = outcome.noActionReason,
                warnings = outcome.warnings,
                journalEntries = emptyList(),
                durationMs = measuredMs,
                promptLayerTokens = outcome.promptLayerTokens,
                promptTotalTokens = outcome.promptTotalTokens,
                attempts = outcome.attempts.map { it.toString() },
                rawOutput = outcome.rawOutput,
                finishReason = outcome.finishReason,
                thinkingTokens = outcome.thinkingTokens,
                outputTokens = outcome.outputTokens,
                conversationMode = outcome.conversationMode,
                contextSeedTokens = outcome.contextSeedTokens,
                contextUpdateTokens = outcome.contextUpdateTokens,
                contextReplyTokens = outcome.contextReplyTokens,
                contextTotalTokens = outcome.contextTotalTokens,
                windowReplies = outcome.windowReplies,
                timeAdvancedMinutes = outcome.timeAdvancedMinutes,
                wakeReason = outcome.wakeReason,
                promptText = outcome.promptSentText,
                triggerText = outcome.triggerText,
            )
            state = outcome.state
        }
        // Time advanced by the configured 30 minutes per action reply.
        assertEquals(30, rounds[1].timeAdvancedMinutes)
        assertEquals(30, rounds[3].timeAdvancedMinutes)
        assertEquals(4L, state.slot)
        assertEquals("Nova", state.resident.name)
        assertEquals("Vigor", state.body.statName("energy", "Energy"))
        // Start 80; take at the dry shelter in rain costs 2 (no rain effort extra); rest adds 0.
        assertEquals(78, state.resident.energy)

        // Locked: the config and body are unchanged by the run and survive save/reopen.
        assertEquals(initialConfigJson, state.config.toJson())
        assertEquals(initialBodyJson, state.body.toString())
        val reopened = WorldSnapshot.decode(WorldSnapshot.encode(state))
        assertEquals(config, reopened.config)
        assertEquals(body, reopened.body)
        assertEquals("Nova", reopened.resident.name)
        assertEquals("Only outside readers can see this journal.", reopened.config.prompts.sections.worldRules.text)
        assertEquals("What do you keep from today?", reopened.config.prompts.sections.journalPrompt.text)
        assertEquals(listOf("sleep"), reopened.config.prompts.hiddenVerbs)
        assertEquals(30, reopened.config.generation.minutesPerActionReply)
        assertEquals(1.5, reopened.config.generation.coldEnergyMultiplier, 0.0)
        assertEquals(2.0, reopened.config.generation.wetEnergyMultiplier, 0.0)
        assertEquals(2.0, reopened.config.generation.yieldPerTake, 0.0)
        assertEquals(0.25, reopened.config.generation.resourceScarcity, 0.0)
        assertEquals(1.0, reopened.config.generation.regrowthRate, 0.0)
        assertFalse(reopened.config.generation.depletionEnabled)
        assertEquals(SizeRules(24, 12, ItemSize.MEDIUM), reopened.config.generation.sizeRules)
        assertEquals(ItemSize.LARGE, reopened.config.generation.sizeOf("wood"))
        assertEquals("drizzle", reopened.config.phenomena.labelFor(Phenomenon.RAIN))
        assertEquals("nightberries", reopened.config.generation.names.label("item.berries", "berries"))
        assertEquals(80 - (rounds.count { it.timeAdvancedMinutes >= 30 } * 0), reopened.body.startEnergy)

        val meta = RunLogMeta(
            worldId = "test_village",
            worldKind = WorldKind.TEST.name,
            seed = seed,
            modelId = "gemma-4-e2b-official",
            backend = "GPU",
            actionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS.name,
            updateVoice = ResidentUpdateVoice.NAME_ADDRESSED.name,
            thinkingEnabled = true,
            thinkingBudgetTokens = 512,
            actionMaxOutputTokens = 1024,
            journalMaxOutputTokens = 1280,
            clockSpeed = "FAST",
            tickMs = 1000L,
            worldCreatedAtMs = startedAt,
            runStartedAtMs = startedAt,
            runEndedAtMs = startedAt + 5000L,
            promptVersion = PromptBudget.VERSION,
            residentName = state.resident.name,
            phenomenaConfig = Phenomenon.entries.joinToString(" | ") { "${it.key}=${state.config.phenomena.labelFor(it)}" },
            generationConfig = state.config.generation.summary(state.body),
            promptConfig = state.config.prompts.summary(),
            bodyConfig = BodySensations.configSummary(state.body, state.config.body),
            weatherConfig = WorldWeather.configSummary(state.config.weather, state.config.generation.weatherFrequencies),
            clockConfig = "in-world clock: 96 slots per day at 15-minute slots; each action reply advances 30 in-world minutes",
            minutesPerActionReply = 30,
        )
        val log = RunLogExporter.build(
            meta = meta,
            rounds = rounds,
            journals = emptyList(),
            interventions = listOf(RunLogIntervention(startedAt + 4500L, "PAUSE", state.slot, "observer paused to read the log")),
        )
        val logFile = File("build/reports/phase2a-sample-run-log.txt")
        logFile.parentFile.mkdirs()
        logFile.writeText(log)
        val i1 = log.indexOf("==== 1. WORLD PARAMETERS (LOCKED AT WORLD CREATION) ====")
        val i2 = log.indexOf("==== 2. ALL INTERRUPTIONS AND THEIR REASONS ====")
        val i3 = log.indexOf("==== 3. TURN-BY-TURN WORLD LOG ====")
        val i4 = log.indexOf("==== 4. VERBOSE TURN LOG (EXACT PROMPT, CHAIN OF THOUGHT, OUTPUT, WORLD CHANGE, DURATION) ====")
        val iJournals = log.indexOf("==== JOURNALS")
        val iSummary = log.indexOf("==== SUMMARY ====")
        assertTrue("sections present and in order: $i1 $i2 $i3 $i4 $iJournals $iSummary", i1 in 0 until i2 && i2 < i3 && i3 < i4 && i4 < iJournals && iJournals < iSummary)

        val header = log.substring(i1, i2)
        for (needle in listOf(
            "Resident: Nova", "World generation params:", "Prompt params:", "Phenomenon names:", "Body config:", "Weather config:",
            "minutes per action reply 30", "nightberries", "rain=drizzle", "cold energy multiplier 1.5x, wet energy multiplier 2.0x",
            "resource scarcity 0.25, regrowth rate 1.0/hour, yield per take 2.0, depletion off",
            "pack capacity 24, carry limit 12, not-takeable medium and larger",
            "sections name=true world=true", "hidden verbs sleep",
            "start energy 80", "start hunger 40", "stat names energy=Vigor, hunger=Appetite, health=Health", "sensation texts:", "hunger.empty=Your belly rumbles.",
            "rest/sleep refused above energy 100", "long rest 24 turns +5/turn", "spent rest (energy <22)", "collapse wake at energy 35",
            "Flat time: 30 in-world minutes per action reply",
        )) {
            assertTrue("header missing <<$needle>>\n$header", header.contains(needle))
        }
        val interruptions = log.substring(i2, i3)
        assertTrue(interruptions, interruptions.contains("PAUSE | slot 4 | reason: observer paused to read the log"))

        val turnByTurn = log.substring(i3, i4)
        for (needle in listOf(
            "ROUND 1 |", "action: examine", "-> applied:", "The bush has red berries on it.",
            "ROUND 2 |", "action: take", "You take from the bush. You add 2 nightberries to your pack.",
            "ROUND 3 |", "action: walk_to", "-> refused/not applied:", "You do not know that place.",
            "ROUND 4 |", "action: rest", "time advanced 30 min",
        )) assertTrue("turn-by-turn missing <<$needle>>\n$turnByTurn", turnByTurn.contains(needle))
        assertFalse("Seed prompt text is not repeated in the turn-by-turn section", turnByTurn.contains("HOW THINGS WORK"))
        assertFalse("Order line belongs to the prompt, not the summary", turnByTurn.contains(PromptConfig.DEFAULT_ORDER_LINE))

        val verbose = log.substring(i4)
        for (needle in listOf(
            "==== ROUND 1 ====", "Prompt sent (seed system frame):", PromptConfig.DEFAULT_ORDER_LINE,
            "Chain of thought: I see a nightberry bush at my feet.",
            "Actual output: I examine the bush.",
            "World-state change / action taken:", "Action taken: examine target=bush", "Duration: ",
            "Trigger sent: Nova, you are awake.",
            "==== ROUND 2 ====", "Prompt sent (environment update):", "Result\nNova — the bush has red berries on it.",
            "==== ROUND 3 ====", "Result\nNova — you take from the bush. You add 2 nightberries to your pack.",
            "Action taken: rest", "Prompt sent (environment update):\nResult\nNova — you do not know that place.",
        )) assertTrue("verbose missing <<$needle>>\n$verbose", verbose.contains(needle))
        assertTrue("Duration ms is shown", Regex("Duration: \\d+ ms").containsMatchIn(verbose))
        for (absent in listOf("Attempt 1:", "Generation diagnostics", "Raw model output:", "Raw output:", "Role sequence", "thinking tokens", "context seed", "context total", "Message tokens:", "Finish reason:", "Tokens: thinking")) {
            assertFalse("Diagnostic text must not be exported: $absent", verbose.contains(absent))
        }
        // Exact prompt text appears only in the verbose section.
        val firstPrompt = rounds.first().promptText
        assertTrue(firstPrompt.isNotBlank())
        assertFalse(log.substring(0, i4).contains(firstPrompt))
        assertTrue(verbose.contains(firstPrompt))

        val report = buildString {
            appendLine("PHASE 2A - SCRIPTED TEST WORLD SAMPLE (NON-DEFAULT CREATION VALUES)")
            appendLine("World: test_village | kind TEST | seed $seed | action format NATIVE_TOOL_CALLS | update voice NAME_ADDRESSED | resident name Nova")
            appendLine("Script: ${script.joinToString(" -> ") { it.call.tool }}")
            appendLine("Rounds complete: ${rounds.size} | failed 0 | final slot ${state.slot} | final energy ${state.resident.energy} | final hunger ${state.resident.hunger}")
            appendLine()
            appendLine("CREATION VALUES SAVED IN WORLD STATE")
            appendLine("World generation: ${config.generation.summary()}")
            appendLine("Phenomena: " + config.phenomena.overrides)
            appendLine("Prompts: ${config.prompts.summary()}")
            appendLine("Body: ${BodySensations.configSummary(body, config.body)}")
            appendLine("Resident name: Nova")
            appendLine()
            appendLine("ROUND-TRIP CHECK (WorldSnapshot encode -> decode after the run)")
            appendLine("config equal: ${reopened.config == config}")
            appendLine("body equal: ${reopened.body == body}")
            appendLine("resident name: ${reopened.resident.name}")
            appendLine("prompts equal: ${reopened.config.prompts == config.prompts}")
            appendLine("generation equal: ${reopened.config.generation == config.generation}")
            appendLine("locked after turns: config json unchanged=${initialConfigJson == state.config.toJson()}, body unchanged=${initialBodyJson == state.body.toString()}")
            appendLine("Note: the SQLite reopen in WorldRepository uses the same WorldSnapshot codec; the JVM suite covers the codec, and the app module compiles the SQLite path.")
            appendLine()
            appendLine("SEED FRAME (exact, NAME_ADDRESSED, custom order line, hidden sleep verb)")
            appendLine(seedFrame.text)
            appendLine("Trigger: ${seedFrame.triggerText}")
            appendLine()
            appendLine("COMPRESSION FRAME (custom journal question and honesty line)")
            appendLine(ResidentPrompts.buildCompressionFrame(state, emptyList()).text)
        }
        val reportFile = File("build/reports/phase2a-roundtrip.txt")
        reportFile.parentFile.mkdirs()
        reportFile.writeText(report)
        assertTrue(reportFile.length() > 0 && logFile.length() > 0)
    }
}
