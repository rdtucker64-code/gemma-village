package com.gemmavillage.core.world

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.PromptConfig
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
    STREAM('R', "stream", false),
    SHORE('S', "sandy area near water edge", true),
    MEADOW('M', "large open grassy area", true),
    WOODS('O', "dense patch of trees", true),
    PATH('P', "worn ground", true),
    CLIFF('C', "sheer large rocks", false),
    VANTAGE('V', "upper rocks", true),
    ROCK_HOLE('H', "small hole in the rocks, dry", true),
    BROKEN_BRIDGE('B', "platform above the water, missing middle", false);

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
    /** Locked at world creation: real-time delay after a reply ends before the next prompt. */
    val replyDelayMs: Long = WorldClock.DEFAULT_REPLY_DELAY_MS,
    /** Locked at world creation: resident-facing update voice, stored by enum name. */
    val updateVoice: String = ResidentUpdateVoice.SECOND_PERSON.name,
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

enum class NodeKind(
    val idPrefix: String,
    val label: String,
    /** Item id yielded by a take, or the large thing id for targets. */
    val yieldItemId: String,
    val unitLabel: String,
    val takeAll: Boolean = false,
    val takeable: Boolean = true,
) {
    BERRY_BUSH("berry_bush", "bush", "berries", "berries", takeAll = true),
    /** Legacy node value kept only so old snapshots decode; TEST loads migrate it to fallen stick ground items. */
    DEAD_BRANCH("fallen_stick", "fallen stick", "fallen_stick", "fallen sticks"),
    FIBER_PLANT("fiber_plant", "fiber plant", "fiber_strands", "fiber strands", takeAll = true),
    LOOSE_STONE("loose_stone", "loose stone", "pebble", "pebbles"),
    SEED_HEADS("seed_heads", "seed heads", "seeds", "seeds"),
    ROCK("rock", "rock", "rock", "rocks"),
    FALLEN_LOG("fallen_log", "fallen log", "fallen_log", "fallen logs"),
    BOULDER("boulder", "boulder", "boulder", "boulders", takeable = false),
    STANDING_TREE("standing_tree", "standing tree", "standing_tree", "standing trees", takeable = false);

    /** Legacy compatibility for old callers that expect a base item kind. */
    val item: ItemKind
        get() = when (yieldItemId) {
            "berries" -> ItemKind.BERRIES
            "fiber_strands" -> ItemKind.FIBER
            "pebble", "rock", "boulder", "sharp_stone" -> ItemKind.STONE
            else -> ItemKind.WOOD
        }

    fun amountWords(amount: Int): String = when {
        amount <= 0 -> if (this == BERRY_BUSH) "no berries on it" else "picked clean"
        else -> "with $amount ${unitLabel}"
    }

    companion object {
        fun byIdPrefix(prefix: String): NodeKind? = entries.firstOrNull { it.idPrefix == prefix }
    }
}

@Serializable
data class ResourceNode(
    val id: String,
    val kind: NodeKind,
    val x: Int,
    val y: Int,
    val amount: Int,
    val maxAmount: Int = amount,
    val regrowthProgress: Double = 0.0,
    /** Item id this node yields; blank keeps the NodeKind default (used by migrated nodes). */
    val itemId: String = "",
) {
    val pos: TilePos get() = TilePos(x, y)
    val yieldItem: String get() = itemId.ifBlank { kind.yieldItemId }
}

@Serializable
data class ItemStack(val itemId: String, val count: Int = 1)

@Serializable
enum class Season(val label: String) {
    SPRING("spring"),
    SUMMER("summer"),
    FALL("fall"),
    WINTER("winter");

    companion object {
        fun fromStored(raw: String?): Season =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) } ?: SPRING
    }
}

@Serializable
enum class AnimalKind(val idPrefix: String, val label: String) {
    RABBIT("rabbit", "rabbit"),
    BIRD("bird", "bird"),
    FISH("fish", "fish"),
    INSECTS("insects", "insects");

