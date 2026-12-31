package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.ExamineConfig
import com.gemmavillage.core.config.ExamineTexts
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.config.WorldGenConfig
import com.gemmavillage.core.tools.FuzzyActionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Resolver target suffixes, combine reach/shortage, examine range, and editable physical text. TEST worlds only. */
class ResolverExamineTest {
    private fun world(
        config: WorldConfig = WorldConfig.DEFAULT,
        body: BodyRuleConfig = BodyRuleConfig(),
    ): WorldState = WorldGenerator.create("resolver_examine", WorldKind.TEST, 7L, config, body)

    private fun act(state: WorldState, tool: String, args: Map<String, String?> = emptyMap()): CallResult =
        WorldRules.apply(state, TurnKind.ACTION, ActionCall(tool, args))

    private fun combine(state: WorldState, a: String, b: String): CallResult =
        act(state, "combine", mapOf("a" to a, "b" to b))

    private fun nodesAt(vararg nodes: ResourceNode, base: WorldState = world()): WorldState =
        base.copy(nodes = nodes.toList(), placed = emptyList())

    private fun placedAt(vararg placed: PlacedThing, base: WorldState = world()): WorldState =
        base.copy(nodes = emptyList(), placed = placed.toList())

    private fun groundStickAt(base: WorldState, dx: Int, dy: Int = 0, id: String = "fallen_stick_1"): PlacedThing =
        PlacedThing(id, base.resident.x + dx, base.resident.y + dy, PlacedKind.GROUND_ITEM, "fallen_stick", 5)

    private fun nodeAt(base: WorldState, kind: NodeKind, dx: Int, dy: Int = 0): ResourceNode =
        ResourceNode(
            id = "${kind.idPrefix}_1",
            kind = kind,
            x = base.resident.x + dx,
            y = base.resident.y + dy,
            amount = 5,
            maxAmount = 5,
        )

    @Test
    fun stripRelationRemovesPerceptionDistanceAndDirectionSuffixes() {
        assertEquals("fallen stick", ThingResolver.stripRelation("fallen stick at your feet"))
        assertEquals("fallen stick", ThingResolver.stripRelation("fallen stick at your feet."))
        assertEquals("bush", ThingResolver.stripRelation("bush east, a few steps away"))
        assertEquals("bush", ThingResolver.stripRelation("bush south-west, a short distance away"))
        assertEquals("bush", ThingResolver.stripRelation("bush north-east, further away."))
        assertEquals("the shore", ThingResolver.stripRelation("the shore to the north, a few steps away"))
        assertEquals("fallen stick", ThingResolver.stripRelation("fallen stick at your feet, east"))
        assertEquals("fallen stick", ThingResolver.stripRelation("fallen stick right here"))
        assertEquals("woven hollow shape", ThingResolver.stripRelation("woven hollow shape"))
        assertEquals("fallen stick", ThingResolver.stripRelation("fallen stick"))
        assertEquals("east", ThingResolver.stripRelation("east"))
    }

