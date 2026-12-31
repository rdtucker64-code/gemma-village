package com.gemmavillage.core.world

import com.gemmavillage.core.config.WorldGenConfig
import java.util.Locale

/** Resolves configured thing labels and counted words for resident-facing text. */

fun WorldGenConfig.itemLabel(kind: ItemKind): String =
    names.label("item.${kind.id}", kind.label)

fun WorldGenConfig.itemLabel(itemId: String): String {
    ItemKind.byName(itemId)?.let { kind -> return names.label("item.${kind.id}", kind.label) }
    val def = ItemCatalog.byId(itemId)
    val default = def?.label ?: itemId.replace('_', ' ')
    return names.label("item.$itemId", default)
}

/** Legacy helper used by old code paths and tests. */
fun WorldGenConfig.itemLabel(kind: ItemKind, unused: Unit = Unit): String = itemLabel(kind)

fun WorldGenConfig.nodeLabel(kind: NodeKind): String =
    names.label("node.${kind.idPrefix}", kind.label)

fun WorldGenConfig.terrainLabel(terrain: Terrain): String =
    names.label("terrain.${terrain.name.lowercase(Locale.US)}", terrain.label)

/** Counted words for a configured item id, such as "2 berries" or "1 fallen stick". */
fun WorldGenConfig.itemCount(itemId: String, count: Int): String {
    val label = itemLabel(itemId)
    if (count == 1) {
        val one = when (itemId) {
            "berries" -> if (label == "berries") "berry" else label
            "cooked_berries" -> if (label == "cooked berries") "cooked berry" else label
            "mashed_berries" -> if (label == "mashed berries") "mashed berry" else label
            "fiber_strands" -> if (label == "fiber strands") "fiber strand" else label
            "seeds" -> if (label == "seeds") "seed" else label
            else -> label
        }
        return "1 $one"
    }
    // A few simple English plurals for the short catalog labels.
    val plural = when (itemId) {
        "berries" -> label
        "fiber_strands" -> label
        "seeds" -> label
        "cooked_berries" -> label
        "mashed_berries" -> label
        "pebble" -> if (label == "pebble") "pebbles" else label
        "fallen_stick" -> if (label == "fallen stick") "fallen sticks" else label
        "sharp_stone" -> if (label == "sharp stone") "sharp stones" else label
        "rock" -> if (label == "rock") "rocks" else label
        "fallen_log" -> if (label == "fallen log") "fallen logs" else label
        "handful_of_pebbles" -> label
        else -> label
    }
    return "$count $plural"
}

fun WorldGenConfig.itemCount(kind: ItemKind, count: Int): String = itemCount(kind.id, count)

/** "with 3 berries" / "picked clean" for a node amount, in configured words. */
fun WorldGenConfig.nodeAmountWords(kind: NodeKind, amount: Int): String =
    if (amount <= 0) {
        if (kind == NodeKind.BERRY_BUSH) "no berries on it" else "picked clean"
    } else {
        "with ${itemCount(kind.yieldItemId, amount)}"
    }

/** Legacy 4-item lookup kept for old callers and tests. */
fun WorldGenConfig.findItem(raw: String): ItemKind? {
    val clean = raw.trim().lowercase(Locale.US)
    ItemKind.byName(raw)?.let { return it }
    return ItemKind.entries.firstOrNull { kind ->
        val label = itemLabel(kind).lowercase(Locale.US)
        label == clean || label.replace(" ", "_") == clean.replace(" ", "_")
    }
}

/** Find a catalog item id by id, built-in label, alias, or configured label. */
fun WorldGenConfig.findItemId(raw: String): String? {
    val clean = raw.trim().lowercase(Locale.US)
    if (clean.isEmpty()) return null
    // Renamed labels win.
    for (def in ItemCatalog.ALL) {
        val label = itemLabel(def.id).lowercase(Locale.US)
        if (label == clean) return def.id
    }
    for (def in ItemCatalog.ALL) {
        if (ItemCatalog.aliasesFor(def.id, itemLabel(def.id)).any { it == clean }) return def.id
    }
    return ItemCatalog.byId(clean)?.id
}

/** "in a large open grassy area", "in the dense patch of trees", "on the sandy area near water edge". */
fun WorldGenConfig.terrainPhrase(terrain: Terrain): String {
    val label = terrainLabel(terrain)
    return when (terrain) {
        Terrain.MEADOW -> "in a $label"
        Terrain.WOODS -> "in the $label"
        Terrain.STREAM -> "in the $label"
        Terrain.ROCK_HOLE -> "in the $label"
        Terrain.WATER, Terrain.BROKEN_BRIDGE, Terrain.SHORE, Terrain.PATH, Terrain.CLIFF, Terrain.VANTAGE -> "on the $label"
    }
}
