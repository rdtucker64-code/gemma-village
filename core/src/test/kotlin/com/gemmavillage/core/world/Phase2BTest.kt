package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.SizeRules
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.config.WorldGenConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** Phase 2B: fire effort, passive woven shapes, plain look/examine/walk, carry rules, ticks, migration. */
class Phase2BTest {
    private fun world(
        config: WorldConfig = WorldConfig.DEFAULT,
        body: BodyRuleConfig = BodyRuleConfig(),
    ): WorldState = WorldGenerator.create("test_village", WorldKind.TEST, 7L, config, body)

    private fun act(state: WorldState, tool: String, args: Map<String, String?> = emptyMap()): CallResult =
        WorldRules.apply(state, TurnKind.ACTION, ActionCall(tool, args))

    private fun combine(state: WorldState, a: String, b: String): CallResult =
        act(state, "combine", mapOf("a" to a, "b" to b))

    @Test
    fun fireEffortIsTwoToThreeRoundsAndStrikingAndFrictionToolsSurvive() {
        val gen = WorldGenConfig()
        assertEquals(2, gen.roundsFor("l3_sparks"))
        assertEquals(2, gen.roundsFor("l3_smoking_fiber"))
        assertEquals(3, gen.roundsFor("l3_friction_smoking_fiber"))
        assertEquals(2, gen.roundsFor("l3_burning_stick"))
        assertEquals(2, gen.roundsFor("l3_cooked_berries"))
        assertEquals(0.20, gen.effort.slipChance, 0.0)

        // Sparks: two rounds, sharp stone and rock both survive.
        var state = CarryRules.addToPack(world().withNearbyRock(), "sharp_stone", 1)
        val rockCountBefore = state.nodes.count { it.kind == NodeKind.ROCK }
        val first = combine(state, "sharp stone", "rock")
        assertTrue(first.applied)
        assertEquals("Sparked once, not finished", 1, first.state.resident.work.single().roundsDone)
        assertEquals(1, CarryRules.carriedCount(first.state, "sharp_stone"))
        state = first.state
        val second = combine(state, "sharp stone", "rock")
        assertTrue(second.applied)
        assertEquals("Sparks appear after two rounds", EffectKind.SPARKS, second.state.effects.single().kind)
        assertEquals(gen.fire.sparkRounds, second.state.effects.single().roundsLeft)
        assertEquals("Sharp stone survives striking", 1, CarryRules.carriedCount(second.state, "sharp_stone"))
        assertEquals("Rock node survives striking", rockCountBefore, second.state.nodes.count { it.kind == NodeKind.ROCK })
        assertTrue(second.observerDetail.contains("rule=l3_sparks"))

        // Friction: three rounds, stick and log both survive.
        val fixtured = CarryRules.placeOnGround(world().copy(placed = emptyList()), "twisted_fiber", 1)
        var friction = CarryRules.addToHand(CarryRules.addToPack(fixtured, "fallen_stick", 1), "fallen_log")
        repeat(2) { round ->
            val step = combine(friction, "fallen stick", "fallen log")
            assertTrue(step.applied)
            assertEquals("Friction round ${round + 1}", round + 1, step.state.resident.work.single().roundsDone)
            assertEquals("Stick survives friction", 1, CarryRules.carriedCount(step.state, "fallen_stick"))
            assertEquals("Log stays in hand", "fallen_log", step.state.resident.hand?.itemId)
            friction = step.state
        }
        val frictionDone = combine(friction, "fallen stick", "fallen log")
        assertTrue(frictionDone.applied)
        assertEquals(EffectKind.SMOKE, frictionDone.state.effects.single().kind)
        assertEquals("Stick survives friction completion", 1, CarryRules.carriedCount(frictionDone.state, "fallen_stick"))
        assertEquals("Log survives friction completion", "fallen_log", frictionDone.state.resident.hand?.itemId)
    }

