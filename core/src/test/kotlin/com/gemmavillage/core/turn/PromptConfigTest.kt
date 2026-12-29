package com.gemmavillage.core.turn

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.tools.V1Tools
import com.gemmavillage.core.world.ResidentActionFormat
import com.gemmavillage.core.world.ResidentUpdateVoice
import com.gemmavillage.core.world.TurnKind
import com.gemmavillage.core.world.WorldGenerator
import com.gemmavillage.core.world.WorldKind
import com.gemmavillage.core.world.WorldSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 2A editable prompt settings and prompt-set defaults. */
class PromptConfigTest {
    private fun worldWithPrompts(prompts: PromptConfig) = WorldGenerator.create(
        "prompts",
        WorldKind.TEST,
        7L,
        WorldConfig.DEFAULT.withPrompts(prompts),
    )

    @Test
    fun seedFrameOverrideReplacesTheSeedBodyAndUsesNamePlaceholder() {
        val state = worldWithPrompts(PromptConfig(seedFrameOverride = "Awake again, {name}.\nWait."))
        val frame = ResidentPrompts.buildSeedFrame(state, emptyList())
        assertEquals(
            "Awake again, Calla.\nWait.\n\nYou wrote down (other residents cannot read this)\n(none)",
            frame.text,
        )
        assertEquals("You are awake.", frame.triggerText)
        // Compression frame is not replaced by the seed override.
        val compression = ResidentPrompts.buildCompressionFrame(state, emptyList())
        assertTrue(compression.text.contains("How things work"))
        assertEquals("You are awake.", compression.triggerText)
    }

    @Test
    fun editableOrderLineQuestionHonestyLineAndTriggerApplyToFrames() {
        val prompts = PromptConfig(
            orderLine = "Pick one now.",
            journalQuestion = "What stays with you?",
            journalHonestyLine = "No one but you can read this journal.",
            triggerText = "Wake up now.",
        )
        val state = worldWithPrompts(prompts)
        val seed = ResidentPrompts.buildSeedFrame(state, emptyList())
        assertEquals("Wake up now.", seed.triggerText)
        assertTrue(seed.text.endsWith("Pick one now."))
        assertTrue(seed.text.contains("No one but you can read this journal."))
        assertFalse(seed.text.contains(PromptConfig.DEFAULT_HONESTY_LINE))

        val compression = ResidentPrompts.buildCompressionFrame(state, emptyList())
        assertTrue(compression.text.endsWith("\n\nWhat stays with you?"))
        assertFalse("Compression is plain text and never appends the native order line", compression.text.contains("Pick one now."))
        assertEquals("Wake up now.", compression.triggerText)

        // First person transforms the frame but keeps the custom honesty line exact and uses custom question verbatim.
        val firstSeed = ResidentPrompts.buildSeedFrame(state, emptyList(), ResidentActionFormat.NATIVE_TOOL_CALLS, ResidentUpdateVoice.FIRST_PERSON)
        assertTrue(firstSeed.text.startsWith("My name is Calla."))
        assertTrue(firstSeed.text.contains("No one but you can read this journal."))
        assertEquals("Wake up now.", firstSeed.triggerText)
        val firstCompression = ResidentPrompts.buildCompressionFrame(state, emptyList(), format = ResidentActionFormat.NATIVE_TOOL_CALLS, voice = ResidentUpdateVoice.FIRST_PERSON)
        assertTrue(firstCompression.text.endsWith("\n\nWhat stays with you?"))
        assertFalse(firstCompression.text.contains("Pick one now."))
        assertTrue(firstCompression.text.contains("No one but you can read this journal."))
    }

