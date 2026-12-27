package com.gemmavillage.core.prompt

import com.gemmavillage.core.config.BodyRuleConfig
import com.gemmavillage.core.config.Phenomenon
import com.gemmavillage.core.config.WorldConfig
import com.gemmavillage.core.world.BodySensations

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
    const val EVENING_QUESTION = "What happened, and what do you want to remember?"
    const val JOURNAL_HEADER = "You wrote down (other residents cannot read this)"

    fun morning(config: WorldConfig, sections: PromptSections): String =
        compose(config, sections, MORNING_QUESTION)

    fun evening(config: WorldConfig, sections: PromptSections): String =
        compose(config, sections, EVENING_QUESTION)

    private fun compose(config: WorldConfig, sections: PromptSections, question: String): String =
        buildString {
            appendLine("World rules")
            if (sections.worldRules.isEmpty()) {
                appendLine("(none)")
            } else {
                sections.worldRules.forEach { appendLine("- $it") }
            }
            appendLine()

            appendLine("Body")
            val bodyLines = ArrayList<String>()
            val thresholds = BodyRuleConfig()
            if (config.body.energyEnabled) {
                BodySensations.energyLine(sections.body.energy, thresholds, true)?.let { bodyLines += it }
            }
            if (config.body.hungerEnabled) {
                BodySensations.hungerLine(sections.body.hunger, thresholds, true)?.let { bodyLines += it }
            }
            BodySensations.healthLine(sections.body.health, thresholds)?.let { bodyLines += it }
            if (bodyLines.isEmpty()) appendLine("(nothing feels wrong)") else bodyLines.forEach { appendLine(it) }
            appendLine()

            appendLine("Tools")
            if (sections.tools.isEmpty()) {
                appendLine("(none)")
            } else {
                sections.tools.forEach { appendLine("- ${it.name} ${it.usage}: ${it.description}") }
            }
            appendLine()

            appendLine("Perception")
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
