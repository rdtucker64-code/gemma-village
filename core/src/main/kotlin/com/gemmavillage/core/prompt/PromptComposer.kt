package com.gemmavillage.core.prompt

import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WorldConfig

/** Body facts shown to a resident. Values are clamped to 0..100 by the rules. */
data class BodyState(val energy: Int, val hunger: Int, val health: Int) {
    init {
        require(energy in 0..100) { "Energy out of range: $energy" }
        require(hunger in 0..100) { "Hunger out of range: $hunger" }
        require(health in 0..100) { "Health out of range: $health" }
    }
}

data class ToolText(val name: String, val usage: String, val description: String)

/**
 * The only sections a resident prompt can hold. There is no persona, trait, or goal field.
 * World rules come from the rule table; nothing here invents goals.
 */
data class PromptSections(
    val worldRules: List<String>,
    val tools: List<ToolText>,
    val body: BodyState,
    val weather: Phenomenon,
    val isNight: Boolean,
    val perception: List<String>,
    val ownJournal: List<String>,
)

/**
 * Phase 0 prompt skeleton. It proves the allowlist, the exact morning question, and that
 * weather words and body facts come from stored config.
 */
object PromptComposer {
    const val MORNING_QUESTION = "What do you do?"
    const val EVENING_QUESTION = "What happened today, and what do you want to remember?"
    const val JOURNAL_HEADER = "OWN JOURNAL (other residents cannot read this)"

    fun morning(config: WorldConfig, sections: PromptSections): String =
        compose(config, sections, MORNING_QUESTION)

    fun evening(config: WorldConfig, sections: PromptSections): String =
        compose(config, sections, EVENING_QUESTION)

    private fun compose(config: WorldConfig, sections: PromptSections, question: String): String =
        buildString {
            appendLine("WORLD RULES")
            if (sections.worldRules.isEmpty()) {
                appendLine("(none)")
            } else {
                sections.worldRules.forEach { appendLine("- $it") }
            }
            appendLine()

            appendLine("BODY")
            if (config.body.energyEnabled) {
                appendLine("Energy: ${sections.body.energy}/100")
            }
            if (config.body.hungerEnabled) {
                appendLine("Hunger: ${sections.body.hunger}/100")
            }
            appendLine("Health: ${sections.body.health}/100")
            appendLine()

            appendLine("TOOLS")
            if (sections.tools.isEmpty()) {
                appendLine("(none)")
            } else {
                sections.tools.forEach { appendLine("- ${it.name} ${it.usage}: ${it.description}") }
            }
            appendLine()

            appendLine("PERCEPTION")
            appendLine("Time of day: ${if (sections.isNight) "night" else "day"}")
            appendLine("Weather: ${config.phenomena.labelFor(sections.weather)}")
            sections.perception.forEach { appendLine("- $it") }
            appendLine()

            appendLine(JOURNAL_HEADER)
            if (sections.ownJournal.isEmpty()) {
                appendLine("(none)")
            } else {
                sections.ownJournal.forEach { appendLine("- $it") }
            }
            appendLine()

            append(question)
        }
}