    companion object {
        fun fromStored(raw: String?): AnimalKind? =
            entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) || it.idPrefix.equals(raw?.trim(), ignoreCase = true) }
    }
}

@Serializable
data class AnimalEntity(
    val id: String,
    val kind: AnimalKind,
    val x: Int,
    val y: Int,
    val homeX: Int = x,
    val homeY: Int = y,
    val alive: Boolean = true,
    val hiding: Boolean = false,
    val lastMovedSlot: Long = 0L,
) {
    val pos: TilePos get() = TilePos(x, y)
}

@Serializable
enum class PlacedKind { GROUND_ITEM, PLATFORM, FIRE, PLANTED_SEEDS, BURIED_ITEM, SHELTER_IMPROVEMENT, BURROW, SNARE }

@Serializable
data class PlacedThing(
    val id: String,
    val x: Int,
    val y: Int,
    val kind: PlacedKind,
    val itemId: String? = null,
    val count: Int = 1,
    val burnRounds: Int = 0,
    val growthStage: Int = 0,
    val growthHours: Double = 0.0,
    val snareArmed: Boolean = true,
    val caughtKind: AnimalKind? = null,
) {
    val pos: TilePos get() = TilePos(x, y)
}

@Serializable
data class WorkProgress(
    val recipeId: String,
    val targetRef: String,
    val inputRefs: List<String>,
    val roundsDone: Int = 0,
    val lastSlot: Long = 0L,
)

@Serializable
enum class EffectKind { SPARKS, SMOKE, HEAT, TRACKS }

@Serializable
data class TimedEffect(
    val id: String,
    val kind: EffectKind,
    val x: Int,
    val y: Int,
    val anchorId: String? = null,
    val roundsLeft: Int,
)

/**
 * Sleep kinds. NAP is a legacy value kept only so old snapshots decode; no new nap starts.
 */
@Serializable
enum class SleepKind { NAP, LONG_REST, COLLAPSE }

/** One pending spoken approach from another resident, answered in the receiver's own turn. */
@Serializable
data class TalkRequest(
    val id: String,
    val fromId: String,
    val toId: String,
    val text: String,
    val slot: Long,
)

/** One shared dialogue line in a separate dialog channel. Channels are keyed by participants (3+ supported). */
@Serializable
data class DialogEntry(
    val id: String,
    val channel: String,
    val fromId: String,
    val toId: String? = null,
    val text: String,
    val slot: Long,
    /** message, accept, or decline. */
    val kind: String = "message",
    /** Exchange time in in-world minutes (about one minute per exchange). */
    val minutes: Int = 1,
)

/** What the resident saw at the last look_around. Tool availability reads this, not live nodes. */
@Serializable
data class PerceivedNode(
    val id: String,
    val kind: NodeKind,
    val x: Int,
    val y: Int,
    val amount: Int,
    /** True when the thing was within taking reach at the moment of the look. */
    val inReach: Boolean,
)

@Serializable
data class PerceptionMemory(
    val slot: Long,
    val nodes: List<PerceivedNode>,
)

/** What the resident is in the middle of. To continue, call the same verb again. */
@Serializable
sealed interface Activity {
    @Serializable
    @SerialName("resting")
    data object Resting : Activity

    @Serializable
    @SerialName("walking")
    data class Walking(val targetX: Int, val targetY: Int, val target: String = "") : Activity

    @Serializable
    @SerialName("sleeping")
    data class Sleeping(
        val kind: SleepKind,
        val turnsRemaining: Int,
        val startedSlot: Long = -1L,
    ) : Activity

    @Serializable
    @SerialName("following")
    data class Following(
        val residentId: String,
        val targetName: String = "",
    ) : Activity
}