    @Test
    fun everyTargetVerbAcceptsPerceptionSuffixesInNativeAndFuzzyFormats() {
        val base = world()
        val rx = base.resident.x
        val ry = base.resident.y
        val stick = groundStickAt(base, 0)
        val state = placedAt(stick, base = base)

        // Native examine with the perception phrase.
        val examined = act(state, "examine", mapOf("target" to "fallen stick at your feet"))
        assertTrue(examined.resultText, examined.applied)
        assertEquals("The fallen stick is brown and dry, snapped at one end.", examined.resultText)

        // Native take with the perception phrase, direct from the ground.
        val taken = act(state, "take", mapOf("target" to "fallen stick at your feet", "count" to "1"))
        assertTrue(taken.resultText, taken.applied)
        assertEquals(1, CarryRules.carriedCount(taken.state, "fallen_stick"))
        assertEquals(4, taken.state.placed.single { it.id == stick.id }.count)

        // Native walk with distance and direction suffixes.
        val walked = WorldRules.resolveWalkTarget(state, "woods west, a short distance away")
        assertNotNull("Walk resolves a perception phrase", walked)
        assertEquals("the dense patch of trees", walked!!.label)
        val shelter = act(state, "walk_to", mapOf("target" to "shelter at your feet"))
        assertTrue(shelter.resultText, shelter.applied)

        // Native combine with suffixes on both inputs.
        val sticks = CarryRules.addToPack(nodesAt(base = base), "fallen_stick", 2)
        val combined = combine(sticks, "fallen stick at your feet", "fallen stick a few steps away")
        assertTrue(combined.resultText, combined.applied)
        assertEquals(1, CarryRules.carriedCount(combined.state, "stick_bundle"))
        assertEquals(0, CarryRules.carriedCount(combined.state, "fallen_stick"))

        // Native eat, place, and put_in_ground with suffixes.
        val berries = CarryRules.addToPack(nodesAt(base = base), "berries", 1)
        val eaten = act(berries, "eat", mapOf("item" to "berries at your feet"))
        assertTrue(eaten.resultText, eaten.applied)
        val placeState = CarryRules.addToPack(nodesAt(base = base), "fallen_stick", 1)
        val placed = act(placeState, "place", mapOf("item" to "fallen stick at your feet"))
        assertTrue(placed.resultText, placed.applied)
        assertEquals("fallen_stick", placed.state.placed.single().itemId)
        val seedState = CarryRules.addToPack(nodesAt(base = base), "seeds", 1)
        val planted = act(seedState, "put_in_ground", mapOf("item" to "seeds at your feet"))
        assertTrue(planted.resultText, planted.applied)
        assertEquals(PlacedKind.PLANTED_SEEDS, planted.state.placed.single().kind)

        // Fuzzy format: perception language reaches the same resolved target.
        val fuzzyExamine = FuzzyActionParser.parse("I examine the fallen stick at your feet.", state, TurnKind.ACTION)
        assertEquals("examine", fuzzyExamine.action?.tool)
        assertEquals("fallen stick", fuzzyExamine.action?.arguments?.get("target"))
        val fuzzyExamineResult = act(state, fuzzyExamine.action!!.tool, fuzzyExamine.action!!.arguments)
        assertTrue(fuzzyExamineResult.resultText, fuzzyExamineResult.applied)

        val fuzzySticks = CarryRules.addToPack(nodesAt(base = base), "fallen_stick", 2)
        val fuzzyCombine = FuzzyActionParser.parse(
            "I combine the fallen stick at your feet with the fallen stick a few steps away.",
            fuzzySticks,
            TurnKind.ACTION,
        )
        assertEquals("combine", fuzzyCombine.action?.tool)
        val fuzzyCombineResult = act(fuzzySticks, fuzzyCombine.action!!.tool, fuzzyCombine.action!!.arguments)
        assertTrue(fuzzyCombineResult.resultText, fuzzyCombineResult.applied)
        assertEquals(1, CarryRules.carriedCount(fuzzyCombineResult.state, "stick_bundle"))

        val fuzzyWalk = FuzzyActionParser.parse("I walk to the woods west, a short distance away.", state, TurnKind.ACTION)
        assertEquals("walk_to", fuzzyWalk.action?.tool)
        assertEquals("woods", fuzzyWalk.action?.arguments?.get("target"))
        assertNotNull(WorldRules.resolveWalkTarget(state, fuzzyWalk.action!!.arguments.getValue("target")!!))

        // Voice framing never changes the resolved thing: examine text has no second-person words.
        val woven = CarryRules.addToPack(nodesAt(base = base), "woven_hollow_shape", 1)
        val wovenLine = act(woven, "examine", mapOf("target" to "woven hollow shape at your feet")).resultText
        assertFalse(wovenLine.contains(" your ", ignoreCase = true))
        assertEquals(wovenLine, ResidentVoice.toFirstPerson(wovenLine))
    }

    @Test
    fun examineSucceedsAtFeetAndFewStepsAndRefusesShortDistanceOrFurtherWithWalkOffer() {
        val base = world(WorldConfig.DEFAULT, BodyRuleConfig(sightRadius = 16))

        val feet = placedAt(groundStickAt(base, 0), base = base)
        val atFeet = act(feet, "examine", mapOf("target" to "fallen stick at your feet"))
        assertTrue(atFeet.resultText, atFeet.applied)
        assertEquals("The fallen stick is brown and dry, snapped at one end.", atFeet.resultText)

        val fewSteps = placedAt(groundStickAt(base, 3), base = base)
        val steps = act(fewSteps, "examine", mapOf("target" to "fallen stick east, a few steps away"))
        assertTrue(steps.resultText, steps.applied)
        assertEquals("The fallen stick is brown and dry, snapped at one end.", steps.resultText)

        val short = placedAt(groundStickAt(base, 6), base = base)
        val tooFar = act(short, "examine", mapOf("target" to "fallen stick east, a short distance away"))
        assertFalse(tooFar.applied)
        assertTrue(tooFar.resultText, tooFar.resultText.contains("fallen stick"))
        assertTrue(tooFar.resultText, tooFar.resultText.contains("walk"))
        assertEquals("The fallen stick is too far away. Would you like to walk to it?", tooFar.resultText)

        val further = placedAt(groundStickAt(base, 12), base = base)
        val far = act(further, "examine", mapOf("target" to "fallen stick east, further away"))
        assertFalse(far.applied)
        assertEquals("The fallen stick is too far away. Would you like to walk to it?", far.resultText)
    }