    @Test
    fun offeredAndHiddenVerbsControlSchemasAndFuzzyVerbLine() {
        val prompts = PromptConfig(
            offeredActionVerbs = listOf("check_body", "take", "rest", "do_nothing"),
            hiddenVerbs = listOf("take"),
        )
        val state = worldWithPrompts(prompts)
        assertEquals(setOf("check_body", "rest", "do_nothing"), V1Tools.offeredIn(state, TurnKind.ACTION))
        val schemas = V1Tools.schemaJsonFor(state, TurnKind.ACTION)
        assertEquals(3, schemas.size)
        assertFalse(schemas.joinToString("\n").contains("\"name\":\"take\""))
        assertTrue(schemas.joinToString("\n").contains("\"name\":\"do_nothing\""))
        // Journal/compression turns are plain text and offer no tools.
        assertTrue(V1Tools.offeredIn(state, TurnKind.JOURNAL).isEmpty())
        assertTrue(V1Tools.schemaJsonFor(state, TurnKind.JOURNAL).isEmpty())

        val fuzzy = ResidentPrompts.buildSeedFrame(state, emptyList(), ResidentActionFormat.FUZZY_TEXT)
        assertTrue(fuzzy.text.contains("You can write: check body, rest, do nothing."))
        assertFalse(fuzzy.text.contains("You can write: check body, check pack"))

        val defaultState = worldWithPrompts(PromptConfig())
        assertTrue(V1Tools.offeredIn(defaultState, TurnKind.ACTION).containsAll(setOf("take", "eat", "walk_to", "sleep")))
        val hiddenTry = PromptConfig().hidden("walk_to")
        assertFalse(V1Tools.offeredIn(worldWithPrompts(hiddenTry), TurnKind.ACTION).contains("walk_to"))
        assertTrue(V1Tools.offeredIn(worldWithPrompts(hiddenTry.visible("walk_to")), TurnKind.ACTION).contains("walk_to"))
        // Hidden verbs are refused by the rules and ignored by the fuzzy parser.
        val hiddenState = worldWithPrompts(PromptConfig().hidden("sleep"))
        val refused = com.gemmavillage.core.world.WorldRules.apply(hiddenState, TurnKind.ACTION, com.gemmavillage.core.world.ActionCall("sleep", emptyMap()))
        assertTrue("hidden sleep is invalid", refused.invalid)
        assertFalse("hidden sleep is refused", refused.applied)
        val hiddenFuzzy = com.gemmavillage.core.tools.FuzzyActionParser.parse("I sleep now.", hiddenState, TurnKind.ACTION)
        assertEquals(null, hiddenFuzzy.action)
        val visibleFuzzy = com.gemmavillage.core.tools.FuzzyActionParser.parse("I sleep now.", worldWithPrompts(PromptConfig()), TurnKind.ACTION)
        assertEquals("sleep", visibleFuzzy.verb)
        // Offered action verbs still validate normally.
        val offeredOnly = worldWithPrompts(PromptConfig(offeredActionVerbs = listOf("check_body", "rest")))
        val takeRefused = com.gemmavillage.core.world.WorldRules.apply(offeredOnly, TurnKind.ACTION, com.gemmavillage.core.world.ActionCall("take", mapOf("target" to "berry_bush_1")))
        assertTrue("take not offered", takeRefused.invalid && !takeRefused.applied)
        // Hiding every action verb falls back to the default action set; offered lists never go empty.
        val allHidden = PromptConfig(hiddenVerbs = PromptConfig.ACTION_VERB_CATALOG)
        assertEquals(PromptConfig.DEFAULT_ACTION_VERBS.toSet(), V1Tools.offeredIn(worldWithPrompts(allHidden), TurnKind.ACTION))
    }

    @Test
    fun legacySavedDefaultsAddPhase2BVerbsUnlessHidden() {
        // Exact shape saved by the pre-2B app: no verbSetVersion and the old offered list.
        val legacy = "{\"seedFrameOverride\":\"\",\"orderLine\":\"\",\"journalQuestion\":\"\",\"journalHonestyLine\":\"\",\"triggerText\":\"\",\"offeredActionVerbs\":[\"look_around\",\"check_body\",\"check_pack\",\"walk_to\",\"take\",\"eat\",\"rest\",\"sleep\",\"do_nothing\"],\"offeredJournalVerbs\":[\"write_journal\"],\"hiddenVerbs\":[]}"
        assertFalse("Old saved defaults have no verbSetVersion marker", legacy.contains("verbSetVersion"))
        val loaded = PromptConfig.fromJsonOrFactory(legacy)
        assertEquals(PromptConfig.CURRENT_VERB_SET_VERSION, loaded.verbSetVersion)
        assertTrue(loaded.toJson().contains("\"verbSetVersion\":${PromptConfig.CURRENT_VERB_SET_VERSION}"))

        val state = worldWithPrompts(loaded)
        val offered = V1Tools.offeredIn(state, TurnKind.ACTION)
        assertEquals(V1Tools.PHASE_5_ACTION_VERBS, offered)
        assertEquals(V1Tools.JOURNAL_VERBS, V1Tools.offeredIn(state, TurnKind.JOURNAL))
        for (verb in listOf("examine", "combine", "place", "put_in_ground", "write_journal")) {
            assertTrue("New world from old saved defaults offers $verb", offered.contains(verb))
        }

        // Explicitly hidden verbs stay hidden during migration; other new verbs are added.
        val hiddenLegacy = legacy.replace("\"hiddenVerbs\":[]", "\"hiddenVerbs\":[\"examine\",\"place\",\"sleep\"]")
        val hiddenLoaded = PromptConfig.fromJsonOrFactory(hiddenLegacy)
        val hiddenState = worldWithPrompts(hiddenLoaded)
        val hiddenOffered = V1Tools.offeredIn(hiddenState, TurnKind.ACTION)
        assertFalse("Hidden examine stays hidden", hiddenOffered.contains("examine"))
        assertFalse("Hidden place stays hidden", hiddenOffered.contains("place"))
        assertFalse("Hidden sleep stays hidden", hiddenOffered.contains("sleep"))
        assertTrue("Unhidden new verbs are still added", hiddenOffered.containsAll(setOf("combine", "put_in_ground", "write_journal")))

        // Current saved prompt sets keep their custom offered list without migration.
        val current = PromptConfig(offeredActionVerbs = listOf("examine", "rest")).toJson()
        assertTrue(current.contains("\"verbSetVersion\":${PromptConfig.CURRENT_VERB_SET_VERSION}"))
        val currentLoaded = PromptConfig.fromJsonOrFactory(current)
        assertEquals(setOf("examine", "rest"), V1Tools.offeredIn(worldWithPrompts(currentLoaded), TurnKind.ACTION))

        // A legacy prompt block inside a stored world config also migrates on load.
        val legacyWorldConfig = "{\"prompts\":$legacy}"
        val migratedConfig = com.gemmavillage.core.config.WorldConfig.fromJson(legacyWorldConfig)
        val migratedState = WorldGenerator.create("legacy_config", WorldKind.TEST, 7L, migratedConfig)
        assertEquals(V1Tools.PHASE_5_ACTION_VERBS, V1Tools.offeredIn(migratedState, TurnKind.ACTION))

        // A legacy snapshot without the marker migrates its stored prompt block too.
        val oldSnapshot = WorldSnapshot.encode(worldWithPrompts(PromptConfig(offeredActionVerbs = listOf("check_body", "rest"))))
            .replace(",\"verbSetVersion\":${PromptConfig.CURRENT_VERB_SET_VERSION}", "")
        assertFalse("Old snapshot has no marker", oldSnapshot.contains("verbSetVersion"))
        val migratedSnapshot = WorldSnapshot.decode(oldSnapshot)
        assertEquals(
            setOf("check_body", "rest") + PromptConfig.PHASE_2B_ADDED_ACTION_VERBS,
            V1Tools.offeredIn(migratedSnapshot, TurnKind.ACTION),
        )
    }