    @Test
    fun fireChainFromSmokingFiberToBurningStickToFireAndCookedBerries() {
        var state = CarryRules.placeOnGround(CarryRules.addToPack(world().copy(placed = emptyList()).withNearbyRock(), "sharp_stone", 1), "twisted_fiber", 1)
        repeat(2) {
            val r = combine(state, "sharp stone", "rock")
            assertTrue(r.resultText, r.applied)
            state = r.state
        }
        assertEquals("Fiber at the spot gives smoking fiber", EffectKind.SMOKE, state.effects.single().kind)
        val fiberPlacedId = state.placed.single { it.itemId == "twisted_fiber" }.id
        assertEquals(fiberPlacedId, state.effects.single().anchorId)

        state = CarryRules.addToPack(state, "fallen_stick", 2)
        val burningFirst = combine(state, "smoking twisted fiber", "fallen stick")
        assertTrue(burningFirst.applied)
        assertEquals(1, burningFirst.state.resident.work.single().roundsDone)
        state = burningFirst.state
        val burningDone = combine(state, "smoking twisted fiber", "fallen stick")
        assertTrue(burningDone.resultText, burningDone.applied)
        state = burningDone.state
        assertEquals("Burning stick is the medium result", "burning_stick", state.resident.hand?.itemId)
        assertEquals("One stick was consumed", 1, CarryRules.carriedCount(state, "fallen_stick"))
        assertTrue("Smoking fiber was consumed", state.placed.none { it.itemId == "twisted_fiber" })
        assertTrue("Effect is consumed with the fiber", state.effects.none { it.kind == EffectKind.SMOKE })

        // Place the burning stick on the remaining stick: a fire starts.
        val placedFire = act(state, "place", mapOf("item" to "burning stick", "onto" to "fallen stick"))
        assertTrue(placedFire.resultText, placedFire.applied)
        state = placedFire.state
        val fire = state.placed.single { it.kind == PlacedKind.FIRE }
        assertEquals(WorldGenConfig().fire.fireStartRounds, fire.burnRounds)
        assertEquals(0, CarryRules.carriedCount(state, "fallen_stick"))
        assertTrue(placedFire.observerDetail.contains("place=fire"))

        // Feed the fire: one stick adds fuel rounds up to the cap and is consumed.
        val fed = combine(CarryRules.addToPack(state, "fallen_stick", 1), "fallen stick", "fire")
        assertTrue(fed.resultText, fed.applied)
        assertEquals(fire.burnRounds + WorldGenConfig().fire.stickFuelRounds, fed.state.placed.single { it.kind == PlacedKind.FIRE }.burnRounds)
        assertEquals(0, CarryRules.carriedCount(fed.state, "fallen_stick"))

        // Cook berries: two rounds, raw berries consumed, cooked berries kept.
        state = CarryRules.addToPack(fed.state, "berries", 1)
        val warm = combine(state, "berries", "fire")
        assertTrue(warm.applied)
        assertEquals(1, warm.state.resident.work.single().roundsDone)
        state = warm.state
        val cooked = combine(state, "berries", "fire")
        assertTrue(cooked.resultText, cooked.applied)
        assertEquals(1, CarryRules.carriedCount(cooked.state, "cooked_berries"))
        assertEquals(0, CarryRules.carriedCount(cooked.state, "berries"))

        // Cooking is a designed incentive, not neutral physics: cooked 20 vs raw 12 hunger.
        val gen = cooked.state.config.generation
        assertEquals(20, gen.food.hungerFor("cooked_berries", cooked.state.body))
        assertEquals(12, gen.food.hungerFor("berries", cooked.state.body))
    }

    @Test
    fun wovenShapesArePassivePackCapacityAndNeverUseTheHand() {
        var state = CarryRules.addToPack(world(), "twisted_fiber", 1)
        state = CarryRules.addToPack(state, "stick_bundle", 1)
        repeat(3) { round ->
            val r = combine(state, "twisted fiber", "stick bundle")
            assertTrue(r.resultText, r.applied)
            state = r.state
            if (round < 2) assertEquals("Pack holds the inputs while working", 1, CarryRules.carriedCount(state, "stick_bundle"))
        }
        assertEquals(1, CarryRules.carriedCount(state, "woven_hollow_shape"))
        assertEquals("Woven shape never occupies the hand", null, state.resident.hand)
        assertTrue(state.resident.pack.any { it.itemId == "woven_hollow_shape" })
        assertEquals(30 + 6, CarryRules.packCapacity(state))
        assertEquals(6, ItemCatalog.packBonus("woven_hollow_shape"))
        assertEquals(12, ItemCatalog.packBonus("bigger_woven_hollow_shape"))

        val tight = WorldConfig.DEFAULT.withGeneration(
            WorldGenConfig(sizeRules = SizeRules(packCapacity = 6, carryLimit = 20)),
        )
        val withShape = world(tight).copy(
            resident = world(tight).resident.copy(
                pack = listOf(ItemStack("woven_hollow_shape", 1), ItemStack("pebble", 10)),
            ),
        )
        assertEquals(12, CarryRules.packCapacity(withShape))
        assertTrue("Woven bonus lets the pack hold past the base capacity", CarryRules.canAddToPack(withShape, "pebble", 1))
        assertFalse("Woven bonus is capacity, not unlimited", CarryRules.canAddToPack(withShape, "pebble", 2))
        assertTrue("Woven capacity still works with full hands", CarryRules.canAddToPack(
            withShape.copy(resident = withShape.resident.copy(hand = ItemStack("fallen_log", 1))), "pebble", 1))
    }

