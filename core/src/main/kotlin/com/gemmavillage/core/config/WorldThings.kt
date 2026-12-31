package com.gemmavillage.core.config

import com.gemmavillage.core.world.ItemCatalog
import com.gemmavillage.core.world.NodeKind
import com.gemmavillage.core.world.Terrain
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

/**
 * One thing shown as a single card in the world builder. A thing can own several saved
 * parameter keys (for example a node and its matching item, or a terrain and its matching
 * item). The keys stay exactly the existing saved keys: no new fields and no migration.
 */
data class WorldThing(
    val id: String,
    val defaultName: String,
    /** Keys in world.config.generation.names. Empty for fixed-name placed things. */
    val nameKeys: List<String> = emptyList(),
    /** Set when the name lives in WorldConfig.phenomena instead of generation.names. */
    val phenomenon: Phenomenon? = null,
    /** ExamineConfig keys shown and edited by this card, primary first. */
    val examineKeys: List<String>,
    /** Catalog item id when the thing has size and food controls. */
    val itemId: String? = null,
)

/** One saved default catalog for thing cards: names, examine text, sizes, food, and phenomena. */
@Serializable
data class WorldThingDefaults(
    val names: ThingNames = ThingNames(),
    val phenomena: PhenomenonNames = PhenomenonNames(),
    val examine: ExamineConfig = ExamineConfig(),
    val food: FoodConfig = FoodConfig(),
    val itemSizes: Map<String, String> = WorldGenConfig.DEFAULT.itemSizes,
) {
    /** Fill catalog entries added after this saved catalog was written with built-in defaults. */
    fun normalized(): WorldThingDefaults {
        val base = FACTORY
        return copy(
            food = food.copy(
                edible = base.food.edible + food.edible,
                hungerDelta = base.food.hungerDelta + food.hungerDelta,
                healthDelta = base.food.healthDelta + food.healthDelta,
            ),
            itemSizes = base.itemSizes + itemSizes,
        )
    }

    fun toJson(): String = json.encodeToString(normalized())

    companion object {
        val FACTORY: WorldThingDefaults = WorldThingDefaults()

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }

        /** Blank, bad, or old saved JSON falls back safely and keeps built-in catalog defaults. */
        fun fromJsonOrFactory(text: String?): WorldThingDefaults {
            if (text.isNullOrBlank()) return FACTORY
            return runCatching { json.decodeFromString<WorldThingDefaults>(text).normalized() }
                .getOrElse { FACTORY }
        }
    }
}

/** A read-only view of one thing card, built from the saved world config. */
data class WorldThingCard(
    val thing: WorldThing,
    val name: String,
    val itemId: String?,
    val size: ItemSize?,
    val edible: Boolean,
    /** Present only while the edible toggle is on. */
    val hungerDelta: Int?,
    /** Present only while the edible toggle is on. */
    val healthDelta: Int?,
    val examine: String,
    val examineDefault: String,
    val examineIsDefault: Boolean,
)

/** The stable list of world-builder things. Dual node, item, terrain, and placed entries appear once. */
object WorldThingCatalog {
    /** Terrain entries that are the same physical thing as a catalog item. */
    private val TERRAIN_ITEMS: Map<Terrain, String> = mapOf(
        Terrain.BROKEN_BRIDGE to "broken_bridge",
        Terrain.STREAM to "stream",
        Terrain.ROCK_HOLE to "shelter",
    )

    /** Legacy ItemKind name keys folded into the matching catalog item card. */
    private val LEGACY_ITEM_NAME_KEYS: Map<String, List<String>> = mapOf(
        "pebble" to listOf("item.stone"),
        "fallen_stick" to listOf("item.wood"),
        "fiber_strands" to listOf("item.fiber"),
    )

    private val NODE_BY_ITEM_ID: Map<String, NodeKind> = NodeKind.entries
        .filter { ItemCatalog.byId(it.idPrefix) != null }
        .associateBy { it.idPrefix }

    private val TERRAIN_BY_ITEM_ID: Map<String, Terrain> = TERRAIN_ITEMS.entries.associate { (terrain, itemId) -> itemId to terrain }