    @Test
    fun promptConfigRoundTripsFiltersUnknownVerbsAndResetsToFactory() {
        val custom = PromptConfig(
            seedFrameOverride = "Custom {name}",
            orderLine = "Do one thing.",
            journalQuestion = "What matters?",
            journalHonestyLine = "Private journal line.",
            triggerText = "Hello again.",
            offeredActionVerbs = listOf("check_body", "take", "bogus_verb"),
            offeredJournalVerbs = listOf("write_journal", "unknown"),
            hiddenVerbs = listOf("take", "unknown"),
        )
        val normalized = custom.normalized()
        assertEquals(listOf("check_body", "take"), normalized.offeredActionVerbs)
        assertEquals(listOf("write_journal"), normalized.offeredJournalVerbs)
        assertEquals(listOf("take"), normalized.hiddenVerbs)
        val restored = PromptConfig.fromJsonOrFactory(normalized.toJson())
        assertEquals(normalized, restored)
        assertEquals(normalized, PromptConfig.fromJsonOrFactory(normalized.toJson()).normalized())
        assertEquals("Custom Calla", restored.seedOverrideText("Calla"))
        assertTrue(restored.summary().contains("custom override"))
        assertTrue(restored.summary().contains("hidden verbs take"))

        // Factory reset returns every field to its default.
        val factory = normalized.factoryReset()
        assertEquals(PromptConfig(), factory)
        assertEquals("", factory.seedFrameOverride)
        assertEquals("", factory.triggerText)
        assertEquals(PromptConfig.DEFAULT_ACTION_VERBS, factory.offeredActionVerbs)
        assertEquals(PromptConfig.DEFAULT_JOURNAL_VERBS, factory.offeredJournalVerbs)
        assertTrue(factory.hiddenVerbs.isEmpty())

        // Bad or blank saved JSON loads the factory set instead of failing.
        assertEquals(PromptConfig(), PromptConfig.fromJsonOrFactory(null))
        assertEquals(PromptConfig(), PromptConfig.fromJsonOrFactory("not json"))
        assertEquals(PromptConfig(), PromptConfig.fromJsonOrFactory("{}"))
        // An empty text field means default, so default frames are produced unchanged.
        val state = WorldGenerator.create("defaults", WorldKind.TEST, 7L, WorldConfig.DEFAULT)
        val seed = ResidentPrompts.buildSeedFrame(state, emptyList())
        assertTrue(seed.text.endsWith("Choose a tool to use."))
        assertEquals("You are awake.", seed.triggerText)
        assertTrue(seed.text.contains(PromptConfig.DEFAULT_HONESTY_LINE))
    }
}