    @Test
    fun checkBodyAddendumSaysNotTiredAboveThresholdsAndSensationsBelow() {
        val state = world()
        val settled = state.copy(resident = state.resident.copy(energy = 100, hunger = 10, health = 90))
        val body = act(settled, "check_body").resultText
        assertEquals("You feel rested. You aren't tired. You aren't hungry.", body)
        assertEquals("I feel rested. I am not tired. I am not hungry.", ResidentVoice.toFirstPerson(body))
        assertEquals(
            "Calla — you feel rested. You aren't tired. You aren't hungry.",
            ResidentVoice.residentText(body, ResidentUpdateVoice.NAME_ADDRESSED, "Calla"),
        )

        val hungry = state.copy(resident = state.resident.copy(energy = 100, hunger = 30, health = 90))
        val hungryBody = act(hungry, "check_body").resultText
        assertTrue(hungryBody, hungryBody.contains("Your stomach feels hollow."))
        assertFalse(hungryBody.contains("You aren't tired."))
        assertFalse("Sensation lines stay as before, no addendum", hungryBody.contains("not tired"))
        assertFalse("No rested addendum while hungry", hungryBody.contains("feel rested"))
        assertFalse("No hunger addendum while hungry", hungryBody.contains("not hungry"))
    }

    @Test
    fun lookAndExamineUsePlainNamesNoIdsOrCountsAndExamineGivesDetail() {
        val state = world().withNearbyBush().withNearbyResource("loose_stone_1", 0, -1)
        val looked = act(state, "look_around")
        assertTrue(looked.applied)
        val lookText = looked.resultText
        assertFalse("Look has no internal ids", lookText.contains("berry_bush_1"))
        assertFalse("Look has no raw item ids", lookText.contains("fallen_stick"))
        assertFalse("Look has no item counts", Regex("\\bwith \\d+\\b").containsMatchIn(lookText))
        assertTrue(lookText.contains("- A bush at your feet."))

        val examined = act(looked.state, "examine", mapOf("target" to "bush"))
        assertTrue(examined.resultText, examined.applied)
        assertEquals("The bush has red berries on it.", examined.resultText)
        assertFalse(examined.resultText.any { it.isDigit() })
        val examinedStone = act(looked.state, "examine", mapOf("target" to "loose stone"))
        assertEquals("The loose stone is small and rough.", examinedStone.resultText)
        val missing = act(looked.state, "examine", mapOf("target" to "moon"))
        assertFalse(missing.applied)
        assertEquals("Nothing like that is in view.", missing.resultText)

        // A carried item can be examined by its plain name; answers are physical only.
        val carrying = CarryRules.addToPack(looked.state, "sharp_stone", 1)
        val sharp = act(carrying, "examine", mapOf("target" to "sharp stone"))
        assertTrue(sharp.resultText, sharp.applied)
        assertEquals("The sharp stone is grey, hard, with one thin edge.", sharp.resultText)
        val carriedStone = CarryRules.addToPack(looked.state, "loose_sharp_head_stick", 1)
        val head = act(carriedStone, "examine", mapOf("target" to "loose sharp head stick"))
        assertTrue(head.resultText, head.applied)
        assertFalse("Carried examine stays physical", head.resultText.contains("spark"))
        assertEquals(
            "The stick with a sharp stone head, loose is a thin grey stone sitting loose on the end of a dry stick.",
            head.resultText,
        )
    }

