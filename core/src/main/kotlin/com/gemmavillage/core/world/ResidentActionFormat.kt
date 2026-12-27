package com.gemmavillage.core.world

/**
 * World action format, locked at world creation and stored in the world record as its name.
 * Existing worlds and unknown stored values default to native tool calls, the behavior before
 * the fuzzy-text toggle.
 */
enum class ResidentActionFormat(val label: String, val description: String) {
    NATIVE_TOOL_CALLS(
        "Native tool calls",
        "Tool declarations are sent to the model and replies use native tool calls. " +
            "Environment updates arrive as role tool tool_response named environment. Roles: system frame, then tool/model turns; no user role.",
    ),
    FUZZY_TEXT(
        "Fuzzy text",
        "No tool declarations are sent. The seed frame asks for plain words and lists the verbs as ordinary words. " +
            "Replies are parsed for the first recognized verb. Environment updates arrive as plain text in a user turn, not tool responses. Roles: system frame, then user/model turns.",
    );

    companion object {
        /** Stored value to format. Unknown or old values fall back to native tool calls. */
        fun fromStored(raw: String?): ResidentActionFormat =
            entries.firstOrNull { it.name == raw } ?: NATIVE_TOOL_CALLS

        fun labelFor(raw: String?): String = fromStored(raw).label
    }
}