    val ALL: List<WorldThing> = run {
        val itemCards = ItemCatalog.ALL.map { def ->
            val node = NODE_BY_ITEM_ID[def.id]
            val terrain = TERRAIN_BY_ITEM_ID[def.id]
            val examineKeys = buildList {
                node?.let { add(ExamineTexts.nodeKey(it)) }
                terrain?.let { add(ExamineTexts.terrainKey(it)) }
                add(ExamineTexts.itemKey(def.id))
                if (def.id == "shelter") add(ExamineTexts.PLACED_SHELTER_IMPROVEMENT)
            }
            val nameKeys = buildList {
                add("item.${def.id}")
                addAll(LEGACY_ITEM_NAME_KEYS[def.id].orEmpty())
                node?.let { add("node.${it.idPrefix}") }
                terrain?.let { add("terrain.${it.name.lowercase(Locale.US)}") }
            }
            WorldThing(
                id = def.id,
                defaultName = def.label,
                nameKeys = nameKeys,
                examineKeys = examineKeys,
                itemId = def.id,
            )
        }
        val nodeCards = NodeKind.entries
            .filter { NODE_BY_ITEM_ID[it.idPrefix] == null }
            .map { kind ->
                WorldThing(
                    id = "node.${kind.idPrefix}",
                    defaultName = kind.label,
                    nameKeys = listOf("node.${kind.idPrefix}"),
                    examineKeys = listOf(ExamineTexts.nodeKey(kind)),
                )
            }
        val terrainCards = Terrain.entries
            .filter { it !in TERRAIN_ITEMS }
            .map { terrain ->
                WorldThing(
                    id = "terrain.${terrain.name.lowercase(Locale.US)}",
                    defaultName = terrain.label,
                    nameKeys = listOf(ExamineTexts.terrainKey(terrain)),
                    examineKeys = listOf(ExamineTexts.terrainKey(terrain)),
                )
            }
        val phenomenonCards = Phenomenon.entries.map { phenomenon ->
            WorldThing(
                id = "phenomenon.${phenomenon.key}",
                defaultName = phenomenon.defaultLabel,
                phenomenon = phenomenon,
                examineKeys = listOf(ExamineTexts.phenomenonKey(phenomenon)),
            )
        }
        val animalCards = com.gemmavillage.core.world.AnimalKind.entries.map { kind ->
            WorldThing(
                id = "animal.${kind.idPrefix}",
                defaultName = kind.label,
                examineKeys = listOf(ExamineTexts.animalKey(kind)),
            )
        }
        val placedCards = listOf(
            WorldThing("placed.fire", "fire", examineKeys = listOf(ExamineTexts.PLACED_FIRE)),
            WorldThing("placed.fire_out", "fire out", examineKeys = listOf(ExamineTexts.PLACED_FIRE_OUT)),
            WorldThing("placed.platform", "platform", examineKeys = listOf(ExamineTexts.PLACED_PLATFORM)),
            WorldThing("placed.buried_item", "buried item", examineKeys = listOf(ExamineTexts.PLACED_BURIED_ITEM)),
            WorldThing("placed.burrow", "burrow", examineKeys = listOf(ExamineTexts.PLACED_BURROW)),
            WorldThing("placed.snare", "loop of long twisted fiber held by sticks (set)", examineKeys = listOf(ExamineTexts.PLACED_SNARE)),
            WorldThing("placed.snare_caught", "loop of long twisted fiber held by sticks (caught)", examineKeys = listOf(ExamineTexts.PLACED_SNARE_CAUGHT)),
        )
        itemCards + nodeCards + terrainCards + phenomenonCards + animalCards + placedCards
    }

    val BY_ID: Map<String, WorldThing> = ALL.associateBy { it.id }

    fun byId(id: String): WorldThing = BY_ID[id] ?: error("Unknown world thing: $id")
}

private val NAME_DEFAULTS: Map<String, String> = ThingNames.EDITABLE_LABELS.toMap()

fun WorldConfig.thingName(thing: WorldThing): String {
    thing.phenomenon?.let { return phenomena.labelFor(it) }
    val primary = thing.nameKeys.firstOrNull() ?: return thing.defaultName
    return generation.names.label(primary, NAME_DEFAULTS[primary] ?: thing.defaultName)
}