    @Test
    fun examineDescriptionsGivePhysicalTraitsOnlyAndNeverUsesOrRecipes() {
        val banned = Regex(
            "\\b(use|uses|useful|purpose|for|make|makes|made|spark|sparks|fire|fires|cook|cooks|cooked|" +
                "eat|eats|food|fuel|tool|tools|weapon|carry|carries|pack|capacity|recipe|recipes|combine|" +
                "combines|bind|binds|attach|attaches|sharpen|sharper)\\b",
            RegexOption.IGNORE_CASE,
        )
        for (def in ItemCatalog.ALL) {
            val look = ItemCatalog.appearance(def.id)
            assertNotNull("Every item has a plain physical appearance: ${def.id}", look)
            assertFalse("No purpose or recipe wording for ${def.id}: $look", banned.containsMatchIn(look!!))
            assertFalse("No digits in appearance for ${def.id}: $look", look.any { it.isDigit() })
        }
        val state = CarryRules.addToPack(world(), "sharp_stone", 1)
        val line = act(state, "examine", mapOf("target" to "sharp stone")).resultText
        assertEquals("The sharp stone is grey, hard, with one thin edge.", line)
        assertFalse(banned.containsMatchIn(line.removePrefix("The sharp stone ")))
    }

    @Test
    fun walkResolvesDirectionsLandmarksAndPlainThingsAndHidesInternalIds() {
        val state = world().withNearbyBush()
        val east = WorldRules.resolveWalkTarget(state, "east")
        assertNotNull(east)
        assertTrue(east!!.direction)
        assertEquals(state.resident.y, east.pos.y)
        assertEquals(state.resident.x + state.body.walkTilesPerTurn, east.pos.x)
        val walkedEast = act(state, "walk_to", mapOf("target" to "east"))
        assertTrue(walkedEast.resultText, walkedEast.applied)
        assertTrue(walkedEast.resultText.contains("You walk east."))

        val bush = WorldRules.resolveWalkTarget(state, "bush")
        assertNotNull(bush)
        assertEquals("the bush", bush!!.label)
        val woods = WorldRules.resolveWalkTarget(state, "woods")
        assertNotNull("Landmark walk target resolves", woods)
        assertEquals("the woods", woods!!.label)

        assertNotNull("Internal id needs a prior look", WorldRules.resolveWalkTarget(state, "berry_bush_1") == null)
        val looked = act(state, "look_around")
        val knownId = WorldRules.resolveWalkTarget(looked.state, "berry_bush_1")
        assertNotNull("Internal id works as hidden alias after look", knownId)
        assertEquals("the bush", knownId!!.label)

        val unknown = act(state, "walk_to", mapOf("target" to "moon"))
        assertFalse(unknown.applied)
        assertEquals("You do not know that place.", unknown.resultText)
    }

    @Test
    fun combinePrecedenceUsesConditionalExactFamilyOrderWithNoTopTies() {
        val base = world().copy(
            resident = world().resident.copy(
                pack = listOf(
                    ItemStack("sharp_stone", 1),
                    ItemStack("rock", 1),
                    ItemStack("fallen_stick", 2),
                    ItemStack("fiber_strands", 2),
                    ItemStack("twisted_fiber", 1),
                    ItemStack("stick_bundle", 1),
                    ItemStack("fallen_log", 1),
                ),
            ),
        )
        assertEquals("No fiber: sharp stone + rock sparks", "l3_sparks", CombineResolver.bestRecipeId(base, "sharp stone", "rock"))
        val fiberHere = CarryRules.placeOnGround(base, "twisted_fiber", 1)
        assertEquals("Fiber at spot: sharp stone + rock smokes fiber", "l3_smoking_fiber", CombineResolver.bestRecipeId(fiberHere, "sharp stone", "rock"))
        assertEquals("Exact pair: rock + fallen stick", "l1_stone_head_stick", CombineResolver.bestRecipeId(base, "rock", "fallen stick"))
        assertEquals("Exact pair: stick + stick", "l1_stick_bundle", CombineResolver.bestRecipeId(base, "fallen stick", "fallen stick"))
        assertEquals("Exact pair: fiber + fiber", "l1_twisted_fiber", CombineResolver.bestRecipeId(base, "fiber strands", "fiber strands"))
        assertEquals("Exact pair: twisted fiber + bundle", "l2_woven_hollow_shape", CombineResolver.bestRecipeId(base, "twisted fiber", "stick bundle"))
        assertEquals("Exact pair: twisted fiber + log", "l2_lashed_log", CombineResolver.bestRecipeId(base, "twisted fiber", "fallen log"))

        // Hidden precedence table: no pair has two rows sharing the top rank.
        val pairs = listOf(
            "sharp stone" to "rock",
            "rock" to "fallen stick",
            "fallen stick" to "fallen stick",
            "fiber strands" to "fiber strands",
            "twisted fiber" to "stick bundle",
            "twisted fiber" to "fallen log",
            "sharp stone" to "fallen log",
        )
        for ((a, b) in pairs) {
            for (state in listOf(base, fiberHere)) {
                val rows = CombineResolver.rankingFor(state, a, b)
                assertTrue("Ranking exists for $a + $b", rows.isNotEmpty())
                val top = rows.first()
                val tied = rows.count { it.second == top.second && it.third == top.third }
                assertEquals("No tie at the top for $a + $b: $rows", 1, tied)
            }
        }
    }

