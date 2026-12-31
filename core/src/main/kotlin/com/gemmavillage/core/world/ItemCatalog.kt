package com.gemmavillage.core.world

import com.gemmavillage.core.config.ItemSize

/** One thing the world can name. Labels are descriptive, never functional. */
data class ItemDef(
    val id: String,
    val label: String,
    val defaultSize: ItemSize,
    val tags: Set<String> = emptySet(),
    val aliases: List<String> = emptyList(),
    /** Passive pack-capacity bonus while carried. A woven shape never takes the hand. */
    val packBonus: Int = 0,
    val passiveCarried: Boolean = false,
    val property: String = "solid",
)

/**
 * The single catalog for carried and world things. Internal ids never go into resident text.
 * Sizes stored in WorldGenConfig override the default here; catalog defaults are used when a
 * world has no stored size for an id.
 */
object ItemCatalog {
    const val TAG_STONE_HEAD = "stone_head_stick_family"
    const val TAG_FUEL = "fuel"
    const val TAG_STONE = "stone"
    const val TAG_FIBER = "fiber"
    const val TAG_WOVEN = "woven_shape"
    const val TAG_HIDE = "hide"
    const val TAG_WARMTH = "warmth"
    const val TAG_BOW = "bow"
    const val TAG_ARROW = "arrow"
    const val TAG_CARCASS = "carcass"

