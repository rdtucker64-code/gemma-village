package com.gemmavillage.core.world

import com.gemmavillage.core.config.WorldGenConfig
import java.util.Locale

/** Resolves configured thing labels and counted words for resident-facing text. */

fun WorldGenConfig.itemLabel(kind: ItemKind): String =
    names.label("item.${kind.id}", kind.label)

fun WorldGenConfig.nodeLabel(kind: NodeKind): String =
    names.label("node.${kind.idPrefix}", kind.label)

fun WorldGenConfig.terrainLabel(terrain: Terrain): String =
    names.label("terrain.${terrain.name.lowercase(Locale.US)}", terrain.label)

/** Plain counted words for resident text. A renamed item uses its label as given. */
fun WorldGenConfig.itemCount(kind: ItemKind, count: Int): String {
    val custom = names.overrides["item.${kind.id}"]?.trim()
    if (custom.isNullOrEmpty()) return kind.plainCount(count)
    return if (count == 1) "1 $custom" else "$count $custom"
}

/** "with 3 berries" / "picked clean" for a node amount, in configured words. */
fun WorldGenConfig.nodeAmountWords(kind: NodeKind, amount: Int): String =
    if (amount <= 0) "picked clean" else "with ${itemCount(kind.item, amount)}"

/** Find an item by id, built-in label, or configured label. */
fun WorldGenConfig.findItem(raw: String): ItemKind? {
    val clean = raw.trim().lowercase(Locale.US)
    ItemKind.byName(raw)?.let { return it }
    return ItemKind.entries.firstOrNull { kind ->
        val label = itemLabel(kind).lowercase(Locale.US)
        label == clean || label.replace(" ", "_") == clean.replace(" ", "_")
    }
}

/** "in a meadow", "in the woods", "on the shore", using configured terrain labels. */
fun WorldGenConfig.terrainPhrase(terrain: Terrain): String {
    val label = terrainLabel(terrain)
    return when (terrain) {
        Terrain.MEADOW -> "in a $label"
        Terrain.WOODS -> "in the $label"
        Terrain.WATER, Terrain.BROKEN_BRIDGE, Terrain.SHORE -> "on the $label"
    }
}