    @Test
    fun seededLooseHeadSlipKeepsProgressAndConsumesNoToolsOnSuccess() {
        val slipState = world().withNearbyRock().copy(seed = 31L, rngCounter = 0L)
            .let { CarryRules.addToHand(it, "loose_sharp_head_stick") }
        val slipped = combine(slipState, "loose sharp head stick", "rock")
        assertTrue(slipped.resultText, slipped.applied)
        assertEquals("The stone slides from the stick.", slipped.resultText)
        assertEquals(1L, slipped.state.rngCounter)
        assertTrue("Loose tool comes apart", slipped.state.resident.hand == null)
        assertEquals(1, CarryRules.carriedCount(slipped.state, "sharp_stone"))
        assertEquals(1, CarryRules.carriedCount(slipped.state, "fallen_stick"))
        assertTrue(slipped.observerDetail.contains("slip=true"))

        val noSlip = world().withNearbyRock().copy(seed = 1L, rngCounter = 0L)
            .let { CarryRules.addToHand(it, "loose_sharp_head_stick") }
        val first = combine(noSlip, "loose sharp head stick", "rock")
        assertTrue(first.applied)
        assertEquals(1, first.state.resident.work.single().roundsDone)
        assertEquals("Loose tool survives a working round", "loose_sharp_head_stick", first.state.resident.hand?.itemId)
        assertEquals("Progress counter advanced", 1L, first.state.rngCounter)
        val second = combine(first.state, "loose sharp head stick", "rock")
        assertTrue(second.resultText, second.applied)
        assertEquals("Progress finishes pebbles", 3, CarryRules.carriedCount(second.state, "pebble"))
        assertEquals("Tool survives completion", "loose_sharp_head_stick", second.state.resident.hand?.itemId)
        assertTrue("Work progress cleared on completion", second.state.resident.work.isEmpty())
        assertTrue(second.observerDetail.contains("progress=2/2"))
    }

