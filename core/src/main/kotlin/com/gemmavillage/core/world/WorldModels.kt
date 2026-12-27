package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.model.ModelRunSettings
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

const val WORLD_SIZE = 64

@Serializable
data class TilePos(val x: Int, val y: Int) {
    fun inBounds(): Boolean = x in 0 until WORLD_SIZE && y in 0 until WORLD_SIZE
}

/** Terrain kinds on the 64x64 island. The map is stored as one character per tile. */
enum class Terrain(val code: Char, val label: String, val walkable: Boolean) {
    WATER('W', "water", false),
    SHORE('S', "shore", true),
    MEADOW('M', "meadow", true),
    WOODS('O', "woods", true),
    BROKEN_BRIDGE('B', "broken bridge", false);

    companion object {
        fun fromCode(code: Char): Terrain = entries.first { it.code == code }
    }
}

/** Read-only view of the generated terrain. */
class WorldMap(val cells: String) {
    init {
        require(cells.length == WORLD_SIZE * WORLD_SIZE) { "A 64x64 map needs 4096 cells." }
    }

    fun terrainAt(x: Int, y: Int): Terrain {
        require(x in 0 until WORLD_SIZE && y in 0 until WORLD_SIZE) { "Tile out of bounds: ($x,$y)" }
        return Terrain.fromCode(cells[y * WORLD_SIZE + x])
    }

    fun isWalkable(x: Int, y: Int): Boolean =
        x in 0 until WORLD_SIZE && y in 0 until WORLD_SIZE && terrainAt(x, y).walkable
}

@Serializable
enum class WorldKind { LIVING, TEST }

enum class WorldSpeed { NORMAL, FAST }

/** Persisted per-world metadata. [settings] holds the per-world model settings. */
data class WorldMeta(
    val worldId: String,
    val kind: WorldKind,
    val speed: WorldSpeed,
    val paused: Boolean,
    val stopped: Boolean,
    val nextSlotDueMs: Long,
    val lastProcessedSlot: Long,
    val modelId: String,
    val modelSha256: String,
    val backend: String,
    val actionFormat: String,
    val createdAtMs: Long,
    val settings: ModelRunSettings = ModelRunSettings(),
    val weatherConfig: String = WorldWeather.configSummary(),
)

data class WorldRecord(
    val state: WorldState,
    val stateHash: String,
    val meta: WorldMeta,
)

@Serializable
enum class TurnKind { ACTION, JOURNAL }

@Serializable
enum class InterventionKind {
    PAUSE,
    RESUME,
    STOP_TURN,
    STOP_SIMULATION,
    CLOCK_RESUMED_AFTER_GAP,
    SLOT_OVERRUN,
    TURN_FAILED,
}

@Serializable
data class InterventionRecord(
    val id: Long = 0,
    val worldId: String,
    val kind: InterventionKind,
    val reason: String,
    val turnId: String? = null,
    val slot: Long,
    val day: Int,
    val hour: Int,
    val atEpochMs: Long,
)

@Serializable
data class PublicEvent(
    val id: Int,
    val slot: Long,
    val text: String,
)

@Serializable
data class JournalEntry(
    val id: String,
    val worldId: String,
    val residentId: String,
    val day: Int,
    val slot: Long,
    val text: String,
    val createdAtEpochMs: Long = 0,
    /** Tile where the entry was written, for mechanical place relevance. -1 means unknown. */
    val x: Int = -1,
    val y: Int = -1,
    /** Plain place words where the entry was written, such as "in a meadow". */
    val place: String = "",
)

enum class ItemKind(val id: String, val label: String, val edible: Boolean, val property: String) {
    BERRIES("berries", "berries", true, "edible"),
    WOOD("wood", "wood", false, "hard"),
    FIBER("fiber", "fiber", false, "dry"),
    STONE("stone", "stone", false, "heavy");

    /** Plain counted words for resident text: "1 berry", "2 berries", "1 piece of wood". */
    fun plainCount(count: Int): String = when (this) {
        BERRIES -> if (count == 1) "1 berry" else "$count berries"
        WOOD -> if (count == 1) "1 piece of wood" else "$count pieces of wood"
        FIBER -> if (count == 1) "1 handful of fiber" else "$count handfuls of fiber"
        STONE -> if (count == 1) "1 stone" else "$count stones"
    }

    companion object {
        fun byName(raw: String): ItemKind? {
            val clean = raw.trim().lowercase()
            return entries.firstOrNull { it.id == clean || it.label == clean || (it == BERRIES && clean == "berry") }
        }
    }
}

enum class NodeKind(val idPrefix: String, val label: String, val item: ItemKind, val unitLabel: String) {
    BERRY_BUSH("berry_bush", "berry bush", ItemKind.BERRIES, "berries"),
    DEAD_BRANCH("wood_pile", "wood pile", ItemKind.WOOD, "pieces of wood"),
    FIBER_PLANT("fiber_plant", "fiber plant", ItemKind.FIBER, "handfuls of fiber"),
    LOOSE_STONE("loose_stone", "loose stone", ItemKind.STONE, "stones");

    fun amountWords(amount: Int): String = when {
        amount <= 0 -> "picked clean"
        else -> "with ${item.plainCount(amount)}"
    }
}

@Serializable
data class ResourceNode(
    val id: String,
    val kind: NodeKind,
    val x: Int,
    val y: Int,
    val amount: Int,
) {
    val pos: TilePos get() = TilePos(x, y)
}

/** What the resident is in the middle of. To continue, call the same verb again. */
@Serializable
sealed interface Activity {
    @Serializable
    @SerialName("resting")
    data object Resting : Activity

    @Serializable
    @SerialName("walking")
    data class Walking(val targetX: Int, val targetY: Int, val target: String = "") : Activity
}

@Serializable
data class ResidentState(
    val id: String = "resident_1",
    val name: String = "Resident 1",
    val x: Int = 30,
    val y: Int = 32,
    val energy: Int = 80,
    val hunger: Int = 30,
    val health: Int = 90,
    val inventory: Map<String, Int> = emptyMap(),
    val activity: Activity? = null,
    /** True during night sleep from the sleep call until the wake hour. */
    val asleep: Boolean = false,
    /** Known tile indices, sorted. */
    val known: List<Int> = emptyList(),
    /** Consecutive awake hours spent at zero energy. Drives the delayed health tick. */
    val zeroEnergyAwakeHours: Int = 0,
    /** Day number of the last written journal (0 = none yet). */
    val journaledDay: Int = 0,
    /** Highest public event id already shown to the resident. */
    val eventsSeen: Int = 0,
) {
    val pos: TilePos get() = TilePos(x, y)
}

@Serializable
data class WorldState(
    val schemaVersion: Int = 1,
    val worldId: String = "living",
    val kind: WorldKind = WorldKind.LIVING,
    val seed: Long = 1L,
    /** Sandbox hours since day 1, 06:00 (slot 0). One slot is one sandbox hour. */
    val slot: Long = 0L,
    val nextEventId: Int = 1,
    val events: List<PublicEvent> = emptyList(),
    val nodes: List<ResourceNode> = emptyList(),
    val resident: ResidentState = ResidentState(),
    val homeX: Int = 30,
    val homeY: Int = 32,
    val config: WorldConfig = WorldConfig.DEFAULT,
    val body: BodyRuleConfig = BodyRuleConfig(),
) {
    val home: TilePos get() = TilePos(homeX, homeY)
    fun isAtHome(): Boolean = resident.x == homeX && resident.y == homeY
}
