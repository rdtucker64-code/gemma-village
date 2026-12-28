package com.gemmavillage.core.world

import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/** The nearest valid alternative offered after a fixable refusal. */
@Serializable
enum class RefusalOfferKind {
    /** Rest or sleep with too much energy: offer do_nothing. */
    DO_NOTHING,
    /** Eat a thing in reach but not carried: offer taking it into the pack first. */
    TAKE_TO_EAT,
    /** Take a thing out of reach: offer walking to it. */
    WALK_TO_TAKE,
    /** Examine a thing out of range: offer getting closer to it. */
    WALK_CLOSER_EXAMINE,
}

/**
 * One pending refusal offer. It is valid only for the next reply after the refusing turn:
 * accepting runs the nearest valid alternative, declining runs the resident's own choice,
 * and any other next reply lets the offer expire.
 */
@Serializable
data class RefusalOffer(
    val kind: RefusalOfferKind,
    val prompt: String = "",
    /** Plain target words for the fallback tool call and observer log. */
    val target: String = "",
    /** Stable node or placed id when the offer targets one. */
    val targetId: String = "",
    /** Item requested by a take-to-eat offer. */
    val itemId: String = "",
    /** Reply count after which this offer is stale. */
    val expiresAfterReplyCount: Int = 0,
)

/** How one reply answers a pending refusal offer. */
data class OfferDecision(
    val accepted: Boolean = false,
    val declined: Boolean = false,
    /** A plain no with no other action to run. */
    val declineNoAction: Boolean = false,
)

/**
 * Parses yes/no fallbacks and runs the offered alternative. Accepting with a plain yes, the
 * matching tool call, or plain agreeing words all run the same fallback. Any other tool call
 * or a no declines the offer and lets the resident's own choice run. Confirmations state what
 * actually changed, including real inventory changes.
 */
object RefusalOffers {
    private val YES_WORDS = setOf("yes", "yeah", "ok", "okay", "sure", "yep", "yup", "alright")
    private val NO_WORDS = setOf("no", "nope", "nah", "naw")
    private val WORDS = Regex("[a-z]+")
    private val NEGATIVE_PHRASE = Regex("\\b(don't|do not|won't|will not|cannot|can't)\\b")

    fun expectedTool(offer: RefusalOffer): String = when (offer.kind) {
        RefusalOfferKind.DO_NOTHING -> "do_nothing"
        RefusalOfferKind.TAKE_TO_EAT -> "take"
        RefusalOfferKind.WALK_TO_TAKE, RefusalOfferKind.WALK_CLOSER_EXAMINE -> "walk_to"
    }

    fun fallbackCall(offer: RefusalOffer): ActionCall = when (offer.kind) {
        RefusalOfferKind.DO_NOTHING -> ActionCall("do_nothing", emptyMap())
        RefusalOfferKind.TAKE_TO_EAT ->
            ActionCall("take", mapOf("target" to offer.target.ifBlank { offer.targetId }))
        RefusalOfferKind.WALK_TO_TAKE, RefusalOfferKind.WALK_CLOSER_EXAMINE ->
            ActionCall("walk_to", mapOf("target" to offer.target.ifBlank { offer.targetId }))
    }

    private fun firstWord(text: String): String? =
        WORDS.find(text.lowercase(Locale.US))?.value

    fun textAgrees(offer: RefusalOffer, text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        if (firstWord(clean) in YES_WORDS) return true
        val lower = clean.lowercase(Locale.US)
        if (NEGATIVE_PHRASE.containsMatchIn(lower)) return false
        return when (offer.kind) {
            RefusalOfferKind.DO_NOTHING ->
                Regex("\\b(do nothing|stay still|sit still|remain still|wait)\\b").containsMatchIn(lower)
            RefusalOfferKind.TAKE_TO_EAT ->
                Regex("\\b(take|grab|pick|pluck|collect)\\b").containsMatchIn(lower)
            RefusalOfferKind.WALK_TO_TAKE, RefusalOfferKind.WALK_CLOSER_EXAMINE ->
                Regex("\\b(walk|go|move|head|approach|get closer|walk closer|come closer)\\b").containsMatchIn(lower)
        }
    }