    @Test
    fun takeAllDepletionRegrowthAndPackOrHandLimits() {
        val base = world()
        val state = base.copy(
            nodes = listOf(ResourceNode("berry_bush_1", NodeKind.BERRY_BUSH, base.resident.x, base.resident.y, 8, 8)),
        )
        val take2 = act(state, "take", mapOf("target" to "bush", "count" to "2"))
        assertTrue(take2.resultText, take2.applied)
        assertEquals("Berries take all up to yield, ignoring requested count", 6, CarryRules.carriedCount(take2.state, "berries"))
        assertEquals(2, take2.state.nodes.single().amount)
        val takeRest = act(take2.state, "take", mapOf("target" to "bush", "count" to "1"))
        assertTrue(takeRest.resultText, takeRest.applied)
        assertEquals(8, CarryRules.carriedCount(takeRest.state, "berries"))
        assertEquals(0, takeRest.state.nodes.single().amount)
        val empty = act(takeRest.state, "take", mapOf("target" to "bush"))
        assertFalse(empty.applied)
        assertEquals("The bush has no berries on it.", empty.resultText)

        // Regrowth only at whole hours, capped at maxAmount.
        val noHour = WorldTick.tick(takeRest.state, 1L)
        assertEquals(0, noHour.nodes.single().amount)
        val oneHour = WorldTick.tick(takeRest.state.copy(slot = 0L), 4L)
        assertEquals(1, oneHour.nodes.single().amount)
        val capped = WorldTick.tick(takeRest.state.copy(nodes = listOf(takeRest.state.nodes.single().copy(amount = 8))), 4L)
        assertEquals(8, capped.nodes.single().amount)

        // Medium rock uses the one hand; second medium is refused while hands are full.
        val rockBase = world()
        val rockState = rockBase.copy(
            nodes = listOf(
                ResourceNode("rock_1", NodeKind.ROCK, rockBase.resident.x, rockBase.resident.y, 1, 1),
                ResourceNode("rock_2", NodeKind.ROCK, rockBase.resident.x, rockBase.resident.y, 1, 1),
            ),
        )
        val handRock = act(rockState, "take", mapOf("target" to "rock"))
        assertTrue(handRock.resultText, handRock.applied)
        assertEquals("rock", handRock.state.resident.hand?.itemId)
        val secondRock = act(handRock.state, "take", mapOf("target" to "rock"))
        assertFalse(secondRock.applied)
        assertEquals("Your hands are full.", secondRock.resultText)

        // Large boulder cannot be lifted.
        val boulderBase = world()
        val boulderState = boulderBase.copy(nodes = listOf(ResourceNode("boulder_1", NodeKind.BOULDER, boulderBase.resident.x, boulderBase.resident.y, 1, 1)))
        val boulder = act(boulderState, "take", mapOf("target" to "boulder"))
        assertFalse(boulder.applied)
        assertEquals("The boulder is too large to lift.", boulder.resultText)

        // Pack capacity and carry limit refuse without deleting the node harvest.
        val packed = WorldConfig.DEFAULT.withGeneration(WorldGenConfig(sizeRules = SizeRules(packCapacity = 30, carryLimit = 3)))
        val packedBase = world(packed)
        val fullPack = CarryRules.addToPack(
            packedBase.copy(nodes = listOf(ResourceNode("berry_bush_1", NodeKind.BERRY_BUSH, packedBase.resident.x, packedBase.resident.y, 8, 8))),
            "pebble", 3,
        )
        val limitRefused = act(fullPack, "take", mapOf("target" to "bush"))
        assertFalse(limitRefused.applied)
        assertEquals("Your arms are full.", limitRefused.resultText)
        assertEquals(8, limitRefused.state.nodes.single().amount)

        val smallPack = WorldConfig.DEFAULT.withGeneration(WorldGenConfig(sizeRules = SizeRules(packCapacity = 2, carryLimit = 20)))
        val smallBase = world(smallPack)
        val capacityFull = CarryRules.addToPack(
            smallBase.copy(nodes = listOf(ResourceNode("berry_bush_1", NodeKind.BERRY_BUSH, smallBase.resident.x, smallBase.resident.y, 8, 8))),
            "pebble", 2,
        )
        val packRefused = act(capacityFull, "take", mapOf("target" to "bush"))
        assertFalse(packRefused.applied)
        assertEquals("The pack is full.", packRefused.resultText)
        assertEquals(8, packRefused.state.nodes.single().amount)
    }

    @Test
    fun resultRoutingSendsOverflowToGroundAndNeverDeletesIt() {
        val tiny = WorldConfig.DEFAULT.withGeneration(WorldGenConfig(sizeRules = SizeRules(packCapacity = 2, carryLimit = 20)))
        val fullPack = CarryRules.addToPack(world(tiny), "pebble", 2)
        val overflowSmall = CarryRules.routeResult(fullPack, "berries", 6)
        assertTrue(overflowSmall.toGround)
        assertEquals(0, CarryRules.carriedCount(overflowSmall.state, "berries"))
        val groundBerries = overflowSmall.state.placed.single { it.kind == PlacedKind.GROUND_ITEM && it.itemId == "berries" }
        assertEquals(PlacedKind.GROUND_ITEM, groundBerries.kind)
        assertEquals("berries", groundBerries.itemId)
        assertEquals("Overflow count is preserved", 6, groundBerries.count)

        val base = world()
        val handFull = base.copy(resident = base.resident.copy(hand = ItemStack("rock", 1)))
        val overflowMedium = CarryRules.routeResult(handFull, "fallen_log", 1)
        assertTrue(overflowMedium.toGround)
        assertEquals("fallen_log", overflowMedium.state.placed.single { it.itemId == "fallen_log" }.itemId)
        assertEquals("Hand item is untouched", "rock", overflowMedium.state.resident.hand?.itemId)

        val freeHand = CarryRules.routeResult(base, "fallen_log", 1)
        assertTrue(freeHand.toHand)
        assertEquals("fallen_log", freeHand.state.resident.hand?.itemId)
    }