@Serializable
data class ResidentState(
    val id: String = "resident_1",
    val name: String = "Resident 1",
    val x: Int = 30,
    val y: Int = 32,
    val energy: Int = 100,
    val hunger: Int = 30,
    val health: Int = 90,
    /** Legacy schema-3 inventory; read for migrated fixtures, never written by new rules. */
    val inventory: Map<String, Int> = emptyMap(),
    /** Small carried items and passive woven shapes. */
    val pack: List<ItemStack> = emptyList(),
    /** The one carried medium item. Woven shapes never go here. */
    val hand: ItemStack? = null,
    /** Combine and cutting progress that survives interruption. */
    val work: List<WorkProgress> = emptyList(),
    val activity: Activity? = null,
    /** True while sleeping (long rest or forced collapse sleep). */
    val asleep: Boolean = false,
    /** Known tile indices, sorted. */
    val known: List<Int> = emptyList(),
    /** Legacy field kept for old snapshots; collapse sleep replaces the zero-energy health tick. */
    val zeroEnergyAwakeHours: Int = 0,
    /** Legacy field kept for old snapshots; compression bookkeeping replaces the daily journal cap. */
    val journaledDay: Int = 0,
    /** Highest public event id already shown to the resident. */
    val eventsSeen: Int = 0,
    /** Snapshot from the last look_around; null before the first look. */
    val perception: PerceptionMemory? = null,
    /** Free information verbs already used in this turn: look_around, check_body, check_pack. */
    val infoCallsThisTurn: List<String> = emptyList(),
    /** Awake action turns since the last successful compression. */
    val awakeTurnsSinceCompression: Int = 0,
    /** Slot of the last successful compression write; -1 means none yet. */
    val lastCompressionSlot: Long = -1L,
    /** True when a compression round is owed on waking from collapse. */
    val pendingCompression: Boolean = false,
    /** Sleep requested after the pre-sleep compression round. */
    val pendingSleep: SleepKind? = null,
    /** Plain-rest energy already restored in this awake period. */
    val restGainUsed: Int = 0,
    /** Journal entries written by this resident, used for unique ids. */
    val journalCount: Int = 0,
    /** Threshold alerts waiting for the next conversation update; delivered once then cleared. */
    val pendingAlerts: List<String> = emptyList(),
    /** Result of the last reply, delivered as the next environment/tool message. */
    val pendingResult: String = "",
    /** One fixable-refusal offer waiting for the next reply; null when none is pending. */
    val pendingOffer: RefusalOffer? = null,
    /** True when the persistent action conversation has a live seed for this resident. */
    val conversationSeeded: Boolean = false,
    /** Consecutive information-only replies (look/check_body/check_pack). */
    val consecutiveInfoReplies: Int = 0,
    /** Consecutive physics-refused action replies (first is free, second advances time). */
    val consecutiveRefusals: Int = 0,
    /** Total model replies in this world for this resident. */
    val replyCount: Int = 0,
    /** Token bookkeeping for the current conversation window (seed + updates + replies). */
    val contextSeedTokens: Int = 0,
    val contextUpdateTokens: Int = 0,
    val contextReplyTokens: Int = 0,
    val windowReplies: Int = 0,
    /** Raw ambient perception lines last sent to the model in a seed or update. */
    val lastPerception: List<String> = emptyList(),
    /** True when the next update must send the full perception layer after a walk or place change. */
    val perceptionDirty: Boolean = false,
    /** True when the next update sends only the result after a refusal or information reply. */
    val resultOnlyNextUpdate: Boolean = false,
    /** This resident's own body parameters (primary resident mirrors the world-level copy). */
    val body: BodyRuleConfig = BodyRuleConfig(),
    /** This resident's own prompt sections, toggles, verbs, and preset. */
    val prompts: PromptConfig = PromptConfig(),
    /** Selected prompt preset id for this resident. */
    val promptPresetId: String = "default",
    /** Home tile for this resident. -1 falls back to the world home. */
    val homeX: Int = -1,
    val homeY: Int = -1,
    /** Observer pause for this resident only; other residents keep acting. */
    val paused: Boolean = false,
    /** Residents this resident has met or been introduced to. */
    val knownResidents: List<String> = emptyList(),
    /** Spoken approaches waiting for this resident's accept or decline in their own turn. */
    val pendingTalks: List<TalkRequest> = emptyList(),
) {
    val pos: TilePos get() = TilePos(x, y)
}