    val ALL: List<ItemDef> = listOf(
        // Small, pack.
        ItemDef("pebble", "pebble", ItemSize.SMALL, setOf(TAG_STONE), listOf("pebbles", "small stone")),
        ItemDef("fallen_stick", "fallen stick", ItemSize.SMALL, setOf(TAG_FUEL), listOf("stick", "sticks", "fallen sticks", "wood")),
        ItemDef("fiber_strands", "fiber strands", ItemSize.SMALL, setOf(TAG_FIBER), listOf("fiber", "fibre", "strands")),
        ItemDef("berries", "berries", ItemSize.SMALL, emptySet(), listOf("berry"), property = "soft"),
        ItemDef("seeds", "seeds", ItemSize.SMALL, emptySet(), listOf("seed")),
        ItemDef("sharp_stone", "sharp stone", ItemSize.SMALL, setOf(TAG_STONE), listOf("sharp rock", "sharp stones")),
        ItemDef("twisted_fiber", "twisted fiber", ItemSize.SMALL, setOf(TAG_FIBER), listOf("twisted fibre", "twisted strands")),
        ItemDef("long_twisted_fiber", "long twisted fiber", ItemSize.SMALL, setOf(TAG_FIBER), listOf("long fiber", "long twisted strands", "rope")),
        ItemDef("mashed_berries", "mashed berries", ItemSize.SMALL, emptySet(), listOf("mashed berry"), property = "soft"),
        ItemDef("handful_of_pebbles", "handful of pebbles", ItemSize.SMALL, setOf(TAG_STONE), listOf("handful of stones")),
        ItemDef("cut_fiber", "cut fiber", ItemSize.SMALL, setOf(TAG_FIBER), listOf("cut fibre")),
        ItemDef("cooked_berries", "cooked berries", ItemSize.SMALL, emptySet(), listOf("cooked berry"), property = "soft"),
        // Phase 2C small animal items, drops, and ammo.
        ItemDef("dead_bird", "dead bird", ItemSize.SMALL, setOf(TAG_CARCASS), listOf("bird carcass")),
        ItemDef("dead_fish", "dead fish", ItemSize.SMALL, setOf(TAG_CARCASS), listOf("fish carcass")),
        ItemDef("raw_meat", "raw meat", ItemSize.SMALL, emptySet(), listOf("meat", "fresh meat"), property = "soft"),
        ItemDef("cooked_meat", "cooked meat", ItemSize.SMALL, emptySet(), listOf("roasted meat"), property = "soft"),
        ItemDef("hide", "animal hide", ItemSize.SMALL, setOf(TAG_HIDE), listOf("hide", "skin", "pelt", "fur")),
        ItemDef("bone", "bone", ItemSize.SMALL, emptySet(), listOf("bones")),
        ItemDef("feather", "feather", ItemSize.SMALL, emptySet(), listOf("feathers")),
        ItemDef("egg", "egg", ItemSize.SMALL, emptySet(), listOf("eggs"), property = "soft"),
        ItemDef("cooked_egg", "cooked egg", ItemSize.SMALL, emptySet(), listOf("roasted egg"), property = "soft"),
        ItemDef("arrow", "stick with a feather tied at one end", ItemSize.SMALL, setOf(TAG_ARROW), listOf("arrow", "feathered stick", "stick with feather")),
        ItemDef("stone_tipped_arrow", "stick with a sharp stone and a feather", ItemSize.SMALL, setOf(TAG_ARROW), listOf("sharp arrow", "tipped arrow", "stone arrow")),
        // Passive pack items: carried in the pack, never occupying the hand.
        ItemDef(
            "woven_hollow_shape", "woven hollow shape", ItemSize.SMALL, setOf(TAG_WOVEN, TAG_FIBER),
            listOf("woven shape", "woven hollow basket", "woven basket"), packBonus = 6, passiveCarried = true,
        ),
        ItemDef(
            "bigger_woven_hollow_shape", "bigger woven hollow shape", ItemSize.SMALL, setOf(TAG_WOVEN, TAG_FIBER),
            listOf("bigger woven shape", "bigger woven basket", "bigger basket"), packBonus = 12, passiveCarried = true,
        ),
        ItemDef(
            "hide_wrap", "hide wrapped and tied", ItemSize.SMALL, setOf(TAG_HIDE, TAG_WARMTH),
            listOf("hide wrap", "wrapped hide", "fur wrap", "clothing"), passiveCarried = true,
        ),
        // Medium, hand (except passive items marked above).
        ItemDef("rock", "rock", ItemSize.MEDIUM, setOf(TAG_STONE), listOf("rocks", "stone", "stones")),
        ItemDef("fallen_log", "fallen log", ItemSize.MEDIUM, setOf(TAG_FUEL), listOf("log", "logs")),
        ItemDef("stone_head_stick", "stick with a stone head", ItemSize.MEDIUM, setOf(TAG_STONE_HEAD), listOf("stone head stick", "stone-head stick")),
        ItemDef("loose_sharp_head_stick", "stick with a sharp stone head, loose", ItemSize.MEDIUM, setOf(TAG_STONE_HEAD), listOf("loose sharp head stick", "loose stone head stick")),
        ItemDef("bound_sharp_head_stick", "stick with a sharp stone head, bound tight", ItemSize.MEDIUM, setOf(TAG_STONE_HEAD), listOf("bound sharp head stick", "bound stone head stick")),
        ItemDef("stick_bundle", "bundle of sticks", ItemSize.MEDIUM, setOf(TAG_FUEL), listOf("stick bundle", "bundle of wood")),
        ItemDef("flat_wood_piece", "flat piece of wood", ItemSize.MEDIUM, emptySet(), listOf("flat wood", "flat wood piece")),
        ItemDef("lashed_log", "log wrapped in twisted fiber", ItemSize.MEDIUM, setOf(TAG_FUEL), listOf("lashed log")),
        ItemDef("flat_wood_stack", "stack of flat wood", ItemSize.MEDIUM, emptySet(), listOf("flat wood stack")),
        ItemDef("burning_stick", "burning stick", ItemSize.MEDIUM, emptySet(), listOf("burning branch")),
        ItemDef("flat_wood_bound_with_fiber", "flat wood bound with fiber", ItemSize.MEDIUM, emptySet(), listOf("bound flat wood")),
        ItemDef("logs_bound_together", "logs bound together", ItemSize.MEDIUM, emptySet(), listOf("bound logs")),
        ItemDef("dead_rabbit", "dead rabbit", ItemSize.MEDIUM, setOf(TAG_CARCASS), listOf("rabbit carcass")),
        ItemDef("bow", "stick with twisted fiber stretched tight between its ends", ItemSize.MEDIUM, setOf(TAG_BOW), listOf("bow", "bent stick", "stick with twisted fiber")),
        ItemDef("fishing_rod", "stick with long twisted fiber hanging from one end", ItemSize.MEDIUM, emptySet(), listOf("fishing rod", "rod", "stick with long twisted fiber")),
        ItemDef("fiber_net", "woven sheet of twisted fiber with holes", ItemSize.MEDIUM, setOf(TAG_FIBER), listOf("net", "woven sheet", "fiber net")),
        ItemDef("snare", "loop of long twisted fiber held by sticks", ItemSize.MEDIUM, setOf(TAG_FIBER), listOf("snare", "fiber loop", "loop of twisted fiber", "stick loop")),
        // Large world things are never carried.
        ItemDef("boulder", "boulder", ItemSize.LARGE, emptySet(), listOf("boulders")),
        ItemDef("standing_tree", "standing tree", ItemSize.LARGE, emptySet(), listOf("tree", "trees")),
        ItemDef("berry_bush", "bush", ItemSize.LARGE, emptySet(), listOf("berry bush", "bushes")),
        ItemDef("fiber_plant", "fiber plant", ItemSize.LARGE, emptySet(), listOf("fiber plants")),
        ItemDef("shelter", "small hole in the rocks, dry", ItemSize.LARGE, emptySet(), listOf("small hole in the rocks", "rock hole", "dry rock hole")),
        ItemDef("broken_bridge", "platform above the water, missing middle", ItemSize.LARGE, emptySet(), listOf("platform above the water", "broken bridge", "bridge")),
        ItemDef("stream", "stream", ItemSize.LARGE, emptySet(), listOf("water")),
    )