    @Test
    fun examineResolvesCarriedHeldPlacedItemsTerrainAndPhenomenon() {
        val base = nodesAt(base = world(WorldConfig.DEFAULT, BodyRuleConfig(sightRadius = 16)))

        // Carried woven shape by name, with and without a perception suffix.
        val wovenState = CarryRules.addToPack(base, "woven_hollow_shape", 1)
        val woven = act(wovenState, "examine", mapOf("target" to "woven hollow shape"))
        assertTrue(woven.resultText, woven.applied)
        assertEquals("The woven hollow shape is woven from pale strands, open at the top and hollow.", woven.resultText)
        val wovenSuffix = act(wovenState, "examine", mapOf("target" to "woven hollow shape at your feet"))
        assertTrue(wovenSuffix.resultText, wovenSuffix.applied)
        assertEquals(woven.resultText, wovenSuffix.resultText)

        // Held medium item.
        val heldState = CarryRules.addToHand(base, "rock")
        val held = act(heldState, "examine", mapOf("target" to "rock"))
        assertTrue(held.resultText, held.applied)
        assertEquals("The rock is rough, grey, and heavy.", held.resultText)

        // Placed item at feet by plain name.
        val placedState = CarryRules.placeOnGround(base, "fallen_log", 1)
        val placed = act(placedState, "examine", mapOf("target" to "fallen log at your feet"))
        assertTrue(placed.resultText, placed.applied)
        assertEquals("The fallen log is thick, rough-barked, and solid.", placed.resultText)

        // Fire at feet.
        val fireState = base.copy(
            placed = base.placed + PlacedThing("thing_1", base.resident.x, base.resident.y, PlacedKind.FIRE, burnRounds = 4),
        )
        val fire = act(fireState, "examine", mapOf("target" to "fire at your feet"))
        assertTrue(fire.resultText, fire.applied)
        assertEquals("Flames move over the dry sticks.", fire.resultText)

        // Terrain at feet.
        assertEquals(Terrain.ROCK_HOLE, WorldRules.mapOf(base).terrainAt(base.resident.x, base.resident.y))
        val hole = act(base, "examine", mapOf("target" to "small hole in the rocks, dry"))
        assertTrue(hole.resultText, hole.applied)
        assertEquals(ExamineTexts.defaultFor(ExamineTexts.terrainKey(Terrain.ROCK_HOLE)), hole.resultText)

        // Current phenomenon by its configured label.
        val weather = WorldWeather.weatherAt(base)
        val weatherLabel = base.config.phenomena.labelFor(weather)
        val sky = act(base, "examine", mapOf("target" to weatherLabel))
        assertTrue(sky.resultText, sky.applied)
        assertEquals(ExamineTexts.defaultFor(ExamineTexts.phenomenonKey(weather)), sky.resultText)
    }

