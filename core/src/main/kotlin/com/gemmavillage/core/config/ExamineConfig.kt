package com.gemmavillage.core.config

import com.gemmavillage.core.world.ItemCatalog
import com.gemmavillage.core.world.NodeKind
import com.gemmavillage.core.world.Terrain
import kotlinx.serialization.Serializable
import java.util.Locale

/**
 * Editable examine descriptions. Each key has a built-in plain physical default in
 * [ExamineTexts]; an override replaces it for TEST worlds. Text answers what a thing is
 * like, never what it is for.
 */
@Serializable
data class ExamineConfig(val overrides: Map<String, String> = emptyMap()) {
    fun overrideFor(key: String): String? = overrides[key]?.trim()?.takeIf { it.isNotEmpty() }

    fun text(key: String): String = overrideFor(key) ?: ExamineTexts.defaultFor(key)

    fun withText(key: String, text: String): ExamineConfig {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "An examine description must not be blank." }
        return copy(overrides = overrides + (key to clean))
    }

    fun reset(key: String): ExamineConfig = copy(overrides = overrides - key)
}

/** Stable examine keys and their built-in physical descriptions. */
object ExamineTexts {
    const val PLACED_FIRE = "placed.fire"
    const val PLACED_FIRE_OUT = "placed.fire_out"
    const val PLACED_PLATFORM = "placed.platform"
    const val PLACED_SHELTER_IMPROVEMENT = "placed.shelter_improvement"
    const val PLACED_BURIED_ITEM = "placed.buried_item"
    const val PLACED_BURROW = "placed.burrow"
    const val PLACED_SNARE = "placed.snare"
    const val PLACED_SNARE_CAUGHT = "placed.snare_caught"

    fun itemKey(id: String): String = "item.$id"

    fun nodeKey(kind: NodeKind): String = "node.${kind.idPrefix}"

    fun terrainKey(terrain: Terrain): String = "terrain.${terrain.name.lowercase(Locale.US)}"

    fun phenomenonKey(phenomenon: Phenomenon): String = "phenomenon.${phenomenon.key}"

    fun animalKey(kind: com.gemmavillage.core.world.AnimalKind): String = "animal.${kind.idPrefix}"

    private val ITEM_DEFAULTS: Map<String, String> = ItemCatalog.ALL.associate { def ->
        val look = ItemCatalog.appearance(def.id) ?: "coarse and ${def.property}"
        itemKey(def.id) to "The ${def.label} is $look."
    }

    private val NODE_DEFAULTS: Map<String, String> = mapOf(
        nodeKey(NodeKind.BERRY_BUSH) to "The bush has red berries on it.",
        nodeKey(NodeKind.DEAD_BRANCH) to "The fallen stick is brown and dry, snapped at one end.",
        nodeKey(NodeKind.FIBER_PLANT) to "The fiber plant has long dry stems.",
        nodeKey(NodeKind.LOOSE_STONE) to "The loose stone is small and rough.",
        nodeKey(NodeKind.SEED_HEADS) to "The seed heads are dry and tan, with small seeds inside.",
        nodeKey(NodeKind.ROCK) to "The rock is rough and grey.",
        nodeKey(NodeKind.FALLEN_LOG) to "The fallen log is rough-barked and solid.",
        nodeKey(NodeKind.BOULDER) to "The boulder is large and heavy, with rough faces.",
        nodeKey(NodeKind.STANDING_TREE) to "The standing tree is tall with rough bark.",
    )

    private val TERRAIN_DEFAULTS: Map<String, String> = mapOf(
        terrainKey(Terrain.MEADOW) to "The large open grassy area is green grass and soft earth.",
        terrainKey(Terrain.WOODS) to "The dense patch of trees is close trees and dark trunks, with dry leaves underfoot.",
        terrainKey(Terrain.SHORE) to "The sandy area near water edge is pale sand and small stones.",
        terrainKey(Terrain.WATER) to "The water is clear and cool, and moves over smooth stones.",
        terrainKey(Terrain.STREAM) to "The stream is shallow and clear, moving over smooth stones.",
        terrainKey(Terrain.PATH) to "The worn ground is packed earth with a few pressed stones.",
        terrainKey(Terrain.CLIFF) to "The sheer large rocks are tall grey stone with rough faces.",
        terrainKey(Terrain.VANTAGE) to "The upper rocks are high level stone, open to the sky.",
        terrainKey(Terrain.ROCK_HOLE) to "The small hole in the rocks, dry is a shallow opening of grey stones and dry earth.",
        terrainKey(Terrain.BROKEN_BRIDGE) to "The platform above the water, missing middle is old grey timber with a wide gap in its center.",
    )