    val BY_ID: Map<String, ItemDef> = ALL.associateBy { it.id }

    /**
     * Plain physical appearance for examine. Shape, color, and feel only. Never a use, a
     * recipe hint, or what the thing can make.
     */
    private val APPEARANCE: Map<String, String> = mapOf(
        "pebble" to "small, smooth, and round",
        "fallen_stick" to "brown and dry, snapped at one end",
        "fiber_strands" to "pale and stringy, with loose ends",
        "berries" to "round and soft, with deep red skins",
        "seeds" to "small, hard, and tan",
        "sharp_stone" to "grey, hard, with one thin edge",
        "twisted_fiber" to "pale and rough, wound in a tight twist",
        "long_twisted_fiber" to "a long length of pale rough strands twisted tight",
        "mashed_berries" to "soft and wet, deep red through",
        "handful_of_pebbles" to "small, smooth, and rounded",
        "cut_fiber" to "pale, straight, with clean ends",
        "cooked_berries" to "warm, soft, and dark red",
        "dead_rabbit" to "still and limp, with soft grey-brown fur",
        "dead_bird" to "still and light, with folded brown feathers",
        "dead_fish" to "cool, wet, and slick with pale scales",
        "raw_meat" to "red, soft, and damp",
        "cooked_meat" to "warm, brown, and firm",
        "hide" to "flat, tough, and lined with short fur",
        "bone" to "pale, hard, and smooth",
        "feather" to "light and soft, with a stiff pale quill",
        "egg" to "small, smooth, and speckled, with a thin shell",
        "cooked_egg" to "warm and firm inside a cracked shell",
        "arrow" to "a straight thin stick with a feather tied at one end",
        "stone_tipped_arrow" to "a straight thin stick with a sharp stone at one end and a feather at the other",
        "woven_hollow_shape" to "woven from pale strands, open at the top and hollow",
        "bigger_woven_hollow_shape" to "woven from pale strands, wider and deeper than a hand spans",
        "hide_wrap" to "soft animal hide folded and tied with twisted fiber",
        "rock" to "rough, grey, and heavy",
        "fallen_log" to "thick, rough-barked, and solid",
        "stone_head_stick" to "a grey rough stone set on the end of a dry stick",
        "loose_sharp_head_stick" to "a thin grey stone sitting loose on the end of a dry stick",
        "bound_sharp_head_stick" to "a thin grey stone sitting tight on a dry stick, wrapped in pale fiber",
        "stick_bundle" to "several dry sticks laid together in a row",
        "flat_wood_piece" to "flat, smooth-grained, and thin",
        "lashed_log" to "a rough-barked log wrapped tight in pale fiber",
        "flat_wood_stack" to "several thin pieces laid flat in a pile",
        "burning_stick" to "brown wood with a glowing red end",
        "flat_wood_bound_with_fiber" to "flat wood wrapped tight in pale fiber",
        "logs_bound_together" to "several rough logs wrapped tight in pale fiber",
        "bow" to "a curved dry stick held taut by twisted fiber tied between its ends",
        "fishing_rod" to "a slender dry stick with long twisted fiber hanging loose from one end",
        "fiber_net" to "a wide sheet of long twisted fiber knotted into open squares",
        "snare" to "a running loop of long twisted fiber propped between dry sticks",
        "boulder" to "large, grey, and heavy, with rough faces",
        "standing_tree" to "tall, with rough bark and many leaves",
        "berry_bush" to "a low leafy bush",
        "fiber_plant" to "a clump of tall dry stems",
        "shelter" to "a shallow opening of grey stones and dry earth",
        "broken_bridge" to "old timbers, broken in the middle",
        "stream" to "clear water moving over stones",
    )