    @Test
    fun combineReachUsesPackHandGroundAndReachableNodesAndRefusesShortageHonestly() {
        val base = nodesAt(base = world())

        // One stick: honest shortage line, inputs kept.
        val oneStick = CarryRules.addToPack(base, "fallen_stick", 1)
        val shortage = combine(oneStick, "fallen stick", "fallen stick")
        assertFalse(shortage.applied)
        assertEquals("You have only one fallen stick.", shortage.resultText)
        assertEquals(oneStick, shortage.state)
        assertEquals(1, CarryRules.carriedCount(shortage.state, "fallen_stick"))
        assertTrue(shortage.state.resident.work.isEmpty())

        // Missing input: honest line naming the missing thing and what is carried.
        val missing = combine(oneStick, "fallen stick", "sharp stone")
        assertFalse(missing.applied)
        assertEquals("You do not have a sharp stone. You carry: 1 fallen stick.", missing.resultText)
        assertFalse(missing.resultText.contains("Nothing happens"))
        assertEquals(oneStick, missing.state)
        assertEquals(1, CarryRules.carriedCount(missing.state, "fallen_stick"))

        // Two sticks in the pack bundle in one round.
        val twoSticks = CarryRules.addToPack(base, "fallen_stick", 2)
        val bundled = combine(twoSticks, "fallen stick", "fallen stick")
        assertTrue(bundled.resultText, bundled.applied)
        assertEquals("The fallen sticks are used up. You pick up the bundle of sticks.", bundled.resultText)
        assertEquals(1, CarryRules.carriedCount(bundled.state, "stick_bundle"))
        assertEquals(0, CarryRules.carriedCount(bundled.state, "fallen_stick"))

        // One in the pack and one on the ground at feet still bundle.
        val split = CarryRules.placeOnGround(CarryRules.addToPack(base, "fallen_stick", 1), "fallen_stick", 1)
        val splitBundle = combine(split, "fallen stick at your feet", "fallen stick")
        assertTrue(splitBundle.resultText, splitBundle.applied)
        assertEquals(1, CarryRules.carriedCount(splitBundle.state, "stick_bundle"))
        assertEquals(0, CarryRules.carriedCount(splitBundle.state, "fallen_stick"))
        assertTrue(splitBundle.state.placed.none { it.kind == PlacedKind.GROUND_ITEM && it.itemId == "fallen_stick" })

        // Reachable rock node combines with a carried sharp stone on round one.
        val rockDx = base.body.takeReachTiles
        val rock = ResourceNode(
            id = "rock_1",
            kind = NodeKind.ROCK,
            x = base.resident.x + rockDx,
            y = base.resident.y,
            amount = 5,
            maxAmount = 5,
        )
        val rockState = CarryRules.addToPack(base.copy(nodes = listOf(rock)), "sharp_stone", 1)
        val strike = combine(rockState, "sharp stone at your feet", "rock east, a few steps away")
        assertTrue(strike.resultText, strike.applied)
        assertEquals(1, strike.state.resident.work.single().roundsDone)
        assertEquals(5, strike.state.nodes.single().amount)
        assertEquals(1, CarryRules.carriedCount(strike.state, "sharp_stone"))
    }

    @Test
    fun combineOutcomesStateConsumptionMissingCarryAndPersistingProgressInputs() {
        val base = nodesAt(base = world())
        val inputs = CarryRules.addToPack(
            CarryRules.addToPack(base, "twisted_fiber", 1),
            "stick_bundle",
            1,
        )

        // Progress ticks say both inputs remain while work continues.
        val first = combine(inputs, "bundle of sticks", "twisted fiber")
        assertTrue(first.resultText, first.applied)
        assertEquals(1, first.state.resident.work.single().roundsDone)
        assertTrue(first.resultText, first.resultText.contains("The bundle of sticks and twisted fiber are still in hand."))
        assertEquals(1, CarryRules.carriedCount(first.state, "twisted_fiber"))
        assertEquals(1, CarryRules.carriedCount(first.state, "stick_bundle"))

        // Completion states both consumed inputs and names the result added to the pack.
        val done = combine(
            CarryRules.addToPack(CarryRules.addToPack(base, "twisted_fiber", 1), "stick_bundle", 1),
            "twisted fiber",
            "bundle of sticks",
        )
        assertTrue(done.resultText, done.applied)
        // Fresh two-round progress first, then the exact final line after the last tick.
        val second = combine(done.state, "twisted fiber", "bundle of sticks")
        assertTrue(second.resultText, second.applied)
        val final = combine(second.state, "twisted fiber", "bundle of sticks")
        assertTrue(final.resultText, final.applied)
        assertEquals(
            "The twisted fiber and bundle of sticks are used up. You add 1 woven hollow shape to your pack.",
            final.resultText,
        )
        assertEquals(1, CarryRules.carriedCount(final.state, "woven_hollow_shape"))
        assertEquals(0, CarryRules.carriedCount(final.state, "twisted_fiber"))
        assertEquals(0, CarryRules.carriedCount(final.state, "stick_bundle"))

        // A missing input names it and lists carried items instead of a generic refusal.
        val missingState = CarryRules.addToPack(
            CarryRules.addToPack(base, "fiber_strands", 9),
            "woven_hollow_shape",
            1,
        )
        val missing = combine(missingState, "twisted fiber", "bundle of sticks")
        assertFalse(missing.applied)
        assertEquals(
            "You do not have a twisted fiber. You carry: 9 fiber strands, 1 woven hollow shape.",
            missing.resultText,
        )
        assertEquals(missingState, missing.state)
    }

