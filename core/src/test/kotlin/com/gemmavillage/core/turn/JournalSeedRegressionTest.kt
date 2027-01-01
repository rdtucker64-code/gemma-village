package com.gemmavillage.core.turn

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.model.ModelRunSettings
import com.gemmavillage.core.prompt.ConversationFrame
import com.gemmavillage.core.prompt.EnvironmentUpdate
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.world.ActionCall
import com.gemmavillage.core.world.JournalEntry
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldClock
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldRules
import com.gemmavillage.core.world.WorldState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression: a journal entry written on the compression turn must be seeded into the next
 * conversation, with and without a custom seed frame override, in both action formats and all
 * three voices. Prompt editing must never be able to remove her journal memory.
 */
class JournalSeedRegressionTest {
    private class ScriptedSession : ResidentModelSession {
        var reply: ModelTurnReply = ModelTurnReply(text = "", finishReason = "STOP", rawText = "")
        val frames = ArrayList<ConversationFrame>()
        val updates = ArrayList<String>()

        override fun start(frame: ConversationFrame, options: RoundOptions): ModelTurnReply {
            frames += frame
            return reply
        }

        override fun send(update: EnvironmentUpdate, options: RoundOptions): ModelTurnReply {
            updates += update.text
            return reply
        }

        override fun retry(options: RoundOptions): ModelTurnReply = reply
    }

    private fun spec(state: WorldState, kind: TurnKind, tag: String, index: Int): TurnSpec = TurnSpec(
        turnId = "t_journal_seed_${tag}_$index",
        worldId = state.worldId,
        residentId = state.resident.id,
        slot = state.slot,
        day = WorldClock.dayOf(state.slot),
        hour = WorldClock.hourOf(state.slot),
        kind = kind,
    )

    private fun replyFor(kind: TurnKind, format: ResidentActionFormat, entryText: String): ModelTurnReply {
        if (kind == TurnKind.JOURNAL) {
            return if (format == ResidentActionFormat.FUZZY_TEXT) {
                ModelTurnReply(text = entryText, finishReason = "STOP", rawText = entryText)
            } else {
                ModelTurnReply(
                    calls = listOf(ActionCall("write_journal", mapOf("entry" to entryText))),
                    text = entryText,
                    finishReason = "STOP",
                    rawText = entryText,
                )
            }
        }
        return if (format == ResidentActionFormat.FUZZY_TEXT) {
            ModelTurnReply(text = "I do nothing.", finishReason = "STOP", rawText = "I do nothing.")
        } else {
            ModelTurnReply(
                calls = listOf(ActionCall("do_nothing", emptyMap())),
                text = "I do nothing.",
                finishReason = "STOP",
                rawText = "I do nothing.",
            )
        }
    }

    private data class OverrideCase(val label: String, val template: String?)

    private fun journalFor(state: WorldState, text: String): JournalEntry = JournalEntry(
        id = "j_${state.resident.id}_${text.hashCode()}",
        worldId = state.worldId,
        residentId = state.resident.id,
        day = 1,
        slot = 10L,
        text = text,
        createdAtEpochMs = 0L,
        x = state.resident.x,
        y = state.resident.y,
        place = "in a dry shelter in a meadow",
    )