    @Test
    fun placePutInGroundSeedsAndGroundBurningStickTick() {
        var state = CarryRules.addToPack(world(), "twisted_fiber", 1)
        state = CarryRules.addToPack(state, "seeds", 1)
        val placed = act(state, "place", mapOf("item" to "twisted fiber"))
        assertTrue(placed.resultText, placed.applied)
        assertEquals(0, CarryRules.carriedCount(placed.state, "twisted_fiber"))
        assertEquals("twisted_fiber", placed.state.placed.single { it.itemId == "twisted_fiber" }.itemId)
        assertTrue(placed.observerDetail.contains("place=GROUND_ITEM"))

        val planted = act(placed.state, "put_in_ground", mapOf("item" to "seeds"))
        assertTrue(planted.resultText, planted.applied)
        val seeds = planted.state.placed.single { it.kind == PlacedKind.PLANTED_SEEDS }
        assertEquals(0, CarryRules.carriedCount(planted.state, "seeds"))
        assertEquals(0, seeds.growthStage)
        var ticked = planted.state
        for (hour in 1..8) ticked = WorldTick.tick(ticked.copy(slot = (hour - 1) * 4L), hour * 4L)
        assertEquals(1, ticked.placed.single { it.kind == PlacedKind.PLANTED_SEEDS }.growthStage)
        assertTrue(ticked.placed.single { it.kind == PlacedKind.PLANTED_SEEDS }.growthHours >= 8.0)

        val burning = CarryRules.addToHand(world(), "burning_stick")
        val setDown = act(burning, "place", mapOf("item" to "burning stick"))
        assertTrue(setDown.resultText, setDown.applied)
        val ground = setDown.state.placed.single { it.itemId == "burning_stick" }
        assertEquals(PlacedKind.GROUND_ITEM, ground.kind)
        assertEquals("burning_stick", ground.itemId)
        assertEquals(WorldGenConfig().fire.groundBurningRounds, ground.burnRounds)
        assertTrue(setDown.observerDetail.contains("place=ground burning stick"))
    }

    @Test
    fun scriptedTestWorldSampleLookExamineFireAndMigration() {
        var state = world().copy(placed = emptyList())
        val lines = ArrayList<String>()
        lines += "PHASE 2B SCRIPTED TEST WORLD SAMPLE (WorldKind.TEST, seed 7)"
        lines += "world=${state.worldId} kind=${state.kind} seed=${state.seed} schema=${state.schemaVersion}"
        lines += ""
        val look = act(state, "look_around")
        lines += "LOOK (result, plain names only):"
        lines += look.resultText
        lines += ""
        state = look.state
        val examine = act(state, "examine", mapOf("target" to "bush"))
        lines += "EXAMINE bush: ${examine.resultText}"
        lines += ""

        state = CarryRules.placeOnGround(CarryRules.addToPack(state, "sharp_stone", 1), "twisted_fiber", 1)
        lines += "FIRE / COMBINE SCRIPT (defaults: spark 2, smoking fiber 2, burning stick 2, cooked berries 2):"
        repeat(2) { round ->
            val r = combine(state, "sharp stone", "rock")
            lines += "  round ${round + 1} sharp stone + rock: ${r.resultText} [${r.observerDetail}]"
            state = r.state
        }
        state = CarryRules.addToPack(state, "fallen_stick", 2)
        repeat(2) { round ->
            val r = combine(state, "smoking twisted fiber", "fallen stick")
            lines += "  round ${round + 1} smoking twisted fiber + fallen stick: ${r.resultText} [${r.observerDetail}]"
            state = r.state
        }
        val placedFire = act(state, "place", mapOf("item" to "burning stick", "onto" to "fallen stick"))
        lines += "  place burning stick on stick: ${placedFire.resultText} [${placedFire.observerDetail}]"
        state = CarryRules.addToPack(placedFire.state, "berries", 1)
        repeat(2) { round ->
            val r = combine(state, "berries", "fire")
            lines += "  round ${round + 1} berries + fire: ${r.resultText} [${r.observerDetail}]"
            state = r.state
        }
        lines += "  pack after cooking: ${WorldRules.inventorySummary(state)}"
        lines += "  cooked hunger ${state.config.generation.food.hungerFor("cooked_berries", state.body)} vs raw ${state.config.generation.food.hungerFor("berries", state.body)} (designed incentive)"
        lines += ""

        val legacy = world().copy(
            schemaVersion = 3,
            kind = WorldKind.LIVING,
            resident = world().resident.copy(inventory = mapOf("wood" to 2, "berries" to 1)),
        )
        val snapshot = WorldSnapshot.encode(legacy)
        val blocked = try {
            WorldSnapshot.decode(snapshot)
            "NOT BLOCKED"
        } catch (e: WorldMigrationRequiredException) {
            e.message.orEmpty()
        }
        lines += "MIGRATION:"
        lines += "  living schema-3 load: blocked -> $blocked"
        lines += "  raw decode keeps schema ${WorldSnapshot.decodeRaw(snapshot).schemaVersion} and legacy inventory ${WorldSnapshot.decodeRaw(snapshot).resident.inventory}"
        val migrated = WorldSnapshot.decode(WorldSnapshot.encode(legacy.copy(kind = WorldKind.TEST)))
        lines += "  TEST schema-3 load: schema=${migrated.schemaVersion} pack=${WorldRules.inventorySummary(migrated)} note=${migrated.migrationNote}"

        val file = File("build/reports/phase2b-sample.txt")
        file.parentFile.mkdirs()
        file.writeText(lines.joinToString("\n", postfix = "\n"))
        assertTrue("Phase 2B sample written", file.exists() && file.length() > 0)
    }