/** Blank resets every name key this thing owns; any other text sets them all to the same name. */
fun WorldConfig.withThingName(thing: WorldThing, text: String): WorldConfig {
    thing.phenomenon?.let { phenomenon ->
        val next = if (text.isBlank()) phenomena.reset(phenomenon) else phenomena.withLabel(phenomenon, text)
        return copy(phenomena = next)
    }
    if (thing.nameKeys.isEmpty()) return this
    val clean = text.trim()
    val names = if (clean.isEmpty()) {
        thing.nameKeys.fold(generation.names) { acc, key -> acc.reset(key) }
    } else {
        thing.nameKeys.fold(generation.names) { acc, key -> acc.withLabel(key, clean) }
    }
    return withGeneration(generation.copy(names = names))
}

fun WorldConfig.thingExamineDefault(thing: WorldThing): String =
    ExamineTexts.defaultFor(thing.examineKeys.first())

fun WorldConfig.thingExamineOverride(thing: WorldThing): String? =
    thing.examineKeys.firstNotNullOfOrNull { generation.examine.overrideFor(it) }

fun WorldConfig.thingExamine(thing: WorldThing): String =
    thingExamineOverride(thing) ?: thingExamineDefault(thing)

/** Blank resets every examine key this thing owns to its built-in default. */
fun WorldConfig.withThingExamine(thing: WorldThing, text: String): WorldConfig {
    val clean = text.trim()
    val default = thingExamineDefault(thing)
    val examine = if (clean.isEmpty() || clean == default) {
        thing.examineKeys.fold(generation.examine) { acc, key -> acc.reset(key) }
    } else {
        thing.examineKeys.fold(generation.examine) { acc, key -> acc.withText(key, clean) }
    }
    return withGeneration(generation.copy(examine = examine))
}

fun WorldConfig.thingCard(thing: WorldThing, body: BodyRuleConfig = BodyRuleConfig()): WorldThingCard {
    val gen = generation
    val itemId = thing.itemId
    val edible = itemId != null && gen.food.isEdible(itemId)
    return WorldThingCard(
        thing = thing,
        name = thingName(thing),
        itemId = itemId,
        size = itemId?.let { gen.sizeOf(it) },
        edible = edible,
        hungerDelta = if (edible && itemId != null) gen.food.hungerFor(itemId, body) else null,
        healthDelta = if (edible && itemId != null) gen.food.healthFor(itemId, body) else null,
        examine = thingExamine(thing),
        examineDefault = thingExamineDefault(thing),
        examineIsDefault = thingExamineOverride(thing) == null,
    )
}

fun WorldConfig.thingCards(body: BodyRuleConfig = BodyRuleConfig()): List<WorldThingCard> =
    WorldThingCatalog.ALL.map { thingCard(it, body) }

/** Current thing-card values, ready to save as the app's default catalog for new worlds. */
fun WorldConfig.thingDefaults(): WorldThingDefaults = WorldThingDefaults(
    names = generation.names,
    phenomena = phenomena,
    examine = generation.examine,
    food = generation.food,
    itemSizes = generation.itemSizes,
)

/** Apply a saved or factory thing-card catalog without changing weather, pacing, or other world fields. */
fun WorldConfig.withThingDefaults(defaults: WorldThingDefaults): WorldConfig {
    val clean = defaults.normalized()
    return copy(
        configVersion = configVersion + 1,
        phenomena = clean.phenomena,
        generation = generation.copy(
            names = clean.names,
            examine = clean.examine,
            food = clean.food,
            itemSizes = clean.itemSizes,
        ),
    )
}

fun WorldConfig.withThingSize(thing: WorldThing, size: ItemSize): WorldConfig {
    val itemId = thing.itemId ?: return this
    return withGeneration(generation.copy(itemSizes = generation.itemSizes + (itemId to size.name)))
}

fun WorldConfig.withThingEdible(thing: WorldThing, edible: Boolean): WorldConfig {
    val itemId = thing.itemId ?: return this
    return withGeneration(generation.copy(food = generation.food.withEdible(itemId, edible)))
}

fun WorldConfig.withThingHunger(thing: WorldThing, value: Int): WorldConfig {
    val itemId = thing.itemId ?: return this
    return withGeneration(generation.copy(food = generation.food.withHunger(itemId, value)))
}

fun WorldConfig.withThingHealth(thing: WorldThing, value: Int): WorldConfig {
    val itemId = thing.itemId ?: return this
    return withGeneration(generation.copy(food = generation.food.withHealth(itemId, value)))
}