    fun textDeclines(text: String): Boolean = firstWord(text) in NO_WORDS

    fun decide(offer: RefusalOffer, calls: List<ActionCall>, text: String): OfferDecision {
        val call = calls.firstOrNull()
        if (textDeclines(text)) {
            return OfferDecision(declined = true, declineNoAction = call == null)
        }
        if (call != null) {
            return if (call.tool == expectedTool(offer)) {
                OfferDecision(accepted = true)
            } else {
                OfferDecision(declined = true)
            }
        }
        if (textAgrees(offer, text)) return OfferDecision(accepted = true)
        return OfferDecision()
    }

    /** Run the offered alternative and return its honest confirmation text. */
    fun executeFallback(state: WorldState, offer: RefusalOffer): CallResult {
        val base = state.copy(resident = state.resident.copy(pendingOffer = null))
        val res = WorldRules.applyFallback(base, offer)
        var text = res.resultText
        if (res.applied) {
            text = when (offer.kind) {
                RefusalOfferKind.DO_NOTHING -> "You do nothing instead. ${res.resultText}"
                RefusalOfferKind.TAKE_TO_EAT -> takeConfirmation(base, res.state, offer.itemId) ?: res.resultText
                RefusalOfferKind.WALK_TO_TAKE -> walkConfirmation(res.state, offer, "take from it", res.resultText)
                RefusalOfferKind.WALK_CLOSER_EXAMINE -> walkConfirmation(res.state, offer, "examine it", res.resultText)
            }
        }
        val finalState = res.state.copy(resident = res.state.resident.copy(pendingOffer = null))
        return res.copy(state = finalState, resultText = text, offer = null)
    }

    private fun takeConfirmation(before: WorldState, after: WorldState, itemId: String): String? {
        if (itemId.isBlank()) return null
        val taken = CarryRules.carriedCount(after, itemId) - CarryRules.carriedCount(before, itemId)
        if (taken <= 0) return null
        val gen = after.config.generation
        val label = gen.itemLabel(itemId)
        val pluralLabel = !label.endsWith("s", ignoreCase = true)
        val words = if (taken == 1 && pluralLabel) {
            gen.itemCount(itemId, 1).substringAfter(' ', label)
        } else {
            gen.itemCount(itemId, maxOf(2, taken)).substringAfter(' ', label)
        }
        val cap = words.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
        val pronoun = if (taken == 1 && pluralLabel) "it" else "them"
        return "$cap added to your pack. You can eat $pronoun now."
    }

    private fun targetDistance(state: WorldState, offer: RefusalOffer): Int? {
        if (offer.targetId.isNotBlank()) {
            state.nodes.firstOrNull { it.id == offer.targetId }?.let { node ->
                return max(abs(node.x - state.resident.x), abs(node.y - state.resident.y))
            }
            state.placed.firstOrNull { it.id == offer.targetId }?.let { placed ->
                return max(abs(placed.x - state.resident.x), abs(placed.y - state.resident.y))
            }
        }
        if (offer.target.isNotBlank()) {
            val ref = ThingResolver.find(state, offer.target) ?: return null
            return max(abs(ref.x - state.resident.x), abs(ref.y - state.resident.y))
        }
        return null
    }

    private fun walkConfirmation(
        state: WorldState,
        offer: RefusalOffer,
        purpose: String,
        baseText: String,
    ): String {
        val distance = targetDistance(state, offer) ?: return baseText
        val threshold = if (offer.kind == RefusalOfferKind.WALK_TO_TAKE) {
            state.body.takeReachTiles
        } else {
            ThingResolver.EXAMINE_RANGE
        }
        if (distance > threshold) return baseText
        val arrived = if (distance == 0) " You have arrived." else ""
        return "$baseText$arrived You are close enough to $purpose."
    }
}