    @Test
    fun livingMigrationIsBlockedWhileTestFixtureMigratesAndExplicitGoWorks() {
        val base = world()
        val legacy = base.copy(
            schemaVersion = 3,
            kind = WorldKind.LIVING,
            resident = base.resident.copy(
                pack = emptyList(),
                hand = null,
                inventory = mapOf("wood" to 100, "berries" to 2, "fiber" to 1, "stone" to 1),
            ),
            nodes = base.nodes.map { it.copy(itemId = "", maxAmount = 0) },
        )
        val text = WorldSnapshot.encode(legacy)

        // Living schema-3 never auto-migrates on load; raw decode leaves it untouched.
        try {
            WorldSnapshot.decode(text)
            fail("Living schema-3 decode must be refused")
        } catch (expected: WorldMigrationRequiredException) {
            assertTrue(expected.message!!.contains("explicit approval"))
        }
        val raw = WorldSnapshot.decodeRaw(text)
        assertEquals(3, raw.schemaVersion)
        assertEquals(mapOf("wood" to 100, "berries" to 2, "fiber" to 1, "stone" to 1), raw.resident.inventory)

        // Explicit migration without the go also refuses LIVING.
        try {
            WorldMigration.toV4(raw, allowLiving = false)
            fail("Explicit migration without allowLiving must be refused")
        } catch (expected: WorldMigrationRequiredException) {
            // expected
        }

        // TEST fixtures migrate on load, and explicit LIVING migration keeps all overflow.
        val testFixture = legacy.copy(kind = WorldKind.TEST)
        val migratedTest = WorldSnapshot.decode(WorldSnapshot.encode(testFixture))
        assertEquals(4, migratedTest.schemaVersion)
        assertTrue(migratedTest.resident.inventory.isEmpty())
        assertTrue(migratedTest.nodes.all { it.itemId.isNotBlank() && it.maxAmount > 0 })
        assertTrue(migratedTest.migrationNote.contains("TEST"))

        val explicit = WorldMigration.toV4(raw, allowLiving = true)
        assertEquals(4, explicit.schemaVersion)
        assertTrue(explicit.migrationNote.contains("LIVING"))
        assertEquals(100, CarryRules.carriedCount(explicit, "fallen_stick"))
        assertEquals(2, CarryRules.carriedCount(explicit, "berries"))
        assertEquals(1, CarryRules.carriedCount(explicit, "fiber_strands"))
        assertEquals(1, CarryRules.carriedCount(explicit, "pebble"))
        assertTrue("Overflow is not deleted even past capacity", CarryRules.packUnits(explicit) > CarryRules.packCapacity(explicit))
    }
}