    @Test
    fun entryWrittenAtCompressionAppearsInNextSeedForAllFormatsVoicesAndOverrides() {
        val overrideCases = listOf(
            OverrideCase("none", null),
            OverrideCase("append", "A custom seed frame for {name}."),
            OverrideCase("placeholder", "A custom seed frame for {name}.\n\n{journal}\n\nEnd of custom frame."),
        )
        val formats = ResidentActionFormat.entries
        val voices = ResidentUpdateVoice.entries
        val loop = TurnLoop()
        val settings = ModelRunSettings()
        val samples = ArrayList<String>()
        var runs = 0
        var seedFramesChecked = 0
        var totalActionTurns = 0

        for (override in overrideCases) {
            for (format in formats) {
                for (voice in voices) {
                    val prompts = if (override.template == null) {
                        PromptConfig()
                    } else {
                        PromptConfig(
                            sections = com.gemmavillage.core.config.PromptSectionSettings(
                                name = com.gemmavillage.core.config.PromptSection("Custom seed frame for {name}."),
                                worldRules = com.gemmavillage.core.config.PromptSection(included = override.label != "append"),
                            ),
                        )
                    }
                    val config = WorldConfig.DEFAULT.withPrompts(prompts)
                    var state = WorldGenerator.create("journal_seed_test", WorldKind.TEST, 7L, config)
                    val session = ScriptedSession()
                    val journals = ArrayList<JournalEntry>()
                    val tag = "${format.name}_${voice.name}_${override.label}"
                    val entryText = "Today I gathered berries and rested. Memory $tag."
                    var index = 0

                    // Run 24 awake action turns (no fixed periodic compression), then pause
                    // before sleep so the before-sleep journal round is due.
                    repeat(24) {
                        assertEquals("$tag action turn while awake", TurnKind.ACTION, WorldRules.turnKindDue(state, contextTokens = 1_000_000))
                        session.reply = replyFor(TurnKind.ACTION, format, entryText)
                        val kind = WorldRules.turnKindDue(state, contextTokens = 1_000_000)
                        val outcome = loop.run(
                            state,
                            spec(state, kind, tag, index++),
                            journals,
                            emptyList(),
                            session,
                            settings.copy(contextTokens = 1_000_000),
                            actionFormat = format,
                            updateVoice = voice,
                        )
                        assertFalse("$tag action turn failed: ${outcome.noActionReason}", outcome.failed)
                        assertTrue("$tag action turn applied", outcome.action != null)
                        state = outcome.state
                        totalActionTurns += 1
                    }
                    state = state.copy(resident = state.resident.copy(pendingSleep = com.gemmavillage.core.world.SleepKind.LONG_REST))
                    assertEquals("$tag before-sleep journal due", TurnKind.JOURNAL, WorldRules.turnKindDue(state, contextTokens = 1_000_000))

                    // Write the journal entry on the compression turn.
                    session.reply = replyFor(TurnKind.JOURNAL, format, entryText)
                    val journalOutcome = loop.run(
                        state,
                        spec(state, TurnKind.JOURNAL, tag, index++),
                        journals,
                        emptyList(),
                        session,
                        settings.copy(contextTokens = 1_000_000),
                        actionFormat = format,
                        updateVoice = voice,
                    )
                    assertFalse("$tag journal turn failed: ${journalOutcome.noActionReason}", journalOutcome.failed)
                    val entry = journalOutcome.journalEntry
                    assertNotNull("$tag journal entry written", entry)
                    assertEquals("$tag journal entry text", entryText, entry!!.text)
                    journals += entry
                    state = journalOutcome.state
                    assertFalse("$tag compression resets the conversation", state.resident.conversationSeeded)

                    // The next action turn starts a fresh seed frame and must carry the entry.
                    assertEquals("$tag next turn is an action", TurnKind.ACTION, WorldRules.turnKindDue(state, contextTokens = 1_000_000))
                    session.reply = replyFor(TurnKind.ACTION, format, entryText)
                    val next = loop.run(
                        state,
                        spec(state, TurnKind.ACTION, tag, index++),
                        journals,
                        emptyList(),
                        session,
                        settings.copy(contextTokens = 1_000_000),
                        actionFormat = format,
                        updateVoice = voice,
                    )
                    assertFalse("$tag next action failed: ${next.noActionReason}", next.failed)
                    val postSeed = session.frames.lastOrNull { it.kind == FrameKind.SEED }
                    assertNotNull("$tag post-compression seed frame sent", postSeed)
                    assertNotNull(postSeed)
                    seedFramesChecked += 1
                    val seedText = postSeed!!.text
                    assertTrue(
                        "$tag seed frame missing entry:\n$seedText",
                        seedText.contains("${ResidentPrompts.EARLIER_WROTE_MARKER}\n- $entryText"),
                    )
                    assertFalse("$tag seed frame still says (none)", seedText.contains("(none)"))
                    if (format == ResidentActionFormat.NATIVE_TOOL_CALLS) {
                        assertTrue("$tag seed frame ends with the tool choice", seedText.endsWith("Choose a tool to use."))
                    }
                    if (override.template != null) {
                        assertTrue("$tag custom name section kept", seedText.contains("Custom seed frame for ${state.resident.name}."))
                        if (override.label == "append") {
                            assertFalse("$tag worldRules toggled off omits How things work", seedText.contains("How things work"))
                        } else {
                            assertTrue("$tag worldRules toggled on keeps How things work", seedText.contains("How things work"))
                        }
                    } else {
                        assertTrue("$tag default seed keeps rules", seedText.contains("How things work"))
                        assertTrue("$tag default seed keeps name", seedText.contains("Your name is ${state.resident.name}.") || seedText.contains("My name is ${state.resident.name}."))
                    }
                    runs += 1
                    if (format == ResidentActionFormat.NATIVE_TOOL_CALLS && override.label != "placeholder") {
                        samples += "=== ${voice.name} | ${format.name} | override=${override.label} ==="
                        samples += seedText
                        samples += ""
                    }
                }
            }
        }

        assertEquals("3 override modes x 2 formats x 3 voices", 18, runs)
        assertEquals("18 post-compression seed frames checked", 18, seedFramesChecked)
        assertEquals("24 awake action turns per run before the before-sleep journal", 18 * 24, totalActionTurns)

        val file = File("build/reports/phase2b-journal-seed-fix-sample.txt")
        file.parentFile.mkdirs()
        file.writeText(
            buildString {
                appendLine("PHASE 2B JOURNAL SEED REGRESSION SAMPLE (TEST world, seed 7)")
                appendLine("Runs: $runs (3 override modes x 2 formats x 3 voices); post-compression seed frames checked: $seedFramesChecked")
                appendLine("Action turns before the before-sleep journal per run: 24; total action turns: $totalActionTurns")
                appendLine("Every run wrote a journal entry on the compression turn and checked the next seed frame.")
                appendLine()
                append(samples.joinToString("\n"))
            },
        )
        assertTrue("Sample report written", file.exists() && file.length() > 0)
    }