@Serializable
data class WorldState(
    val schemaVersion: Int = 6,
    val worldId: String = "living",
    val kind: WorldKind = WorldKind.LIVING,
    val seed: Long = 1L,
    /** 15-minute turns since day 1, 06:00 (slot 0). 4 turns per hour, 96 per day. */
    val slot: Long = 0L,
    val nextEventId: Int = 1,
    val events: List<PublicEvent> = emptyList(),
    val nodes: List<ResourceNode> = emptyList(),
    val placed: List<PlacedThing> = emptyList(),
    val effects: List<TimedEffect> = emptyList(),
    val animals: List<AnimalEntity> = emptyList(),
    val animalRegrowthProgress: Double = 0.0,
    val nextThingSeq: Int = 1,
    /** Deterministic counter for loose-head slip rolls and other seeded world luck. */
    val rngCounter: Long = 0L,
    val resident: ResidentState = ResidentState(),
    /** Additional residents after the primary resident. The primary stays in [resident]. */
    val residents: List<ResidentState> = emptyList(),
    val homeX: Int = 30,
    val homeY: Int = 32,
    val config: WorldConfig = WorldConfig.DEFAULT,
    val body: BodyRuleConfig = BodyRuleConfig(),
    /** Shared dialogue channel entries, separate from journals and turn history. */
    val dialogue: List<DialogEntry> = emptyList(),
    /** Accumulated talk exchange minutes shown in observer details. */
    val talkMinutes: Int = 0,
    /** Completed talk exchanges per dialog channel since the last non-talk world action. */
    val dialogExchanges: Map<String, Int> = emptyMap(),
    /** Plain observer note written by an explicit migration; blank on new worlds. */
    val migrationNote: String = "",
) {
    val home: TilePos get() = TilePos(homeX, homeY)
    fun isAtHome(): Boolean = resident.x == homeX && resident.y == homeY

    /** All residents in canonical order: primary first, then additional residents. */
    fun allResidents(): List<ResidentState> = listOf(resident) + residents

    fun residentById(id: String): ResidentState? = allResidents().firstOrNull { it.id == id }

    fun homeTileFor(resident: ResidentState): TilePos =
        if (resident.homeX >= 0 && resident.homeY >= 0) TilePos(resident.homeX, resident.homeY) else TilePos(homeX, homeY)

    /** Replaces one resident wherever it lives (primary or additional list). */
    fun updateResident(id: String, transform: (ResidentState) -> ResidentState): WorldState {
        if (resident.id == id) return copy(resident = transform(resident))
        if (residents.none { it.id == id }) return this
        return copy(residents = residents.map { if (it.id == id) transform(it) else it })
    }

    /**
     * Returns a view where [id] is the acting resident (state.resident), its own body and prompt
     * config are active, and its home is the world home. All other residents stay in [residents].
     */
    fun perspective(id: String): WorldState {
        if (resident.id == id) return this
        val target = residents.firstOrNull { it.id == id } ?: return this
        val others = listOf(resident) + residents.filter { it.id != id }
        val home = homeTileFor(target)
        return copy(
            resident = target,
            residents = others,
            body = target.body,
            config = config.copy(prompts = target.prompts),
            homeX = home.x,
            homeY = home.y,
        )
    }

    /**
     * Returns a canonical view with [primaryId] back in [resident] and the world body/prompt
     * config restored to the primary resident's copies, keeping all resident changes.
     */
    fun restorePrimary(primaryId: String, primaryBody: BodyRuleConfig, primaryConfig: WorldConfig): WorldState {
        val list = allResidents()
        val primary = list.firstOrNull { it.id == primaryId } ?: return this
        val others = list.filter { it.id != primaryId }
        val home = homeTileFor(primary)
        return copy(
            resident = primary,
            residents = others,
            body = primaryBody,
            config = primaryConfig,
            homeX = home.x,
            homeY = home.y,
        )
    }
}