    private val PHENOMENON_DEFAULTS: Map<String, String> = mapOf(
        phenomenonKey(Phenomenon.CLEAR) to "The sky is clear and blue, with no clouds.",
        phenomenonKey(Phenomenon.RAIN) to "Rain falls cool and steady, with a soft patter.",
        phenomenonKey(Phenomenon.STORM) to "The sky is dark, rain falls hard, and thunder rolls.",
        phenomenonKey(Phenomenon.SNOW) to "Snow falls soft and cold, with a sharp smell in the air.",
        phenomenonKey(Phenomenon.COLD_NIGHT) to "The air is sharp and cold, and breath shows white.",
        phenomenonKey(Phenomenon.WARM_DAY) to "The air is warm and still, and the light is bright.",
    )

    private val ANIMAL_DEFAULTS: Map<String, String> = mapOf(
        animalKey(com.gemmavillage.core.world.AnimalKind.RABBIT) to "The rabbit is small, grey-brown, with long ears and quick hind legs.",
        animalKey(com.gemmavillage.core.world.AnimalKind.BIRD) to "The bird is small and brown-feathered, with a sharp beak and thin legs.",
        animalKey(com.gemmavillage.core.world.AnimalKind.FISH) to "The fish is narrow and silver-backed, moving through the clear water.",
        animalKey(com.gemmavillage.core.world.AnimalKind.INSECTS) to "Small dark winged insects hum and dart near the leaves.",
    )

    private val PLACED_DEFAULTS: Map<String, String> = mapOf(
        PLACED_FIRE to "Flames move over the dry sticks.",
        PLACED_FIRE_OUT to "The fire has gone out.",
        PLACED_PLATFORM to "The platform is low and level.",
        PLACED_SHELTER_IMPROVEMENT to "The small hole in the rocks looks sturdier.",
        PLACED_BURIED_ITEM to "The ground is loose here, with something just under the surface.",
        PLACED_BURROW to "A narrow dark hole runs down under the grass roots, with loose earth at its mouth.",
        PLACED_SNARE to "A loop of long twisted fiber is propped open between dry sticks.",
        PLACED_SNARE_CAUGHT to "The loop of long twisted fiber is pulled tight around a dead rabbit.",
    )

    /** Every editable examine key with its built-in default, in screen order. */
    val EDITABLE: List<Pair<String, String>> = run {
        val items = ItemCatalog.ALL.map { itemKey(it.id) to ITEM_DEFAULTS.getValue(itemKey(it.id)) }
        val nodes = NodeKind.entries.map { nodeKey(it) to NODE_DEFAULTS.getValue(nodeKey(it)) }
        val terrains = Terrain.entries.map { terrainKey(it) to TERRAIN_DEFAULTS.getValue(terrainKey(it)) }
        val phenomena = Phenomenon.entries.map { phenomenonKey(it) to PHENOMENON_DEFAULTS.getValue(phenomenonKey(it)) }
        val animals = com.gemmavillage.core.world.AnimalKind.entries.map { animalKey(it) to ANIMAL_DEFAULTS.getValue(animalKey(it)) }
        val placed = listOf(
            PLACED_FIRE, PLACED_FIRE_OUT, PLACED_PLATFORM, PLACED_SHELTER_IMPROVEMENT, PLACED_BURIED_ITEM,
            PLACED_BURROW, PLACED_SNARE, PLACED_SNARE_CAUGHT,
        ).map { it to PLACED_DEFAULTS.getValue(it) }
        items + nodes + terrains + phenomena + animals + placed
    }

    val defaults: Map<String, String> = EDITABLE.toMap()

    fun defaultFor(key: String): String = defaults[key].orEmpty()
}