    @Test
    fun customSectionsKeepNewestTwoAndPlaceRelevantOlderEntries() {
        val state = WorldGenerator.create(
            "journal_selection_test",
            WorldKind.TEST,
            7L,
            WorldConfig.DEFAULT.withPrompts(
                PromptConfig(
                    sections = com.gemmavillage.core.config.PromptSectionSettings(
                        name = com.gemmavillage.core.config.PromptSection("Custom frame for {name}."),
                    ),
                ),
            ),
        )
        val fill = "x".repeat(1000)
        val own = listOf(
            journalFor(state, "FAR_PLACE_ENTRY $fill").copy(id = "old_far", slot = 1L, x = 55, y = 10, place = "in the woods"),
            journalFor(state, "SAME_PLACE_ENTRY").copy(id = "old_same", slot = 2L),
            journalFor(state, "RECENT_ONE $fill").copy(id = "recent1", slot = 50L, x = 55, y = 10, place = "in the woods"),
            journalFor(state, "RECENT_TWO $fill").copy(id = "recent2", slot = 51L, x = 55, y = 10, place = "in the woods"),
            journalFor(state, "OTHER_RESIDENT_SECRET").copy(id = "other_resident", residentId = "resident_2"),
            journalFor(state, "OTHER_WORLD_SECRET").copy(id = "other_world", worldId = "other_world"),
        )
        val frame = ResidentPrompts.buildSeedFrame(state, own)
        assertTrue("Custom name section kept", frame.text.startsWith("Custom frame for ${state.resident.name}."))
        assertTrue("Same-place older entry kept", frame.text.contains("SAME_PLACE_ENTRY"))
        assertTrue("Newest entry kept", frame.text.contains("RECENT_ONE"))
        assertTrue("Second newest entry kept", frame.text.contains("RECENT_TWO"))
        assertFalse("Far older entry dropped by budget preference", frame.text.contains("FAR_PLACE_ENTRY"))
        assertFalse("Other resident entry excluded", frame.text.contains("OTHER_RESIDENT_SECRET"))
        assertFalse("Other world entry excluded", frame.text.contains("OTHER_WORLD_SECRET"))
        val positions = listOf("SAME_PLACE_ENTRY", "RECENT_ONE", "RECENT_TWO").map { frame.text.indexOf(it) }
        assertTrue("Entries stay chronological", positions[0] < positions[1] && positions[1] < positions[2])
        assertEquals(
            "Each entry has the past marker",
            3,
            Regex(Regex.escape(ResidentPrompts.EARLIER_WROTE_MARKER)).findAll(frame.text).count(),
        )
    }

    @Test
    fun journalLayerPersistsEvenWhenOptionalSectionsAreToggledOff() {
        val entryText = "A remembered afternoon by the dry shelter."
        val base = WorldGenerator.create("journal_section_test", WorldKind.TEST, 7L)
        val entry = journalFor(base, entryText)

        val minimalState = WorldGenerator.create(
            "journal_section_test",
            WorldKind.TEST,
            7L,
            WorldConfig.DEFAULT.withPrompts(
                PromptConfig(
                    sections = com.gemmavillage.core.config.PromptSectionSettings(
                        name = com.gemmavillage.core.config.PromptSection(included = false),
                        worldRules = com.gemmavillage.core.config.PromptSection(included = false),
                        energy = com.gemmavillage.core.config.PromptSection(included = false),
                        hunger = com.gemmavillage.core.config.PromptSection(included = false),
                        journalPrompt = com.gemmavillage.core.config.PromptSection(included = false),
                        autonomy = com.gemmavillage.core.config.PromptSection(included = false),
                    ),
                ),
            ),
        )
        val frame = ResidentPrompts.buildSeedFrame(minimalState, listOf(entry))
        assertTrue(frame.text.contains("${ResidentPrompts.EARLIER_WROTE_MARKER}\n- $entryText"))
        assertEquals(
            "Journal block appears once",
            1,
            Regex(Regex.escape(ResidentPrompts.EARLIER_WROTE_MARKER)).findAll(frame.text).count(),
        )
    }
}
