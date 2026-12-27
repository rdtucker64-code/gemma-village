package com.gemmavillage.core.world

/**
 * Resident-facing update voice, locked at world creation and stored in the world record as its
 * name. Existing worlds and unknown stored values default to second person, the behavior before
 * the voice toggle. The voice changes wording only: no new instructions, goals, or role text.
 */
enum class ResidentUpdateVoice(val label: String, val description: String) {
    SECOND_PERSON(
        "Second person",
        "Updates address her as \"you\": \"You take 1 stone. Your stomach feels hollow.\" " +
            "Trigger: \"You are awake.\" Seed frame and compression question unchanged.",
    ),
    NAME_ADDRESSED(
        "Name-addressed",
        "Updates start with her recorded name: \"Tessa — you take 1 stone. Your stomach feels hollow.\" " +
            "Trigger: \"Tessa, you are awake.\" Seed frame otherwise unchanged. " +
            "A blank recorded name falls back to second person.",
    ),
    FIRST_PERSON(
        "First-person sensation",
        "Updates are written as her own experience: \"I take 1 stone. My stomach feels hollow.\" " +
            "Trigger: \"I am awake.\" Compression question: \"What happened, and what do I want to remember?\" " +
            "The journal honesty line stays exact.",
    );

    companion object {
        /** Stored value to voice. Unknown or old values fall back to second person. */
        fun fromStored(raw: String?): ResidentUpdateVoice =
            entries.firstOrNull { it.name == raw } ?: SECOND_PERSON

        fun labelFor(raw: String?): String = fromStored(raw).label
    }
}
