package com.gemmavillage.core.world

import com.gemmavillage.core.config.PromptConfig
import com.gemmavillage.core.prompt.FrameKind
import com.gemmavillage.core.prompt.ResidentPrompts
import com.gemmavillage.core.world.ResidentUpdateVoice.FIRST_PERSON
import com.gemmavillage.core.world.ResidentUpdateVoice.NAME_ADDRESSED
import com.gemmavillage.core.world.ResidentUpdateVoice.SECOND_PERSON
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResidentVoiceTest {
    private fun state() = WorldGenerator.create("test_village", WorldKind.TEST, 7L)

    private fun assertNoLeftover(text: String, vararg allowed: String) {
        val leftovers = ResidentVoice.leftoverSecondPerson(text)
            .filter { line -> allowed.none { line.contains(it) } }
        assertTrue("Leftover second-person lines: $leftovers", leftovers.isEmpty())
    }

    @Test
    fun voiceEnumDefaultsAndStoredNamesRoundTrip() {
        assertEquals(3, ResidentUpdateVoice.entries.size)
        assertEquals(SECOND_PERSON, ResidentUpdateVoice.fromStored(null))
        assertEquals(SECOND_PERSON, ResidentUpdateVoice.fromStored(""))
        assertEquals(SECOND_PERSON, ResidentUpdateVoice.fromStored("TEXT_LINES"))
        assertEquals(SECOND_PERSON, ResidentUpdateVoice.fromStored("OLD_UNKNOWN"))
        for (voice in ResidentUpdateVoice.entries) {
            assertEquals(voice, ResidentUpdateVoice.fromStored(voice.name))
        }
        assertEquals("Calla", WorldGenerator.residentName(state()))
    }

    @Test
    fun secondPersonKeepsCurrentTextAndTrigger() {
        assertEquals("You are awake.", ResidentVoice.trigger(SECOND_PERSON, "Calla"))
        assertEquals("You are awake.", ResidentVoice.trigger(SECOND_PERSON, ""))
        assertEquals("You take 1 stone. Your stomach feels hollow.", ResidentVoice.residentText("You take 1 stone. Your stomach feels hollow.", SECOND_PERSON, "Calla"))
        assertEquals("What happened, and what do you want to remember?", ResidentVoice.journalQuestion(SECOND_PERSON))
        val base = state()
        val update = ResidentPrompts.buildEnvironmentUpdate(
            base.copy(resident = base.resident.copy(pendingResult = "You take 1 stone.", pendingAlerts = listOf("Your stomach feels hollow."))),
            SECOND_PERSON,
        )
        assertEquals("You take 1 stone.", update.result)
        assertEquals(listOf("Your stomach feels hollow."), update.alerts)
        val perception = "Perception\n" + WorldRules.ambientPerceptionLines(base).joinToString("\n") { "- $it" }
        assertEquals(
            "Result\nYou take 1 stone.\n\n$perception\n\nAlerts\n- Your stomach feels hollow.",
            update.text,
        )
        assertEquals(setOf("result", "perception", "alerts"), update.layerTokens.keys)
    }

    @Test
    fun nameAddressedPrefixesUpdateAlertLookRefusalWakeAndTrigger() {
        assertEquals("Calla, you are awake.", ResidentVoice.trigger(NAME_ADDRESSED, "Calla"))
        assertEquals("Calla — you take 1 stone. None remain.", ResidentVoice.residentText("You take 1 stone. None remain.", NAME_ADDRESSED, "Calla"))
        assertEquals("Calla — your stomach feels hollow.", ResidentVoice.residentText("Your stomach feels hollow.", NAME_ADDRESSED, "Calla"))
        val blocked = ResidentVoice.residentText("You are asleep.", NAME_ADDRESSED, "Calla")
        assertEquals("Calla — you are asleep.", blocked)
        assertEquals("Calla — there is no place called \"moon\" that you know.", ResidentVoice.residentText("There is no place called \"moon\" that you know.", NAME_ADDRESSED, "Calla"))
        assertEquals("Calla — you wake from your sleep.", ResidentVoice.residentText("You wake from your sleep.", NAME_ADDRESSED, "Calla"))
        val perceptionText = "Perception\n- You are in a dry shelter in a meadow.\n- The sun is low in the east."
        val namedPerception = ResidentVoice.residentText(perceptionText, NAME_ADDRESSED, "Calla")
        assertTrue(namedPerception.startsWith("Calla — perception\n- You are in a dry shelter in a meadow."))
        assertTrue("Name-addressed keeps second-person wording inside perception blocks", namedPerception.contains("You are in a dry shelter"))

        val base = state()
        val st = base.resident
        val update = ResidentPrompts.buildEnvironmentUpdate(
            base.copy(resident = st.copy(pendingResult = "You take 1 stone. None remain.", pendingAlerts = listOf("Your stomach feels hollow."))),
            NAME_ADDRESSED,
        )
        assertEquals("Calla — you take 1 stone. None remain.", update.result)
        assertEquals(listOf("Calla — your stomach feels hollow."), update.alerts)
        val perception = "Perception\n" + WorldRules.ambientPerceptionLines(base).joinToString("\n") { "- $it" }
        assertEquals(
            "Result\nCalla — you take 1 stone. None remain.\n\n$perception\n\nAlerts\n- Calla — your stomach feels hollow.",
            update.text,
        )
        assertEquals(setOf("result", "perception", "alerts"), update.layerTokens.keys)
    }

    @Test
    fun nameAddressedFallsBackToSecondPersonForBlankName() {
        val blank = state().copy(resident = state().resident.copy(name = ""))
        assertEquals("You are awake.", ResidentVertexTrigger(blank))
        assertEquals("You take 1 stone.", ResidentVoice.residentText("You take 1 stone.", NAME_ADDRESSED, blank.resident.name))
        assertEquals("Your stomach feels hollow.", ResidentVoice.residentText("Your stomach feels hollow.", NAME_ADDRESSED, blank.resident.name))
        val update = ResidentPrompts.buildEnvironmentUpdate(
            blank.copy(resident = blank.resident.copy(pendingResult = "You take 1 stone.", pendingAlerts = listOf("Your stomach feels hollow."))),
            NAME_ADDRESSED,
        )
        assertEquals("You take 1 stone.", update.result)
        assertEquals(listOf("Your stomach feels hollow."), update.alerts)
        val frame = ResidentPrompts.buildSeedFrame(blank, emptyList(), voice = NAME_ADDRESSED)
        assertEquals("You are awake.", frame.triggerText)
    }

    private fun ResidentVertexTrigger(st: WorldState): String {
        val frame = ResidentPrompts.buildSeedFrame(st, emptyList(), voice = NAME_ADDRESSED)
        return frame.triggerText
    }

    @Test
    fun firstPersonTransformsUpdateAlertRefusalWakeAndTrigger() {
        assertEquals("I am awake.", ResidentVoice.trigger(FIRST_PERSON, "Calla"))
        assertEquals("What happened, and what do I want to remember?", ResidentVoice.journalQuestion(FIRST_PERSON))
        assertEquals("I take 1 stone. My stomach feels hollow.", ResidentVoice.residentText("You take 1 stone. Your stomach feels hollow.", FIRST_PERSON, "Calla"))
        assertEquals("I ate the berries. The hollow feeling eases a little.", ResidentVoice.residentText("You ate the berries. The hollow feeling eases a little.", FIRST_PERSON, "Calla"))
        assertEquals("I bite the wood. It is hard; my teeth do not break it. It stays in my pack.", ResidentVoice.residentText("You bite the wood. It is hard; your teeth do not break it. It stays in your pack.", FIRST_PERSON, "Calla"))
        assertEquals("I lie down to sleep. I wake from my sleep. A little energy returns.", ResidentVoice.residentText("You lie down to sleep. You wake from your sleep. A little energy returns.", FIRST_PERSON, "Calla"))
        assertEquals("I wake from my sleep. The light has changed. My energy has returned.", ResidentVoice.residentText("You wake from your sleep. The light has changed. Your energy has returned.", FIRST_PERSON, "Calla"))

        assertEquals("My stomach feels hollow.", ResidentVoice.residentText("Your stomach feels hollow.", FIRST_PERSON, "Calla"))
        assertEquals("I feel a little tired.", ResidentVoice.residentText("You feel a little tired.", FIRST_PERSON, "Calla"))
        assertEquals("My limbs feel very heavy. My eyes keep closing.", ResidentVoice.residentText("Your limbs feel very heavy. Your eyes keep closing.", FIRST_PERSON, "Calla"))
        assertEquals("My legs will not carry me. I have no energy to walk.", ResidentVoice.residentText("Your legs will not carry you. You have no energy to walk.", FIRST_PERSON, "Calla"))
        assertEquals("My body will not settle.", ResidentVoice.residentText("Your body will not settle.", FIRST_PERSON, "Calla"))
        assertEquals("I am asleep.", ResidentVoice.residentText("You are asleep.", FIRST_PERSON, "Calla"))
        assertEquals("I am not tired.", ResidentVoice.residentText("You aren't tired.", FIRST_PERSON, "Calla"))
        assertEquals("There is no place called \"moon\" that I know.", ResidentVoice.residentText("There is no place called \"moon\" that you know.", FIRST_PERSON, "Calla"))
        assertEquals("The berry bush was not within reach when I last looked.", ResidentVoice.residentText("The berry bush was not within reach when you last looked.", FIRST_PERSON, "Calla"))
        assertEquals("I am already at the shelter.", ResidentVoice.residentText("You are already at the shelter.", FIRST_PERSON, "Calla"))
        assertEquals("I am carrying: 2 berries, 1 stone.", ResidentVoice.residentText("You are carrying: 2 berries, 1 stone.", FIRST_PERSON, "Calla"))
        assertEquals("I am in a meadow, just south of the shelter.", ResidentVoice.residentText("You are in a meadow, just south of the shelter.", FIRST_PERSON, "Calla"))
    }

    @Test
    fun firstPersonLookResultUsesOwnExperienceAndNoSecondPersonLeftovers() {
        val base = state().withNearbyBush()
        val ambient = "Perception\n" + WorldRules.ambientPerceptionLines(base).joinToString("\n") { "- $it" }
        val voiced = ResidentVoice.toFirstPerson(ambient)
        assertTrue(voiced.startsWith("Perception\n- I am in the small hole in the rocks, dry.\n"))
        assertTrue("Ambient node line becomes I see: $voiced", voiced.contains("- I see a bush at my feet."))
        assertFalse("Ambient perception hides internal ids", voiced.contains("berry_bush_1"))
        assertTrue("Ambient perception hides item counts", !voiced.contains("with 8"))
        assertNoLeftover(voiced)
        assertEquals("I see nothing.", ResidentVoice.toFirstPerson("Nothing comes into view."))
        assertEquals("- I see nothing.", ResidentVoice.toFirstPerson("- Nothing comes into view."))
    }

    @Test
    fun firstPersonTransformsBodyAlertsFromRealWorldRules() {
        val base = state()
        val hungry = base.copy(resident = base.resident.copy(hunger = 60))
        val voiceHunger = ResidentVoice.toFirstPerson(WorldRules.apply(hungry, TurnKind.ACTION, ActionCall("check_body", emptyMap())).resultText)
        assertTrue(voiceHunger.contains("My stomach feels empty."))
        assertNoLeftover(voiceHunger)
        val tired = base.copy(resident = base.resident.copy(energy = 50))
        val voiceEnergy = ResidentVoice.toFirstPerson(WorldRules.apply(tired, TurnKind.ACTION, ActionCall("check_body", emptyMap())).resultText)
        assertTrue(voiceEnergy.contains("I feel a little tired."))
        assertNoLeftover(voiceEnergy)
        val alerts = AlertRules.bodyAlerts(
            hungry.resident,
            hungry.resident.copy(hunger = 76),
            base.body,
            base.config.body,
        )
        assertEquals(listOf("Your stomach aches with hunger."), alerts)
        assertEquals(listOf("My stomach aches with hunger."), alerts.map { ResidentVoice.residentText(it, FIRST_PERSON, "Calla") })
    }

    @Test
    fun firstPersonRefusalAndWakeComeFromRealWorldRulesCalls() {
        val base = state()
        val starved = base.copy(resident = base.resident.copy(energy = 0))
        val refusal = WorldRules.apply(starved, TurnKind.ACTION, ActionCall("walk_to", mapOf("target" to "shelter")))
        assertTrue(refusal.resultText.startsWith("Your legs will not carry you."))
        assertEquals("My legs will not carry me. I have no energy to walk.", ResidentVoice.toFirstPerson(refusal.resultText))

        val readyForSleep = base.copy(resident = base.resident.copy(energy = 40))
        val sleeping = WorldRules.apply(readyForSleep, TurnKind.ACTION, ActionCall("sleep", emptyMap()))
        assertTrue(sleeping.applied && sleeping.state.resident.asleep)
        val wake = WorldRules.completeSleep(sleeping.state)
        assertTrue("Wake text: ${wake.resultText}", wake.resultText.startsWith("You wake from your sleep."))
        val voiced = ResidentVoice.toFirstPerson(wake.resultText)
        assertTrue(voiced.startsWith("I wake from my sleep."))
        assertNoLeftover(voiced)

        val refusedRest = WorldRules.apply(base, TurnKind.ACTION, ActionCall("rest", emptyMap()))
        assertFalse(refusedRest.applied)
        assertEquals("You have too much energy to rest.", refusedRest.resultText)
        assertEquals("I have too much energy to rest.", ResidentVoice.toFirstPerson(refusedRest.resultText))
    }

    @Test
    fun framesAndCompressionQuestionFollowVoiceAndKeepHonestyAndJournalTextExact() {
        val base = state()
        val journal = JournalEntry(
            id = "journal_test_1",
            worldId = base.worldId,
            residentId = base.resident.id,
            day = 1,
            slot = 0L,
            text = "I remember you at the water.",
        )
        val seedSecond = ResidentPrompts.buildSeedFrame(base, listOf(journal), voice = SECOND_PERSON)
        val seedName = ResidentPrompts.buildSeedFrame(base, listOf(journal), voice = NAME_ADDRESSED)
        val seedFirst = ResidentPrompts.buildSeedFrame(base, listOf(journal), voice = FIRST_PERSON)
        assertEquals("Name-addressed seed frame is unchanged", seedSecond.text, seedName.text)
        assertEquals("You are awake.", seedSecond.triggerText)
        assertEquals("Calla, you are awake.", seedName.triggerText)
        assertEquals("I am awake.", seedFirst.triggerText)
        assertTrue(seedFirst.text.startsWith("My name is Calla.\n\nHow things work\n"))
        assertTrue("First-person journal header", seedFirst.text.contains("I wrote down (other residents cannot read this)"))
        assertTrue("Past marker stays a fixed literal", seedFirst.text.contains("Earlier you wrote:"))
        assertTrue(seedFirst.text.contains("Time passes because I act. Each action takes a while."))
        assertTrue(seedFirst.text.contains("- I am not in the middle of anything."))
        assertTrue(seedFirst.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE))
        assertFalse(seedFirst.text.contains("Other residents cannot read my journal"))
        assertTrue("Journal entry text is never transformed", seedFirst.text.contains("- I remember you at the water."))
        assertNoLeftover(
            seedFirst.text,
            ResidentVoice.JOURNAL_HONESTY_LINE,
            ResidentPrompts.EARLIER_WROTE_MARKER,
            "I remember you at the water.",
        )

        val due = base.copy(resident = base.resident.copy(pendingCompression = true))
        val compSecond = ResidentPrompts.buildCompressionFrame(due, listOf(journal), voice = SECOND_PERSON)
        val compName = ResidentPrompts.buildCompressionFrame(due, listOf(journal), voice = NAME_ADDRESSED)
        val compFirst = ResidentPrompts.buildCompressionFrame(due, listOf(journal), voice = FIRST_PERSON)
        assertEquals(compSecond.text, compName.text)
        assertEquals(ResidentVoice.JOURNAL_QUESTION, ResidentVoice.journalQuestion(SECOND_PERSON))
        assertEquals("Calla, you are awake.", compName.triggerText)
        assertTrue(compSecond.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\n${PromptConfig.DEFAULT_JOURNAL_PROMPT}"))
        assertTrue(compFirst.text.endsWith("\n\n${PromptConfig.DEFAULT_HONESTY_LINE}\nWrite what happened, what I noticed, and what I want to do next."))
        assertFalse(compSecond.text.contains("What happened, and what do you want to remember?"))
        assertFalse(compFirst.text.contains("What happened, and what do I want to remember?"))
        assertTrue(compFirst.text.contains(ResidentVoice.JOURNAL_HONESTY_LINE))
        assertTrue(compFirst.text.contains("- I remember you at the water."))
        assertFalse("Compression has no ambient perception", compSecond.text.contains("Perception\n"))
        assertFalse("Compression has no ambient perception", compFirst.text.contains("Perception\n"))
        assertEquals("I am awake.", compFirst.triggerText)
        assertNoLeftover(
            compFirst.text,
            ResidentVoice.JOURNAL_HONESTY_LINE,
            ResidentPrompts.EARLIER_WROTE_MARKER,
            "I remember you at the water.",
        )
    }

    @Test
    fun fuzzyActionLayerAndCompressionEndingAreVoicedOnlyInFirstPerson() {
        val base = state()
        val fuzzySecond = ResidentPrompts.buildSeedFrame(base, emptyList(), ResidentActionFormat.FUZZY_TEXT, SECOND_PERSON)
        val fuzzyName = ResidentPrompts.buildSeedFrame(base, emptyList(), ResidentActionFormat.FUZZY_TEXT, NAME_ADDRESSED)
        val fuzzyFirst = ResidentPrompts.buildSeedFrame(base, emptyList(), ResidentActionFormat.FUZZY_TEXT, FIRST_PERSON)
        assertEquals(fuzzySecond.text, fuzzyName.text)
        assertTrue(fuzzyFirst.text.contains("How I act\nI act by writing what I do in plain words at the start of my reply."))
        assertTrue(fuzzyFirst.text.contains("I can write: check body, check pack, examine, walk, take, eat, combine, place, put in ground, rest, sleep, do nothing, write journal, talk to, follow, give, accept talk, decline talk."))
        assertTrue(fuzzyFirst.text.contains("If I write something that cannot be done here, nothing happens."))
        assertEquals("Write my journal entry in plain words in my reply.", ResidentVoice.frameText(ResidentPrompts.FUZZY_JOURNAL_LINE, FIRST_PERSON))
        assertEquals("Write your journal entry in plain words in your reply.", ResidentVoice.frameText(ResidentPrompts.FUZZY_JOURNAL_LINE, NAME_ADDRESSED))
    }

    @Test
    fun voiceIsRecordedInWorldMetaBackupAndFromStored() {
        val base = state()
        val defaultMeta = WorldMeta(
            worldId = base.worldId,
            kind = base.kind,
            speed = WorldSpeed.FAST,
            paused = false,
            stopped = true,
            nextSlotDueMs = 0L,
            lastProcessedSlot = -1L,
            modelId = "model",
            modelSha256 = "sha",
            backend = "GPU",
            actionFormat = ResidentActionFormat.NATIVE_TOOL_CALLS.name,
            createdAtMs = 0L,
        )
        assertEquals("SECOND_PERSON", defaultMeta.updateVoice)
        for (voice in ResidentUpdateVoice.entries) {
            val meta = defaultMeta.copy(updateVoice = voice.name)
            assertEquals(voice, ResidentUpdateVoice.fromStored(meta.updateVoice))
            val record = WorldRecord(base, WorldSnapshot.stateHash(base, emptyList()), meta)
            val backup = WorldBackup.build(record, emptyList(), 0L)
            assertTrue("Backup records voice ${voice.name}", backup.contains("\"updateVoice\": \"${voice.name}\""))
            assertTrue("Backup keeps action format", backup.contains("\"actionFormat\": \"NATIVE_TOOL_CALLS\""))
        }
    }
}