    /** Plain physical appearance phrase for a carried or placed item, or null when unknown. */
    fun appearance(id: String): String? = APPEARANCE[normalizeId(id)]

    /** Legacy ids that old saved worlds and fixtures may still store. */
    private val LEGACY: Map<String, String> = mapOf(
        "wood" to "fallen_stick",
        "fiber" to "fiber_strands",
        "stone" to "pebble",
    )

    fun byId(id: String): ItemDef? = BY_ID[id] ?: BY_ID[LEGACY[id.trim().lowercase()]]

    fun normalizeId(raw: String): String {
        val clean = raw.trim().lowercase()
        return LEGACY[clean] ?: clean
    }

    fun tagsOf(id: String): Set<String> = byId(id)?.tags.orEmpty()

    fun hasTag(id: String, tag: String): Boolean = tag in tagsOf(id)

    fun defaultSize(id: String): ItemSize = byId(id)?.defaultSize ?: ItemSize.MEDIUM

    fun defaultLabel(id: String): String = byId(id)?.label ?: id.replace('_', ' ')

    fun packBonus(id: String): Int = byId(id)?.packBonus ?: 0

    fun isPassiveCarried(id: String): Boolean = byId(id)?.passiveCarried == true

    fun propertyOf(id: String): String = byId(id)?.property ?: "solid"

    /**
     * Foods with safe defaults. Cooked berries and cooked meat are deliberately more filling
     * than raw food. Raw meat eases hunger but carries a flat -5 health cost.
     */
    val DEFAULT_EDIBLE: Map<String, Boolean> = ALL.associate { def ->
        def.id to (def.id in setOf("berries", "cooked_berries", "seeds", "fiber_strands", "raw_meat", "cooked_meat", "egg", "cooked_egg"))
    }
    val DEFAULT_HUNGER: Map<String, Int> = mapOf(
        "berries" to 12,
        "cooked_berries" to 20,
        "seeds" to 3,
        "fiber_strands" to 4,
        "raw_meat" to 14,
        "cooked_meat" to 32,
        "egg" to 6,
        "cooked_egg" to 12,
    )
    val DEFAULT_HEALTH: Map<String, Int> = mapOf(
        "berries" to 1,
        "cooked_berries" to 2,
        "seeds" to 0,
        "fiber_strands" to 0,
        "raw_meat" to -5,
        "cooked_meat" to 3,
        "egg" to 0,
        "cooked_egg" to 1,
    )

    /** All names that can refer to an item, including its configured label. */
    fun aliasesFor(id: String, configuredLabel: String): List<String> {
        val def = byId(id)
        return buildList {
            add(id)
            add(id.replace('_', ' '))
            def?.let { d ->
                add(d.label)
                addAll(d.aliases)
            }
            if (configuredLabel.isNotBlank()) add(configuredLabel)
        }.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
    }
}