    @Test
    fun everyCatalogNodeTerrainAndPhenomenonHasEditablePhysicalExamineText() {
        val banned = Regex(
            "\\b(use|uses|useful|purpose|for|make|makes|made|spark|sparks|fire|fires|cook|cooks|cooked|" +
                "eat|eats|food|fuel|tool|tools|weapon|carry|carries|pack|capacity|recipe|recipes|combine|" +
                "combines|bind|binds|attach|attaches|sharpen|sharper)\\b",
            RegexOption.IGNORE_CASE,
        )
        val required = ArrayList<String>()
        for (def in ItemCatalog.ALL) {
            val key = ExamineTexts.itemKey(def.id)
            val appearance = ItemCatalog.appearance(def.id)
            assertNotNull("Catalog entry has appearance: ${def.id}", appearance)
            assertNotNull("Catalog entry has examine key: ${def.id}", ExamineTexts.defaults[key])
            assertTrue("Item examine text is nonblank: ${def.id}", ExamineTexts.defaultFor(key).isNotBlank())
            assertFalse("Item appearance has no use-label: $key", banned.containsMatchIn(appearance!!))
            required += key
        }
        for (kind in NodeKind.entries) {
            val key = ExamineTexts.nodeKey(kind)
            assertTrue("Node examine text is nonblank: $key", ExamineTexts.defaultFor(key).isNotBlank())
            assertFalse("Node examine text has no use-label: $key", banned.containsMatchIn(ExamineTexts.defaultFor(key)))
            required += key
        }
        for (terrain in Terrain.entries) {
            val key = ExamineTexts.terrainKey(terrain)
            assertTrue("Terrain examine text is nonblank: $key", ExamineTexts.defaultFor(key).isNotBlank())
            assertFalse("Terrain examine text has no use-label: $key", banned.containsMatchIn(ExamineTexts.defaultFor(key)))
            required += key
        }
        for (phenomenon in Phenomenon.entries) {
            val key = ExamineTexts.phenomenonKey(phenomenon)
            assertTrue("Phenomenon examine text is nonblank: $key", ExamineTexts.defaultFor(key).isNotBlank())
            assertFalse("Phenomenon examine text has no use-label: $key", banned.containsMatchIn(ExamineTexts.defaultFor(key)))
            required += key
        }
        for (key in required) {
            assertTrue("Editable list includes $key", ExamineTexts.EDITABLE.any { it.first == key })
        }

        // Overrides in World parameters win at runtime for item, node, terrain, and phenomenon.
        val edited = WorldConfig.DEFAULT.withGeneration(
            WorldGenConfig(
                examine = ExamineConfig()
                    .withText(ExamineTexts.itemKey("sharp_stone"), "The sharp stone is smooth and cold.")
                    .withText(ExamineTexts.nodeKey(NodeKind.BERRY_BUSH), "The bush is twiggy and bare.")
                    .withText(ExamineTexts.terrainKey(Terrain.MEADOW), "The meadow is wet, dark soil.")
                    .withText(ExamineTexts.phenomenonKey(Phenomenon.CLEAR), "The sky is pale and still."),
            ),
        )
        val base = world(edited, BodyRuleConfig(sightRadius = 16))
        val bush = ResourceNode(
            "berry_bush_1", NodeKind.BERRY_BUSH, base.resident.x, base.resident.y, 5, 5,
        )
        val state = CarryRules.addToPack(base.copy(nodes = listOf(bush)), "sharp_stone", 1)
        assertEquals("The sharp stone is smooth and cold.", act(state, "examine", mapOf("target" to "sharp stone")).resultText)
        assertEquals("The bush is twiggy and bare.", act(state, "examine", mapOf("target" to "bush")).resultText)
        val map = WorldRules.mapOf(state)
        val meadowPos = (0 until WORLD_SIZE).asSequence()
            .flatMap { y -> (0 until WORLD_SIZE).asSequence().map { x -> TilePos(x, y) } }
            .first { map.terrainAt(it.x, it.y) == Terrain.MEADOW }
        val meadowState = state.copy(resident = state.resident.copy(x = meadowPos.x, y = meadowPos.y))
        assertEquals("The meadow is wet, dark soil.", act(meadowState, "examine", mapOf("target" to "meadow")).resultText)
        assertEquals("The sky is pale and still.", act(state, "examine", mapOf("target" to "clear sky")).resultText)

        // Blank reset returns to the built-in default, and overrides survive config JSON.
        val reset = edited.generation.examine.reset(ExamineTexts.itemKey("sharp_stone"))
        assertNull(reset.overrideFor(ExamineTexts.itemKey("sharp_stone")))
        assertEquals(
            ExamineTexts.defaultFor(ExamineTexts.itemKey("sharp_stone")),
            reset.text(ExamineTexts.itemKey("sharp_stone")),
        )
        val decoded = WorldConfig.fromJson(edited.toJson())
        assertEquals("The bush is twiggy and bare.", decoded.generation.examine.text(ExamineTexts.nodeKey(NodeKind.BERRY_BUSH)))
    }
}
